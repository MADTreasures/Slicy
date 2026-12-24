package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LanSockets
import io.github.madtreasures.slicy.printerlink.PrinterTls
import io.github.madtreasures.slicy.printerlink.TlsEngineSocket
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.X509ExtendedTrustManager

/** The byte streams of a camera connection. */
internal interface CameraChannel {
    val input: InputStream
    val output: OutputStream

    /** How long a read may wait before it throws [java.net.SocketTimeoutException]. */
    fun setReadTimeout(ms: Int)
}

/**
 * Lets another thread end a connection at once, also while it is still being made: the
 * socket is closed, which ends a blocked connect, handshake, read or write with an exception.
 */
internal class Abort {
    // A connection can be tried with two sockets at once (see LanSockets.connect).
    private val sockets = CopyOnWriteArrayList<Socket>()

    @Volatile
    var requested = false
        private set

    fun attach(socket: Socket) {
        sockets.add(socket)
        if (requested) closeQuietly(socket)
    }

    fun abort() {
        requested = true
        for (socket in sockets) closeQuietly(socket)
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (e: IOException) {
            // nothing to do
        }
    }
}

/** Where a connection attempt failed; the cause is kept for the classification, never shown. */
internal class CameraConnectException(val stage: Stage, cause: Exception) : IOException("camera connection failed at ${stage.name.lowercase()}", cause) {
    enum class Stage { CONNECT, HANDSHAKE }
}

/**
 * A TLS connection to the camera service of the printer, made exactly like the MQTT and FTPS
 * connections: only to an address [LanGuard] accepted, with the printer's trust decision
 * ([CameraTrust], which checks like [io.github.madtreasures.slicy.printerlink.PrinterTrustManager]).
 */
internal class CameraConnection private constructor(private val socket: Socket, private val tls: TlsEngineSocket) : CameraChannel, Closeable {
    override val input: InputStream get() = tls.input
    override val output: OutputStream get() = tls.output

    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }

    /** Ends the connection politely (TLS close message); may write, so only from the connection's own thread. */
    override fun close() = tls.close()

    /** Closes the socket at once, from any thread. */
    fun abort() = tls.abort()

    companion object {
        /**
         * Connects and performs the TLS handshake.
         * @param address an address that [LanGuard.resolve] returned
         * @throws CameraConnectException if the connection or the handshake fails
         */
        fun open(address: InetAddress, port: Int, trust: X509ExtendedTrustManager, connectTimeoutMs: Int, handshakeTimeoutMs: Int, abort: Abort): CameraConnection {
            require(LanGuard.isLocal(address)) { "Not an address in the local network" }
            val socket = try {
                LanSockets.connect(address, port, connectTimeoutMs, abort::attach)
            } catch (e: Exception) {
                throw CameraConnectException(CameraConnectException.Stage.CONNECT, e)
            }
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = handshakeTimeoutMs
                // Host and port only name the TLS session for the cache; nothing is looked up.
                val engine = PrinterTls.context(trust).createSSLEngine(address.hostAddress, port)
                engine.useClientMode = true
                engine.enabledProtocols = PrinterTls.protocols
                val tls = TlsEngineSocket(socket, engine)
                tls.handshake()
                return CameraConnection(socket, tls)
            } catch (e: Exception) {
                closeQuietly(socket)
                throw CameraConnectException(CameraConnectException.Stage.HANDSHAKE, e)
            }
        }

        private fun closeQuietly(socket: Socket) {
            try {
                socket.close()
            } catch (e: IOException) {
                // nothing to do
            }
        }
    }
}
