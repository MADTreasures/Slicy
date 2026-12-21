package io.github.madtreasures.slicy.core

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.history.JobDetails
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobHistory
import io.github.madtreasures.slicy.journey.FakePrinter
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInFileServer
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.io.File
import java.net.BindException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A cancel while a job is being sent, at the moments in which all of the file has gone out but
 * the print has not been started: nothing may be started then, the file goes from the printer
 * again and the job ends like any cancelled upload, without a trace in the history.
 *
 * A stand-in inside the test plays the printer (an idle H2D): its broker and its file server
 * listen at the ports of a printer on an address of this machine, as the app only connects to
 * those ports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SendCancelTest {
    companion object {
        private const val SERIAL = "094TEST000000001"
        private const val ACCESS_CODE = "12345678"
        private const val REMOTE = "/Probe.gcode.3mf"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(SERIAL) }

        private fun resource(name: String): String =
            (SendCancelTest::class.java.getResourceAsStream("/io/github/madtreasures/slicy/printerlink/$name") ?: error("$name is missing"))
                .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val closeables = ArrayList<Closeable>()
    private val reportTopic = "device/$SERIAL/report"
    private lateinit var broker: StandInBroker
    private lateinit var fileServer: StandInFileServer
    private lateinit var history: JobHistory
    private lateinit var repository: PrinterRepository
    private lateinit var file: File
    private val content = ByteArray(200_000) { (it * 31).toByte() }

    private val state: PrintersState get() = repository.state.value

    @Before
    fun setUp() {
        val identity = identity
        assumeTrue("needs the keytool of the JDK to make a certificate for the stand-in printer", identity != null)
        LanGuard.allowLoopback = true
        val servers = StandInIdentity.onFreeAddress { address ->
            val broker = StandInBroker(identity!!.context, address, 8883)
            try {
                Pair(broker, StandInFileServer(identity.context, address, ACCESS_CODE, 990))
            } catch (e: BindException) {
                broker.close()
                throw e
            }
        }
        assumeTrue("needs the right to listen at the ports of a printer (8883 and 990)", servers != null)
        broker = servers!!.first.also { closeables.add(it) }
        fileServer = servers.second.also { closeables.add(it) }
        broker.onPublish = { _, text -> answerAsPrinter(text) }

        history = JobHistory(File(app.filesDir, "history"))
        repository = PrinterRepository(app, Prefs(app), PrinterStore(app), history)
        await("the list of printers") { state.loaded }
        repository.save(SavedPrinter("a", "", broker.address.hostAddress!!, SERIAL, ACCESS_CODE, pinnedCertificate = identity!!.fingerprint))
        repository.setVisible(true)
        await("the printer's status") { state.isOnline && state.status.isReadyForJob && state.status.model.known }
        file = File(app.cacheDir, "Probe.gcode.3mf").also { it.writeBytes(content) }
    }

    @After
    fun tearDown() {
        if (::repository.isInitialized) repository.delete("a")
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanGuard.allowLoopback = false
    }

    /** What an idle H2D says to the requests of the app; it takes every job. */
    private fun answerAsPrinter(text: String) {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: return
        fun command(group: String) = ((root[group] as? JsonObject)?.get("command") as? JsonPrimitive)?.content
        when {
            command("info") == "get_version" -> broker.publish(reportTopic, resource("h2d_version.json"))
            command("pushing") == "pushall" -> broker.publish(reportTopic, JsonObject(mapOf("print" to FakePrinter.report("IDLE", ""))).toString())
            command("print") == "project_file" -> {
                val sequenceId = ((root["print"] as JsonObject)["sequence_id"] as JsonPrimitive).content
                broker.publish(reportTopic, """{"print":{"command":"project_file","sequence_id":"$sequenceId","result":"success","reason":""}}""")
            }
        }
    }

    private fun await(what: String, seconds: Long = 40, done: () -> Boolean) {
        val start = System.nanoTime()
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(seconds)) fail("Timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun send() {
        repository.send(file, "Probe", 1, emptyMap(), PrintOptions(), details = JobDetails("Probe", 1, JobEstimate()))
        assertEquals(SendPhase.UPLOADING, state.send?.phase)
    }

    private fun startCommands(): List<String> = broker.published.map { it.second }.filter { "\"project_file\"" in it }

    /** The job has ended the way a cancelled upload ends, and nothing of it is left anywhere. */
    private fun assertCancelledWithoutATrace() {
        await("the end of sending") { state.send?.inProgress != true }
        assertNull("a cancelled job just ends: ${state.send}", state.send)
        // the session is still the one the job was sent on: a command would have arrived by now
        assertTrue(state.isOnline)
        assertEquals("the print must not be started", emptyList<String>(), startCommands())
        assertNull("the file must not stay on the printer", fileServer.files[REMOTE])
        // before the upload any older file of that name is removed, after the cancel the one just sent
        assertEquals(listOf("DELE $REMOTE", "STOR $REMOTE", "DELE $REMOTE"), fileServer.requests("STOR", "DELE"))
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a job that was not started is not in the history", 0, history.state.value.jobs.size)
        // and the next job can be sent as usual
        assertTrue(repository.state.value.send == null)
    }

    @Test
    fun aJobThatNobodyCancelsIsStartedAndKept() {
        send()
        await("the end of sending") { state.send?.inProgress != true }
        assertEquals("${state.send?.problem} ${state.send?.detail}", SendPhase.DONE, state.send?.phase)
        assertEquals(1, startCommands().size)
        assertArrayEquals(content, fileServer.files[REMOTE])
        await("the job in the history") { history.state.value.jobs.size == 1 }
    }

    @Test
    fun cancelWhileThePrinterConfirmsTheFileStartsNothing() {
        var shown: SendState? = null
        // All of the file is on the printer, which has not confirmed it yet: the bar is full
        // and the button to cancel is still there.
        fileServer.beforeStoreReply = {
            repository.cancelSend()
            shown = state.send
        }
        send()
        assertCancelledWithoutATrace()
        assertTrue("the cancel is shown at once: $shown", shown?.phase == SendPhase.UPLOADING && shown?.cancelling == true)
        assertEquals("the file is removed on the connection that sent it", 1, fileServer.connections.get())
    }

    @Test
    fun cancelRightAfterThePrinterConfirmedTheFileStartsNothing() {
        // The printer has confirmed the file and is asked for its size, the last thing an
        // upload does: from here on only the app itself can still stop the job.
        fileServer.onCommand = { if (it == "SIZE $REMOTE") repository.cancelSend() }
        send()
        assertCancelledWithoutATrace()
        assertEquals("the file is removed over a connection of its own", 2, fileServer.connections.get())
    }

    @Test
    fun cancelAtTheLastMomentBeforeTheStartCommandStartsNothing() {
        // The button to cancel is on the screen until the dialog has drawn "starting". This
        // watcher runs inside the change of the state to that phase, on the thread that makes
        // it, so its cancel comes before that thread goes on to the start command.
        val watcher = CoroutineScope(Dispatchers.Unconfined)
        closeables.add(Closeable { watcher.cancel() })
        watcher.launch { repository.state.collect { if (it.send?.phase == SendPhase.STARTING) repository.cancelSend() } }
        send()
        assertCancelledWithoutATrace()
    }
}
