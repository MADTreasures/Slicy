package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInFileServer
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun session(ftpPort: Int = 990): PrinterSession {
        val endpoint = PrinterEndpoint(
            ip = "127.0.0.1",
            serial = TestData.SERIAL,
            accessCode = ACCESS_CODE,
            pinnedCertificate = identity!!.fingerprint,
            mqttPort = broker.port,
            ftpPort = ftpPort,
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
        // (an A1 says nothing while it receives a large file). The session connects again only
        // after 90 s of such silence (see the tests below).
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

    private fun startCommand(sequenceId: String, jobId: String) = PrintJob.startCommand(
        sequenceId = sequenceId,
        fileName = "job.gcode.3mf",
        plateIndex = 1,
        filamentCount = 1,
        sources = mapOf(0 to FilamentSource(1, 0)),
        options = PrintOptions(),
        dualNozzle = true,
        jobId = jobId,
    )

    @Test
    fun answerToTheStartCommandIsSeenAfterAnyNumberOfOtherAnswers() {
        val session = session()
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        // A session that has been open for a while: the printer's answers to the commands of
        // this app and of every other program that talks to it, more than the session keeps.
        for (i in 1..40) {
            broker.publish(REPORT, """{"print":{"command":"gcode_line","sequence_id":"$i","result":"success"}}""")
        }
        waitFor("the 40 answers") { recorder.replies.size == 40 }
        // The printer refuses the job and says why.
        broker.onPublish = { _, text ->
            val print = TestData.parse(text).obj("print")
            if (print?.str("command") == "project_file") {
                val id = print.str("sequence_id")
                broker.publish(REPORT, """{"print":{"command":"project_file","sequence_id":"$id","result":"fail","reason":"x"}}""")
            }
        }
        val started = System.nanoTime()
        val result = session.startPrint("7", timeoutMs = 8_000) { sequenceId -> startCommand(sequenceId, "7") }
        val took = (System.nanoTime() - started) / 1_000_000
        assertEquals(StartResult.Refused("x", null), result)
        assertTrue("the answer was seen after $took ms", took < 4_000)
    }

    @Test
    fun sessionIsNotOnlineWhileItsSubscriptionIsNotConfirmed() {
        // The broker takes the login and drops the session when it subscribes to the reports.
        broker.dropOn = setOf(StandInBroker.SUBSCRIBE)
        val session = session()
        val started = System.nanoTime()
        session.start()
        waitFor("the second attempt") { broker.connections.get() >= 2 }
        // The attempts follow each other after 2, 4 and 8 s. A session that takes the dropped
        // connection for a confirmed subscription reports "online" every time and starts the
        // waiting times anew: an attempt every 2 s, without end.
        Thread.sleep(maxOf(0L, 9_000 - (System.nanoTime() - started) / 1_000_000))
        val states = recorder.states.toList()
        assertTrue("the session was never online: $states", states.none { it is LinkState.Online })
        assertTrue("$states", states.any { it is LinkState.Offline && it.retrying })
        assertTrue("${broker.connections.get()} attempts in 9 s", broker.connections.get() <= 3)
    }

    @Test
    fun startCommandIsWaitedForAlthoughItsConnectionEndedBeforeTheBrokerAcknowledgedIt() {
        val session = session()
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        waitFor("the first requests of the session") { requests("pushall") >= 1 }
        // The broker takes the start command and drops the connection instead of acknowledging
        // it. The printer may have taken the command all the same.
        broker.dropOn = setOf(StandInBroker.PUBLISH)
        var result: StartResult? = null
        val starter = thread(isDaemon = true) {
            result = session.startPrint("7", timeoutMs = 30_000) { sequenceId -> startCommand(sequenceId, "7") }
        }
        waitFor("the connection to end") { recorder.states.any { it is LinkState.Offline } }
        broker.dropOn = emptySet()
        // It has: its status says so once the session is back.
        waitFor("the session to come back") { recorder.states.count { it is LinkState.Online } >= 2 }
        assertEquals(1, broker.publish(REPORT, """{"print":{"command":"push_status","gcode_state":"RUNNING","subtask_id":"7"}}"""))
        starter.join(10_000)
        assertEquals(StartResult.Accepted, result)
    }

    private fun millisSince(nanos: Long) = (System.nanoTime() - nanos) / 1_000_000

    @Test
    fun aPrinterThatReportsNothingAtAllIsConnectedToAgain() {
        // The broker answers pings, and the printer behind it sends no report, however often
        // it is asked: the session ends the connection and connects again.
        val session = session()
        session.reconnectAfterSilenceMs = 2_000
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val online = System.nanoTime()
        waitFor("a second connection", timeoutMs = 20_000) { broker.connections.get() >= 2 }
        assertTrue("connected again ${millisSince(online)} ms after the first time", millisSince(online) >= 2_000)
        waitFor("the session online again") { recorder.states.count { it == LinkState.Online } >= 2 }
        val lost = recorder.states.filterIsInstance<LinkState.Offline>()
        assertTrue("${recorder.states}", lost.isNotEmpty() && lost.all { it.problem == LinkProblem.CONNECTION_LOST && it.retrying })
    }

    @Test
    fun aPrinterThatReportsIsNotConnectedToAgain() {
        val session = session()
        session.reconnectAfterSilenceMs = 2_000
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val online = System.nanoTime()
        while (millisSince(online) < 7_000) {
            broker.publish(REPORT, """{"print":{"command":"push_status","gcode_state":"IDLE"}}""")
            Thread.sleep(500)
        }
        assertEquals(listOf(LinkState.Connecting, LinkState.Online), recorder.states.toList())
        assertEquals(1, broker.connections.get())
    }

    @Test
    fun noNewConnectionWhileAFileGoesToThePrinterNorRightAfterIt() {
        val files = StandInFileServer(identity!!.context, InetAddress.getLoopbackAddress(), ACCESS_CODE).also { closeables.add(it) }
        // The printer writes the file for 7 s before it confirms it, and reports nothing all
        // the while: the session waits for the file and then as long again as for a silent
        // printer before it connects again.
        files.beforeStoreReply = { Thread.sleep(7_000) }
        val session = session(ftpPort = files.port)
        session.reconnectAfterSilenceMs = 3_000
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val file = File.createTempFile("slicy-silence", ".3mf").apply { deleteOnExit() }
        file.writeBytes(ByteArray(200_000) { it.toByte() })
        session.upload(file, "job.gcode.3mf", progress = { _, _ -> }, cancelled = { false })
        val ended = System.nanoTime()
        assertEquals("connections while the file went to the printer", 1, broker.connections.get())
        assertEquals(200_000, files.files.values.single().size)
        waitFor("a second connection", timeoutMs = 20_000) { broker.connections.get() >= 2 }
        assertTrue("connected again ${millisSince(ended)} ms after the file", millisSince(ended) >= 3_000)
    }

    @Test
    fun noNewConnectionWhileAFileComesFromThePrinterOverAConnectionOfItsOwn() {
        // The app fetches the file of a job that other software started with a file server
        // connection of its own, and tells the session so.
        val session = session()
        session.reconnectAfterSilenceMs = 2_000
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val transfer = session.transferStarted()
        Thread.sleep(6_000)
        assertEquals("connections while the file came", 1, broker.connections.get())
        transfer.close()
        transfer.close() // a second close counts once
        val ended = System.nanoTime()
        waitFor("a second connection", timeoutMs = 20_000) { broker.connections.get() >= 2 }
        assertTrue("connected again ${millisSince(ended)} ms after the file", millisSince(ended) >= 2_000)
    }

    @Test
    fun noNewConnectionWhileTheSessionWaitsForTheStartOfAJob() {
        val session = session()
        session.reconnectAfterSilenceMs = 2_000
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        // The printer takes 6 s to start the job and says nothing in that time.
        broker.onPublish = { _, text ->
            val print = TestData.parse(text).obj("print")
            if (print?.str("command") == "project_file") {
                thread(isDaemon = true) {
                    Thread.sleep(6_000)
                    broker.publish(REPORT, """{"print":{"command":"push_status","gcode_state":"RUNNING","subtask_id":"7"}}""")
                }
            }
        }
        val result = session.startPrint("7", timeoutMs = 20_000) { sequenceId -> startCommand(sequenceId, "7") }
        assertEquals(StartResult.Accepted, result)
        assertEquals(1, broker.connections.get())
        assertEquals(listOf(LinkState.Connecting, LinkState.Online), recorder.states.toList())
    }

    @Test
    fun theChamberLightIsSwitchedAsBambuStudioDoes() {
        val session = session()
        assertEquals("no connection yet", false, session.setChamberLight(true))
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        assertTrue(session.setChamberLight(false))
        assertTrue(session.setChamberLight(true))
        fun commands() = broker.published.filter { "\"ledctrl\"" in it.second }
        waitFor("four commands") { commands().size == 4 }
        assertTrue(commands().all { it.first == "device/${TestData.SERIAL}/request" })
        val lights = commands().map { TestData.parse(it.second).obj("system")!! }
        assertEquals(listOf("chamber_light", "chamber_light2", "chamber_light", "chamber_light2"), lights.map { it.str("led_node") })
        assertEquals(listOf("off", "off", "on", "on"), lights.map { it.str("led_mode") })
        assertEquals("a sequence number of its own for each", 4, lights.map { it.str("sequence_id") }.toSet().size)
        for (light in lights) {
            assertEquals("ledctrl", light.str("command"))
            assertEquals(500L, light.long("led_on_time"))
            assertEquals(500L, light.long("led_off_time"))
            assertEquals(1L, light.long("loop_times"))
            assertEquals(1000L, light.long("interval_time"))
        }
        // The printer reports the new state.
        broker.publish(REPORT, """{"print":{"command":"push_status","lights_report":[{"node":"chamber_light","mode":"on"}]}}""")
        waitFor("the state of the light") { session.status.chamberLight == true }
    }

    @Test
    fun pauseResumeAndStopSayWhetherTheyReachedThePrinter() {
        val session = session()
        assertNull("no connection yet", session.pausePrint())
        assertNull("no connection yet", session.resumePrint())
        assertNull("no connection yet", session.stopPrint())
        session.start()
        waitFor("the connection") { session.linkState is LinkState.Online }
        val ids = listOf(session.pausePrint(), session.resumePrint(), session.stopPrint())
        assertTrue("taken by the printer's broker: $ids", ids.all { it != null })
        fun commands() = broker.published.mapNotNull { TestData.parse(it.second).obj("print") }
            .filter { it.str("command") in setOf("pause", "resume", "stop") }
        waitFor("three commands") { commands().size == 3 }
        assertEquals(ids, commands().map { it.str("sequence_id") })
    }
}
