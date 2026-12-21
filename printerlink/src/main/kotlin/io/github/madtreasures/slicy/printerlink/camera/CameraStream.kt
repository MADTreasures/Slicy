package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.BblCa
import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.TlsRenegotiationException
import io.github.madtreasures.slicy.printerlink.TrustFailure
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

/**
 * The live picture of a printer's camera, for the app: picks the kind of stream, connects,
 * delivers frames and states to a [CameraListener], and reconnects with back-off while open.
 *
 * Which stream: what the printer's status says ([CameraInfo], see [update]), else its model.
 * An RTSP address or an RTSP family means RTSP over TLS (port 322) and nothing else: on those
 * printers port 6000 can be a file transfer service (H2 series, P2S, X2D), so it never gets a
 * camera login. Anything else means the JPEG stream (port 6000); if that port refuses the
 * connection (or closes it during the TLS handshake), RTSP over TLS is tried, once per plan
 * (a status that changes the plan allows it again). The kind that streamed is kept.
 *
 * The printers serve one viewer at a time (bambuddy camera_fanout.py): a second connection is
 * refused or takes the camera from the first one, also from Bambu Studio or Bambu Handy. Use
 * one stream per printer and hand its frames to every view that shows them; close a stream
 * before opening another one for the same printer.
 *
 * Waits before the next connection, counted over the connections that end in a row before one
 * delivered pictures for 10 s:
 * - after a connection that delivered pictures for 10 s or longer: 1 s;
 * - after one that delivered pictures for a shorter time (another viewer took the camera, or
 *   firmware that ends its sessions after a few seconds, first noted on the P2S, bambuddy
 *   camera_profiles.py): 1, 2, 4, then 5 s, never more (bambuddy also stops at 5 s). Two
 *   viewers that take the camera from each other so take turns every few seconds, not every
 *   second;
 * - after one that delivered no picture: 1, 2, 4, 8, 16, then 30 s;
 * - after a TLS renegotiation that the printer started and that the TLS of this side refused
 *   ([io.github.madtreasures.slicy.printerlink.TlsRenegotiationException]; Conscrypt, the TLS of
 *   Android, does so while the printer goes on sending): at once, on a connection that
 *   delivered pictures, but not sooner than 1 s after the start of the one before. It is
 *   reported as [CameraState.Unreachable] with [UnreachableCause.LOST] like any other
 *   connection that broke.
 * States that need the user, or a status that says otherwise, wait without end. A view can
 * keep the last picture while a stream that delivered pictures is [CameraState.Unreachable] or
 * [CameraState.Connecting] again: those breaks usually last a few seconds.
 *
 * Only the configured address is contacted, and only if [LanGuard] accepts it. Of an RTSP
 * address in the status only the path is used, and only if it names the configured address.
 * The TLS certificate is checked as [CameraTrust] describes: the certificate the user accepted
 * for the camera ([PrinterEndpoint.cameraPinnedCertificate]) or the printer, or one of Bambu
 * Lab's authorities for this serial number; a refused certificate is reported, never bypassed.
 *
 * Frames are handed over on a thread of their own, so a slow listener does not hold up the
 * connection. What waits for it is bounded: of JPEG pictures only the newest one; of video at
 * most [MAX_QUEUED_FRAMES] frames, after that the waiting frames are dropped and video resumes
 * with the next key frame.
 */
class CameraStream(val endpoint: PrinterEndpoint, private val listener: CameraListener) : Closeable {
    private val lock = Object()
    private var camera: CameraInfo? = null
    private var worker: Thread? = null

    @Volatile
    private var closed = false

    /** Raised by [update] (when the plan changes), [retryNow] and [close]: ends waits and the running attempt. */
    private var version = 0

    @Volatile
    private var active: Attempt? = null

    private val delivery = FrameDelivery(listener, MAX_QUEUED_FRAMES, MAX_QUEUED_BYTES, MAX_QUEUED_STATES)

    @Volatile
    var state: CameraState = CameraState.Connecting(CameraKind.UNKNOWN)
        private set

    /** Timeouts and back-off; tests make them short. */
    internal var timing = Timing()

    /** Certificate authorities for [CameraTrust]; tests name the authority of their stand-in certificates. */
    internal var authorities: List<X509Certificate>? = null

    internal class Timing(
        val connectTimeoutMs: Int = 5_000,
        val handshakeTimeoutMs: Int = 10_000,
        val pollMs: Int = 250,
        val responseTimeoutMs: Long = 10_000,
        /** RTSP: longest time without a packet. */
        val rtspStallMs: Long = 10_000,
        val jpegStallMs: Long = 30_000,
        /** close(): how long the running connection may take to end politely before it is closed hard. */
        val closeGraceMs: Long = 1_000,
        /** Waiting time before the next attempt after [failures] failed ones in a row (0 after a stream that ran for [stableStreamMs]). */
        val backoffMs: (failures: Int) -> Long = { failures -> minOf(30_000L, 1_000L shl minOf(failures, 5)) },
        /** A stream that delivered pictures for this long counts as working: the back-off starts over when it ends. */
        val stableStreamMs: Long = 10_000,
        /** RTSP: longest time with packets but without a picture, after PLAY and between pictures. */
        val rtspPictureMs: Long = 15_000,
        /**
         * RTSP: instead of [rtspPictureMs] while complete frames come and decoding waits for a key
         * frame: before the first one (whether the parameter sets are known or not, they may come
         * with it), and after a loss.
         */
        val rtspKeyFrameMs: Long = 60_000,
        /** close(): longest time it waits in all. */
        val closeWaitMs: Long = 2_000,
        /** Longest wait after a connection that delivered pictures for less than [stableStreamMs]. */
        val shortSessionBackoffMaxMs: Long = 5_000,
        /** After a renegotiation this side refused: the next connection starts at once, but not sooner than this after the one before started. */
        val renegotiationReconnectMs: Long = 1_000,
    )

    /** Connection attempts made so far (for the tests). */
    internal val attempts = AtomicInteger()

    /** Frames that were not delivered: dropped because the listener was too slow, or still waiting at [close]. */
    val framesDropped: Long get() = delivery.dropped

    /** Frames that wait for the listener now (for the tests). */
    internal val framesWaiting: Int get() = delivery.waiting()

    /**
     * Starts streaming in the background.
     * @param camera what the printer's status says about its camera, or null if no status has come yet
     */
    fun start(camera: CameraInfo? = null) {
        synchronized(lock) {
            if (closed || worker != null) return
            if (camera != null) this.camera = camera
            delivery.start()
            worker = Thread({ run() }, "slicy-camera").apply {
                isDaemon = true
                start()
            }
        }
    }

    /**
     * Takes a new status of the printer's camera (call it with every status; nothing happens
     * if what matters for the stream stayed the same). A changed plan ends the running
     * connection and starts the new one.
     */
    fun update(camera: CameraInfo) {
        val running: Attempt?
        synchronized(lock) {
            if (closed) return
            val before = plan(this.camera)
            this.camera = camera
            if (plan(camera) == before) return
            version++
            // Only the attempt of the old plan: one that the worker starts for the new plan
            // after this (it needs the lock to start) must not be stopped.
            running = active
            lock.notifyAll()
        }
        running?.stop()
    }

    /** Tries again right away if the stream waits (back-off, or a state that needed the user). */
    fun retryNow() {
        synchronized(lock) {
            if (closed) return
            version++
            lock.notifyAll()
        }
    }

    /**
     * Stops everything and releases the connection. The listener gets [CameraState.Closed]
     * next and last: frames and states that still wait for it are dropped, and none comes after
     * Closed.
     *
     * Blocks until the connection has ended and Closed was delivered: usually well under a
     * second (an RTSP session is ended with TEARDOWN first), and never longer than about two
     * seconds in all: a connection that does not end within one second is closed hard, and if a
     * listener callback is still running when the two seconds are up, close() returns anyway
     * (Closed follows that callback). So call it off the main thread. Called from a listener
     * callback, it does not wait for Closed, which follows that callback.
     */
    override fun close() {
        val thread: Thread?
        val running: Attempt?
        synchronized(lock) {
            if (closed) return
            closed = true
            version++
            lock.notifyAll()
            thread = worker
            running = active
        }
        state = CameraState.Closed
        // from now on the listener gets Closed and nothing else
        delivery.finish()
        running?.stop()
        val deadline = System.nanoTime() + timing.closeWaitMs * 1_000_000
        fun left(): Long = maxOf(0L, (deadline - System.nanoTime()) / 1_000_000)
        if (thread != null && thread !== Thread.currentThread()) {
            thread.join(maxOf(1L, minOf(timing.closeGraceMs, left())))
            if (thread.isAlive) {
                active?.abort()
                val rest = left()
                if (rest > 0) thread.join(rest)
            }
        }
        if (!delivery.isDeliveryThread()) {
            val rest = left()
            if (rest > 0) delivery.awaitEnd(rest)
        }
    }

    override fun toString(): String = "CameraStream(${endpoint.ip}, $state)"

    // --- planning ---

    internal sealed class Plan {
        data class Blocked(val state: CameraState) : Plan()

        data class Connect(val kinds: List<CameraKind>, val path: String) : Plan()
    }

    internal fun plan(camera: CameraInfo?): Plan {
        try {
            LanGuard.resolve(endpoint.ip)
        } catch (e: LanGuard.NotLocalException) {
            return Plan.Blocked(CameraState.NotLocal)
        }
        if (camera != null) {
            if (camera.liveViewDisabled) return Plan.Blocked(CameraState.DisabledOnPrinter)
            if (camera.present == false) return Plan.Blocked(CameraState.NoCamera)
        }
        val reported = camera?.kind ?: CameraKind.UNKNOWN
        val kind = if (reported == CameraKind.UNKNOWN) PrinterModels.resolve(endpoint.model, endpoint.serial).camera else reported
        val path = if (camera == null) RtspUrls.DEFAULT_PATH else RtspUrls.streamPath(camera.rtspUrl, camera.streamPath, endpoint.ip)
        return when (kind) {
            CameraKind.NONE -> Plan.Blocked(CameraState.NoCamera)
            CameraKind.RTSP -> Plan.Blocked(CameraState.Unsupported(UnsupportedCause.PLAIN_RTSP))
            // never port 6000: on these printers it can be a file transfer service
            CameraKind.RTSPS -> Plan.Connect(listOf(CameraKind.RTSPS), path)
            CameraKind.JPEG_STREAM, CameraKind.UNKNOWN -> Plan.Connect(listOf(CameraKind.JPEG_STREAM, CameraKind.RTSPS), path)
        }
    }

    // --- the worker ---

    private sealed class Outcome {
        /** Ended on request (update, retry, close). */
        object Stopped : Outcome()

        /**
         * @param streamed pictures came on this connection
         * @param stable they came for [Timing.stableStreamMs] or longer
         * @param renegotiationRefused it ended because this side refused a TLS renegotiation of the printer
         * @param startedNanos when the connection attempt started
         */
        class Ended(
            val state: CameraState,
            val retry: Boolean,
            val connectionLevel: Boolean,
            val streamed: Boolean,
            val stable: Boolean,
            val renegotiationRefused: Boolean = false,
            val startedNanos: Long = System.nanoTime(),
        ) : Outcome()
    }

    private fun run() {
        var failures = 0
        // the kind that streamed under the current plan; then it is the only one tried
        var preferred: CameraKind? = null
        var fallbackTried = false
        var lastPlan: Plan? = null
        while (!closed) {
            val plan: Plan
            val seen: Int
            synchronized(lock) {
                plan = plan(camera)
                seen = version
            }
            if (plan != lastPlan) {
                lastPlan = plan
                preferred = null
                fallbackTried = false
                failures = 0
            }
            when (plan) {
                is Plan.Blocked -> {
                    post(plan.state)
                    waitFor(seen, Long.MAX_VALUE)
                }
                is Plan.Connect -> {
                    val first = preferred ?: plan.kinds[0]
                    var outcome = attempt(first, plan, seen, streamedBefore = preferred != null)
                    val other = plan.kinds.firstOrNull { it != first }
                    if (other != null && preferred == null && !fallbackTried && outcome is Outcome.Ended && outcome.connectionLevel && !changed(seen)) {
                        // the other kind once per plan: later rounds retry the first kind only
                        fallbackTried = true
                        val second = attempt(other, plan, seen, streamedBefore = false)
                        if (second is Outcome.Stopped || second is Outcome.Ended && second.streamed) {
                            if (second is Outcome.Ended) preferred = other
                            outcome = second
                        }
                    }
                    if (outcome is Outcome.Ended) {
                        if (outcome.streamed && preferred == null) preferred = first
                        // a stream that broke soon after it started (another viewer may have
                        // taken the camera) counts as a failure: the waits grow
                        if (outcome.stable) failures = 0 else failures++
                        if (!closed && !changed(seen)) {
                            post(outcome.state)
                            waitFor(seen, waitAfter(outcome, failures))
                        }
                    }
                }
            }
        }
    }

    /** The wait before the next attempt, after [failures] connections in a row that ended early (see the class description). */
    private fun waitAfter(outcome: Outcome.Ended, failures: Int): Long = when {
        !outcome.retry -> Long.MAX_VALUE
        // before the wait after a stream that ran long: this rule holds however long the pictures came
        outcome.renegotiationRefused && outcome.streamed ->
            maxOf(0L, timing.renegotiationReconnectMs - (System.nanoTime() - outcome.startedNanos) / 1_000_000)
        outcome.stable -> timing.backoffMs(0)
        outcome.streamed -> minOf(timing.backoffMs(failures - 1), timing.shortSessionBackoffMaxMs)
        else -> timing.backoffMs(failures - 1)
    }

    private fun changed(seen: Int): Boolean = synchronized(lock) { closed || version != seen }

    private fun waitFor(seen: Int, ms: Long) {
        synchronized(lock) {
            val deadline = if (ms == Long.MAX_VALUE) Long.MAX_VALUE else System.nanoTime() + ms * 1_000_000
            while (!closed && version == seen) {
                if (deadline == Long.MAX_VALUE) {
                    lock.wait()
                } else {
                    val remaining = (deadline - System.nanoTime()) / 1_000_000
                    if (remaining <= 0) break
                    lock.wait(remaining)
                }
            }
        }
    }

    /** One running connection; [stop] asks it to end politely, [abort] closes its socket. */
    private class Attempt {
        val abort = Abort()

        @Volatile
        var stopper: (() -> Unit)? = null

        fun stop() {
            val polite = stopper
            if (polite != null) polite() else abort.abort()
        }

        fun abort() = abort.abort()
    }

    /** @param streamedBefore a connection of this plan delivered pictures already */
    private fun attempt(kind: CameraKind, plan: Plan.Connect, seen: Int, streamedBefore: Boolean): Outcome {
        val address: InetAddress = try {
            LanGuard.resolve(endpoint.ip)
        } catch (e: LanGuard.NotLocalException) {
            return Outcome.Ended(CameraState.NotLocal, retry = false, connectionLevel = false, streamed = false, stable = false)
        }
        val trust = CameraTrust(endpoint.serial, endpoint.cameraPinnedCertificate, endpoint.pinnedCertificate, authorities ?: BblCa.certificates)
        val current = Attempt()
        synchronized(lock) {
            if (closed || version != seen) return Outcome.Stopped
            active = current
        }
        post(CameraState.Connecting(kind))
        attempts.incrementAndGet()
        val started = System.nanoTime()
        val streaming = StreamingReport(kind)
        try {
            val port = if (kind == CameraKind.RTSPS) endpoint.rtspPort else endpoint.chamberImagePort
            val connection = CameraConnection.open(address, port, trust, timing.connectTimeoutMs, timing.handshakeTimeoutMs, current.abort)
            var polite = false
            try {
                if (kind == CameraKind.RTSPS) {
                    val url = "rtsps://${address.hostAddress}:$port${plan.path}"
                    val client = RtspClient(
                        connection, url, ChamberImage.USER, endpoint.accessCode,
                        onFrame = { frame -> streaming.video(frame) },
                        pollMs = timing.pollMs, responseTimeoutMs = timing.responseTimeoutMs, stallMs = timing.rtspStallMs,
                        pictureMs = timing.rtspPictureMs, keyFrameMs = timing.rtspKeyFrameMs,
                    )
                    current.stopper = { client.stopRequested = true }
                    if (changed(seen)) client.stopRequested = true
                    client.run()
                } else {
                    val client = ChamberImageClient(
                        connection, endpoint.accessCode,
                        onFrame = { frame -> streaming.jpeg(frame) },
                        pollMs = timing.pollMs, stallMs = timing.jpegStallMs,
                    )
                    current.stopper = { client.stopRequested = true }
                    if (changed(seen)) client.stopRequested = true
                    client.run()
                }
                polite = true
                return Outcome.Stopped
            } finally {
                current.stopper = null
                if (polite && !current.abort.requested) {
                    try {
                        connection.close()
                    } catch (e: IOException) {
                        // the connection is gone either way
                    }
                } else {
                    connection.abort()
                }
            }
        } catch (e: Exception) {
            if (closed || changed(seen) && current.abort.requested) return Outcome.Stopped
            return classify(e, trust, streaming, streamedBefore, started)
        } finally {
            active = null
        }
    }

    /** Reports [CameraState.Streaming] with the first frame and when the picture size changes. */
    private inner class StreamingReport(private val kind: CameraKind) {
        @Volatile
        var started = false

        @Volatile
        private var firstAt = 0L

        @Volatile
        private var lastAt = 0L
        private var reported: CameraState? = null

        /** Pictures came for [ms] or longer (from the first to the last one). */
        fun ranFor(ms: Long): Boolean = started && lastAt - firstAt >= ms * 1_000_000

        fun jpeg(frame: JpegFrame) {
            if (closed) return
            val size = ChamberImage.jpegSize(frame.data)
            report(CameraState.Streaming(kind, CameraCodec.JPEG, size?.first ?: 0, size?.second ?: 0))
            delivery.jpeg(frame)
        }

        fun video(frame: VideoFrame) {
            if (closed) return
            report(CameraState.Streaming(kind, frame.format.codec, frame.format.width, frame.format.height))
            delivery.video(frame)
        }

        private fun report(now: CameraState) {
            lastAt = System.nanoTime()
            if (!started) {
                firstAt = lastAt
                started = true
            }
            if (now != reported) {
                reported = now
                post(now)
            }
        }
    }

    private fun classify(e: Exception, trust: CameraTrust, streaming: StreamingReport, streamedBefore: Boolean, started: Long): Outcome.Ended {
        val streamed = streaming.started
        val stable = streaming.ranFor(timing.stableStreamMs)
        fun ended(state: CameraState, retry: Boolean = true, connectionLevel: Boolean = false) =
            Outcome.Ended(state, retry, connectionLevel, streamed, stable, e is TlsRenegotiationException, started)
        fun unreachable(cause: UnreachableCause, connectionLevel: Boolean = false) = ended(CameraState.Unreachable(cause), connectionLevel = connectionLevel)
        val cause = (e as? CameraConnectException)?.cause ?: e
        val failure = trust.lastFailure
        if (failure != null && (cause is SSLException || cause is CertificateException)) {
            val problem = when (failure) {
                TrustFailure.SERIAL_MISMATCH -> LinkProblem.SERIAL_MISMATCH
                TrustFailure.PIN_MISMATCH -> LinkProblem.CERTIFICATE_CHANGED
                TrustFailure.UNKNOWN_ISSUER, TrustFailure.EXPIRED -> LinkProblem.CERTIFICATE_UNKNOWN
            }
            return ended(CameraState.CertificateProblem(problem, trust.lastCertificate?.let { CertificateInfo.of(it) }), retry = false)
        }
        if (e is CameraConnectException) {
            return when {
                e.stage == CameraConnectException.Stage.CONNECT && cause is ConnectException -> unreachable(UnreachableCause.REFUSED, connectionLevel = true)
                e.stage == CameraConnectException.Stage.CONNECT && cause is SocketTimeoutException -> unreachable(UnreachableCause.NO_ANSWER)
                e.stage == CameraConnectException.Stage.CONNECT -> unreachable(UnreachableCause.NO_CONNECTION)
                cause is SocketTimeoutException -> unreachable(UnreachableCause.NO_ANSWER)
                cause is java.io.EOFException || cause is SocketException -> unreachable(UnreachableCause.CLOSED, connectionLevel = true)
                else -> unreachable(UnreachableCause.TLS_FAILED)
            }
        }
        return when (cause) {
            is RtspStatusException -> when (cause.status) {
                401 -> ended(CameraState.WrongAccessCode, retry = false)
                else -> ended(CameraState.Unreachable(UnreachableCause.ERROR_STATUS, cause.status))
            }
            // no picture on this connection: on a stream that worked before, it stopped sending
            is UndecodableStreamException ->
                if (streamedBefore) unreachable(UnreachableCause.STOPPED_SENDING) else ended(CameraState.Unsupported(cause.unsupported), retry = false)
            is UnsupportedStreamException -> ended(CameraState.Unsupported(cause.unsupported), retry = false)
            is ChamberRefusedException -> ended(CameraState.Refused)
            // an ordinary end of the connection, not a refusal of the camera (see waitAfter)
            is TlsRenegotiationException -> unreachable(UnreachableCause.LOST)
            is SocketTimeoutException -> unreachable(if (streamed) UnreachableCause.STOPPED_SENDING else UnreachableCause.CAMERA_SILENT)
            is ProtocolException -> unreachable(UnreachableCause.UNEXPECTED_DATA)
            is IOException -> unreachable(UnreachableCause.LOST)
            // a code that cannot be sent at all (longer than the login packet holds)
            is AccessCodeTooLongException -> ended(CameraState.WrongAccessCode, retry = false)
            else -> unreachable(UnreachableCause.OTHER)
        }
    }

    private fun post(state: CameraState) {
        synchronized(lock) {
            if (closed) return
            this.state = state
        }
        delivery.state(state)
    }

    companion object {
        /** Video frames that may wait for a slow listener (about one second of video). */
        const val MAX_QUEUED_FRAMES = 30
        const val MAX_QUEUED_BYTES = 16L * 1024 * 1024
        const val MAX_QUEUED_STATES = 16
    }
}
