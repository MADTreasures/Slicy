package io.github.madtreasures.slicy.printerlink.camera

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.SocketTimeoutException

/** An RTSP request or response (RFC 2326 section 6 and 7). */
internal class RtspMessage(val startLine: String, val headers: List<Pair<String, String>>, val body: ByteArray) {
    val isResponse: Boolean get() = startLine.startsWith("RTSP/")

    /** The status code of a response, -1 for a request or a malformed status line. */
    val statusCode: Int
        get() = if (!isResponse) -1 else startLine.split(' ').getOrNull(1)?.toIntOrNull()?.takeIf { it in 100..999 } ?: -1

    /** The method of a request, "" for a response. */
    val method: String get() = if (isResponse) "" else startLine.substringBefore(' ')

    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun headers(name: String): List<String> = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    val cseq: Int? get() = header("CSeq")?.trim()?.toIntOrNull()

    override fun toString(): String = "RtspMessage(${startLine.take(60)})"
}

/** What [RtspReader.next] found on the connection. */
internal sealed class RtspItem {
    /** A packet of the interleaved transport (RFC 2326 section 10.12): "$", channel, 16-bit length, data. */
    class Interleaved(val channel: Int, val data: ByteArray) : RtspItem()

    class Message(val message: RtspMessage) : RtspItem()
}

/**
 * Reads RTSP messages and interleaved packets, mixed as they come on one connection.
 *
 * Every read of the stream goes through [fill]. When the socket's read timeout expires there,
 * [idle] is called (it may send something or throw to give up) and the read is repeated, so a
 * timeout never loses data in the middle of a message.
 */
internal class RtspReader(private val input: InputStream, private val idle: () -> Unit) {
    private var buffer = ByteArray(16 * 1024)
    private var start = 0
    private var end = 0

    /** The next item, or null if the connection ended between two items. */
    fun next(): RtspItem? {
        // a line end left over from a message, or empty lines between messages
        var skipped = 0
        while (true) {
            if (!ensure(1)) return null
            val b = buffer[start].toInt()
            if (b != '\r'.code && b != '\n'.code) break
            start++
            if (++skipped > MAX_EMPTY_LINES) throw ProtocolException("unexpected data")
        }
        val first = buffer[start].toInt() and 0xFF
        if (first == '$'.code) {
            if (!ensure(4)) throw EOFException("connection closed")
            val channel = buffer[start + 1].toInt() and 0xFF
            val length = ((buffer[start + 2].toInt() and 0xFF) shl 8) or (buffer[start + 3].toInt() and 0xFF)
            start += 4
            if (!ensure(length)) throw EOFException("connection closed")
            val data = buffer.copyOfRange(start, start + length)
            start += length
            return RtspItem.Interleaved(channel, data)
        }
        // A message starts with "RTSP/" (response) or the name of a method in capitals.
        if (first !in 'A'.code..'Z'.code) throw ProtocolException("unexpected data")
        return RtspItem.Message(readMessage())
    }

    private fun readMessage(): RtspMessage {
        val startLine = readLine()
        if (!START_LINE.matches(startLine)) throw ProtocolException("unexpected data")
        val headers = ArrayList<Pair<String, String>>()
        var headerBytes = startLine.length
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            headerBytes += line.length
            if (headerBytes > MAX_HEADER_BYTES || headers.size >= MAX_HEADERS) throw ProtocolException("header too long")
            if ((line[0] == ' ' || line[0] == '\t') && headers.isNotEmpty()) {
                // a folded line continues the previous header
                val (name, value) = headers.removeAt(headers.size - 1)
                headers.add(name to (value + " " + line.trim()))
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) throw ProtocolException("malformed header")
            headers.add(line.substring(0, colon).trim() to line.substring(colon + 1).trim())
        }
        val lengthText = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second
        val length = if (lengthText == null) 0 else lengthText.trim().toIntOrNull() ?: throw ProtocolException("malformed header")
        if (length < 0 || length > MAX_BODY_BYTES) throw ProtocolException("body too long")
        if (!ensure(length)) throw EOFException("connection closed")
        val body = buffer.copyOfRange(start, start + length)
        start += length
        return RtspMessage(startLine, headers, body)
    }

    /** One line without its end (CRLF or LF), in ISO-8859-1. */
    private fun readLine(): String {
        var scanned = 0
        while (true) {
            for (i in start + scanned until end) {
                if (buffer[i].toInt() == '\n'.code) {
                    var lineEnd = i
                    if (lineEnd > start && buffer[lineEnd - 1].toInt() == '\r'.code) lineEnd--
                    val line = String(buffer, start, lineEnd - start, Charsets.ISO_8859_1)
                    start = i + 1
                    if (line.any { it.code < 0x20 && it != '\t' || it.code == 0x7F }) throw ProtocolException("unexpected data")
                    return line
                }
            }
            scanned = end - start
            if (scanned > MAX_LINE_BYTES) throw ProtocolException("line too long")
            if (!ensure(scanned + 1)) throw EOFException("connection closed")
        }
    }

    /** Makes [count] bytes available from [start]; false at the end of the stream. */
    private fun ensure(count: Int): Boolean {
        while (end - start < count) {
            if (start > 0 && (buffer.size - start < count || start == end)) {
                System.arraycopy(buffer, start, buffer, 0, end - start)
                end -= start
                start = 0
            }
            if (buffer.size < count) buffer = buffer.copyOf(maxOf(count, buffer.size * 2))
            if (!fill()) return false
        }
        return true
    }

    private fun fill(): Boolean {
        while (true) {
            val n = try {
                input.read(buffer, end, buffer.size - end)
            } catch (e: SocketTimeoutException) {
                idle()
                continue
            }
            if (n < 0) return false
            end += n
            return true
        }
    }

    companion object {
        const val MAX_LINE_BYTES = 8 * 1024
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_HEADERS = 100
        const val MAX_BODY_BYTES = 256 * 1024
        private const val MAX_EMPTY_LINES = 64

        private val START_LINE = Regex("""^(RTSP/\d\.\d \d{3}( .*)?|[A-Z_]{1,32} \S+ RTSP/\d\.\d)$""")
    }
}

/** The status of a response is not success; [status] is its code (the reason text is not kept). */
internal class RtspStatusException(val status: Int) : IOException("RTSP status $status")

/** Addresses in RTSP requests. Only ever used as text on the open connection: none of them opens one. */
internal object RtspUrls {
    private val SAFE_PATH = Regex("""^/[A-Za-z0-9/._~%!$&'()*+,;=:@-]{0,200}$""")
    private val HOST = Regex("""^rtsps?://([^/?#]*)""", RegexOption.IGNORE_CASE)

    const val DEFAULT_PATH = "/streaming/live/1"

    /**
     * The path to ask for: the path of the reported address if that names the configured
     * address, else the path every Bambu Lab printer uses. (Bambu Studio always asks for
     * "/streaming/live/1" at the configured address, whatever the status names:
     * MediaPlayCtrl.cpp:597.) An address naming another host is ignored.
     */
    fun streamPath(reportedUrl: String, reportedPath: String?, configuredIp: String): String {
        if (reportedPath == null) return DEFAULT_PATH
        val authority = HOST.find(reportedUrl.trim())?.groupValues?.get(1) ?: return DEFAULT_PATH
        val host = authority.substringAfterLast('@').substringBefore(':')
        if (host != configuredIp.trim()) return DEFAULT_PATH
        return if (SAFE_PATH.matches(reportedPath)) reportedPath else DEFAULT_PATH
    }

    /** True if [url] can stand in a request line: visible ASCII only, no spaces, not too long. */
    fun usable(url: String): Boolean = url.length in 1..1024 && url.all { it.code in 0x21..0x7E }

    /**
     * Resolves a control attribute of a session description against the base address (RFC 2326
     * C.1.1), the way common clients do it: "*" or nothing is the base itself, an absolute
     * address stays as it is, anything else is appended to the base with one "/".
     */
    fun resolve(base: String, control: String?): String {
        val value = control?.trim().orEmpty()
        if (value.isEmpty() || value == "*") return base
        if (value.contains("://")) return value
        return if (base.endsWith("/")) base + value.removePrefix("/") else "$base/${value.removePrefix("/")}"
    }
}
