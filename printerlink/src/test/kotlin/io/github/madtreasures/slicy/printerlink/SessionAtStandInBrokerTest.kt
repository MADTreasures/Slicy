package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * A session at a broker inside the test that plays the printer the way the test needs it: one
 * that says nothing for a long time, answers with what the test hands it, or drops the session.
 */
class SessionAtStandInBrokerTest {
    companion object {
        private const val ACCESS_CODE = "12345678"
        private const val REPORT = "device/${TestData.SERIAL}/report"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(TestData.SERIAL) }
    }

    private class Recorder : SessionListener {
        val states = CopyOnWriteArrayList<LinkState>()
        val replies = CopyOnWriteArrayList<CommandReply>()

        override fun onLinkState(state: LinkState) {
            states.add(state)
        }

        override fun onReply(reply: CommandReply) {
            replies.add(reply)
        }
    }

    private val closeables = ArrayList<Closeable>()
    private lateinit var broker: StandInBroker
    private val recorder = Recorder()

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

    private fun session(): PrinterSession {
        val endpoint = PrinterEndpoint(
            ip = "127.0.0.1",
            serial = TestData.SERIAL,
            accessCode = ACCESS_CODE,
            pinnedCertificate = identity!!.fingerprint,
            mqttPort = broker.port,
        )
        val session = PrinterSession(endpoint)
        closeables.add(session)
        session.addListener(recorder)
        return session
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for: $what")
    }

    private fun requests(command: String): Int = broker.published.count { "\"$command\"" in it.second }

    @Test
    fun aPrinterThatSaysNothingForMoreThanAMinuteIsNotCutOff() {
        // With the times of a real session: a keep-alive time of 30 s, a ping when it is due
        // after 15 s, the status asked for every 5 s once the printer has been quiet for 30 s,
        // and the connection given up 45 s after the last byte from the broker. The broker
        // answers pings and nothing else comes from it: a printer that is busy with something
        // (an A1 says nothing while it receives a large file).
        val session = session()
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        // The requests for the status used to put the pings off, so that nothing came back from
        // the broker any more: the session gave up its own connection after 60 to 77 s.
        while (elapsedMs() < 82_000 && recorder.states.none { it is LinkState.Offline }) Thread.sleep(200)
        assertEquals(
            "the session gave up a connection whose broker answers pings, after ${elapsedMs()} ms",
            listOf(LinkState.Connecting, LinkState.Online),
            recorder.states.toList(),
        )
        assertEquals("one connection all the while", 1, broker.connections.get())
        // it went on asking for the status, and a ping went out for every 15 s of silence
        assertTrue("${requests("pushall")} requests for the status", requests("pushall") >= 8)
        val pings = broker.count(StandInBroker.PINGREQ)
        assertTrue("$pings pings in 82 s", pings in 4..6)
    }
}
