package io.github.madtreasures.slicy.printerlink.standin

import io.github.madtreasures.slicy.printerlink.camera.standin.TlsStandIn
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * The file server of a printer (FTPS, port 990) for tests on one machine, as far as the app
 * uses it to send a job: implicit TLS, the login with the access code, passive mode, protected
 * data connections, STOR, SIZE and DELE. The files are kept in memory ([files]).
 *
 * It can do what a printer does when sending goes wrong, which a real file server cannot be
 * told to: take its time before it confirms a file ([beforeStoreReply]), end a transfer with an
 * error and keep only a part of the file ([storeReply], [keepBytes]), take the data slowly
 * ([readPauseMs]), stop taking it for a while ([pauseAfter]) or stop taking it and say nothing
 * more ([stallAfter]).
 *
 * The end of a data connection is the end of the file for it, also where a client just dropped
 * the connection (the TLS of the JDK does not tell the two apart); only a connection that
 * breaks with an error leaves a part of a file and the answer 426.
 */
class StandInFileServer(
    private val context: SSLContext,
    bindAddress: InetAddress,
    private val accessCode: String,
    port: Int = 0,
) : TlsStandIn(context, bindAddress, port) {
    /** The files on the storage, by their paths. */
    val files = ConcurrentHashMap<String, ByteArray>()

    /** The command lines received so far, in the order of arrival, without the access code. */
    val commands = CopyOnWriteArrayList<String>()

    /** Called with every command line (as in [commands]) before it is answered, on the thread of its connection. */
    @Volatile
    var onCommand: (String) -> Unit = {}

    /**
     * Called with the path when a file has arrived completely, before the server confirms it,
     * on the thread of its connection: a printer writes the file to its storage in this time.
     */
    @Volatile
    var beforeStoreReply: (String) -> Unit = {}

    /** What the server says when a file has arrived completely. */
    @Volatile
    var storeReply = "226 Transfer complete."

    /** The server keeps only this many bytes of a file it receives, like a storage that ran full. */
    @Volatile
    var keepBytes: Int? = null

    /** How long the server waits after each piece of a file it has read: a printer that takes the data slowly. */
    @Volatile
    var readPauseMs = 0L

    /**
     * After this many bytes of a file the server stops reading for [pauseMs] and then goes on,
     * once per file: a printer that is busy writing to its storage.
     */
    @Volatile
    var pauseAfter: Long? = null

    @Volatile
    var pauseMs = 0L

    /**
     * After this many bytes of a file the server stops reading and says nothing more on that
     * connection, like a file service that hangs, until [endStall] or until it is closed.
     */
    @Volatile
    var stallAfter: Long? = null

    /** The bytes of files read so far, over all transfers. */
    val received = AtomicLong()

    private val stallEnded = CountDownLatch(1)

    @Volatile
    private var stallAnswer: String? = null
    private val dataSockets = CopyOnWriteArrayList<Closeable>()

    init {
        startAccepting()
    }

    /**
     * Ends what [stallAfter] began (once per server): the server says [answer] about the
     * transfer it had stopped reading, keeps what came of the file and takes commands again.
     * It leaves the data connection as it is: giving that up is the client's part.
     */
    fun endStall(answer: String = "426 Failure reading network stream.") {
        stallAnswer = answer
        stallEnded.countDown()
    }

    /** The commands with one of these verbs, e.g. "STOR", "DELE". */
    fun requests(vararg verbs: String): List<String> = commands.filter { it.substringBefore(' ') in verbs }

    override fun serve(socket: SSLSocket, input: InputStream, output: OutputStream) {
        // a client may take its time between two commands
        socket.soTimeout = 0
        val reader = input.bufferedReader(Charsets.UTF_8)
        val say = { line: String ->
            output.write("$line\r\n".toByteArray(Charsets.UTF_8))
            output.flush()
        }
        var passive: ServerSocket? = null
        try {
            say("220 ready")
            while (true) {
                val line = reader.readLine() ?: return
                val verb = line.substringBefore(' ').uppercase()
                val argument = line.substringAfter(' ', "")
                val shown = if (verb == "PASS") "PASS" else line
                commands.add(shown)
                onCommand(shown)
                when (verb) {
                    "USER" -> say("331 Please specify the password.")
                    "PASS" -> say(if (argument == accessCode) "230 Login successful." else "530 Login incorrect.")
                    "PBSZ", "PROT", "TYPE" -> say("200 OK")
                    "SIZE" -> say(files[argument]?.let { "213 ${it.size}" } ?: "550 Could not get file size.")
                    "DELE" -> say(if (files.remove(argument) != null) "250 Delete operation successful." else "550 Delete operation failed.")
                    "PASV" -> {
                        passive?.close()
                        val data = ServerSocket()
                        // A small buffer, so that a client soon notices when its data is not taken.
                        // It has to be set before the socket listens to count for its connections.
                        if (stallAfter != null || pauseAfter != null) data.receiveBufferSize = 16 * 1024
                        data.bind(java.net.InetSocketAddress(address, 0), 1)
                        dataSockets.add(data)
                        passive = data
                        val host = address.address.joinToString(",") { (it.toInt() and 0xFF).toString() }
                        say("227 Entering Passive Mode ($host,${data.localPort shr 8},${data.localPort and 0xFF}).")
                    }
                    "STOR" -> {
                        val data = passive
                        passive = null
                        if (data == null) say("425 Use PASV first.") else store(data, argument, say)
                    }
                    "QUIT" -> {
                        say("221 Goodbye.")
                        return
                    }
                    else -> say("500 Unknown command.")
                }
            }
        } finally {
            runCatching { passive?.close() }
        }
    }

    private fun store(passive: ServerSocket, path: String, say: (String) -> Unit) {
        say("150 Ok to send data.")
        val plain = passive.use { it.accept() }
        dataSockets.add(plain)
        val content = ByteArrayOutputStream()
        var complete = false
        var stalled = false
        var paused = false
        try {
            val tls = context.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
            tls.useClientMode = false
            tls.startHandshake()
            val input = tls.inputStream
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val limit = stallAfter
                if (limit != null && content.size() >= limit) {
                    // hangs: neither reads nor answers
                    stalled = true
                    stallEnded.await()
                    break
                }
                val pauseAt = pauseAfter
                if (pauseAt != null && !paused && content.size() >= pauseAt) {
                    paused = true
                    Thread.sleep(pauseMs)
                }
                val n = input.read(buffer)
                if (n < 0) {
                    complete = true
                    break
                }
                content.write(buffer, 0, n)
                received.addAndGet(n.toLong())
                if (readPauseMs > 0) Thread.sleep(readPauseMs)
            }
        } catch (e: IOException) {
            // the client dropped the data connection
        } finally {
            if (!stalled) runCatching { plain.close() }
        }
        val bytes = content.toByteArray()
        if (stalled) {
            val answer = stallAnswer ?: return // this server is being closed
            files[path] = bytes
            say(answer)
            return
        }
        if (!complete) {
            // what came stays, as on a printer, until it is deleted
            files[path] = bytes
            say("426 Failure reading network stream.")
            return
        }
        files[path] = keepBytes?.let { bytes.copyOf(minOf(it, bytes.size)) } ?: bytes
        beforeStoreReply(path)
        say(storeReply)
    }

    override fun close() {
        stallEnded.countDown()
        for (socket in dataSockets) runCatching { socket.close() }
        super.close()
    }
}
