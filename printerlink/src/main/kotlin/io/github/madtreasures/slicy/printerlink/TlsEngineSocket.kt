package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSession

/**
 * A TLS connection over a plain socket, driven by an [SSLEngine].
 *
 * The FTPS server of the printers only accepts a data connection that resumes the TLS session
 * of the control connection. With an SSLEngine the session cache key (peer host and port) can
 * be chosen freely, so the data connection can be created with the key of the control
 * connection. That is not possible with an SSLSocket, whose key always contains the real port.
 *
 * Reading and writing may happen on different threads, but each direction only on one thread.
 */
internal class TlsEngineSocket(private val socket: Socket, private val engine: SSLEngine) : Closeable {
    private val rawIn: InputStream = socket.getInputStream()
    private val rawOut: OutputStream = socket.getOutputStream()

    // netIn and appIn are kept in "read mode" (flipped) between calls.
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
    private fun wrapAndSend(src: ByteBuffer) {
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
                    Status.OK -> return
                    Status.BUFFER_OVERFLOW ->
                        netOut = ByteBuffer.allocate(maxOf(engine.session.packetBufferSize, netOut.capacity() * 2))
                    Status.CLOSED -> {
                        if (src.hasRemaining()) throw SSLException("The TLS connection is closed")
                        return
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

    private fun fillNetIn(): Boolean {
        netIn.compact()
        try {
            if (!netIn.hasRemaining()) {
                val larger = ByteBuffer.allocate(netIn.capacity() * 2)
                netIn.flip()
                larger.put(netIn)
                netIn = larger
            }
            val n = rawIn.read(netIn.array(), netIn.arrayOffset() + netIn.position(), netIn.remaining())
            if (n < 0) return false
            netIn.position(netIn.position() + n)
            return true
        } finally {
            netIn.flip()
        }
    }

    private fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (!appIn.hasRemaining()) {
            if (inboundDone || closed) return -1
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> {
                    runTasks()
                    continue
                }
                HandshakeStatus.NEED_WRAP -> {
                    wrapAndSend(EMPTY)
                    continue
                }
                else -> {}
            }
            if (!unwrapOnce()) {
                inboundDone = true
                return -1
            }
        }
        val n = minOf(len, appIn.remaining())
        appIn.get(b, off, n)
        return n
    }

    private fun write(b: ByteArray, off: Int, len: Int) {
        if (outputFinished || closed) throw IOException("The connection is closed")
        val src = ByteBuffer.wrap(b, off, len)
        while (src.hasRemaining()) {
            val before = src.remaining()
            wrapAndSend(src)
            if (src.remaining() == before) {
                // nothing was accepted: the engine wants to handshake first
                when (engine.handshakeStatus) {
                    HandshakeStatus.NOT_HANDSHAKING, HandshakeStatus.FINISHED ->
                        throw SSLException("The TLS engine does not accept data")
                    else -> runHandshake()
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
    }
}
