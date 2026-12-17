package io.github.madtreasures.slicy.printerlink.camera

import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException

/**
 * An RTSP 1.0 client (RFC 2326) for the camera of the printers with an RTSP server (X1, X2, H2
 * and P2S according to bambuddy virtual_printer/camera_bridge.py): OPTIONS, DESCRIBE, SETUP
 * with RTP over the RTSP connection ("RTP/AVP/TCP;unicast;interleaved=0-1"), PLAY, keep-alive
 * while playing, TEARDOWN when stopped. It works on one open connection and never opens another
 * one: addresses from the server (Content-Base, control attributes) are only used as text in
 * requests on it.
 *
 * The printer's address is rtsps://<printer>:322/streaming/live/1 with the user "bblp" and the
 * access code as password (OpenBambuAPI video.md); its server asks for Digest authentication
 * (bambuddy virtual_printer/camera_bridge.py). How the server answers in detail (session
 * description, control attributes, keep-alive) is not documented there: this client follows
 * RFC 2326 and accepts the usual variants of it.
 *
 * While playing, two things end the connection besides an error: no packets for [stallMs], and
 * packets without a picture for [pictureMs] (after PLAY, and between pictures; [keyFrameMs]
 * while complete frames come and decoding waits for a key frame to start or resume: before the
 * first key frame also while the parameter sets are unknown, which may come with it). Keep-alive
 * answers other than "454 Session Not Found" never do: the packets show whether the session
 * lives, so a refused keep-alive is signed again (401) or replaced by OPTIONS.
 */
internal class RtspClient(
    private val channel: CameraChannel,
    /** The address to ask for, "rtsps://<configured address>:<port><path>". */
    private val url: String,
    user: String,
    password: String,
    private val onFrame: (VideoFrame) -> Unit,
    private val pollMs: Int = 250,
    private val responseTimeoutMs: Long = 10_000,
    private val stallMs: Long = 10_000,
    private val clock: () -> Long = System::nanoTime,
    private val pictureMs: Long = 15_000,
    /** Instead of [pictureMs] while complete frames come and decoding waits for a key frame. */
    private val keyFrameMs: Long = 60_000,
) {
    @Volatile
    var stopRequested = false

    private val auth = RtspAuthenticator(user, password)
    private var cseq = 0
    private var session: String? = null
    private var sessionUrl = url
    private var keepAliveMethod = "GET_PARAMETER"
    private var keepAliveIntervalNs = 30_000_000_000L
    private var nextKeepAlive = Long.MAX_VALUE
    private var lastPacket = 0L
    private var playing = false
    private var playStarted = 0L
    private var lastPicture = 0L
    private var pictures = 0L

    /** The depacketizer's complete frames when the last picture came. */
    private var completeAtPicture = 0L
    private var keepAliveSignedAgain = false
    private var waitDeadline = Long.MAX_VALUE
    private val pendingKeepAlives = HashSet<Int>()
    private var rtpChannel = 0
    private var depacketizer: VideoDepacketizer? = null
    private lateinit var reader: RtspReader

    /** The track that was set up, once DESCRIBE has been answered. */
    var track: VideoTrack? = null
        private set

    /** What the server answered to the requests of this connection, for the tests. */
    val statusLog = ArrayList<String>()

    val stats: VideoDepacketizer? get() = depacketizer

    /**
     * Sets the stream up and delivers frames until [stopRequested] (returns normally, after
     * sending TEARDOWN) or until the connection fails (throws).
     * @throws RtspStatusException for an error status; 401 means that the access code was refused
     * @throws UnsupportedStreamException if the stream cannot be played
     * @throws UndecodableStreamException if packets came but no picture within [pictureMs] (or [keyFrameMs]) after PLAY
     */
    fun run() {
        if (!RtspUrls.usable(url)) throw UnsupportedStreamException(UnsupportedCause.ADDRESS)
        channel.setReadTimeout(pollMs)
        reader = RtspReader(channel.input) { idle() }
        try {
            val options = request("OPTIONS", url)
            val public = options.header("Public").orEmpty().split(',').map { it.trim().uppercase() }
            if (public.isNotEmpty() && public.any { it.isNotEmpty() } && "GET_PARAMETER" !in public) keepAliveMethod = "OPTIONS"

            val describe = request("DESCRIBE", url, listOf("Accept" to "application/sdp"))
            val type = describe.header("Content-Type")
            if (type != null && !type.contains("application/sdp", ignoreCase = true)) {
                throw UnsupportedStreamException(UnsupportedCause.NO_DESCRIPTION)
            }
            val description = SessionDescription.parse(String(describe.body, Charsets.UTF_8))
            val chosen = VideoTrack.choose(description)
            track = chosen
            val base = listOfNotNull(describe.header("Content-Base"), describe.header("Content-Location"))
                .map { it.trim() }.firstOrNull { RtspUrls.usable(it) && it.contains("://") } ?: url
            val trackUrl = RtspUrls.resolve(base, chosen.control)
            sessionUrl = RtspUrls.resolve(base, description.control)
            if (!RtspUrls.usable(trackUrl) || !RtspUrls.usable(sessionUrl)) throw ProtocolException("unusable address")

            val setup = try {
                request("SETUP", trackUrl, listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
            } catch (e: RtspStatusException) {
                if (e.status == 461) throw UnsupportedStreamException(UnsupportedCause.TRANSPORT)
                throw e
            }
            readSession(setup.header("Session") ?: throw ProtocolException("no session"))
            readTransport(setup.header("Transport"))
            depacketizer = VideoDepacketizer(chosen.codec, chosen.payloadType, chosen.clockRate, chosen.parameterSets, chosen.donl, { frame -> picture(frame) }, clock)

            lastPacket = clock()
            request("PLAY", sessionUrl, listOf("Range" to "npt=0.000-"))
            lastPacket = clock()
            playStarted = lastPacket
            playing = true
            nextKeepAlive = clock() + keepAliveIntervalNs
            while (true) {
                when (val item = reader.next() ?: throw EOFException("connection closed")) {
                    is RtspItem.Interleaved -> packet(item)
                    is RtspItem.Message -> message(item.message)
                }
                maintain()
            }
        } catch (e: StopRequested) {
            teardown()
        }
    }

    private fun idle() {
        if (stopRequested) throw StopRequested()
        val now = clock()
        if (now > waitDeadline) throw SocketTimeoutException("no answer")
        if (depacketizer != null && waitDeadline == Long.MAX_VALUE) maintain()
    }

    private fun picture(frame: VideoFrame) {
        pictures++
        lastPicture = clock()
        completeAtPicture = depacketizer?.framesComplete ?: 0L
        onFrame(frame)
    }

    /** Keep-alive and stall checks while playing; called after every item and when reads time out. */
    private fun maintain() {
        if (stopRequested) throw StopRequested()
        val now = clock()
        if (now - lastPacket > stallMs * 1_000_000) throw SocketTimeoutException("no packets")
        val waited = now - (if (pictures == 0L) playStarted else lastPicture)
        if (playing && waited > pictureMs * 1_000_000) {
            val stream = depacketizer
            // complete frames come and decoding waits for a key frame: key frames may be far apart
            val keyFrameDue = stream != null && stream.waitsForKeyFrame(completeAtPicture)
            if (!keyFrameDue || waited > keyFrameMs * 1_000_000) {
                // packets come, but nothing a decoder could show
                if (pictures == 0L && stream != null) throw UndecodableStreamException(stream.undecodableCause())
                throw SocketTimeoutException("no pictures")
            }
        }
        if (now >= nextKeepAlive) {
            nextKeepAlive = now + keepAliveIntervalNs
            val uri = if (keepAliveMethod == "OPTIONS") url else sessionUrl
            pendingKeepAlives.add(send(keepAliveMethod, uri, emptyList()))
        }
    }

    private fun packet(item: RtspItem.Interleaved) {
        if (item.channel != rtpChannel) return // RTCP and anything else
        lastPacket = clock()
        val packet = RtpPacket.parse(item.data) ?: return
        depacketizer?.push(packet)
    }

    /** A message while playing: the answer to a keep-alive, or a request of the server. */
    private fun message(message: RtspMessage) {
        if (!message.isResponse) {
            answerServer(message)
            return
        }
        val number = message.cseq ?: return
        if (!pendingKeepAlives.remove(number)) return
        keepAliveAnswered(message)
    }

    /**
     * Only "454 Session Not Found" ends the connection: for any other refusal the packets show
     * whether the stream goes on. A 401 (a new nonce, for instance) is answered by signing the
     * keep-alive again at once; anything else, or a second 401, makes OPTIONS the keep-alive.
     */
    private fun keepAliveAnswered(message: RtspMessage) {
        val status = message.statusCode
        when {
            status in 200..299 -> keepAliveSignedAgain = false
            status == 454 -> throw RtspStatusException(status)
            status == 401 && !keepAliveSignedAgain && auth.accept(AuthChallenge.parse(message.headers("WWW-Authenticate"))) -> {
                keepAliveSignedAgain = true
                nextKeepAlive = clock()
            }
            keepAliveMethod != "OPTIONS" -> keepAliveMethod = "OPTIONS"
            else -> {} // nothing else to try; a session that ended shows as a stall
        }
    }

    /**
     * Sends a request and waits for its answer; asks again once with credentials after a 401,
     * and once more if the server only says that its nonce was outdated.
     */
    private fun request(method: String, uri: String, headers: List<Pair<String, String>> = emptyList()): RtspMessage {
        var staleRetries = 0
        while (true) {
            val signed = auth.active
            val number = send(method, uri, headers)
            val response = await(number)
            val status = response.statusCode
            statusLog.add("$method $status")
            if (status in 200..299) return response
            if (status != 401) throw RtspStatusException(status)
            val challenges = AuthChallenge.parse(response.headers("WWW-Authenticate"))
            if (!signed) {
                if (!auth.accept(challenges)) throw UnsupportedStreamException(UnsupportedCause.SIGN_IN_METHOD)
                continue
            }
            if (staleRetries++ < 1 && auth.isStale(challenges)) {
                auth.accept(challenges)
                continue
            }
            throw RtspStatusException(401)
        }
    }

    /** Writes a request; returns its CSeq. */
    private fun send(method: String, uri: String, headers: List<Pair<String, String>>): Int {
        val number = ++cseq
        val text = StringBuilder()
        text.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n")
        text.append("CSeq: ").append(number).append("\r\n")
        text.append("User-Agent: Slicy\r\n")
        session?.let { text.append("Session: ").append(it).append("\r\n") }
        for ((name, value) in headers) text.append(name).append(": ").append(value).append("\r\n")
        auth.header(method, uri)?.let { text.append("Authorization: ").append(it).append("\r\n") }
        text.append("\r\n")
        val bytes = text.toString().toByteArray(Charsets.ISO_8859_1)
        channel.output.write(bytes)
        channel.output.flush()
        bytes.fill(0)
        return number
    }

    private fun await(number: Int): RtspMessage {
        waitDeadline = clock() + responseTimeoutMs * 1_000_000
        try {
            while (true) {
                when (val item = reader.next() ?: throw EOFException("connection closed")) {
                    is RtspItem.Interleaved -> packet(item)
                    is RtspItem.Message -> {
                        val message = item.message
                        if (!message.isResponse) {
                            answerServer(message)
                        } else if (message.cseq == number || message.cseq == null) {
                            return message
                        } else if (pendingKeepAlives.remove(message.cseq)) {
                            // a late answer to a keep-alive; its status does not matter here
                        }
                    }
                }
                if (stopRequested) throw StopRequested()
                if (clock() > waitDeadline) throw SocketTimeoutException("no answer")
            }
        } finally {
            waitDeadline = Long.MAX_VALUE
        }
    }

    /**
     * Answers a request of the server: OPTIONS and GET_PARAMETER (used as "are you there") with
     * 200, anything else (ANNOUNCE, REDIRECT, ...) with 501. A REDIRECT is never followed.
     */
    private fun answerServer(request: RtspMessage) {
        val status = if (request.method == "OPTIONS" || request.method == "GET_PARAMETER") "200 OK" else "501 Not Implemented"
        val text = StringBuilder("RTSP/1.0 ").append(status).append("\r\n")
        val number = request.cseq
        if (number != null) text.append("CSeq: ").append(number).append("\r\n")
        text.append("\r\n")
        channel.output.write(text.toString().toByteArray(Charsets.ISO_8859_1))
        channel.output.flush()
    }

    private fun readSession(value: String) {
        val id = value.substringBefore(';').trim()
        if (!SESSION_ID.matches(id)) throw ProtocolException("malformed session")
        session = id
        val timeout = value.split(';').drop(1).map { it.trim() }
            .firstOrNull { it.startsWith("timeout=", ignoreCase = true) }
            ?.substringAfter('=')?.trim()?.toIntOrNull()?.takeIf { it in 1..3600 } ?: 60
        // RFC 2326 12.37: the client has to show activity within the timeout; ask at half of it
        keepAliveIntervalNs = maxOf(1_000L, timeout * 1000L / 2) * 1_000_000
    }

    private fun readTransport(value: String?) {
        val transport = value.orEmpty()
        val match = INTERLEAVED.find(transport)
        if (!transport.contains("TCP", ignoreCase = true) || match == null) {
            throw UnsupportedStreamException(UnsupportedCause.TRANSPORT)
        }
        rtpChannel = match.groupValues[1].toInt().takeIf { it in 0..255 } ?: throw ProtocolException("malformed transport")
    }

    private fun teardown() {
        if (session == null) return
        try {
            send("TEARDOWN", sessionUrl, emptyList())
        } catch (e: IOException) {
            // the connection is ending anyway
        }
    }

    override fun toString(): String = "RtspClient(session=${session != null})"

    private companion object {
        val SESSION_ID = Regex("""^[A-Za-z0-9$\-_.+]{1,128}$""")
        val INTERLEAVED = Regex("""interleaved=(\d{1,3})(-\d{1,3})?""", RegexOption.IGNORE_CASE)
    }
}
