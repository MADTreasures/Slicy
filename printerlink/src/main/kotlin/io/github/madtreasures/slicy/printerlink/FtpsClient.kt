package io.github.madtreasures.slicy.printerlink

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLContext

/** An FTP reply that reports a failure. [code] is the three digit reply code. */
class FtpException(val code: Int, val reply: String) : IOException("FTP error $code: $reply")

/** Thrown by [FtpsClient.upload] and [FtpsClient.download] when the transfer was cancelled by the caller. */
class TransferCancelledException : IOException("Transfer cancelled")

/** An entry of a directory on the printer's storage. */
data class RemoteFile(
    val name: String,
    /** Size in bytes, or null if the server's listing does not tell it. */
    val size: Long?,
    val isDirectory: Boolean,
)

/**
 * Minimal FTPS client for the file server of the printers: implicit TLS (port 990), passive
 * mode, protected data channel that resumes the TLS session of the control connection.
 *
 * Use a new client for every upload or download: after a failed or cancelled transfer a server
 * may no longer accept the TLS session, so further transfers on the same connection would fail.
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

    // Set when the printer did not answer on the control connection: [close] does not wait for it either.
    private var unresponsive = false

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
        val socket = LanSockets.create(address)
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

    /**
     * Looks for the first of [paths] that exists, without opening a data connection.
     *
     * @return the path and its size; null if none exists
     * @throws FtpException with code 502 if the server cannot tell (it does not know SIZE)
     */
    fun firstExisting(paths: List<String>): Pair<String, Long>? = existing(paths, firstOnly = true).firstOrNull()

    /**
     * All of [paths] that exist, with their sizes, in the order of [paths]; asked without opening
     * a data connection.
     *
     * @throws FtpException with code 502 if the server cannot tell (it does not know SIZE)
     */
    fun existing(paths: List<String>): List<Pair<String, Long>> = existing(paths, firstOnly = false)

    private fun existing(paths: List<String>, firstOnly: Boolean): List<Pair<String, Long>> {
        val found = ArrayList<Pair<String, Long>>()
        for (path in paths) {
            val reply = command("SIZE $path")
            when (reply.code) {
                213 -> reply.text.trim().substringAfterLast(' ').toLongOrNull()?.let { size ->
                    found.add(Pair(path, size))
                    if (firstOnly) return found
                }
                // "not understood", "not implemented": asking for the other paths is pointless
                500, 502, 504 -> throw FtpException(502, reply.text)
                else -> {}
            }
        }
        return found
    }

    /** Deletes a file. Returns false if it could not be deleted (e.g. because it does not exist). */
    fun delete(path: String): Boolean = command("DELE $path").code in 200..299

    /** File names in a directory of the printer's storage. */
    fun listNames(path: String): List<String> = readListing("NLST $path").map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * The entries of a directory with their sizes, from the server's long listing (LIST). The
     * printers and most other servers answer in the form of "ls -l"; if the answer has another
     * form, the names are returned without sizes, and a directory is only known as one if the
     * server marks it with "/".
     */
    fun list(path: String): List<RemoteFile> {
        val lines = readListing("LIST $path")
        val entries = lines.mapNotNull { parseListLine(it) }
        if (entries.isNotEmpty() || lines.none { it.isNotBlank() && !it.startsWith("total ") }) return entries
        return listNames(path).mapNotNull { line ->
            // Some servers put the directory in front of the names and mark directories with "/".
            val name = line.trimEnd('/').substringAfterLast('/')
            if (isEntryName(name)) RemoteFile(name, null, line.endsWith("/")) else null
        }
    }

    /**
     * When the files in a directory were last changed, by name, as far as the long listing (LIST)
     * tells: to the minute for files of the last months, else to the day. The printers' listings
     * have the form of "ls -l" (community software reads the dates from it as well); names
     * whose line has no readable date, and directories, are missing from the result.
     *
     * @param nowMillis the current time: recent files are listed without their year
     * @return milliseconds since 1970 by name, read as UTC (only the order of the times counts)
     */
    fun modificationTimes(path: String, nowMillis: Long = System.currentTimeMillis()): Map<String, Long> {
        val times = LinkedHashMap<String, Long>()
        for (line in readListing("LIST $path")) {
            val entry = parseListEntry(line, nowMillis) ?: continue
            if (entry.file.isDirectory) continue
            entry.modifiedMillis?.let { times[entry.file.name] = it }
        }
        return times
    }

    private fun readListing(commandLine: String): List<String> {
        val data = openDataConnection(commandLine)
        val bytes = ByteArrayOutputStream()
        var tooLong = false
        try {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = data.input.read(buffer)
                if (n < 0) break
                bytes.write(buffer, 0, n)
                if (bytes.size() > MAX_LISTING_BYTES) {
                    tooLong = true
                    break
                }
            }
        } catch (e: Throwable) {
            abortTransfer(data)
            throw e
        }
        if (tooLong) {
            abortTransfer(data)
            throw IOException("Directory listing too long")
        }
        data.close()
        val reply = readReply()
        if (reply.code !in 200..299) throw FtpException(reply.code, reply.text)
        return bytes.toString(StandardCharsets.UTF_8.name()).split("\r\n", "\n")
    }

    /**
     * Drops a data connection whose transfer ended early and reads the server's answer to that,
     * so that the control connection stays usable. Returns that answer, or null.
     */
    private fun abortTransfer(data: TlsEngineSocket, timeoutMs: Int = replyTimeoutMs): Reply? {
        data.abort()
        return runCatching { readReply(timeoutMs) }.getOrNull()
    }

    /**
     * Downloads the file [path] into [target].
     *
     * @param progress called with the number of bytes received so far
     * @param cancelled polled between blocks; when it returns true the download is aborted with a
     *        [TransferCancelledException]
     * @param expectedSize size of the file if already known (e.g. from [firstExisting]); otherwise
     *        the server is asked. The download fails if another number of bytes arrives.
     * @return the number of bytes received
     * @throws FtpException e.g. 550 if the file does not exist
     * @throws IOException as thrown by [target] if the file cannot be written here (not an
     *         [FtpException]: the printer is not to blame)
     */
    fun download(
        path: String,
        target: OutputStream,
        progress: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
        expectedSize: Long? = null,
    ): Long {
        val length = expectedSize ?: size(path)
        val data = openDataConnection("RETR $path")
        var received = 0L
        var failure: IOException? = null // the network
        var stopped: Throwable? = null // anything on this side: writing the file, a callback
        var wasCancelled = false
        try {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) {
                    wasCancelled = true
                    break
                }
                val n = try {
                    data.input.read(buffer)
                } catch (e: IOException) {
                    failure = e
                    break
                }
                if (n < 0) break
                target.write(buffer, 0, n)
                received += n
                progress(received)
            }
        } catch (e: Throwable) {
            stopped = e
        }

        if (wasCancelled || failure != null || stopped != null) {
            // The server answers the broken transfer; that reply has to be consumed, whatever
            // ended the transfer, or the next command would get it as its answer.
            val answer = abortTransfer(data)
            stopped?.let { throw it }
            if (wasCancelled) throw TransferCancelledException()
            if (answer != null && answer.code >= 400) throw FtpException(answer.code, answer.text).apply { initCause(failure) }
            throw failure!!
        }

        data.close()
        val reply = readReply()
        // A connection that broke off looks like the end of the file, so the size has the last word.
        if (length != null && received != length) throw IOException("Incomplete download: $received of $length bytes arrived")
        if (reply.code !in 200..299) throw FtpException(reply.code, reply.text)
        return received
    }

    /**
     * Uploads [length] bytes from [source] to [path].
     *
     * @param progress called with the number of bytes sent so far
     * @param cancelled polled between blocks, and once more when the printer has confirmed the
     *        file; when it returns true the upload is aborted with a [TransferCancelledException]
     *        and the file is removed from the printer, as far as it got there. While a block
     *        waits to be taken by the printer it is polled from another thread.
     * @param completionTimeoutMs how long to wait for the printer to confirm that it has stored
     *        the file (an H2D can take more than 30 seconds)
     * @param stallTimeoutMs how long one block (64 KiB) may wait to be taken by the printer
     *        before the upload is given up with a [SocketTimeoutException]: the printer has
     *        stopped taking data. It is no limit for the whole upload: a slow printer, or one
     *        that pauses while it writes to its storage, has all the time it needs as long as
     *        it goes on taking data.
     * @throws FtpException with the printer's answer if it did not store the file (e.g. 552: the
     *         storage is full); what it kept of the file is removed
     * @throws IOException if the file did not arrive completely for another reason
     */
    fun upload(
        path: String,
        source: InputStream,
        length: Long,
        progress: (Long) -> Unit = {},
        cancelled: () -> Boolean = { false },
        completionTimeoutMs: Int = 180_000,
        stallTimeoutMs: Int = 120_000,
    ) {
        val data = openDataConnection("STOR $path")
        var sent = 0L
        var failure: IOException? = null // the network
        var stopped: Throwable? = null // anything on this side: reading the file, a callback
        var wasCancelled = false
        val watch = WriteWatch(data, cancelled, stallTimeoutMs)
        try {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) {
                    wasCancelled = true
                    break
                }
                val n = source.read(buffer)
                if (n < 0) break
                try {
                    watch.during { data.output.write(buffer, 0, n) }
                } catch (e: IOException) {
                    failure = e
                    break
                }
                sent += n
                progress(sent)
            }
            // End of file: the printer now writes the file to its storage and then confirms.
            if (!wasCancelled && failure == null) watch.during { data.finishOutput() }
        } catch (e: Throwable) {
            stopped = e
        } finally {
            watch.close()
        }

        val gaveUp = watch.verdict
        if (wasCancelled || failure != null || stopped != null || gaveUp != null) {
            // The server answers the broken transfer; that reply has to be consumed. A printer
            // that had stopped taking data may not answer at all: it gets a short time for it,
            // and without an answer the connection is not asked for anything more.
            val answer = if (gaveUp == null) abortTransfer(data) else abortTransfer(data, minOf(replyTimeoutMs, STUCK_REPLY_TIMEOUT_MS))
            if (gaveUp == null || answer != null) runCatching { delete(path) } else unresponsive = true
            stopped?.let { throw it }
            watch.thrown?.let { throw it }
            if (wasCancelled || gaveUp == WriteWatch.Verdict.CANCELLED) throw TransferCancelledException()
            if (gaveUp == WriteWatch.Verdict.STALLED) {
                throw SocketTimeoutException("The printer has stopped taking the file").apply { initCause(failure) }
            }
            // The server's reason (storage full, data connection refused, ...) says more than "broken pipe".
            if (answer != null && answer.code >= 400) throw FtpException(answer.code, answer.text).apply { initCause(failure) }
            throw failure!!
        }

        val reply = try {
            readReply(completionTimeoutMs)
        } catch (e: SocketTimeoutException) {
            null
        } finally {
            data.close()
        }
        // The wait above can be long, and nothing has been started yet: a cancel that came
        // after the last block still counts. Without the printer's answer the connection is
        // not asked for anything more: a late answer would be taken for the one to the next
        // command.
        if (cancelled()) {
            if (reply != null) runCatching { delete(path) }
            throw TransferCancelledException()
        }
        if (sent != length) throw IOException("The file changed while it was being sent")

        val stored = runCatching { size(path) }.getOrNull()
        when {
            // The size on the printer is the best evidence there is: it also counts where a
            // printer ends a transfer that went well with an error.
            stored != null && stored == length -> return
            // The printer's reason (storage full, ...) says more than the number of bytes that
            // are missing, and the part of the file that it kept is of no use.
            reply != null && reply.code >= 400 -> {
                runCatching { delete(path) }
                throw FtpException(reply.code, reply.text)
            }
            stored != null -> {
                // without the printer's answer the connection is not asked for more, as above
                if (reply != null) runCatching { delete(path) }
                throw IOException("Incomplete upload: $stored of $length bytes arrived")
            }
            reply == null -> throw SocketTimeoutException("The printer did not confirm the upload")
            reply.code in 200..299 -> return
            else -> throw FtpException(reply.code, reply.text)
        }
    }

    /**
     * Watches the writes of an upload from a thread of its own. A write to a printer that has
     * stopped taking data does not return by itself (a socket has no time limit for writing),
     * and the loop of [upload] cannot ask whether the transfer was cancelled while it is stuck
     * in one. The watch ends such a write by dropping the data connection.
     */
    private class WriteWatch(
        private val data: TlsEngineSocket,
        private val cancelled: () -> Boolean,
        private val stallTimeoutMs: Int,
    ) : Closeable {
        enum class Verdict { STALLED, CANCELLED, FAILED }

        /** Why the watch dropped the data connection; null if it did not. Final once [close] has returned. */
        @Volatile
        var verdict: Verdict? = null
            private set

        /** What [cancelled] threw when the watch asked it ([Verdict.FAILED]). */
        @Volatile
        var thrown: Throwable? = null
            private set

        @Volatile
        private var writing = false

        @Volatile
        private var writingSince = 0L
        private var done = false // guarded by this
        private val thread = Thread({ run() }, "slicy-upload-watch").apply {
            isDaemon = true
            start()
        }

        /** Runs [write], which hands data to the printer, under the watch. */
        fun during(write: () -> Unit) {
            writingSince = System.nanoTime()
            writing = true
            try {
                write()
            } finally {
                writing = false
            }
        }

        private fun run() {
            while (true) {
                try {
                    Thread.sleep(WATCH_POLL_MS)
                } catch (e: InterruptedException) {
                    return
                }
                if (!writing) continue
                val waitedMs = (System.nanoTime() - writingSince) / 1_000_000
                val reason = try {
                    when {
                        waitedMs >= stallTimeoutMs -> Verdict.STALLED
                        // A block that is taken in the usual time is left to the loop of upload,
                        // which asks between two blocks.
                        waitedMs >= CANCEL_GRACE_MS && cancelled() -> Verdict.CANCELLED
                        else -> null
                    }
                } catch (e: Throwable) {
                    thrown = e
                    Verdict.FAILED
                }
                if (reason == null) continue
                synchronized(this) {
                    if (done) return
                    verdict = reason
                }
                data.abort()
                return
            }
        }

        /** Ends the watch. Without a [verdict] by now it leaves the data connection alone for good. */
        override fun close() {
            synchronized(this) { done = true }
            thread.interrupt()
        }
    }

    private fun openDataConnection(commandLine: String): TlsEngineSocket {
        val dataPort = passivePort()
        val socket = LanSockets.create(address)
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

    companion object {
        private const val MAX_LISTING_BYTES = 4 * 1024 * 1024

        // How often the watch of an upload looks at the write in progress.
        private const val WATCH_POLL_MS = 200L

        // A cancel ends a write that has waited this long to be taken by the printer.
        private const val CANCEL_GRACE_MS = 2_000L

        // What a printer that had stopped taking data gets to answer the broken transfer.
        private const val STUCK_REPLY_TIMEOUT_MS = 3_000

        // "-rw-r--r--    1 1000     1000      1632221 Jun 17  2025 name with spaces.3mf"
        private val LIST_LINE = Regex("""^([-dlbcps])[-rwxsStT]{9}\S*\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+)\s+(\S+)\s+(\S+)\s(.+)$""")

        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        // A listing shows the time instead of the year for the files of about the last six months.
        // The printer's clock may run ahead of this one, so a date up to this far in the future
        // still counts as this year's (as community software reads these listings).
        private const val CLOCK_AHEAD_MILLIS = 31L * 24 * 60 * 60 * 1000

        /** An entry of a listing with the time of its last change, if the line tells it. */
        internal class ListEntry(val file: RemoteFile, val modifiedMillis: Long?)

        /** One line of a listing in the form of "ls -l"; null for anything else. */
        internal fun parseListLine(line: String): RemoteFile? = parseListEntry(line, System.currentTimeMillis())?.file

        internal fun parseListEntry(line: String, nowMillis: Long): ListEntry? {
            val match = LIST_LINE.find(line.trimEnd('\r', '\n')) ?: return null
            val kind = match.groupValues[1]
            var name = match.groupValues[6]
            if (kind == "l") name = name.substringBefore(" -> ")
            if (!isEntryName(name)) return null
            val directory = kind == "d"
            // The number in the line of a link is the length of the link, not of the file behind it.
            val size = if (kind == "-") match.groupValues[2].toLongOrNull() else null
            val modified = listedTime(match.groupValues[3], match.groupValues[4], match.groupValues[5], nowMillis)
            return ListEntry(RemoteFile(name, size, directory), modified)
        }

        /** "Dec 16 00:10" (this year or the last) or "Jun 17 2025" as milliseconds, read as UTC; null if it is no date. */
        internal fun listedTime(monthText: String, dayText: String, timeOrYear: String, nowMillis: Long): Long? {
            val month = MONTHS.indexOf(monthText.lowercase()) + 1
            val day = dayText.toIntOrNull() ?: return null
            if (month == 0) return null
            fun at(year: Int, hour: Int, minute: Int): Long? = try {
                java.time.LocalDateTime.of(year, month, day, hour, minute).toEpochSecond(java.time.ZoneOffset.UTC) * 1000
            } catch (e: java.time.DateTimeException) {
                null // e.g. 31 Feb, or 29 Feb in a year without it
            }
            val clock = Regex("""(\d{1,2}):(\d{2})""").matchEntire(timeOrYear)
            if (clock == null) {
                val year = timeOrYear.toIntOrNull()?.takeIf { it in 1970..9999 } ?: return null
                return at(year, 0, 0)
            }
            val hour = clock.groupValues[1].toInt()
            val minute = clock.groupValues[2].toInt()
            if (hour > 23 || minute > 59) return null
            // the latest year that does not put the date too far into the future
            val thisYear = java.time.Instant.ofEpochMilli(nowMillis).atZone(java.time.ZoneOffset.UTC).year
            for (year in thisYear + 1 downTo thisYear - 1) {
                val time = at(year, hour, minute) ?: continue
                if (time <= nowMillis + CLOCK_AHEAD_MILLIS) return time
            }
            return null
        }

        // The names come from the server and callers put them into further commands and onto the
        // screen: nothing with control characters is passed on.
        private fun isEntryName(name: String): Boolean =
            name.isNotEmpty() && name != "." && name != ".." && name.none { it.isISOControl() }
    }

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
        try {
            if (!unresponsive) {
                controlSocket?.soTimeout = 3000
                tls.output.write("QUIT\r\n".toByteArray(StandardCharsets.US_ASCII))
                tls.output.flush()
                // The server's goodbye (read from [control], so that is dropped only afterwards):
                // once it is here, the server has taken the end of the session.
                runCatching { readLine() }
            }
        } catch (e: IOException) {
            // closing anyway
        } finally {
            control = null
            tls.close()
            controlSocket = null
        }
    }
}
