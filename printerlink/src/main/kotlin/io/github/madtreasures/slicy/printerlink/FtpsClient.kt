package io.github.madtreasures.slicy.printerlink

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLContext

/** An FTP reply that reports a failure. [code] is the three digit reply code. */
class FtpException(val code: Int, val reply: String) : IOException("FTP error $code: $reply")

/** Thrown by [FtpsClient.upload] when the transfer was cancelled by the caller. */
class TransferCancelledException : IOException("Transfer cancelled")

/**
 * Minimal FTPS client for the file server of the printers: implicit TLS (port 990), passive
 * mode, protected data channel that resumes the TLS session of the control connection.
 *
 * Use a new client for every upload: after a failed or cancelled transfer a server may no
 * longer accept the TLS session, so further transfers on the same connection would fail.
 */
class FtpsClient(
    private val address: InetAddress,
    private val context: SSLContext,
    private val port: Int = 990,
    private val connectTimeoutMs: Int = 10_000,
    private val replyTimeoutMs: Int = 30_000,
) : Closeable {
    private var controlSocket: Socket? = null
    private var control: TlsEngineSocket? = null

    /** True if the last data connection resumed the TLS session of the control connection. */
    var lastDataSessionReused = false
        private set

    init {
        require(LanGuard.isLocal(address)) { "Not an address in the local network" }
    }

    private fun newEngineSocket(socket: Socket): TlsEngineSocket {
        // Host and port are the key of the TLS session cache. Using the control connection's key
        // for the data connections makes them resume its session (see TlsEngineSocket).
        val engine = context.createSSLEngine(address.hostAddress, port)
        engine.useClientMode = true
        engine.enabledProtocols = PrinterTls.protocols
        return TlsEngineSocket(socket, engine)
    }

    /** Connects and logs in. Throws [FtpException] with code 530 if the access code is wrong. */
    fun connect(user: String, password: String) {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), connectTimeoutMs)
            socket.soTimeout = replyTimeoutMs
            socket.tcpNoDelay = true
            val tls = newEngineSocket(socket)
            tls.handshake()
            controlSocket = socket
            control = tls
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
        expect(readReply(), 220)
        val userReply = command("USER $user")
        when (userReply.code) {
            230 -> {}
            331 -> expect(command("PASS $password", logAs = "PASS ****"), 230)
            else -> throw FtpException(userReply.code, userReply.text)
        }
        expect(command("PBSZ 0"), 200)
        expect(command("PROT P"), 200)
        expect(command("TYPE I"), 200)
    }

    /** Size of a file on the printer in bytes, or null if it does not exist (or SIZE is not supported). */
    fun size(path: String): Long? {
        val reply = command("SIZE $path")
        if (reply.code != 213) return null
        return reply.text.trim().substringAfterLast(' ').toLongOrNull()
    }

    /** Deletes a file. Returns false if it could not be deleted (e.g. because it does not exist). */
    fun delete(path: String): Boolean = command("DELE $path").code in 200..299

    /** File names in a directory of the printer's storage. */
    fun listNames(path: String): List<String> {
        val data = openDataConnection("NLST $path")
        val bytes = ByteArrayOutputStream()
        try {
            data.input.copyTo(bytes)
        } finally {
            data.close()
        }
        val reply = readReply()
        if (reply.code !in 200..299) throw FtpException(reply.code, reply.text)
        return bytes.toString(StandardCharsets.UTF_8.name()).split("\r\n", "\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    /**
     * Uploads [length] bytes from [source] to [path].
     *
     * @param progress called with the number of bytes sent so far
     * @param cancelled polled between blocks; when it returns true the upload is aborted with a
     *        [TransferCancelledException] and the partial file is removed
     * @param completionTimeoutMs how long to wait for the printer to confirm that it has stored
     *        the file (an H2D can take more than 30 seconds)
     */
    fun upload(
        path: String,
        source: InputStream,
        length: Long,
        progress: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
        completionTimeoutMs: Int = 180_000,
    ) {
        val data = openDataConnection("STOR $path")
        var sent = 0L
        var failure: IOException? = null
        var wasCancelled = false
        try {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) {
                    wasCancelled = true
                    break
                }
                val n = source.read(buffer)
                if (n < 0) break
                data.output.write(buffer, 0, n)
                sent += n
                progress(sent)
            }
        } catch (e: IOException) {
            failure = e
        }

        if (wasCancelled || failure != null) {
            data.abort()
            // The server answers the broken transfer; that reply has to be consumed.
            val answer = runCatching { readReply() }.getOrNull()
            runCatching { delete(path) }
            if (wasCancelled) throw TransferCancelledException()
            // The server's reason (storage full, data connection refused, ...) says more than "broken pipe".
            if (answer != null && answer.code >= 400) throw FtpException(answer.code, answer.text).apply { initCause(failure) }
            throw failure!!
        }

        // End of file: the printer now writes the file to its storage and then confirms.
        data.finishOutput()
        val reply = try {
            readReply(completionTimeoutMs)
        } catch (e: SocketTimeoutException) {
            null
        } finally {
            data.close()
        }
        if (sent != length) throw IOException("The file changed while it was being sent")

        val stored = runCatching { size(path) }.getOrNull()
        when {
            // The size on the printer is the best evidence there is.
            stored != null && stored == length -> return
            stored != null -> throw IOException("Incomplete upload: $stored of $length bytes arrived")
            reply == null -> throw SocketTimeoutException("The printer did not confirm the upload")
            reply.code in 200..299 -> return
            else -> throw FtpException(reply.code, reply.text)
        }
    }

    private fun openDataConnection(commandLine: String): TlsEngineSocket {
        val dataPort = passivePort()
        val socket = Socket()
        try {
            // Always connect to the printer's own address, whatever address the reply contains.
            socket.connect(InetSocketAddress(address, dataPort), connectTimeoutMs)
            socket.soTimeout = replyTimeoutMs
            var reply = command(commandLine)
            if (reply.code in 200..299) reply = readReply() // some servers send an extra 2xx first
            if (reply.code !in 100..199) throw FtpException(reply.code, reply.text)
            val tls = newEngineSocket(socket)
            tls.handshake()
            lastDataSessionReused = control?.session?.id?.let { id -> id.isNotEmpty() && id.contentEquals(tls.session.id) } == true
            return tls
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun passivePort(): Int {
        val pasv = command("PASV")
        if (pasv.code == 227) {
            val numbers = Regex("""\((\d+),(\d+),(\d+),(\d+),(\d+),(\d+)\)""").find(pasv.text)
                ?: Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""").find(pasv.text)
                ?: throw FtpException(pasv.code, pasv.text)
            val p1 = numbers.groupValues[5].toInt()
            val p2 = numbers.groupValues[6].toInt()
            return p1 * 256 + p2
        }
        val epsv = command("EPSV")
        if (epsv.code == 229) {
            val match = Regex("""\(\|\|\|(\d+)\|\)""").find(epsv.text) ?: throw FtpException(epsv.code, epsv.text)
            return match.groupValues[1].toInt()
        }
        throw FtpException(pasv.code, pasv.text)
    }

    private class Reply(val code: Int, val text: String)

    private fun expect(reply: Reply, code: Int) {
        if (reply.code != code) throw FtpException(reply.code, reply.text)
    }

    private fun command(line: String, logAs: String = line): Reply {
        val tls = control ?: throw IOException("Not connected")
        require(line.none { it == '\r' || it == '\n' }) { "Invalid character in FTP command: $logAs" }
        tls.output.write((line + "\r\n").toByteArray(StandardCharsets.UTF_8))
        tls.output.flush()
        return readReply()
    }

    private fun readReply(timeoutMs: Int = replyTimeoutMs): Reply {
        val socket = controlSocket ?: throw IOException("Not connected")
        socket.soTimeout = timeoutMs
        try {
            val first = readLine()
            if (first.length < 3 || !first.substring(0, 3).all { it.isDigit() }) throw IOException("Unexpected FTP reply: $first")
            val code = first.substring(0, 3).toInt()
            val text = StringBuilder(first)
            if (first.length > 3 && first[3] == '-') {
                // multi line reply, ends with a line "<code><space>..."
                while (true) {
                    val line = readLine()
                    text.append('\n').append(line)
                    if (line.length >= 4 && line.startsWith(first.substring(0, 3)) && line[3] == ' ') break
                }
            }
            return Reply(code, text.toString())
        } finally {
            socket.soTimeout = replyTimeoutMs
        }
    }

    private fun readLine(): String {
        val tls = control ?: throw IOException("Not connected")
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = tls.input.read()
            if (b < 0) {
                if (bytes.size() == 0) throw EOFException("The printer closed the FTP connection")
                break
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) bytes.write(b)
            if (bytes.size() > 8192) throw IOException("FTP reply too long")
        }
        return bytes.toString(StandardCharsets.UTF_8.name())
    }

    override fun close() {
        val tls = control ?: return
        control = null
        try {
            controlSocket?.soTimeout = 3000
            tls.output.write("QUIT\r\n".toByteArray(StandardCharsets.US_ASCII))
            tls.output.flush()
            runCatching { readLine() }
        } catch (e: IOException) {
            // closing anyway
        } finally {
            tls.close()
            controlSocket = null
        }
    }
}
