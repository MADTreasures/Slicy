package io.github.madtreasures.slicy.printerlink

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** The broker refused the connection. [returnCode] 4 or 5 means wrong user name / password. */
class MqttConnectException(val returnCode: Int) : IOException("MQTT connection refused (code $returnCode)") {
    val badCredentials: Boolean get() = returnCode == 4 || returnCode == 5
}

interface MqttListener {
    /** Called on the receiver thread for every message of a subscribed topic. */
    fun onMessage(topic: String, payload: ByteArray)

    /** Called once when the connection is lost or closed. [cause] is null after [MqttClient.close]. */
    fun onDisconnected(cause: Throwable?)
}

/**
 * Minimal MQTT 3.1.1 client over TLS, as needed for the printers' built-in broker:
 * one connection, subscribe, publish with QoS 0 or 1, keep-alive.
 */
class MqttClient(
    private val address: InetAddress,
    private val context: SSLContext,
    private val listener: MqttListener,
    private val port: Int = 8883,
    private val keepAliveSeconds: Int = 30,
    private val connectTimeoutMs: Int = 10_000,
) : Closeable {
    private var socket: Socket? = null
    private var output: OutputStream? = null
    private val writeLock = Any()
    private val nextPacketId = AtomicInteger(1)

    // What is waited for, by packet id. An acknowledgement takes its entry away and ends the
    // wait; the end of the connection only ends the wait.
    private val pendingAcks = ConcurrentHashMap<Int, CountDownLatch>()
    private val failedSubscriptions = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var closed = false

    @Volatile
    private var disconnectReported = false

    // Counted down once the listener has been told that the connection ended.
    private val disconnectDelivered = CountDownLatch(1)

    @Volatile
    private var lastSendNanos = System.nanoTime()

    @Volatile
    private var lastReceiveNanos = System.nanoTime()
    private var readerThread: Thread? = null
    private var pingThread: Thread? = null

    init {
        require(LanGuard.isLocal(address)) { "Not an address in the local network" }
    }

    val isConnected: Boolean get() = !closed && !disconnectReported && socket != null

    /**
     * Opens the connection and logs in.
     * @throws MqttConnectException if the broker refuses the login
     * @throws IOException for network and TLS errors
     */
    fun connect(clientId: String, username: String, password: String) {
        val plain = LanSockets.create(address)
        val tls: SSLSocket
        try {
            plain.connect(InetSocketAddress(address, port), connectTimeoutMs)
            plain.tcpNoDelay = true
            tls = context.socketFactory.createSocket(plain, address.hostAddress, port, true) as SSLSocket
            tls.enabledProtocols = PrinterTls.protocols
            tls.useClientMode = true
            tls.soTimeout = connectTimeoutMs
            tls.startHandshake()
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw e
        }
        try {
            val out = tls.outputStream
            val body = ByteArrayOutputStream()
            writeString(body, "MQTT")
            body.write(4) // protocol level: 3.1.1
            body.write(0x80 or 0x40 or 0x02) // user name, password, clean session
            body.write(keepAliveSeconds shr 8)
            body.write(keepAliveSeconds and 0xFF)
            writeString(body, clientId)
            writeString(body, username)
            writeString(body, password)
            out.write(packet(0x10, body.toByteArray()))
            out.flush()

            val input = DataInputStream(tls.inputStream)
            val header = input.readUnsignedByte()
            val length = readLength(input)
            val payload = ByteArray(length)
            input.readFully(payload)
            if (header shr 4 != 2 || length < 2) throw IOException("Unexpected answer from the MQTT broker")
            val returnCode = payload[1].toInt() and 0xFF
            if (returnCode != 0) throw MqttConnectException(returnCode)

            // A silent connection is considered dead after 1.5 keep-alive periods.
            tls.soTimeout = keepAliveSeconds * 1500
            socket = tls
            output = out
            lastSendNanos = System.nanoTime()
            lastReceiveNanos = lastSendNanos
            readerThread = Thread({ readLoop(input) }, "slicy-mqtt-reader").apply {
                isDaemon = true
                start()
            }
            pingThread = Thread({ pingLoop() }, "slicy-mqtt-ping").apply {
                isDaemon = true
                start()
            }
        } catch (e: Exception) {
            runCatching { tls.close() }
            throw e
        }
    }

    /**
     * Subscribes to a topic and waits for the broker's confirmation.
     * @throws IOException if the broker did not confirm it: it refused, did not answer in time,
     *         or the connection ended first
     */
    fun subscribe(topic: String, timeoutMs: Long = 10_000) {
        val id = newPacketId()
        val body = ByteArrayOutputStream()
        body.write(id shr 8)
        body.write(id and 0xFF)
        writeString(body, topic)
        body.write(0) // QoS 0
        val latch = CountDownLatch(1)
        pendingAcks[id] = latch
        try {
            send(packet(0x82, body.toByteArray()))
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("The printer did not confirm the subscription")
            if (pendingAcks.containsKey(id)) throw IOException("The connection ended before the printer confirmed the subscription")
            if (failedSubscriptions.remove(id)) throw IOException("The printer refused the subscription")
        } finally {
            pendingAcks.remove(id)
        }
    }

    /**
     * Publishes a message.
     * @param qos 0 or 1
     * @param ackTimeoutMs with QoS 1: how long to wait for the broker's acknowledgement (0 = do not wait)
     * @return false if an acknowledgement was awaited but did not arrive: not in time, or the
     *         connection ended first
     */
    fun publish(topic: String, payload: ByteArray, qos: Int = 0, ackTimeoutMs: Long = 0): Boolean {
        require(qos == 0 || qos == 1)
        val body = ByteArrayOutputStream()
        writeString(body, topic)
        var latch: CountDownLatch? = null
        var id = 0
        if (qos == 1) {
            id = newPacketId()
            body.write(id shr 8)
            body.write(id and 0xFF)
            if (ackTimeoutMs > 0) {
                latch = CountDownLatch(1)
                pendingAcks[id] = latch
            }
        }
        body.write(payload)
        try {
            send(packet(0x30 or (qos shl 1), body.toByteArray()))
            if (latch == null) return true
            return latch.await(ackTimeoutMs, TimeUnit.MILLISECONDS) && !pendingAcks.containsKey(id)
        } finally {
            if (latch != null) pendingAcks.remove(id)
        }
    }

    private fun newPacketId(): Int = nextPacketId.getAndUpdate { if (it >= 0xFFFF) 1 else it + 1 }

    private fun send(bytes: ByteArray) {
        val out = output ?: throw IOException("Not connected")
        try {
            synchronized(writeLock) {
                out.write(bytes)
                out.flush()
                lastSendNanos = System.nanoTime()
            }
        } catch (e: IOException) {
            fail(e)
            throw e
        }
    }

    private fun readLoop(input: DataInputStream) {
        try {
            while (!closed) {
                val header = input.readUnsignedByte()
                val length = readLength(input)
                if (length > MAX_PACKET) throw IOException("MQTT packet too large")
                val payload = ByteArray(length)
                input.readFully(payload)
                lastReceiveNanos = System.nanoTime()
                when (header shr 4) {
                    3 -> handlePublish(header, payload)
                    4 -> if (payload.size >= 2) pendingAcks.remove(packetId(payload, 0))?.countDown() // PUBACK
                    9 -> if (payload.size >= 3) { // SUBACK
                        val id = packetId(payload, 0)
                        if ((payload[2].toInt() and 0x80) != 0) failedSubscriptions.add(id)
                        pendingAcks.remove(id)?.countDown()
                    }
                    else -> {} // PINGRESP and anything else: only proves that the connection is alive
                }
            }
        } catch (e: Throwable) {
            fail(if (closed) null else e)
            return
        }
        fail(null)
    }

    private fun handlePublish(header: Int, payload: ByteArray) {
        if (payload.size < 2) return
        val topicLength = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        var offset = 2 + topicLength
        if (offset > payload.size) return
        val topic = String(payload, 2, topicLength, StandardCharsets.UTF_8)
        val qos = (header shr 1) and 0x03
        if (qos > 0) {
            if (offset + 2 > payload.size) return
            val id = packetId(payload, offset)
            offset += 2
            if (qos == 1) {
                runCatching { send(byteArrayOf(0x40, 0x02, (id shr 8).toByte(), (id and 0xFF).toByte())) }
            }
        }
        val message = payload.copyOfRange(offset, payload.size)
        try {
            listener.onMessage(topic, message)
        } catch (e: Exception) {
            // a faulty message must not end the connection
        }
    }

    private fun pingLoop() {
        val intervalNanos = keepAliveSeconds * 500_000_000L // half the keep-alive time
        var lastPingNanos = System.nanoTime()
        try {
            while (!closed && !disconnectReported) {
                Thread.sleep(1000)
                val now = System.nanoTime()
                // A ping is due when nothing was sent for that long, and also when nothing came
                // from the broker for that long. What this side sends in between does not show
                // that the connection is alive: a request for the status goes out without an
                // answer of the broker, and a printer that is busy may not react to it. Without
                // a ping nothing would come back then, and the receiver gives the connection up
                // after 1.5 keep-alive times without a byte. One ping per interval is enough.
                val quietNanos = minOf(now - lastReceiveNanos, now - lastPingNanos)
                if (now - lastSendNanos >= intervalNanos || quietNanos >= intervalNanos) {
                    send(byteArrayOf(0xC0.toByte(), 0x00))
                    lastPingNanos = System.nanoTime()
                }
            }
        } catch (e: InterruptedException) {
            // closing
        } catch (e: IOException) {
            // reported by send()
        }
    }

    private fun fail(cause: Throwable?) {
        val report: Boolean
        synchronized(this) {
            report = !disconnectReported
            disconnectReported = true
        }
        runCatching { socket?.close() }
        pingThread?.interrupt()
        for (latch in pendingAcks.values) latch.countDown()
        if (report) {
            runCatching { listener.onDisconnected(if (closed) null else cause) }
            disconnectDelivered.countDown()
        }
    }

    /** Cuts the connection without saying goodbye, as a network failure would (for tests). */
    internal fun abortConnection() {
        runCatching { socket?.close() }
    }

    /** Ends the connection. When it returns, the listener has been told (unless it calls this itself). */
    override fun close() {
        if (closed) return
        closed = true
        val out = output
        if (out != null && !disconnectReported) {
            runCatching {
                synchronized(writeLock) {
                    out.write(byteArrayOf(0xE0.toByte(), 0x00)) // DISCONNECT
                    out.flush()
                }
            }
        }
        fail(null)
        // The receiver thread may have seen the end first and be telling the listener right now.
        if (Thread.currentThread() !== readerThread) {
            try {
                disconnectDelivered.await(2, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private companion object {
        const val MAX_PACKET = 8 * 1024 * 1024

        fun packetId(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

        fun writeString(out: ByteArrayOutputStream, text: String) {
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= 0xFFFF)
            out.write(bytes.size shr 8)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }

        fun packet(header: Int, body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(body.size + 5)
            out.write(header)
            var length = body.size
            do {
                var digit = length % 128
                length /= 128
                if (length > 0) digit = digit or 0x80
                out.write(digit)
            } while (length > 0)
            out.write(body)
            return out.toByteArray()
        }

        fun readLength(input: DataInputStream): Int {
            var multiplier = 1
            var value = 0
            for (i in 0 until 4) {
                val digit = input.readUnsignedByte()
                value += (digit and 0x7F) * multiplier
                if ((digit and 0x80) == 0) return value
                multiplier *= 128
            }
            throw EOFException("Malformed MQTT packet length")
        }
    }
}
