package io.github.madtreasures.slicy.printerlink.camera.standin

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * A scripted RTSP 1.0 server (RFC 2326) that plays an [RtpClip] over the RTSP connection
 * (interleaved, "$" framing), behind TLS. It answers OPTIONS, DESCRIBE (the clip's session
 * description with control attributes added), SETUP (only "RTP/AVP/TCP" with interleaved
 * channels), PLAY (then forwards every recorded datagram as "$", 0, length, datagram),
 * GET_PARAMETER and TEARDOWN. Asks for Digest (RFC 2617; the printers do: bambuddy camera_bridge.py)
 * or Basic. Realm, nonce and descriptions are in the style of live555, an assumption.
 * Variants for tests: the methods it offers ([publicMethods]), a refused keep-alive
 * ([getParameterStatus]), a nonce that becomes outdated during the session ([staleNonceAfter]),
 * packets changed on their way ([packetFilter]) and TLS 1.2 renegotiations in the middle of the
 * stream ([renegotiateEveryPackets]).
 */
class RtspStandIn(context: SSLContext, private val accessCode: String, bindAddress: InetAddress, port: Int = 0) : TlsStandIn(context, bindAddress, port) {
    enum class Auth { NONE, DIGEST, DIGEST_QOP, BASIC, BASIC_AND_DIGEST }

    /** How the session description names the track. */
    enum class Control {
        /** "a=control:*" for the session, "a=control:trackID=0" for the track, with a Content-Base. */
        RELATIVE,

        /** The track's control is a full address on this server. */
        ABSOLUTE,

        /** No control attributes: the client sets up the base address itself. */
        NONE,

        /** Content-Base and the track's control name [foreignBase], another host. */
        FOREIGN,
    }

    class Request(val method: String, val uri: String, val headers: List<Pair<String, String>>, val text: String) {
        /** [System.nanoTime] when the request had been read. */
        val receivedNanos = System.nanoTime()

        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    @Volatile
    var auth = Auth.DIGEST

    @Volatile
    var clip: RtpClip? = null

    /** A whole session description to send instead of the clip's (e.g. with another codec). */
    @Volatile
    var sdpOverride: String? = null

    /** Leave the parameter sets out of the session description: the client has to find them in the stream. */
    @Volatile
    var stripParameterSets = false

    @Volatile
    var control = Control.RELATIVE

    @Volatile
    var foreignBase = "rtsps://203.0.113.7:322/foreign/"

    /** The "c=" address written into the session description. */
    @Volatile
    var connectionAddress = "0.0.0.0"

    @Volatile
    var sessionTimeout = 60

    /** False: read requests but never answer them. */
    @Volatile
    var answer = true

    /** Close the connection after this many packets of a PLAY (0 or less: never). */
    @Volatile
    var closeAfterPackets = -1

    /**
     * Start a TLS 1.2 renegotiation after this many packets of a PLAY, and again after each
     * further this many (0 or less: never), sending as [renegotiation] says meanwhile.
     */
    @Volatile
    var renegotiateEveryPackets = 0

    @Volatile
    var renegotiation = Renegotiation.INTERLEAVED

    /** Play the clip again and again, with sequence numbers and timestamps going on. */
    @Volatile
    var loop = false

    /** 1.0 plays at the speed it was recorded at, 0 as fast as the connection takes it. */
    @Volatile
    var speed = 1.0

    /** Text the server sends to the client right after answering PLAY (a request of its own). */
    @Volatile
    var afterPlay: String? = null

    /** The "Public" header of the OPTIONS answer: the methods the server offers. */
    @Volatile
    var publicMethods = "OPTIONS, DESCRIBE, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER"

    /** If set, GET_PARAMETER is answered with this status line instead of "200 OK" (e.g. "451 Parameter Not Understood"). */
    @Volatile
    var getParameterStatus: String? = null

    /**
     * After this many signed requests of a connection were accepted (0: never), the nonce
     * becomes outdated: the next request signed with it gets "401" with stale=true and a new
     * nonce (RFC 7616 3.3), once per connection.
     */
    @Volatile
    var staleNonceAfter = 0

    /**
     * Changes the RTP packets of a PLAY on their way: called with the packet's number on this
     * connection (from 0) and a copy of it; returns the packet to send, or null to leave it out.
     */
    @Volatile
    var packetFilter: ((index: Int, packet: ByteArray) -> ByteArray?)? = null

    val realm = "LIVE555 Streaming Media"
    val requests = CopyOnWriteArrayList<Request>()

    /** Responses the client sent to requests of the server. */
    val clientResponses = CopyOnWriteArrayList<String>()
    val authFailures = AtomicInteger()

    /** Requests refused only because their nonce was outdated ([staleNonceAfter]). */
    val staleRefusals = AtomicInteger()

    /** Keep-alive requests answered with an error ([getParameterStatus]). */
    val keepAliveRefusals = AtomicInteger()
    val plays = AtomicInteger()
    val teardowns = AtomicInteger()
    val keepAlives = AtomicInteger()
    val packetsSent = AtomicInteger()

    private val random = SecureRandom()

    init {
        startAccepting()
    }

    private inner class Connection(val socket: SSLSocket, val output: OutputStream) {
        val lock = Any()
        var nonce = newNonce()
        var outdatedNonce: String? = null
        var signedAccepted = 0
        val session = "%08X".format(random.nextInt())
        var sender: Thread? = null

        @Volatile
        var stopped = false

        fun write(bytes: ByteArray) {
            synchronized(lock) {
                output.write(bytes)
                output.flush()
            }
        }

        fun respond(cseq: String?, status: String, headers: List<Pair<String, String>> = emptyList(), body: ByteArray = ByteArray(0)) {
            val text = StringBuilder("RTSP/1.0 ").append(status).append("\r\n")
            if (cseq != null) text.append("CSeq: ").append(cseq).append("\r\n")
            for ((name, value) in headers) text.append(name).append(": ").append(value).append("\r\n")
            if (body.isNotEmpty()) text.append("Content-Length: ").append(body.size).append("\r\n")
            text.append("\r\n")
            write(text.toString().toByteArray(Charsets.ISO_8859_1) + body)
        }
    }

    private fun newNonce(): String = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    override fun serve(socket: SSLSocket, input: InputStream, output: OutputStream) {
        socket.soTimeout = 0
        val connection = Connection(socket, output)
        try {
            while (true) {
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val first = lines[0]
                val headers = lines.drop(1).filter { it.contains(':') }.map { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
                val length = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second?.toIntOrNull() ?: 0
                if (length > 0) readFully(input, ByteArray(length))
                if (first.startsWith("RTSP/")) {
                    clientResponses.add(head)
                    continue
                }
                val parts = first.split(' ')
                val request = Request(parts[0], parts.getOrElse(1) { "" }, headers, head)
                requests.add(request)
                if (!answer) continue
                if (!handle(connection, request)) return
            }
        } finally {
            connection.stopped = true
            connection.sender?.join(2_000)
        }
    }

    /** @return false when the connection is to end */
    private fun handle(connection: Connection, request: Request): Boolean {
        val cseq = request.header("CSeq")
        if (request.method != "OPTIONS" && !authorized(connection, request)) {
            val signed = request.header("Authorization")
            val outdated = connection.outdatedNonce
            if (signed != null && outdated != null && signed.contains("nonce=\"$outdated\"")) {
                // signed with the nonce that just became outdated: only that is wrong
                connection.outdatedNonce = null
                staleRefusals.incrementAndGet()
                connection.respond(cseq, "401 Unauthorized", challenges(connection, stale = true))
                return true
            }
            if (signed != null) authFailures.incrementAndGet()
            // like live555: a new nonce with every refusal
            connection.nonce = newNonce()
            connection.respond(cseq, "401 Unauthorized", challenges(connection))
            return true
        }
        if (request.method != "OPTIONS" && auth != Auth.NONE && ++connection.signedAccepted == staleNonceAfter) {
            connection.outdatedNonce = connection.nonce
            connection.nonce = newNonce()
        }
        when (request.method) {
            "OPTIONS" -> {
                if (request.header("Session") != null) keepAlives.incrementAndGet()
                connection.respond(cseq, "200 OK", listOf("Public" to publicMethods))
            }
            "DESCRIBE" -> {
                val base = if (control == Control.FOREIGN) foreignBase else request.uri.trimEnd('/') + "/"
                val body = description(request.uri).toByteArray(Charsets.UTF_8)
                connection.respond(cseq, "200 OK", listOf("Content-Base" to base, "Content-Type" to "application/sdp"), body)
            }
            "SETUP" -> {
                val transport = request.header("Transport").orEmpty()
                if (!transport.contains("RTP/AVP/TCP") || !transport.contains("interleaved=0-1")) {
                    connection.respond(cseq, "461 Unsupported Transport")
                } else {
                    connection.respond(
                        cseq, "200 OK",
                        listOf(
                            "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1",
                            "Session" to "${connection.session};timeout=$sessionTimeout",
                        ),
                    )
                }
            }
            "PLAY" -> {
                if (request.header("Session") != connection.session) {
                    connection.respond(cseq, "454 Session Not Found")
                } else {
                    plays.incrementAndGet()
                    connection.respond(cseq, "200 OK", listOf("Session" to connection.session, "Range" to "npt=0.000-"))
                    afterPlay?.let { connection.write(it.toByteArray(Charsets.ISO_8859_1)) }
                    startSending(connection)
                }
            }
            "GET_PARAMETER" -> {
                val refusal = getParameterStatus
                if (refusal != null) {
                    keepAliveRefusals.incrementAndGet()
                    connection.respond(cseq, refusal, listOf("Session" to connection.session))
                } else {
                    keepAlives.incrementAndGet()
                    connection.respond(cseq, "200 OK", listOf("Session" to connection.session))
                }
            }
            "TEARDOWN" -> {
                teardowns.incrementAndGet()
                connection.stopped = true
                connection.respond(cseq, "200 OK")
                connection.socket.close()
                return false
            }
            else -> connection.respond(cseq, "501 Not Implemented")
        }
        return true
    }

    private fun challenges(connection: Connection, stale: Boolean = false): List<Pair<String, String>> {
        val digest = "Digest realm=\"$realm\", nonce=\"${connection.nonce}\"" + if (stale) ", stale=true" else ""
        return when (auth) {
            Auth.NONE -> emptyList()
            Auth.DIGEST -> listOf("WWW-Authenticate" to digest)
            Auth.DIGEST_QOP -> listOf("WWW-Authenticate" to "$digest, qop=\"auth\", algorithm=MD5, opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"")
            Auth.BASIC -> listOf("WWW-Authenticate" to "Basic realm=\"$realm\"")
            Auth.BASIC_AND_DIGEST -> listOf("WWW-Authenticate" to "Basic realm=\"$realm\"", "WWW-Authenticate" to digest)
        }
    }

    private fun authorized(connection: Connection, request: Request): Boolean {
        if (auth == Auth.NONE) return true
        val header = request.header("Authorization") ?: return false
        val basicOk = header == "Basic " + Base64.getEncoder().encodeToString("bblp:$accessCode".toByteArray(Charsets.UTF_8))
        return when (auth) {
            Auth.BASIC -> basicOk
            Auth.BASIC_AND_DIGEST -> basicOk || digestOk(connection, request, header)
            else -> digestOk(connection, request, header)
        }
    }

    /** RFC 2617 section 3.2.2, written out here on its own. */
    private fun digestOk(connection: Connection, request: Request, header: String): Boolean {
        if (!header.startsWith("Digest ")) return false
        val params = Regex("""(\w+)=(?:"([^"]*)"|([^\s,]+))""").findAll(header.removePrefix("Digest "))
            .associate { it.groupValues[1].lowercase() to (it.groups[2]?.value ?: it.groupValues[3]) }
        if (params["username"] != "bblp" || params["realm"] != realm || params["nonce"] != connection.nonce || params["uri"] != request.uri) return false
        fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val ha1 = md5("bblp:$realm:$accessCode")
        val ha2 = md5("${request.method}:${request.uri}")
        val qop = params["qop"]
        val expected = if (qop == null) {
            if (auth == Auth.DIGEST_QOP) return false
            md5("$ha1:${connection.nonce}:$ha2")
        } else {
            if (qop != "auth") return false
            md5("$ha1:${connection.nonce}:${params["nc"]}:${params["cnonce"]}:$qop:$ha2")
        }
        return params["response"] == expected
    }

    /** The session description for a DESCRIBE of [uri]: the clip's, with control attributes. */
    fun description(uri: String): String {
        sdpOverride?.let { return it }
        val clip = clip ?: return "v=0\r\no=- 0 0 IN IP4 0.0.0.0\r\ns=No Name\r\nt=0 0\r\n"
        val trackControl = when (control) {
            Control.RELATIVE -> "trackID=0"
            Control.ABSOLUTE -> uri.trimEnd('/') + "/trackID=0"
            Control.NONE -> null
            Control.FOREIGN -> foreignBase + "trackID=0"
        }
        val out = StringBuilder()
        for (raw in clip.sdp.lines()) {
            var line = raw.trimEnd('\r')
            if (line.isEmpty()) continue
            when {
                line.startsWith("c=") -> line = "c=IN IP4 $connectionAddress"
                line.startsWith("m=video") -> line = line.replace(Regex("""^m=video \d+"""), "m=video 0")
                line.startsWith("a=fmtp:") && stripParameterSets ->
                    line = line.replace(Regex("""\s*sprop-(parameter-sets|vps|sps|pps)=[^;]*;?"""), "").trimEnd(';', ' ')
            }
            out.append(line).append("\r\n")
            if (line.startsWith("t=") && control != Control.NONE) out.append("a=control:*\r\n")
        }
        if (trackControl != null) out.append("a=control:").append(trackControl).append("\r\n")
        return out.toString()
    }

    private fun startSending(connection: Connection) {
        val clip = clip ?: return
        connection.sender = Thread({ send(connection, clip) }, "stand-in-rtp-$port").apply {
            isDaemon = true
            start()
        }
    }

    private fun send(connection: Connection, clip: RtpClip) {
        try {
            // an RTCP sender report on channel 1 first: a client has to skip it
            connection.write(senderReport())
            val start = System.nanoTime()
            val clipNanos = RtpClip.SECONDS * 1_000_000_000L
            var round = 0
            var sent = 0
            do {
                for (packet in clip.packets) {
                    if (connection.stopped) return
                    if (speed > 0) {
                        val due = start + ((round * clipNanos + packet.offsetNanos) / speed).toLong()
                        val wait = (due - System.nanoTime()) / 1_000_000
                        if (wait > 0) Thread.sleep(wait)
                    }
                    var data = if (round > 0) RtpClip.shifted(packet.data, round * clip.packets.size, round * clip.timestampSpan) else packet.data.copyOf()
                    val filter = packetFilter
                    if (filter != null) data = filter(sent, data) ?: ByteArray(0)
                    if (data.isNotEmpty()) {
                        connection.write(interleaved(0, data))
                        packetsSent.incrementAndGet()
                    }
                    if (closeAfterPackets in 1..++sent) {
                        connection.socket.close()
                        return
                    }
                    val every = renegotiateEveryPackets
                    if (every > 0 && sent % every == 0) {
                        renegotiate(connection.socket, renegotiation)
                        // going on: application data right behind the HelloRequest, whatever the pace
                        if (renegotiation == Renegotiation.INTERLEAVED) connection.write(senderReport())
                    }
                }
                round++
            } while (loop)
        } catch (e: Exception) {
            // the connection ended
        }
    }

    private fun senderReport(): ByteArray = interleaved(1, ByteArray(28).also { it[0] = 0x80.toByte(); it[1] = 200.toByte(); it[3] = 6 })

    private fun interleaved(channel: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 4)
        out.write('$'.code)
        out.write(channel)
        out.write(data.size shr 8)
        out.write(data.size and 0xFF)
        out.write(data)
        return out.toByteArray()
    }

    /** One request or response head up to the empty line, or null at the end of the stream. */
    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (out.size() == 0) return null
                throw EOFException("closed in a request")
            }
            if (out.size() == 0 && (b == '\r'.code || b == '\n'.code)) continue
            out.write(b)
            val bytes = out.toByteArray()
            val n = bytes.size
            if (n >= 4 && bytes[n - 4] == '\r'.code.toByte() && bytes[n - 3] == '\n'.code.toByte() && bytes[n - 2] == '\r'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()) {
                return String(bytes, 0, n - 4, Charsets.ISO_8859_1)
            }
            if (n > 65536) throw EOFException("request too long")
        }
    }
}
