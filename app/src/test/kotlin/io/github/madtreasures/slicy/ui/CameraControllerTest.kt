package io.github.madtreasures.slicy.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.camera.CameraPins
import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.CameraListener
import io.github.madtreasures.slicy.printerlink.camera.CameraState
import io.github.madtreasures.slicy.printerlink.camera.JpegFrame
import io.github.madtreasures.slicy.printerlink.camera.UnreachableCause
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class CameraControllerTest : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val main = shadowOf(Looper.getMainLooper())
    private val printer = SavedPrinter("one", "", "192.168.1.5", "S1", "test", "N1", "a".repeat(64))
    private val other = printer.copy(id = "two", ip = "192.168.1.6", serial = "S2")
    private val info = CameraInfo(true, CameraKind.JPEG_STREAM)
    private val online = PrintersState(true, listOf(printer, other), printer.id, LinkState.Online, PrinterStatus(camera = info))
    private val queue = ArrayDeque<Runnable>()
    private var denied = false
    private val connections = mutableListOf<Connection>()
    private val camera = CameraController(app, queue::addLast, ::Connection) { denied }
    private lateinit var monitor: Closeable

    private inner class Connection(val endpoint: PrinterEndpoint, val listener: CameraListener) : LiveStream {
        val reports = mutableListOf<CameraInfo>()
        var closed = false

        override fun start(info: CameraInfo) {
            assertTrue("close before open", connections.all { it.closed })
            connections += this
            reports += info
        }

        override fun update(info: CameraInfo) {
            check(!closed)
            reports += info
        }

        override fun close() {
            check(!closed)
            closed = true
            listener.onState(CameraState.Closed)
        }
    }

    @Before
    fun register() {
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        monitor = camera.observe(lifecycle)
    }

    @After
    fun dispose() {
        monitor.close()
        camera.close()
        drain()
        assertTrue(connections.all { it.closed })
    }

    private fun drain() {
        do {
            while (queue.isNotEmpty()) queue.removeFirst().run()
            main.idle()
        } while (queue.isNotEmpty())
    }

    private fun live(): Connection {
        lifecycle.currentState = Lifecycle.State.RESUMED
        camera.update(online, visible = true)
        camera.setInViewport(true)
        drain()
        return connections.last()
    }

    @Test
    fun onlyVisibleResumedAndUnlockedWithOneViewerAcrossLayouts() {
        camera.update(online, visible = true)
        camera.setInViewport(true)
        lifecycle.currentState = Lifecycle.State.STARTED
        drain()
        assertTrue(connections.isEmpty())
        val first = live()
        camera.update(online, visible = true)
        camera.setInViewport(true)
        drain()
        assertSame(first, connections.single())
        camera.setInViewport(false)
        drain()
        assertTrue(first.closed)
        camera.setInViewport(true)
        drain()
        lifecycle.currentState = Lifecycle.State.STARTED
        drain()
        assertTrue(connections.last().closed)
        lifecycle.currentState = Lifecycle.State.RESUMED
        drain()
        assertFalse(connections.last().closed)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        drain()
        assertTrue(connections.last().closed)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        drain()
        assertEquals(3, connections.size)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        drain()
        assertEquals(4, connections.size)
        camera.update(online, visible = false)
        drain()
        assertTrue(connections.last().closed)
        assertEquals(CameraState.Closed, camera.state)
        camera.update(online, visible = true)
        drain()
        assertEquals("wait for the new viewport", 4, connections.size)
        camera.setInViewport(true)
        drain()
        assertEquals(5, connections.size)
        camera.close()
        camera.retry()
        drain()
        assertTrue(connections.last().closed)
    }

    @Test
    fun untrustedOfflineOrUnconfiguredMainConnectionNeverStartsTheCamera() {
        denied = true
        lifecycle.currentState = Lifecycle.State.RESUMED
        camera.update(online, visible = true)
        camera.setInViewport(true)
        drain()
        denied = false
        for (state in listOf(
            online.copy(link = null),
            online.copy(link = LinkState.Connecting),
            online.copy(link = LinkState.Offline(LinkProblem.CERTIFICATE_UNKNOWN, "", null, false)),
            online.copy(printers = listOf(printer.copy(accessCode = ""))),
            online.copy(activeId = ""),
        )) {
            camera.update(state, visible = true)
            drain()
        }
        assertTrue(connections.isEmpty())
        camera.update(online, visible = true)
        camera.update(online, visible = false) // worker has not started yet
        drain()
        assertTrue(connections.isEmpty())
        val viewer = live()
        denied = true
        camera.update(online, visible = true)
        drain()
        assertTrue(viewer.closed)
    }

    @Test
    fun newReportsGoToTheSameViewerButANewPrinterModelOrSessionReplacesIt() {
        val original = live()
        val disabled = info.copy(liveViewDisabled = true)
        camera.update(online.copy(status = PrinterStatus(camera = disabled)), visible = true)
        drain()
        assertEquals(listOf(info, disabled), original.reports)
        val reported = online.copy(status = PrinterStatus(camera = info, capabilities = PrinterCapabilities.of(PrinterModels.byCode("O1D"))))
        camera.update(reported, visible = true)
        drain()
        assertTrue(original.closed)
        assertEquals("O1D", connections.last().endpoint.model)
        val before = camera.pictures
        camera.update(reported.copy(connectionId = 2), visible = true)
        drain()
        assertNotSame(before, camera.pictures)
        val old = connections.last()
        old.listener.onState(CameraState.WrongAccessCode) // posted while current, delivered after switch
        camera.update(online.copy(activeId = other.id), visible = true)
        drain()
        assertTrue(old.closed)
        assertEquals(other.toEndpoint(), connections.last().endpoint)
        assertEquals(other.ip, camera.ip)
        old.listener.onState(CameraState.DisabledOnPrinter)
        drain()
        assertEquals(CameraState.Connecting(info.kind), camera.state)
        val current = connections.last()
        camera.retry()
        drain()
        assertTrue(current.closed)
        assertFalse(connections.last().closed)
    }

    @Test
    fun acceptOnlyTheCurrentCameraCertificateAndKeepThePrinterPin() {
        val viewer = live()
        val pins = CameraPins(app)
        val cert = CertificateInfo("b".repeat(64), "Camera", "", 0)
        val mismatch = CameraState.CertificateProblem(LinkProblem.SERIAL_MISMATCH, cert)
        viewer.listener.onState(mismatch)
        drain()
        camera.accept(mismatch)
        drain()
        assertNull(pins.get(printer.serial))
        val first = mismatch.copy(problem = LinkProblem.CERTIFICATE_UNKNOWN)
        viewer.listener.onState(first)
        drain()
        camera.accept(first.copy())
        drain()
        assertNull(pins.get(printer.serial))
        camera.accept(first)
        drain()
        assertEquals(cert.sha256, pins.get(printer.serial))
        val accepted = connections.last()
        assertEquals(printer.pinnedCertificate, accepted.endpoint.pinnedCertificate)
        assertEquals(cert.sha256, accepted.endpoint.cameraPinnedCertificate)
        val different = first.copy(problem = LinkProblem.CERTIFICATE_CHANGED, certificate = cert.copy(sha256 = "c".repeat(64)))
        accepted.listener.onState(different)
        drain()
        camera.accept(different)
        camera.update(online.copy(activeId = other.id), visible = true)
        drain()
        assertEquals(cert.sha256, pins.get(printer.serial))
        assertNull(pins.get(other.serial))
        assertNull(connections.last().endpoint.cameraPinnedCertificate)
    }

    @Test
    fun framesExpireDuringInterruptionsAndNeverCrossViewerBoundaries() {
        val viewer = live()
        val jpeg = ByteArrayOutputStream()
        Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, jpeg)
        val frame = JpegFrame(jpeg.toByteArray(), 100)
        val streaming = CameraState.Streaming(info.kind, CameraCodec.JPEG, 32, 16)
        viewer.listener.onState(streaming)
        viewer.listener.onFrame(frame)
        drain()
        assertTrue(camera.pictures.ready)
        val lost = CameraState.Unreachable(UnreachableCause.LOST)
        viewer.listener.onState(lost)
        drain()
        assertEquals(lost, camera.state)
        assertTrue(camera.pictures.ready)
        main.idleFor(3, TimeUnit.SECONDS)
        assertFalse(camera.pictures.ready)
        viewer.listener.onState(streaming)
        viewer.listener.onFrame(frame)
        viewer.listener.onState(lost)
        viewer.listener.onState(streaming)
        viewer.listener.onFrame(frame)
        drain()
        main.idleFor(4, TimeUnit.SECONDS)
        assertTrue(camera.pictures.ready)
        viewer.listener.onState(CameraState.DisabledOnPrinter)
        drain()
        assertFalse(camera.pictures.ready)
        camera.retry()
        drain()
        viewer.listener.onState(streaming)
        viewer.listener.onFrame(frame)
        drain()
        assertFalse(camera.pictures.ready)
    }

    @Test
    fun productionWorkerClosesTheSocketOffMainBeforeStartingAnother() {
        val first = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val second = CountDownLatch(1)
        val control = CameraController(app, create = { _, _ ->
            object : LiveStream {
                override fun start(info: CameraInfo) {
                    if (first.count > 0) first.countDown() else second.countDown()
                }
                override fun update(info: CameraInfo) {}
                override fun close() {
                    if (Looper.myLooper() == Looper.getMainLooper()) return
                    closing.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        })
        lifecycle.currentState = Lifecycle.State.RESUMED
        control.use {
            control.observe(lifecycle).use {
                try {
                    control.update(online, visible = true)
                    control.setInViewport(true)
                    assertTrue(first.await(5, TimeUnit.SECONDS))
                    control.retry()
                    assertTrue(closing.await(5, TimeUnit.SECONDS))
                    assertEquals(1, second.count)
                } finally {
                    release.countDown()
                }
                assertTrue(second.await(5, TimeUnit.SECONDS))
            }
        }
    }
}
