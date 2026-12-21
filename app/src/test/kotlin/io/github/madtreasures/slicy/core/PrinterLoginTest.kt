package io.github.madtreasures.slicy.core

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.journey.FakePrinter
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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
 * The login that the form of a printer makes before it saves the printer
 * ([PrinterRepository.test]), with a certificate that the user accepted: such a certificate says
 * nothing about the serial number, and a printer takes the login under any number. Only a
 * printer that then reports under the number counts.
 *
 * A stand-in inside the test plays the printer, as a printer behaves: it listens and reports
 * under its own serial number only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrinterLoginTest {
    companion object {
        private const val SERIAL = "094TEST000000001"
        private const val ANOTHER_SERIAL = "094TEST000000007"
        private const val ACCESS_CODE = "12345678"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(SERIAL) }

        private fun resource(name: String): String =
            (PrinterLoginTest::class.java.getResourceAsStream("/io/github/madtreasures/slicy/printerlink/$name") ?: error("$name is missing"))
                .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val closeables = ArrayList<Closeable>()
    private lateinit var broker: StandInBroker
    private lateinit var repository: PrinterRepository

    /** How long the printer takes for each of its answers. */
    @Volatile
    private var answersAfterMs = 0L

    @Before
    fun setUp() {
        assumeTrue("needs the keytool of the JDK to make a certificate for the stand-in printer", identity != null)
        LanGuard.allowLoopback = true
        broker = StandInBroker(identity!!.context, InetAddress.getByName("127.0.0.1")).also { closeables.add(it) }
        broker.onPublish = { topic, text -> if (topic == "device/$SERIAL/request") answerAsPrinter(text) }
        repository = PrinterRepository(app, Prefs(app), PrinterStore(app))
        val start = System.nanoTime()
        while (!repository.state.value.loaded) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(30)) fail("Timed out waiting for the list of printers")
            Thread.sleep(10)
        }
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanGuard.allowLoopback = false
    }

    /** What an idle H2D says to what a session asks right after its login. */
    private fun answerAsPrinter(text: String) {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: return
        fun command(group: String) = ((root[group] as? JsonObject)?.get("command") as? JsonPrimitive)?.content
        val answer = when {
            command("info") == "get_version" -> resource("h2d_version.json")
            command("pushing") == "pushall" -> JsonObject(mapOf("print" to FakePrinter.report("IDLE", ""))).toString()
            else -> return
        }
        val wait = answersAfterMs
        // not on the thread of the connection: the broker goes on serving it meanwhile
        thread(isDaemon = true) {
            Thread.sleep(wait)
            broker.publish("device/$SERIAL/report", answer)
        }
    }

    private class Login(val result: LoginResult, val tookMs: Long)

    private fun login(serial: String, pinned: String? = identity!!.fingerprint, reportTimeoutMs: Long = 15_000): Login {
        val endpoint = PrinterEndpoint("127.0.0.1", serial, ACCESS_CODE, pinnedCertificate = pinned, mqttPort = broker.port)
        val start = System.nanoTime()
        val result = runBlocking { repository.test(endpoint, reportTimeoutMs = reportTimeoutMs) }
        return Login(result, (System.nanoTime() - start) / 1_000_000)
    }

    private fun describe(result: LoginResult): String = when (result) {
        is LoginResult.Failed -> "failed: ${result.problem} ${result.detail}"
        LoginResult.Works -> "works"
        LoginResult.NoReport -> "no report"
    }

    @Test
    fun aSerialNumberThePrinterDoesNotReportUnderIsNotTakenForAWorkingPrinter() {
        // The printer takes the login and the subscription, as printers do under any number.
        val login = login(ANOTHER_SERIAL, reportTimeoutMs = 2_000)
        assertSame(describe(login.result), LoginResult.NoReport, login.result)
        assertEquals("the login itself was taken", 1, broker.count(StandInBroker.CONNECT))
        assertEquals(1, broker.count(StandInBroker.SUBSCRIBE))
        assertTrue("it waited ${login.tookMs} ms for a report", login.tookMs >= 2_000)
    }

    @Test
    fun aPrinterThatReportsUnderTheSerialNumberCountsAtOnce() {
        // with the waiting time of the app (15 s): a printer that answers does not have to wait for it
        val login = login(SERIAL)
        assertSame(describe(login.result), LoginResult.Works, login.result)
        assertTrue("adding a printer that answers took ${login.tookMs} ms", login.tookMs < 10_000)
    }

    @Test
    fun aPrinterThatTakesItsTimeToReportStillCounts() {
        answersAfterMs = 1_500
        val login = login(SERIAL, reportTimeoutMs = 8_000)
        assertSame(describe(login.result), LoginResult.Works, login.result)
        assertTrue("the first report was waited for: ${login.tookMs} ms", login.tookMs >= 1_500)
    }

    @Test
    fun aConnectionThatEndsBeforeThePrinterSaidAnythingIsAFailure() {
        // the broker takes the login and drops the session with the first thing it is asked
        broker.dropOn = setOf(StandInBroker.PUBLISH)
        val result = login(SERIAL).result
        assertTrue(describe(result), result is LoginResult.Failed && result.problem == LinkProblem.CONNECTION_LOST)
    }

    @Test
    fun aCertificateThatNobodyAcceptedFailsAsBefore() {
        // without an accepted certificate the stand-in is no printer at all for the app
        val result = login(SERIAL, pinned = null).result
        assertTrue(describe(result), result is LoginResult.Failed && result.problem == LinkProblem.CERTIFICATE_UNKNOWN)
    }

    @Test
    fun aPrinterThatDoesNotAnswerAtItsAddressIsUnreachableAsBefore() {
        broker.close()
        val result = login(SERIAL).result
        assertTrue(describe(result), result is LoginResult.Failed && result.problem == LinkProblem.UNREACHABLE)
    }
}
