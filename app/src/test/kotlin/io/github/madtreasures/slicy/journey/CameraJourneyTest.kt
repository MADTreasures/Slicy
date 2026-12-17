package io.github.madtreasures.slicy.journey

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PrinterStore
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.camera.CameraPins
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.StandInTls
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Properties
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The two TLS services are on the same LAN address as the MQTT printer, with their own certificate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraJourneyTest : ConnectedModelJourney() {
    private val pink = Color.rgb(245, 12, 151)
    private val lime = Color.rgb(188, 245, 16)

    @Test
    fun trustOnlyTheCameraWatchTheLivePictureAndReleaseItOnEveryExit() {
        val lan = File(requireNotNull(System.getProperty("slicy.lan")))
        val config = Properties().apply { lan.inputStream().use { load(it) } }
        val cert = File(config.getProperty("otherCertPem"))
        val tls = StandInTls.serverContext(cert, File(cert.parentFile, "other.key"))
        val camera = cert.inputStream().use { CertificateInfo.of(CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate) }
        assertNotEquals(fake.certificate, camera.sha256)
        val address = LanGuard.resolve(fake.host)
        fake.a1Mini = true
        fake.gcodeState = "RUNNING"
        fake.jobName = "Deckel"
        openCube()
        waitFor("the printer list") { printers.loaded }
        val printer = SavedPrinter(
            app.printers.newPrinterId(), "A1 mini", fake.host, fake.serial, fake.accessCode,
            model = "N1", pinnedCertificate = fake.certificate,
        )
        app.printers.save(printer)
        waitFor("the A1 mini and its camera", 60) {
            printers.isOnline && printers.status.model.code == "N1" && printers.status.camera.kind == CameraKind.JPEG_STREAM
        }
        press(text(R.string.profile_switch_action, "A1 mini"))
        waitFor("the selected printer profile") { engine.busy == null && engine.catalog.printerModelId == "N1" }
        openTab(R.string.tab_printer)
        assertShown(text(R.string.state_printing))
        waitFor("the configured printer on disk") { PrinterStore(app).load().singleOrNull()?.product == "Bambu Lab A1 mini" }

        val pins = CameraPins(app)
        val oldPin = "0".repeat(64)
        assertTrue(pins.accept(fake.serial, oldPin))
        val files = privateFiles()
        ChamberImageStandIn(tls, fake.accessCode, address, 6000).use { jpeg ->
            jpeg.pictures = listOf(card(pink))
            jpeg.intervalMs = 120
            assertEquals(0, jpeg.connections.get())
            press(R.string.hero_live)
            assertShown(text(R.string.camera_cert_changed))
            assertTrue(jpeg.logins.isEmpty())
            press(R.string.certificate_show)
            assertShown(text(R.string.certificate_changed_title))
            assertShown(text(R.string.certificate_serial, camera.commonName))
            assertShown(camera.sha256.uppercase().chunked(4).joinToString(" "))
            shot("certificate")
            pressInDialog(R.string.action_cancel)
            assertEquals(oldPin, pins.get(fake.serial))
            assertTrue(jpeg.logins.isEmpty())
            press(R.string.certificate_show)
            pressInDialog(R.string.certificate_accept)
            live(pink)
            assertEquals(camera.sha256, pins.get(fake.serial))
            assertEquals(fake.certificate, printers.active!!.pinnedCertificate)
            shot("jpeg")

            // A subsequent JPEG replaces the first one even without reconnecting.
            jpeg.pictures = listOf(card(lime))
            live(lime)
            assertFalse(hasMarker(pink))
            press(R.string.hero_fullscreen)
            assertWhole(text(R.string.hero_fullscreen_close))
            assertShown(text(R.string.print_layer, 2, 200))
            live(lime)
            shot("fullscreen")
            systemBack()
            assertTab(R.string.tab_printer)
            press(R.string.hero_fullscreen)
            press(R.string.hero_fullscreen_close)
            live(lime)
            assertEquals("one connection throughout full screen", 1, jpeg.goodLogins.get())
            assertEquals(files, privateFiles())

            // On this compact phone, scrolling to the spool and firmware details hides the camera.
            jpeg.leaving { rule.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
            rule.onNode(clickable(text(R.string.hero_fullscreen))).assertIsNotDisplayed()
            assertFalse(hasMarker(lime))
            scrollTo(text(R.string.hero_live))
            live(lime)

            jpeg.leaving { openTab(R.string.tab_files) }
            openTab(R.string.tab_printer)
            live(lime)
            jpeg.leaving { press(R.string.hero_3d) }
            press(R.string.hero_live)
            live(lime)
            jpeg.leaving { scenario!!.moveToState(Lifecycle.State.CREATED) }
            scenario!!.moveToState(Lifecycle.State.RESUMED)
            live(lime)

            jpeg.leaving {
                fake.cameraUrl = "disable"
                fake.publishStatus()
                assertShown(text(R.string.camera_disabled))
            }
            assertFalse(hasMarker(lime))
            assertFalse(exists(hasText(text(R.string.camera_live))))
            shot("disabled")
            readInfo(text(R.string.camera_disabled), text(R.string.camera_disabled_info))

            // A JPEG printer just closes after a rejected login. It cannot confirm the reason.
            val firstCodeByte = jpeg.expectedLogin[48]
            jpeg.expectedLogin[48] = (firstCodeByte.toInt() xor 1).toByte()
            fake.cameraUrl = null
            fake.publishStatus()
            assertShown(text(R.string.camera_refused))
            assertTrue(jpeg.badLogins.get() > 0)
            assertFalse(exists(hasText(text(R.string.camera_access_code))))
            jpeg.expectedLogin[48] = firstCodeByte
            live(lime)

            // An explicit RTSPS address takes precedence over the model default. Unlike JPEG,
            // this camera answers a signed DESCRIBE with 401, so the UI can identify the cause.
            RtspStandIn(tls, fake.accessCode + "-different", address, 322).use { video ->
                jpeg.leaving {
                    fake.cameraUrl = "rtsps://" + fake.host + ":322/streaming/live/1"
                    fake.publishStatus()
                }
                assertEquals(CameraKind.RTSPS, printers.status.camera.kind)
                assertShown(text(R.string.camera_access_code))
                assertTrue(video.authFailures.get() > 0)
                assertEquals(0, video.plays.get())
                assertFalse(hasMarker(lime))
                assertFalse(exists(hasText(text(R.string.camera_live))))
                shot("access-code")
                press(R.string.hero_3d)
            }
        }
        assertEquals(files, privateFiles())
        assertEquals(fake.certificate, PrinterStore(app).load().single().pinnedCertificate)
        app.printers.delete(printer.id)
        waitFor("the camera pin to be removed") { pins.get(fake.serial) == null }
        assertNull(printers.active)
    }

    private fun ChamberImageStandIn.leaving(action: () -> Unit) {
        val closed = disconnects.get()
        action()
        waitFor("the JPEG socket to close", 5) { disconnects.get() > closed }
    }

    private fun privateFiles(): Set<String> = listOf(app.filesDir, app.cacheDir).flatMap { dir ->
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(app.dataDir).path }
    }.toSet()

    /** Synthetic colour bars and a circular target. Only screen captures in the test output persist. */
    private fun card(marker: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val bars = listOf(0xFFF9FAF9, 0xFFFFCB36, 0xFF1AC7C9, 0xFF3BB650, 0xFF7F4CCB, 0xFFE34546, 0xFF286FCC, 0xFF16243F)
            bars.forEachIndexed { index, color ->
                paint.color = color.toInt()
                canvas.drawRect(index * 60f, 0f, (index + 1) * 60f, 270f, paint)
            }
            paint.color = Color.BLACK
            canvas.drawCircle(240f, 135f, 74f, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(240f, 135f, 68f, paint)
            paint.color = marker
            canvas.drawCircle(240f, 135f, 62f, paint)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun live(marker: Int) {
        assertShown(text(R.string.camera_live))
        waitFor("the current, unstretched JPEG target on screen") { hasMarker(marker) }
    }

    /** Read what the activity actually drew. A stretched or squeezed 16:9 stream distorts the circle. */
    private fun hasMarker(marker: Int): Boolean {
        val root = activity.window.decorView
        val width = root.width
        val height = root.height
        val pixels = IntArray(width * height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            bitmap.recycle()
        }
        var left = width
        var right = 0
        var top = height
        var bottom = 0
        val red = Color.red(marker)
        val green = Color.green(marker)
        val blue = Color.blue(marker)
        for (y in 0 until height step 2) for (x in 0 until width step 2) {
            val p = pixels[y * width + x]
            if (abs((p shr 16 and 255) - red) > 12 || abs((p shr 8 and 255) - green) > 12 || abs((p and 255) - blue) > 12) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
        val diameter = right - left
        return diameter > 100 && abs(diameter - (bottom - top)) < diameter * 0.05
    }
}
