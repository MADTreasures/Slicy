package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterTls
import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.StandInTls
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Properties
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.net.ssl.SSLContext
import org.conscrypt.Conscrypt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before

/**
 * Common ground of the camera tests against stand-in camera services on this machine: they
 * listen on the address of the stand-in printer (-PprinterlinkIt=<config file>, see
 * scripts/lan-testserver.sh) with its certificate, on ports of their own.
 */
abstract class CameraItBase(protected val tls: String) {
    protected class Config(file: File) {
        private val properties = Properties().apply { file.inputStream().use { load(it) } }

        private fun value(key: String) = properties.getProperty(key) ?: error("$key is missing in the test configuration")

        val host = value("host")
        val serial = value("serial")
        val certSha256 = value("certSha256")

        /** The directory with ca.crt, printer.crt/.key and other.crt/.key. */
        val certificates: File = File(value("caPem")).absoluteFile.parentFile
    }

    protected lateinit var config: Config
    protected lateinit var printerTls: SSLContext
    protected lateinit var otherTls: SSLContext
    protected lateinit var bind: InetAddress
    private val closeables = ArrayList<Closeable>()

    @Before
    fun setUpStandIns() {
        val path = System.getProperty("printerlink.it")
        Assume.assumeTrue("needs -PprinterlinkIt=<config file>, see scripts/lan-testserver.sh", !path.isNullOrBlank())
        config = Config(File(path!!))
        printerTls = StandInTls.serverContext(File(config.certificates, "printer.crt"), File(config.certificates, "printer.key"))
        otherTls = StandInTls.serverContext(File(config.certificates, "other.crt"), File(config.certificates, "other.key"))
        bind = LanGuard.resolve(config.host)
        // the tests also run decoy servers on 127.0.0.1: allowed, and still never contacted
        LanGuard.allowLoopback = true
        PrinterTls.provider = if (tls == "conscrypt") Conscrypt.newProvider() else null
    }

    @After
    fun tearDownStandIns() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        closeables.clear()
        streams.clear()
        LanGuard.allowLoopback = false
        PrinterTls.provider = null
    }

    internal fun <T : Closeable> track(closeable: T): T {
        closeables.add(closeable)
        return closeable
    }

    // ------------------------------------------------------------ stand-ins

    internal fun chamber(context: SSLContext = printerTls, code: String = CODE, address: InetAddress = bind): ChamberImageStandIn =
        track(ChamberImageStandIn(context, code, address)).apply {
            pictures = PICTURES
            intervalMs = 20
        }

    internal fun clip(kind: RtpClip.Kind): RtpClip {
        Assume.assumeTrue("needs ffmpeg and ffprobe", RtpClip.ffmpegAvailable())
        return RtpClip.of(kind, File("build/camera-it/clips"))
    }

    internal fun rtsp(kind: RtpClip.Kind? = RtpClip.Kind.H264, context: SSLContext = printerTls, code: String = CODE, address: InetAddress = bind): RtspStandIn {
        val clip = kind?.let { clip(it) }
        return track(RtspStandIn(context, code, address)).apply { this.clip = clip }
    }

    /** A port on the stand-in printer's address where nothing listens: connections are refused. */
    internal fun closedPort(): Int = ServerSocket(0, 1, bind).use { it.localPort }

    internal fun endpoint(
        chamberPort: Int,
        rtspPort: Int,
        code: String = CODE,
        model: String = "",
        pin: String? = config.certSha256,
        cameraPin: String? = null,
        ip: String = config.host,
    ) = PrinterEndpoint(
        ip = ip, serial = config.serial, accessCode = code, pinnedCertificate = pin, model = model,
        cameraPinnedCertificate = cameraPin, chamberImagePort = chamberPort, rtspPort = rtspPort,
    )

    internal fun stream(endpoint: PrinterEndpoint, events: Events, timing: CameraStream.Timing = fastTiming()): CameraStream =
        track(CameraStream(endpoint, events)).also {
            it.timing = timing
            streams.add(it to events)
        }

    /** A stream with a listener of the test's own. */
    internal fun streamTo(endpoint: PrinterEndpoint, listener: CameraListener, timing: CameraStream.Timing = fastTiming()): CameraStream =
        track(CameraStream(endpoint, listener)).also { it.timing = timing }

    /** The streams of the running test, to say what they did when a wait times out. */
    private val streams = CopyOnWriteArrayList<Pair<CameraStream, Events>>()

    internal fun fastTiming(backoffMs: Long = 200, jpegStallMs: Long = 3_000, stableStreamMs: Long = 10_000) = CameraStream.Timing(
        connectTimeoutMs = 3_000, handshakeTimeoutMs = 5_000, pollMs = 50, responseTimeoutMs = 5_000,
        rtspStallMs = 3_000, jpegStallMs = jpegStallMs, closeGraceMs = 1_000, backoffMs = { backoffMs },
        stableStreamMs = stableStreamMs, rtspPictureMs = 3_000, rtspKeyFrameMs = 6_000,
    )

    // ------------------------------------------------------------ listener

    /** Records what a stream delivers, in order. */
    internal class Events(private val frameDelayMs: Long = 0, private val failing: Boolean = false) : CameraListener {
        val log = CopyOnWriteArrayList<Any>()

        /** What [log] holds, each with the [System.nanoTime] at which it was delivered. */
        val timeline = CopyOnWriteArrayList<Pair<Long, Any>>()
        val threads = CopyOnWriteArraySet<String>()

        @Volatile
        var onStateHook: ((CameraState) -> Unit)? = null

        override fun onState(state: CameraState) {
            threads.add(Thread.currentThread().name)
            log.add(state)
            timeline.add(System.nanoTime() to state)
            onStateHook?.invoke(state)
            if (failing) throw IllegalStateException("listener failure")
        }

        override fun onFrame(frame: CameraFrame) {
            threads.add(Thread.currentThread().name)
            log.add(frame)
            timeline.add(System.nanoTime() to frame)
            if (frameDelayMs > 0) Thread.sleep(frameDelayMs)
            if (failing) throw IllegalStateException("listener failure")
        }

        val states: List<CameraState> get() = log.filterIsInstance<CameraState>()
        val jpegs: List<JpegFrame> get() = log.filterIsInstance<JpegFrame>()
        val videos: List<VideoFrame> get() = log.filterIsInstance<VideoFrame>()
    }

    /**
     * One connection as the listener saw it, in [System.nanoTime]: from its [CameraState.Connecting]
     * to the state that ended it ([ended], null while it runs or if it was stopped).
     */
    internal class Session(val connecting: Long, val firstPicture: Long?, val lastPicture: Long?, val ended: Long?, val end: CameraState?) {
        /** From the first picture to the last one, 0 without pictures. */
        val picturesMs: Long get() = if (firstPicture == null || lastPicture == null) 0 else (lastPicture - firstPicture) / 1_000_000
    }

    /** The connections in what [events] received. */
    internal fun sessions(events: Events): List<Session> {
        val out = ArrayList<Session>()
        var connecting = -1L
        var first: Long? = null
        var last: Long? = null
        fun close(at: Long?, end: CameraState?) {
            if (connecting >= 0) out.add(Session(connecting, first, last, at, end))
            connecting = -1
            first = null
            last = null
        }
        for ((time, item) in events.timeline) {
            when (item) {
                is CameraState.Connecting -> {
                    close(null, null)
                    connecting = time
                }
                is CameraFrame -> if (connecting >= 0) {
                    if (first == null) first = time
                    last = time
                }
                is CameraState.Streaming -> {}
                // stopped, not ended
                CameraState.Closed -> close(null, null)
                is CameraState -> close(time, item)
            }
        }
        close(null, null)
        return out
    }

    /** The waits between the connections: from the end of one to the start of the next, in ms. */
    internal fun waits(sessions: List<Session>): List<Long> =
        sessions.zipWithNext().mapNotNull { (a, b) -> a.ended?.let { (b.connecting - it) / 1_000_000 } }

    internal fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        val report = streams.joinToString("\n") { (stream, events) ->
            "  $stream, ${events.videos.size} video frames, ${events.jpegs.size} pictures, states ${events.states.takeLast(12)}"
        }
        fail("Timed out waiting for: $what\n$report")
    }

    /** Lets [ms] pass and checks that [condition] holds all the time. */
    internal fun holds(what: String, ms: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < deadline) {
            assertTrue(what, condition())
            Thread.sleep(10)
        }
    }

    internal fun cameraThreads(): List<Thread> = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name.startsWith("slicy-camera") }

    /** Closes [stream] and checks that it ends at once and completely. */
    internal fun closePromptly(stream: CameraStream, events: Events, limitMs: Long = 2_000): Long {
        val start = System.nanoTime()
        stream.close()
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("close() took $ms ms", ms < limitMs)
        assertSame(CameraState.Closed, stream.state)
        waitFor("Closed delivered", 3_000) { events.log.lastOrNull() === CameraState.Closed }
        assertEquals(1, events.states.count { it === CameraState.Closed })
        waitFor("the camera threads to end", 3_000) { cameraThreads().isEmpty() }
        // nothing comes after Closed
        Thread.sleep(100)
        assertSame(CameraState.Closed, events.log.last())
        return ms
    }

    // ------------------------------------------------------------ media

    internal fun sha256(certificate: File): String {
        val parsed = CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream()) as X509Certificate
        return MessageDigest.getInstance("SHA-256").digest(parsed.encoded).joinToString("") { "%02x".format(it) }
    }

    internal class Probe(val values: Map<String, String>, val errors: String) {
        val frames: Int get() = values["nb_read_frames"]?.toIntOrNull() ?: -1
        val width: Int get() = values["width"]?.toIntOrNull() ?: -1
        val height: Int get() = values["height"]?.toIntOrNull() ?: -1
        val codec: String get() = values["codec_name"].orEmpty()

        override fun toString() = "$values errors=[$errors]"
    }

    /** Decodes a raw H.264 / H.265 file with ffprobe and counts its pictures. */
    internal fun ffprobe(file: File, format: String): Probe {
        val errors = File(file.path + ".errors")
        val process = ProcessBuilder(
            "ffprobe", "-v", "error", "-count_frames", "-select_streams", "v:0",
            "-show_entries", "stream=codec_name,width,height,nb_read_frames", "-of", "default=noprint_wrappers=1",
            "-f", format, file.path,
        ).redirectError(errors).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue("ffprobe did not finish", process.waitFor(60, TimeUnit.SECONDS))
        val values = output.lines().filter { it.contains('=') }.associate { it.substringBefore('=') to it.substringAfter('=') }
        return Probe(values, errors.readText().trim())
    }

    /** Writes the frames one after the other, as a raw Annex-B stream. */
    internal fun annexBFile(name: String, frames: List<VideoFrame>): File {
        val directory = File("build/camera-it/out").apply { mkdirs() }
        val file = File(directory, "$name-$tls")
        file.outputStream().use { out -> for (frame in frames) out.write(frame.data) }
        return file
    }

    companion object {
        /** An access code that no other text in these tests contains. */
        const val CODE = "Zq7xK9pW"

        /** Three pictures, 1280x720 as the printers' camera sends them. */
        val PICTURES: List<ByteArray> by lazy { List(3) { picture(1280, 720, it) } }

        fun picture(width: Int, height: Int, seed: Int): ByteArray {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val random = Random(seed.toLong())
            val colours = IntArray(16) { random.nextInt(0x1000000) }
            for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, colours[((x / 40) + (y / 40) * 3 + seed) and 15])
            val out = ByteArrayOutputStream()
            ImageIO.write(image, "jpg", out)
            return out.toByteArray()
        }
    }
}
