package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.camera.CameraFrame
import io.github.madtreasures.slicy.printerlink.camera.CameraItBase
import io.github.madtreasures.slicy.printerlink.camera.CameraListener
import io.github.madtreasures.slicy.printerlink.camera.CameraStream
import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.TlsStandIn
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInFileServer
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Properties
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * Every connection to a printer is made with a socket that [LanSockets.beforeConnect] was shown
 * before it connected: the session, the certificate probe, the control and data connections of
 * the file server, both kinds of camera stream. And a hook that fails changes nothing: the
 * connection is made with a socket the hook never touched.
 */
class LanSocketsTest {
    companion object {
        private const val ACCESS_CODE = "12345678"

        private val made: StandInIdentity? by lazy { StandInIdentity.create(TestData.SERIAL) }
    }

    /** A socket as the hook was shown it. */
    private class Shown(val socket: Socket, val address: InetAddress) {
        val connected = socket.isConnected
        val bound = socket.isBound
        val closed = socket.isClosed
    }

    private val shown = CopyOnWriteArrayList<Shown>()
    private val closeables = ArrayList<Closeable>()
    private val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val hookBefore = LanSockets.beforeConnect

    @Before
    fun setUp() {
        LanGuard.allowLoopback = true
        LanSockets.beforeConnect = { socket, address -> shown.add(Shown(socket, address)) }
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanSockets.beforeConnect = hookBefore
        LanGuard.allowLoopback = false
    }

    private fun <T : Closeable> track(closeable: T): T = closeable.also { closeables.add(it) }

    private fun identity(): StandInIdentity {
        Assume.assumeTrue("needs the keytool of the JDK to make a certificate for the stand-ins", made != null)
        return made!!
    }

    private fun endpoint(mqttPort: Int = 1, ftpPort: Int = 1, chamberPort: Int = 1, rtspPort: Int = 1) = PrinterEndpoint(
        ip = "127.0.0.1",
        serial = TestData.SERIAL,
        accessCode = ACCESS_CODE,
        pinnedCertificate = identity().fingerprint,
        mqttPort = mqttPort,
        ftpPort = ftpPort,
        chamberImagePort = chamberPort,
        rtspPort = rtspPort,
    )

    private fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for: $what")
    }

    private fun temporaryDirectory(): File =
        Files.createTempDirectory("slicy-sockets").toFile().also { directory -> closeables.add(Closeable { directory.deleteRecursively() }) }

    /**
     * Every socket the hook was shown was new and untouched then, and is the socket of a
     * connection to [address] now. Returns the ports they are connected to, in the hook's order.
     */
    private fun portsOfShownSockets(address: InetAddress): List<Int> {
        for (it in shown) {
            assertEquals(address, it.address)
            assertFalse("the hook was shown a socket that was connected already", it.connected)
            assertFalse(it.bound)
            assertFalse(it.closed)
            assertTrue("a socket the hook was shown was not used for the connection", it.socket.isConnected)
            assertEquals(address, it.socket.inetAddress)
        }
        return shown.map { it.socket.port }
    }

    // ------------------------------------------------------------ the hook itself

    @Test
    fun withoutAHookTheSocketIsAPlainNewOne() {
        LanSockets.beforeConnect = hookBefore
        val socket = track(LanSockets.create(loopback))
        assertFalse(socket.isConnected)
        assertFalse(socket.isBound)
        assertFalse(socket.isClosed)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun theHookIsShownTheSocketThatIsHandedOut() {
        val socket = track(LanSockets.create(loopback))
        assertEquals(1, shown.size)
        assertSame(socket, shown[0].socket)
        assertEquals(loopback, shown[0].address)
        assertFalse(socket.isConnected)
        assertFalse(socket.isClosed)
    }

    @Test
    fun aHookThatFailsLeavesAnUntouchedSocket() {
        for (failure in listOf(IOException("Binding socket to network 101 failed: EPERM"), SecurityException("no permission"), IllegalStateException())) {
            shown.clear()
            LanSockets.beforeConnect = { socket, address ->
                shown.add(Shown(socket, address))
                // what a hook did before it failed must not reach the connection
                socket.soTimeout = 1234
                throw failure
            }
            val socket = track(LanSockets.create(loopback))
            assertEquals(1, shown.size)
            assertNotSame("the socket the failed hook had in its hands was handed out", shown[0].socket, socket)
            assertTrue("the socket of the failed hook stays open", shown[0].socket.isClosed)
            assertFalse(socket.isConnected)
            assertFalse(socket.isBound)
            assertFalse(socket.isClosed)
            assertEquals(0, socket.soTimeout)
        }
    }

    // ------------------------------------------------------------ the connections

    @Test
    fun sessionConnectsWithASocketTheHookWasShown() {
        val broker = track(StandInBroker(identity().context, loopback))
        val session = track(PrinterSession(endpoint(mqttPort = broker.port)))
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        assertEquals(1, broker.connections.get())
        assertEquals(listOf(broker.port), portsOfShownSockets(loopback))
    }

    @Test
    fun certificateProbeConnectsWithASocketTheHookWasShown() {
        val broker = track(StandInBroker(identity().context, loopback))
        val (certificate, signedByBambuLab) = PrinterSession.probeCertificate("127.0.0.1", port = broker.port)
        assertEquals(identity().fingerprint, certificate.sha256)
        assertFalse(signedByBambuLab)
        assertEquals(1, broker.connections.get())
        assertEquals(listOf(broker.port), portsOfShownSockets(loopback))
    }

    @Test
    fun sendingAFileConnectsWithSocketsTheHookWasShown() {
        val server = track(StandInFileServer(identity().context, loopback, ACCESS_CODE))
        val content = ByteArray(200_000).also { Random(21).nextBytes(it) }
        val file = File(temporaryDirectory(), "job.3mf").apply { writeBytes(content) }
        val session = track(PrinterSession(endpoint(ftpPort = server.port)))

        val path = session.upload(file, "job.gcode.3mf", { _, _ -> }, { false })
        assertArrayEquals(content, server.files[path])
        assertTrue(session.removeUpload(path))

        // two logins (to send the file, to remove it) and the data connection of the file
        assertEquals(2, server.connections.get())
        assertEquals(1, server.requests("STOR").size)
        val ports = portsOfShownSockets(loopback)
        assertEquals("$ports", 3, ports.size)
        assertEquals("$ports", 2, ports.count { it == server.port })
    }

    @Test
    fun fetchingAFileAndListingConnectWithSocketsTheHookWasShown() {
        // The stand-in file server of this class takes files only; a real file server, the one
        // of the integration tests, also lists and hands them out.
        val path = System.getProperty("printerlink.it")
        Assume.assumeTrue("needs -PprinterlinkIt=<config file>, see scripts/lan-testserver.sh", !path.isNullOrBlank())
        val properties = Properties().apply { File(path!!).inputStream().use { load(it) } }
        fun value(key: String) = properties.getProperty(key) ?: error("$key is missing in the test configuration")
        val address = LanGuard.resolve(value("host"))
        val ftpPort = value("ftpPort").toInt()
        val content = ByteArray(150_000).also { Random(22).nextBytes(it) }
        val name = "it_sockets_" + java.lang.Long.toString(System.nanoTime(), 36) + ".bin"
        val onServer = File(value("ftpRoot"), name)
        closeables.add(Closeable { onServer.delete() })
        onServer.writeBytes(content)
        val session = track(
            PrinterSession(
                PrinterEndpoint(
                    ip = value("host"), serial = value("serial"), accessCode = value("accessCode"),
                    pinnedCertificate = value("certSha256"), ftpPort = ftpPort,
                ),
            ),
        )

        assertTrue(session.listFiles("/").any { it.name == name })
        val target = File(temporaryDirectory(), "fetched.bin")
        session.download("/$name", target)
        assertArrayEquals(content, target.readBytes())

        // a login and a data connection for the listing, and the same for the file
        val ports = portsOfShownSockets(address)
        assertEquals("$ports", 4, ports.size)
        assertEquals("$ports", 2, ports.count { it == ftpPort })
    }

    private class Pictures : CameraListener {
        val frames = AtomicInteger()

        override fun onFrame(frame: CameraFrame) {
            frames.incrementAndGet()
        }
    }

    /** Closes [stream] and checks that the stand-in accepted exactly the connections of the sockets the hook was shown. */
    private fun assertEveryCameraConnectionWasShown(stream: CameraStream, server: TlsStandIn) {
        stream.close()
        // a connection that was being made when the stream was closed may never have connected
        waitFor("the stand-in to accept what was connected") { server.connections.get() == shown.count { it.socket.isConnected } }
        assertTrue(server.connections.get() >= 1)
        for (it in shown) {
            assertEquals(loopback, it.address)
            assertFalse("the hook was shown a socket that was connected already", it.connected)
            assertFalse(it.closed)
            if (it.socket.isConnected) assertEquals(server.port, it.socket.port)
        }
    }

    @Test
    fun pictureStreamOfTheCameraConnectsWithSocketsTheHookWasShown() {
        val server = track(ChamberImageStandIn(identity().context, ACCESS_CODE, loopback)).apply {
            pictures = listOf(CameraItBase.picture(64, 48, 1))
            intervalMs = 20
        }
        val nothing = ServerSocket(0, 1, loopback).use { it.localPort }
        val pictures = Pictures()
        val stream = track(CameraStream(endpoint(chamberPort = server.port, rtspPort = nothing), pictures))
        stream.start(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM))
        waitFor("pictures") { pictures.frames.get() >= 3 }
        assertEveryCameraConnectionWasShown(stream, server)
    }

    @Test
    fun videoStreamOfTheCameraConnectsWithSocketsTheHookWasShown() {
        // No video is needed for this: the stand-in is asked for its stream, which is what counts.
        val server = track(RtspStandIn(identity().context, ACCESS_CODE, loopback))
        val nothing = ServerSocket(0, 1, loopback).use { it.localPort }
        val stream = track(CameraStream(endpoint(chamberPort = nothing, rtspPort = server.port), Pictures()))
        stream.start(CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "rtsps://127.0.0.1:322/streaming/live/1"))
        waitFor("the request for the stream") { server.requests.any { it.method == "DESCRIBE" } }
        assertEveryCameraConnectionWasShown(stream, server)
    }

    // ------------------------------------------------------------ a hook that fails

    @Test
    fun aHookThatFailsChangesNothingForTheConnections() {
        val failed = CopyOnWriteArrayList<Socket>()
        LanSockets.beforeConnect = { socket, _ ->
            failed.add(socket)
            throw IOException("Binding socket to network 101 failed: EPERM (Operation not permitted)")
        }
        val broker = track(StandInBroker(identity().context, loopback))
        val server = track(StandInFileServer(identity().context, loopback, ACCESS_CODE))
        val content = ByteArray(200_000).also { Random(23).nextBytes(it) }
        val file = File(temporaryDirectory(), "job.3mf").apply { writeBytes(content) }
        val session = track(PrinterSession(endpoint(mqttPort = broker.port, ftpPort = server.port)))

        assertEquals(identity().fingerprint, PrinterSession.probeCertificate("127.0.0.1", port = broker.port).first.sha256)
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val path = session.upload(file, "job.gcode.3mf", { _, _ -> }, { false })
        assertArrayEquals(content, server.files[path])

        // the probe and the session; the login at the file server and the file's data connection
        assertEquals(2, broker.connections.get())
        assertEquals(1, server.connections.get())
        assertEquals(4, failed.size)
        for (socket in failed) {
            assertFalse("a socket whose hook failed was used for a connection", socket.isConnected)
            assertTrue(socket.isClosed)
        }
    }
}
