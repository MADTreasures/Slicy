package io.github.madtreasures.slicy.printerlink.standin

import io.github.madtreasures.slicy.printerlink.camera.standin.TlsStandIn
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * The MQTT broker of a printer (port 8883) for tests on one machine, as far as the app uses it:
 * MQTT 3.1.1 behind TLS, one or more clients, subscriptions by the exact topic, messages with
 * QoS 0 or 1. It accepts any login.
 *
 * Unlike a real broker it does what a test tells it: it says nothing by itself (a printer that
 * is quiet), publishes what the test hands it ([publish], the printer's reports and answers),
 * can leave pings unanswered ([answersPings]) and can drop a client instead of answering a
 * packet ([dropOn]). It keeps what the clients sent ([packets], [published]).
 */
class StandInBroker(context: SSLContext, bindAddress: InetAddress, port: Int = 0) : TlsStandIn(context, bindAddress, port) {
    /** A packet that a client sent: its type ([CONNECT], [PUBLISH], ...) and when it came (System.nanoTime). */
    class Packet(val type: Int, val nanos: Long)

    /** Every packet the clients sent, in the order of arrival. */
    val packets = CopyOnWriteArrayList<Packet>()

    /** The messages the clients published, in the order of arrival: topic and text. */
    val published = CopyOnWriteArrayList<Pair<String, String>>()

    /** false: a PINGREQ gets no answer. */
    @Volatile
    var answersPings = true

    /** A packet of one of these types is not answered: the client's connection is dropped instead. */
    @Volatile
    var dropOn: Set<Int> = emptySet()

    /**
     * Called with every message a client published, once it is acknowledged, on the thread of
     * that client's connection: the place for a test to answer as the printer would ([publish]).
     */
    @Volatile
    var onPublish: (topic: String, text: String) -> Unit = { _, _ -> }

    private class Client(private val output: OutputStream) {
        val topics = CopyOnWriteArraySet<String>()

        @Synchronized
        fun send(bytes: ByteArray) {
            output.write(bytes)
            output.flush()
        }
    }

    private val clients = CopyOnWriteArrayList<Client>()

    init {
        startAccepting()
    }

    /** How many packets of [type] have come. */
    fun count(type: Int): Int = packets.count { it.type == type }

    /**
     * Sends a message with QoS 0 to every client that subscribed to [topic], as the printer
     * publishes its reports.
     * @return the number of clients it went to
     */
    fun publish(topic: String, text: String): Int {
        val body = ByteArrayOutputStream()
        writeString(body, topic)
        body.write(text.toByteArray(Charsets.UTF_8))
        val bytes = packet(PUBLISH shl 4, body.toByteArray())
        var receivers = 0
        for (client in clients) {
            if (topic in client.topics && runCatching { client.send(bytes) }.isSuccess) receivers++
        }
        return receivers
    }

    override fun serve(socket: SSLSocket, input: InputStream, output: OutputStream) {
        // a client may be quiet for as long as its keep-alive allows
        socket.soTimeout = 0
        val client = Client(output)
        clients.add(client)
        try {
            while (true) {
                val header = input.read()
                if (header < 0) return
                val body = ByteArray(readLength(input))
                readFully(input, body)
                val type = header shr 4
                packets.add(Packet(type, System.nanoTime()))
                if (type in dropOn) return
                when (type) {
                    CONNECT -> client.send(byteArrayOf(0x20, 0x02, 0x00, 0x00))
                    SUBSCRIBE -> {
                        var offset = 2
                        var filters = 0
                        while (offset + 2 <= body.size) {
                            val length = unsignedShort(body, offset)
                            client.topics.add(String(body, offset + 2, length, Charsets.UTF_8))
                            offset += 2 + length + 1 // the wanted QoS follows the topic
                            filters++
                        }
                        // every subscription is granted with QoS 0
                        client.send(byteArrayOf(0x90.toByte(), (2 + filters).toByte(), body[0], body[1]) + ByteArray(filters))
                    }
                    PUBLISH -> {
                        val qos = (header shr 1) and 0x03
                        val topicLength = unsignedShort(body, 0)
                        val topic = String(body, 2, topicLength, Charsets.UTF_8)
                        var offset = 2 + topicLength
                        if (qos > 0) {
                            if (qos == 1) client.send(byteArrayOf(0x40, 0x02, body[offset], body[offset + 1]))
                            offset += 2
                        }
                        val text = String(body, offset, body.size - offset, Charsets.UTF_8)
                        published.add(Pair(topic, text))
                        onPublish(topic, text)
                    }
                    PINGREQ -> if (answersPings) client.send(byteArrayOf(0xD0.toByte(), 0x00))
                    DISCONNECT -> return
                    else -> {} // acknowledgements of the client
                }
            }
        } finally {
            clients.remove(client)
        }
    }

    companion object {
        // MQTT 3.1.1 control packet types (the upper half of a packet's first byte)
        const val CONNECT = 1
        const val PUBLISH = 3
        const val SUBSCRIBE = 8
        const val PINGREQ = 12
        const val DISCONNECT = 14

        private fun unsignedShort(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

        private fun writeString(out: ByteArrayOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            out.write(bytes.size shr 8)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }

        private fun packet(header: Int, body: ByteArray): ByteArray {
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

        private fun readLength(input: InputStream): Int {
            var multiplier = 1
            var value = 0
            for (i in 0 until 4) {
                val digit = input.read()
                if (digit < 0) throw EOFException("closed")
                value += (digit and 0x7F) * multiplier
                if ((digit and 0x80) == 0) return value
                multiplier *= 128
            }
            throw EOFException("Malformed MQTT packet length")
        }
    }
}
