package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSession

/**
 * The printer started a new TLS handshake on an established connection (a TLS 1.2
 * renegotiation) and it failed on this side. Conscrypt (the TLS of Android) refuses it when the
 * printer sends application data between its HelloRequest and the end of the new handshake
 * (BoringSSL reports UNEXPECTED_RECORD); the JDK's TLS goes along. The connection cannot be
 * used any more; a new one works.
 */
internal class TlsRenegotiationException(cause: SSLException) : SSLException("The TLS renegotiation the printer started failed", cause)

/**
 * A TLS connection over a plain socket, driven by an [SSLEngine].
 *
 * The FTPS server of the printers only accepts a data connection that resumes the TLS session
 * of the control connection. With an SSLEngine the session cache key (peer host and port) can
 * be chosen freely, so the data connection can be created with the key of the control
 * connection. That is not possible with an SSLSocket, whose key always contains the real port.
 *
 * A renegotiation the printer starts (TLS 1.2: a HelloRequest after the handshake) is carried
 * out by whichever direction needs it: a read takes the printer's handshake messages, and a
 * write that the engine does not take until they came (Conscrypt takes no application data
 * during a renegotiation, the JDK's TLS does) reads them itself, or waits for a read on another
 * thread that does, through read timeouts of the socket, for at most handshakeWaitMs. If it
 * fails on this side, a [TlsRenegotiationException] says so (see [renegotiationsStarted]).
 *
 * Reading and writing may happen on different threads, but each direction only on one thread.
 *
 * @param handshakeWaitMs how long a write waits for the printer's part of a renegotiation, read
 *        timeouts of the socket included
 */
internal class TlsEngineSocket(private val socket: Socket, private val engine: SSLEngine, private val handshakeWaitMs: Long = 10_000) : Closeable {
    private val rawIn: InputStream = socket.getInputStream()
    private val rawOut: OutputStream = socket.getOutputStream()

    // netIn and appIn are kept in "read mode" (flipped) between calls; both belong to unwrapLock.
    private var netIn: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize).apply { flip() }
    private var appIn: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize).apply { flip() }
    private var netOut: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)
    private val wrapLock = Any()
    private val unwrapLock = Any()

    @Volatile
    private var inboundDone = false

    @Volatile
    private var outputFinished = false

    @Volatile
    private var closed = false

    /** Where the peer is in its handshakes, from the types of the TLS records it sent (TLS 1.2). */
    private enum class Peer { HANDSHAKE, FINISHED_NEXT, ESTABLISHED, RENEGOTIATING }

    @Volatile
    private var peer = Peer.HANDSHAKE

    // the TLS record header being read, and what is left of the record's body
    private val recordHeader = ByteArray(5)
    private var recordHeaderBytes = 0
    private var recordLeft = 0

    /** New handshakes the peer started after the first one (TLS 1.2 renegotiations). */
    @Volatile
    var renegotiationsStarted = 0
        private set

    val session: SSLSession get() = engine.session

    val input: InputStream = object : InputStream() {
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF

        override fun read(b: ByteArray, off: Int, len: Int): Int = this@TlsEngineSocket.read(b, off, len)
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) = this@TlsEngineSocket.write(b, off, len)

        override fun flush() = rawOut.flush()
    }

    /** Performs the TLS handshake. Must be called once before any data is exchanged. */
    fun handshake() {
        engine.beginHandshake()
        runHandshake()
    }

    private fun runHandshake() {
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.NEED_WRAP -> wrapAndSend(EMPTY)
                HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING -> return
                // NEED_UNWRAP. Newer JDKs have a second state of that kind, which Android does not
                // know: it must not be named here, or the class would not load cleanly on a phone.
                else -> if (!unwrapOnce()) throw EOFException("Connection closed during the TLS handshake")
            }
        }
    }

    private fun runTasks() {
        while (true) {
            val task = engine.delegatedTask ?: break
            task.run()
        }
    }

    /** Wraps (encrypts) as much of [src] as fits into one record and sends it. */
    private fun wrapAndSend(src: ByteBuffer): SSLEngineResult {
        synchronized(wrapLock) {
            while (true) {
                netOut.clear()
                val result = engine.wrap(src, netOut)
                netOut.flip()
                if (netOut.hasRemaining()) {
                    rawOut.write(netOut.array(), netOut.arrayOffset() + netOut.position(), netOut.remaining())
                    rawOut.flush()
                }
                when (result.status) {
                    Status.OK -> return result
                    Status.BUFFER_OVERFLOW ->
                        netOut = ByteBuffer.allocate(maxOf(engine.session.packetBufferSize, netOut.capacity() * 2))
                    Status.CLOSED -> {
                        if (src.hasRemaining()) throw SSLException("The TLS connection is closed")
                        return result
                    }
                    else -> throw SSLException("Unexpected TLS engine state: ${result.status}")
                }
            }
        }
    }

    /**
     * Unwraps (decrypts) one record, reading from the socket as needed.
     * @return false at the end of the stream
     */
    private fun unwrapOnce(): Boolean {
        synchronized(unwrapLock) {
            while (true) {
                appIn.compact()
                val result = try {
                    engine.unwrap(netIn, appIn)
                } finally {
                    appIn.flip()
                }
                when (result.status) {
                    Status.OK -> return true
                    Status.BUFFER_UNDERFLOW -> if (!fillNetIn()) return false
                    Status.BUFFER_OVERFLOW -> {
                        if (appIn.hasRemaining()) return true // the caller has to take the data first
                        appIn = ByteBuffer.allocate(maxOf(engine.session.applicationBufferSize, appIn.capacity() * 2))
                            .apply { flip() }
                    }
                    Status.CLOSED -> {
                        inboundDone = true
                        return false
                    }
                    else -> throw SSLException("Unexpected TLS engine state")
                }
            }
        }
    }

    /** [unwrapOnce] for a handshake the engine waits for, unless a read on another thread got there first. */
    private fun unwrapForHandshake(): Boolean {
        synchronized(unwrapLock) {
            return when (engine.handshakeStatus) {
                HandshakeStatus.NOT_HANDSHAKING, HandshakeStatus.FINISHED, HandshakeStatus.NEED_TASK, HandshakeStatus.NEED_WRAP -> true
                else -> unwrapOnce()
            }
        }
    }

    private fun fillNetIn(): Boolean {
        netIn.compact()
        try {
            if (!netIn.hasRemaining()) {
                val larger = ByteBuffer.allocate(netIn.capacity() * 2)
                netIn.flip()
                larger.put(netIn)
                netIn = larger
            }
            val start = netIn.position()
            val n = rawIn.read(netIn.array(), netIn.arrayOffset() + start, netIn.remaining())
            if (n < 0) return false
            netIn.position(start + n)
            notice(netIn.array(), netIn.arrayOffset() + start, n)
            return true
        } finally {
            netIn.flip()
        }
    }

    /**
     * Follows the record headers of what the peer sends, to see when it starts a new handshake:
     * after its ChangeCipherSpec, its next handshake record is its Finished message; a
     * handshake record after that starts a renegotiation (TLS 1.3 hides the record types, so
     * this never sees one there).
     */
    private fun notice(data: ByteArray, offset: Int, length: Int) {
        var i = offset
        val end = offset + length
        while (i < end) {
            if (recordLeft > 0) {
                val skip = minOf(recordLeft, end - i)
                i += skip
                recordLeft -= skip
                continue
            }
            recordHeader[recordHeaderBytes++] = data[i++]
            if (recordHeaderBytes < recordHeader.size) continue
            recordHeaderBytes = 0
            recordLeft = ((recordHeader[3].toInt() and 0xFF) shl 8) or (recordHeader[4].toInt() and 0xFF)
            when (recordHeader[0].toInt()) {
                CHANGE_CIPHER_SPEC -> peer = Peer.FINISHED_NEXT
                HANDSHAKE -> when (peer) {
                    Peer.FINISHED_NEXT -> peer = Peer.ESTABLISHED
                    Peer.ESTABLISHED -> {
                        peer = Peer.RENEGOTIATING
                        renegotiationsStarted++
                    }
                    else -> {}
                }
            }
        }
    }

    /** Runs [block]; a TLS failure while the peer renegotiates is reported as such. */
    private inline fun <T> tls(block: () -> T): T = try {
        block()
    } catch (e: SSLException) {
        if (peer != Peer.RENEGOTIATING || e is TlsRenegotiationException) throw e
        throw TlsRenegotiationException(e)
    }

    private fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            synchronized(unwrapLock) {
                if (appIn.hasRemaining()) {
                    val n = minOf(len, appIn.remaining())
                    appIn.get(b, off, n)
                    return n
                }
            }
            if (inboundDone || closed) return -1
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> {
                    runTasks()
                    continue
                }
                HandshakeStatus.NEED_WRAP -> {
                    tls { wrapAndSend(EMPTY) }
                    continue
                }
                else -> {}
            }
            if (!tls { unwrapOnce() }) {
                inboundDone = true
                return -1
            }
        }
    }

    private fun write(b: ByteArray, off: Int, len: Int) {
        if (outputFinished || closed) throw IOException("The connection is closed")
        val src = ByteBuffer.wrap(b, off, len)
        var waitingSince = 0L
        var idleRounds = 0
        while (src.hasRemaining()) {
            val result = tls { wrapAndSend(src) }
            if (result.bytesConsumed() > 0 || result.bytesProduced() > 0) {
                waitingSince = 0L
                idleRounds = 0
                continue
            }
            // nothing went out: the engine is in a handshake
            var status = result.handshakeStatus
            if (status == HandshakeStatus.NOT_HANDSHAKING || status == HandshakeStatus.FINISHED) status = engine.handshakeStatus
            if (status != HandshakeStatus.NEED_UNWRAP && ++idleRounds > MAX_IDLE_ROUNDS) throw SSLException("The TLS engine makes no progress")
            when (status) {
                HandshakeStatus.NOT_HANDSHAKING, HandshakeStatus.FINISHED -> throw SSLException("The TLS engine does not accept data")
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.NEED_WRAP -> {}
                // it needs the peer's handshake messages first: read them here, the data that
                // comes with them waits for the next read
                else -> {
                    if (closed) throw IOException("The connection is closed")
                    val now = System.nanoTime()
                    if (waitingSince == 0L) {
                        waitingSince = now
                    } else if (now - waitingSince > handshakeWaitMs * 1_000_000) {
                        throw SocketTimeoutException("The printer did not finish the TLS handshake")
                    }
                    try {
                        if (!tls { unwrapForHandshake() }) throw EOFException("Connection closed during the TLS handshake")
                    } catch (e: SocketTimeoutException) {
                        // the read timeout of the socket may be shorter than the wait for the handshake
                    }
                }
            }
        }
    }

    /**
     * Ends the outgoing direction: sends the TLS closing message and the TCP end-of-stream,
     * without waiting for the other side. The connection stays open until [close].
     */
    fun finishOutput() {
        if (outputFinished || closed) return
        outputFinished = true
        try {
            synchronized(wrapLock) {
                engine.closeOutbound()
                var rounds = 0
                while (!engine.isOutboundDone && rounds++ < 16) {
                    netOut.clear()
                    val result = engine.wrap(EMPTY, netOut)
                    netOut.flip()
                    if (netOut.hasRemaining()) {
                        rawOut.write(netOut.array(), netOut.arrayOffset() + netOut.position(), netOut.remaining())
                    } else if (result.status != Status.BUFFER_OVERFLOW) {
                        break
                    }
                }
                rawOut.flush()
            }
            socket.shutdownOutput()
        } catch (e: IOException) {
            // the other side is already gone
        }
    }

    override fun close() {
        if (closed) return
        finishOutput()
        closed = true
        try {
            socket.close()
        } catch (e: IOException) {
            // nothing to do
        }
    }

    /** Closes the socket immediately, without the TLS closing message. */
    fun abort() {
        closed = true
        outputFinished = true
        try {
            socket.close()
        } catch (e: IOException) {
            // nothing to do
        }
    }

    private companion object {
        val EMPTY: ByteBuffer = ByteBuffer.allocate(0)

        /** Rounds of a write in which the engine neither takes data nor waits for the peer. */
        const val MAX_IDLE_ROUNDS = 64

        // TLS record content types (RFC 5246 6.2.1)
        const val CHANGE_CIPHER_SPEC = 20
        const val HANDSHAKE = 22
    }
}
