package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.BblCa
import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.PrinterTrustManager
import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.security.Permission
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * What the camera may contact and what it may show: only the configured printer (whatever the
 * status names), only over TLS with a certificate that was checked, and never the access code.
 */
@RunWith(Parameterized::class)
class CameraPrivacyIntegrationTest(tls: String) : CameraItBase(tls) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun implementations(): List<Array<String>> = listOf(arrayOf("platform"), arrayOf("conscrypt"))

        const val WRONG_CODE = "Wq4Rong8"
    }

    /**
     * Records every host and port that code in this JVM connects to or looks up (the JDK asks
     * the security manager before each connect and each name lookup); permits everything.
     */
    @Suppress("DEPRECATION", "removal")
    private class ConnectRecorder : SecurityManager() {
        val connects = CopyOnWriteArrayList<String>()

        override fun checkConnect(host: String, port: Int) {
            connects.add("$host:$port")
        }

        override fun checkConnect(host: String, port: Int, context: Any?) {
            connects.add("$host:$port")
        }

        override fun checkPermission(perm: Permission) {}

        override fun checkPermission(perm: Permission, context: Any?) {}
    }

    @Suppress("DEPRECATION", "removal")
    private fun <T> recordingConnects(block: () -> T): Pair<T, List<String>> {
        val recorder = ConnectRecorder()
        System.setSecurityManager(recorder)
        try {
            return block() to recorder.connects.toList()
        } finally {
            System.setSecurityManager(null)
        }
    }

    private fun rtspCamera(url: String) = CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = url)

    @Test
    fun onlyTheConfiguredPrinterIsContactedWhateverTheStatusNames() {
        clip(io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip.Kind.H264)
        val loopback = InetAddress.getLoopbackAddress()
        val video = rtsp().apply {
            loop = true
            // the server's own addresses name another host too
            control = RtspStandIn.Control.FOREIGN
            afterPlay = "REDIRECT rtsps://203.0.113.9:322/x RTSP/1.0\r\nCSeq: 9\r\nLocation: rtsps://203.0.113.9:322/x\r\n\r\n"
        }
        val jpeg = chamber()
        val decoyOnLoopback = rtsp(address = loopback)
        val decoyOtherPort = rtsp()
        val decoyPicturesOnLoopback = chamber(address = loopback)
        val allowed = setOf("${config.host}:${video.port}", "${config.host}:${jpeg.port}")

        val (paths, connects) = recordingConnects {
            val cases = listOf(
                rtspCamera("rtsps://127.0.0.1:${decoyOnLoopback.port}/decoy/loopback") to "/streaming/live/1",
                rtspCamera("rtsps://${config.host}:${decoyOtherPort.port}/custom/path") to "/custom/path",
                rtspCamera("rtsps://203.0.113.9:322/public/path") to "/streaming/live/1",
                rtspCamera("rtsps://printer.example.com:322/named/path") to "/streaming/live/1",
                rtspCamera("rtsps://bblp:secret@10.20.30.40:322/other/printer") to "/streaming/live/1",
                CameraInfo(present = true, kind = CameraKind.JPEG_STREAM, rtspUrl = "rtsps://127.0.0.1:${decoyPicturesOnLoopback.port}/x") to null,
            )
            val paths = ArrayList<String?>()
            for ((camera, path) in cases) {
                val events = Events()
                val stream = stream(endpoint(jpeg.port, video.port), events)
                val describes = video.requests.count { it.method == "DESCRIBE" }
                stream.start(camera)
                waitFor("frames for ${camera.rtspUrl}") { events.jpegs.size + events.videos.size >= 3 }
                closePromptly(stream, events)
                val described = video.requests.filter { it.method == "DESCRIBE" }.drop(describes)
                paths.add(described.lastOrNull()?.uri?.substringAfter(":${video.port}"))
                assertEquals(path, paths.last())
            }
            // a configured address that is not local, or a name: refused before any socket
            for (ip in listOf("203.0.113.5", "8.8.8.8", "printer.example.com", "fd00::1")) {
                val events = Events()
                val stream = stream(endpoint(jpeg.port, video.port, ip = ip), events)
                stream.start(rtspCamera("rtsps://$ip:322/streaming/live/1"))
                waitFor("NotLocal for $ip") { stream.state == CameraState.NotLocal }
                closePromptly(stream, events)
                assertEquals(0, stream.attempts.get())
            }
            paths
        }
        println("camera connections: ${connects.toSet()} for the paths $paths")
        assertTrue("nothing recorded: the recorder does not work", connects.any { it in allowed })
        assertEquals(emptyList<String>(), connects.filter { it !in allowed })
        for (decoy in listOf(decoyOnLoopback, decoyOtherPort, decoyPicturesOnLoopback)) assertEquals(0, decoy.connections.get())
    }

    @Test
    fun aCertificateThatDoesNotMatchIsReportedAndNeverBypassed() {
        val otherSha = sha256(File(config.certificates, "other.crt"))
        // the printer's certificate was pinned; the camera presents another one, which is not
        // known (a camera with a certificate of its own looks like this): the user can accept it
        for (kind in listOf(CameraKind.JPEG_STREAM, CameraKind.RTSPS)) {
            val pictures = chamber(context = otherTls)
            val video = rtsp(context = otherTls)
            val events = Events()
            val stream = stream(endpoint(pictures.port, video.port), events)
            stream.start(CameraInfo(present = true, kind = kind))
            waitFor("CertificateProblem ($kind)") { stream.state is CameraState.CertificateProblem }
            val problem = stream.state as CameraState.CertificateProblem
            assertEquals(LinkProblem.CERTIFICATE_UNKNOWN, problem.problem)
            assertEquals(otherSha, problem.certificate?.sha256)
            holds("no second connection, no other kind", 800) { pictures.connections.get() + video.connections.get() == 1 }
            // nothing went over the refused connection
            assertEquals(0, pictures.handshakes.get() + video.handshakes.get())
            assertTrue(pictures.logins.isEmpty())
            assertTrue(video.requests.isEmpty())
            assertTrue(events.jpegs.isEmpty() && events.videos.isEmpty())
            closePromptly(stream, events)
        }
        // nothing pinned: the stand-in's authority is not Bambu Lab's
        run {
            val pictures = chamber()
            val events = Events()
            val stream = stream(endpoint(pictures.port, closedPort(), pin = null), events)
            stream.start(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM))
            waitFor("CertificateProblem") { stream.state is CameraState.CertificateProblem }
            val problem = stream.state as CameraState.CertificateProblem
            assertEquals(LinkProblem.CERTIFICATE_UNKNOWN, problem.problem)
            assertEquals(config.certSha256, problem.certificate?.sha256)
            assertTrue(pictures.logins.isEmpty())
            closePromptly(stream, events)
        }
        // the user accepted the camera's own certificate: it is trusted for the camera
        run {
            val pictures = chamber(context = otherTls)
            val events = Events()
            val stream = stream(endpoint(pictures.port, closedPort(), cameraPin = otherSha), events)
            stream.start(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM))
            waitFor("pictures") { events.jpegs.size >= 3 }
            closePromptly(stream, events)
        }
        // ... and later the camera presents another one, which is neither that one nor the
        // printer's (nothing pinned for the printer here): that certificate has changed
        run {
            val pictures = chamber()
            val events = Events()
            val stream = stream(endpoint(pictures.port, closedPort(), pin = null, cameraPin = otherSha), events)
            stream.start(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM))
            waitFor("CertificateProblem") { stream.state is CameraState.CertificateProblem }
            val problem = stream.state as CameraState.CertificateProblem
            assertEquals(LinkProblem.CERTIFICATE_CHANGED, problem.problem)
            assertEquals(config.certSha256, problem.certificate?.sha256)
            holds("no second connection", 600) { pictures.connections.get() == 1 }
            assertTrue(pictures.logins.isEmpty())
            closePromptly(stream, events)
        }
    }

    @Test
    fun aCertificateOfTheAuthoritiesForThisPrinterCountsAlsoWhenAnotherOneIsPinned() {
        // the stand-in certificates come from a test authority, named here instead of Bambu Lab's
        val authority = BblCa.parsePem(File(config.certificates, "ca.crt").readText())
        val otherSha = sha256(File(config.certificates, "other.crt"))
        fun start(server: ChamberImageStandIn, pin: String?, events: Events): CameraStream =
            stream(endpoint(server.port, closedPort(), pin = pin), events).also {
                it.authorities = authority
                it.start(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM))
            }
        // the printer's MQTT certificate was pinned (another one); the camera's certificate is
        // issued by the authority for this serial number
        for (pin in listOf(otherSha, null)) {
            val pictures = chamber()
            val events = Events()
            val stream = start(pictures, pin, events)
            waitFor("pictures (pin $pin)") { events.jpegs.size >= 3 }
            closePromptly(stream, events)
        }
        // issued by the authority, but for another printer: refused, whatever is pinned
        for (pin in listOf(config.certSha256, null)) {
            val pictures = chamber(context = otherTls)
            val events = Events()
            val stream = start(pictures, pin, events)
            waitFor("CertificateProblem (pin $pin)") { stream.state is CameraState.CertificateProblem }
            val problem = stream.state as CameraState.CertificateProblem
            assertEquals(LinkProblem.SERIAL_MISMATCH, problem.problem)
            assertEquals(otherSha, problem.certificate?.sha256)
            holds("no second connection", 600) { pictures.connections.get() == 1 }
            assertTrue(pictures.logins.isEmpty() && events.jpegs.isEmpty())
            closePromptly(stream, events)
        }
    }

    private class Tee(private val first: OutputStream, private val second: OutputStream) : OutputStream() {
        override fun write(b: Int) {
            first.write(b)
            second.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            first.write(b, off, len)
            second.write(b, off, len)
        }

        override fun flush() {
            first.flush()
            second.flush()
        }
    }

    @Test
    fun theAccessCodeAppearsInNoTextOutputOrException() {
        clip(io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip.Kind.H264)
        val texts = ArrayList<String>()
        val captured = ByteArrayOutputStream()
        val out = System.out
        val err = System.err
        val records = CopyOnWriteArrayList<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                records.add("${record.loggerName} ${record.message} ${record.parameters?.joinToString()} ${record.thrown?.stackTraceToString()}")
            }

            override fun flush() {}

            override fun close() {}
        }
        val root = Logger.getLogger("")
        val level = root.level
        System.setOut(PrintStream(Tee(out, captured), true))
        System.setErr(PrintStream(Tee(err, captured), true))
        root.addHandler(handler)
        root.level = Level.ALL
        try {
            val pictures = chamber()
            val video = rtsp().apply { loop = true }
            val basic = rtsp().apply {
                loop = true
                auth = RtspStandIn.Auth.BASIC
            }
            for ((port, kind) in listOf(pictures.port to CameraKind.JPEG_STREAM, video.port to CameraKind.RTSPS, basic.port to CameraKind.RTSPS)) {
                for (code in listOf(CODE, WRONG_CODE)) {
                    val events = Events()
                    val endpoint = endpoint(if (kind == CameraKind.JPEG_STREAM) port else closedPort(), if (kind == CameraKind.RTSPS) port else closedPort(), code = code)
                    val stream = stream(endpoint, events)
                    stream.start(CameraInfo(present = true, kind = kind))
                    if (code == CODE) {
                        waitFor("frames") { events.jpegs.size + events.videos.size >= 3 }
                    } else {
                        waitFor("refused") { stream.state == CameraState.Refused || stream.state == CameraState.WrongAccessCode }
                    }
                    texts += stream.toString()
                    texts += endpoint.toString()
                    closePromptly(stream, events)
                    texts += events.log.map { it.toString() }
                }
            }
            // Digest: the code is never sent, not even inside TLS
            assertFalse(video.requests.any { it.text.contains(CODE) || it.text.contains(WRONG_CODE) })

            // the clients' own exceptions, with all their causes
            val address = bind
            val trust = PrinterTrustManager(config.serial, config.certSha256)
            val failures = ArrayList<Throwable>()
            CameraConnection.open(address, video.port, trust, 3_000, 5_000, Abort()).use { connection ->
                val client = RtspClient(connection, "rtsps://${config.host}:${video.port}/streaming/live/1", "bblp", WRONG_CODE, onFrame = {}, pollMs = 50)
                try {
                    client.run()
                    fail("signed in with a wrong code")
                } catch (e: Exception) {
                    failures += e
                }
                texts += client.toString()
            }
            CameraConnection.open(address, pictures.port, trust, 3_000, 5_000, Abort()).use { connection ->
                try {
                    ChamberImageClient(connection, WRONG_CODE, onFrame = {}, pollMs = 50).run()
                    fail("logged in with a wrong code")
                } catch (e: Exception) {
                    failures += e
                }
            }
            try {
                CameraConnection.open(address, closedPort(), trust, 3_000, 5_000, Abort())
                fail("connected to a closed port")
            } catch (e: Exception) {
                failures += e
            }
            try {
                ChamberImage.authPacket("bblp", CODE.repeat(5))
            } catch (e: Exception) {
                failures += e
            }
            assertTrue(failures[0] is RtspStatusException)
            assertTrue(failures[1] is ChamberRefusedException)
            assertTrue(failures[2] is CameraConnectException)
            assertTrue(failures[3] is IllegalArgumentException)
            texts += failures.map { it.stackTraceToString() }
            texts += RtspAuthenticator("bblp", CODE).apply { accept(AuthChallenge.parse(listOf("Digest realm=\"r\", nonce=\"n\""))) }.toString()
        } finally {
            System.setOut(out)
            System.setErr(err)
            root.removeHandler(handler)
            root.level = level
        }
        texts += captured.toString(Charsets.UTF_8.name())
        texts += records
        val secrets = listOf(CODE, WRONG_CODE, Base64.getEncoder().encodeToString("bblp:$CODE".toByteArray()))
        for (text in texts) for (secret in secrets) assertFalse("the access code in: $text", text.contains(secret))
        assertTrue(texts.size > 20)
    }
}
