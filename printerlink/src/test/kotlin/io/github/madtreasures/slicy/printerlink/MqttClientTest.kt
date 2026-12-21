package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The MQTT client at a broker inside the test that does what a real broker cannot be told to
 * do: say nothing for as long as the test likes, or drop a client at a chosen moment.
 */
class MqttClientTest {
    companion object {
        private const val ACCESS_CODE = "12345678"
        private const val REPORT = "device/${TestData.SERIAL}/report"
        private const val REQUEST = "device/${TestData.SERIAL}/request"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(TestData.SERIAL) }
    }

    private class Recorder : MqttListener {
        @Volatile
        var messages = 0

        @Volatile
        var ended = false

        @Volatile
        var cause: Throwable? = null

        override fun onMessage(topic: String, payload: ByteArray) {
            messages++
        }

        override fun onDisconnected(cause: Throwable?) {
            this.cause = cause
            ended = true
        }
    }

    private val closeables = ArrayList<Closeable>()
    private lateinit var broker: StandInBroker

    @Before
    fun setUp() {
        Assume.assumeTrue("needs the keytool of the JDK to make a certificate for the broker", identity != null)
        LanGuard.allowLoopback = true
        broker = StandInBroker(identity!!.context, InetAddress.getLoopbackAddress()).also { closeables.add(it) }
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanGuard.allowLoopback = false
    }

    private fun client(listener: MqttListener, keepAliveSeconds: Int): MqttClient {
        val trust = PrinterTrustManager(TestData.SERIAL, identity!!.fingerprint)
        val client = MqttClient(LanGuard.resolve("127.0.0.1"), PrinterTls.context(trust), listener, broker.port, keepAliveSeconds)
        closeables.add(client)
        client.connect("test-client", "bblp", ACCESS_CODE)
        return client
    }

    @Test
    fun aQuietPrinterIsPingedAlthoughThisSideKeepsSending() {
        // The keep-alive time is 4 s: a ping is due after 2 s, and after 6 s without a byte
        // from the broker the client gives the connection up.
        val listener = Recorder()
        val client = client(listener, keepAliveSeconds = 4)
        client.subscribe(REPORT)
        // What a session does once its printer has gone quiet: it keeps asking for the status,
        // with QoS 0, which a broker does not answer. The printer stays quiet (an A1 says
        // nothing while it receives a large file).
        val until = System.nanoTime() + 14_000_000_000L
        while (System.nanoTime() < until && !listener.ended) {
            client.publish(REQUEST, """{"pushing":{"command":"pushall"}}""".toByteArray())
            Thread.sleep(300)
        }
        assertFalse("the client gave up a connection whose broker answers pings: ${listener.cause}", listener.ended)
        assertTrue(client.isConnected)
        // the pings that kept it: about one for every 3 s of silence, none of them left out
        val pings = broker.count(StandInBroker.PINGREQ)
        assertTrue("$pings pings in 14 s", pings in 3..7)
    }

    @Test
    fun noPingIsSentWhileBothSidesTalk() {
        // The normal state with a printer that reports every second or so, as an H2D does:
        // what it receives from this side is its commands and requests and nothing else.
        val listener = Recorder()
        val client = client(listener, keepAliveSeconds = 4)
        client.subscribe(REPORT)
        val until = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < until && !listener.ended) {
            assertEquals(1, broker.publish(REPORT, """{"print":{"command":"push_status"}}"""))
            client.publish(REQUEST, """{"pushing":{"command":"pushall"}}""".toByteArray())
            Thread.sleep(300)
        }
        assertFalse("${listener.cause}", listener.ended)
        assertTrue("${listener.messages} reports", listener.messages >= 20)
        assertEquals(0, broker.count(StandInBroker.PINGREQ))
    }

    @Test
    fun subscriptionIsNotTakenForConfirmedWhenTheConnectionEndsInstead() {
        broker.dropOn = setOf(StandInBroker.SUBSCRIBE)
        val listener = Recorder()
        val client = client(listener, keepAliveSeconds = 30)
        val started = System.nanoTime()
        try {
            client.subscribe(REPORT, timeoutMs = 8_000)
            fail("the broker dropped the connection instead of confirming the subscription")
        } catch (e: IOException) {
            assertEquals("The connection ended before the printer confirmed the subscription", e.message)
        }
        // the end of the connection ended the wait, not the time limit
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertFalse(client.isConnected)
    }

    @Test
    fun messageIsNotTakenForAcknowledgedWhenTheConnectionEndsInstead() {
        val listener = Recorder()
        val client = client(listener, keepAliveSeconds = 30)
        client.subscribe(REPORT)
        val message = """{"print":{"command":"pause"}}""".toByteArray()
        assertTrue("the broker acknowledges a message", client.publish(REQUEST, message, qos = 1, ackTimeoutMs = 8_000))

        broker.dropOn = setOf(StandInBroker.PUBLISH)
        val started = System.nanoTime()
        assertFalse(
            "the broker dropped the connection instead of acknowledging the message",
            client.publish(REQUEST, message, qos = 1, ackTimeoutMs = 8_000),
        )
        // the end of the connection ended the wait, not the time limit
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertFalse(client.isConnected)
    }
}
