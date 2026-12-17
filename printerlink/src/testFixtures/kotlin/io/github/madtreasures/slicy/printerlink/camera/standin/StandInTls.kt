package io.github.madtreasures.slicy.printerlink.camera.standin

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HandshakeCompletedEvent
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Stand-in camera services of a printer, for tests on one machine: [ChamberImageStandIn]
 * (the JPEG stream of port 6000) and [RtspStandIn] (the RTSP server of port 322), both behind
 * TLS with a certificate of the caller's choice, and [RtpClip], a video clip that ffmpeg
 * encodes and packetizes into RTP packets for the RTSP stand-in.
 *
 * Use from another module's tests (Gradle):
 * ```
 * dependencies { testImplementation(testFixtures(project(":printerlink"))) }
 * ```
 * The certificate and key can be those of the local stand-in printer (scripts/lan-testserver.sh
 * writes them next to the CA file named in its configuration: printer.crt, printer.key).
 */
object StandInTls {
    /** A TLS server context with a certificate chain and its PKCS#8 private key (RSA or EC), both as PEM text. */
    fun serverContext(certificatePem: String, privateKeyPem: String): SSLContext {
        val certificates = CertificateFactory.getInstance("X.509").generateCertificates(certificatePem.byteInputStream()).toTypedArray()
        val password = "stand-in".toCharArray()
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry("stand-in", privateKey(privateKeyPem), password, certificates)
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, password)
        val context = SSLContext.getInstance("TLS")
        context.init(keys.keyManagers, null, SecureRandom())
        return context
    }

    fun serverContext(certificatePem: File, privateKeyPem: File): SSLContext = serverContext(certificatePem.readText(), privateKeyPem.readText())

    /**
     * Starts a TLS 1.2 renegotiation on the server side of [socket], an established connection
     * of the JDK's TLS: sends a HelloRequest (RFC 5246 7.4.1.1) and returns at once. The thread
     * that reads from the socket carries out the new handshake when the client answers; [done]
     * is called (on a thread of its own) when it completed. TLS 1.3 has no renegotiation.
     */
    fun renegotiate(socket: SSLSocket, done: () -> Unit = {}) {
        val protocol = socket.session.protocol
        check(protocol == "TLSv1.2") { "a renegotiation needs TLS 1.2, not $protocol" }
        socket.addHandshakeCompletedListener(object : HandshakeCompletedListener {
            override fun handshakeCompleted(event: HandshakeCompletedEvent) {
                socket.removeHandshakeCompletedListener(this)
                done()
            }
        })
        socket.startHandshake()
    }

    private fun privateKey(pem: String): PrivateKey {
        val body = pem.substringAfter("-----BEGIN PRIVATE KEY-----", "").substringBefore("-----END PRIVATE KEY-----", "")
        require(body.isNotBlank()) { "a PKCS#8 key (BEGIN PRIVATE KEY) is needed" }
        val spec = PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(body))
        return try {
            KeyFactory.getInstance("RSA").generatePrivate(spec)
        } catch (e: Exception) {
            KeyFactory.getInstance("EC").generatePrivate(spec)
        }
    }
}

/**
 * A TCP server that ends TLS for its connections and hands each one to [serve] on a thread
 * of its own. Counts what happens, so that tests can tell whether (and how often) a client
 * connected.
 */
abstract class TlsStandIn(private val context: SSLContext, bindAddress: InetAddress, port: Int = 0) : Closeable {
    enum class AcceptMode {
        /** Normal: TLS handshake, then the protocol. */
        TLS,

        /** Close every connection right after accepting it, before any TLS (like a switched-off service). */
        CLOSE_AT_ONCE,

        /** Accept, then neither answer the TLS handshake nor close. */
        HOLD,
    }

    /**
     * How many clients are served at once. The printers serve one camera viewer at a time
     * (bambuddy camera_fanout.py: a second viewer "either fails or kicks the first viewer off").
     */
    enum class ViewerLimit {
        /** Any number. */
        NONE,

        /** One: while a client is served, a new connection is closed right after it was accepted. */
        REFUSE_NEW,

        /** One: a new client takes over; the connections of the others are closed after its TLS handshake. */
        DROP_OLDEST,
    }

    /** What the stand-in sends while a renegotiation it started runs ([renegotiate]). */
    enum class Renegotiation {
        /** Nothing of its own from its HelloRequest until the client finished the new handshake, as at a quiet moment of a protocol. */
        QUIET,

        /** It goes on sending as before. */
        INTERLEAVED,
    }

    private val server = ServerSocket(port, 50, bindAddress)
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val threads = CopyOnWriteArrayList<Thread>()

    @Volatile
    private var closed = false

    @Volatile
    var acceptMode = AcceptMode.TLS

    @Volatile
    var viewerLimit = ViewerLimit.NONE

    /** Connections closed by [ViewerLimit.REFUSE_NEW]. */
    val refusedViewers = AtomicInteger()

    /** Connections closed by [ViewerLimit.DROP_OLDEST]. */
    val droppedViewers = AtomicInteger()

    /** Connections after their TLS handshake, while they are served. */
    private val served = CopyOnWriteArrayList<Socket>()

    /** Accepted TCP connections. */
    val connections = AtomicInteger()

    /** Completed TLS handshakes. */
    val handshakes = AtomicInteger()

    /** Connections whose other side closed or broke them (seen by a read or write here). */
    val disconnects = AtomicInteger()

    /** TLS renegotiations started here (HelloRequests sent). */
    val renegotiationsStarted = AtomicInteger()

    /** TLS renegotiations started here that the client completed. */
    val renegotiationsCompleted = AtomicInteger()

    val address: InetAddress get() = server.inetAddress
    val port: Int get() = server.localPort

    private var acceptor: Thread? = null

    /** Starts taking connections; subclasses call it at the end of their initialisation. */
    protected fun startAccepting() {
        if (acceptor != null) return
        acceptor = Thread({ acceptLoop() }, "stand-in-accept-${server.localPort}").apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop() {
        while (!closed) {
            val raw = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            connections.incrementAndGet()
            sockets.add(raw)
            if (viewerLimit == ViewerLimit.REFUSE_NEW && served.isNotEmpty()) {
                refusedViewers.incrementAndGet()
                runCatching { raw.close() }
                continue
            }
            when (acceptMode) {
                AcceptMode.CLOSE_AT_ONCE -> {
                    runCatching { raw.close() }
                    continue
                }
                AcceptMode.HOLD -> {
                    watchForClose(raw)
                    continue
                }
                AcceptMode.TLS -> {}
            }
            val thread = Thread({ handle(raw) }, "stand-in-connection-${server.localPort}").apply { isDaemon = true }
            threads.add(thread)
            thread.start()
        }
    }

    /** For held connections: notices when the client gives up. */
    private fun watchForClose(raw: Socket) {
        val thread = Thread({
            try {
                val input = raw.getInputStream()
                val buffer = ByteArray(4096)
                while (input.read(buffer) >= 0) {
                    // the client hello is read and ignored
                }
            } catch (e: IOException) {
                // reset by the client
            }
            disconnects.incrementAndGet()
        }, "stand-in-hold-${server.localPort}").apply { isDaemon = true }
        threads.add(thread)
        thread.start()
    }

    private fun handle(raw: Socket) {
        try {
            raw.soTimeout = 15_000
            val tls = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
            tls.useClientMode = false
            sockets.add(tls)
            tls.startHandshake()
            handshakes.incrementAndGet()
            if (viewerLimit == ViewerLimit.DROP_OLDEST) {
                for (other in served) {
                    droppedViewers.incrementAndGet()
                    runCatching { other.close() }
                }
            }
            served.add(tls)
            try {
                serve(tls, tls.inputStream, tls.outputStream)
            } finally {
                served.remove(tls)
            }
        } catch (e: Exception) {
            // the client went away, or the handshake failed (a test may want exactly that)
            if (e is EOFException || e is IOException) disconnects.incrementAndGet()
        } finally {
            runCatching { raw.close() }
        }
    }

    /** Speaks the protocol on one connection; returns or throws when it is over. */
    protected abstract fun serve(socket: SSLSocket, input: InputStream, output: OutputStream)

    /**
     * Starts a TLS 1.2 renegotiation on [socket] ([StandInTls.renegotiate]). With
     * [Renegotiation.QUIET] it returns when the client completed it, at most after [waitMs]: the
     * caller sends nothing meanwhile.
     * @return false if a quiet renegotiation did not complete in time
     */
    protected fun renegotiate(socket: SSLSocket, mode: Renegotiation, waitMs: Long = 10_000): Boolean {
        val done = CountDownLatch(1)
        renegotiationsStarted.incrementAndGet()
        StandInTls.renegotiate(socket) {
            renegotiationsCompleted.incrementAndGet()
            done.countDown()
        }
        return mode == Renegotiation.INTERLEAVED || done.await(waitMs, TimeUnit.MILLISECONDS)
    }

    /** Closes every open connection, as a printer that drops off would. */
    fun dropConnections() {
        for (socket in sockets) runCatching { socket.close() }
        sockets.clear()
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        dropConnections()
        acceptor?.join(2_000)
        for (thread in threads) thread.join(2_000)
    }

    protected fun readFully(input: InputStream, target: ByteArray) {
        var done = 0
        while (done < target.size) {
            val n = input.read(target, done, target.size - done)
            if (n < 0) throw EOFException("closed")
            done += n
        }
    }
}
