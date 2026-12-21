package io.github.madtreasures.slicy.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.journey.FakePrinter
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The form of a printer with a printer whose certificate the user has to accept, and a serial
 * number typed by hand. The certificate says nothing about the number and the printer takes the
 * login under any number, so a mistyped one used to be saved: the printer's page then stayed
 * empty, without a word about the reason.
 *
 * A stand-in inside the test plays the printer at the port of a printer: it listens and reports
 * under its own serial number only, as a printer does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class PrinterFormSerialTest {
    companion object {
        private const val SERIAL = "094TEST000000001"
        private const val MISTYPED = "094TEST000000007"
        private const val ACCESS_CODE = "12345678"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(SERIAL) }

        private fun resource(name: String): String =
            (PrinterFormSerialTest::class.java.getResourceAsStream("/io/github/madtreasures/slicy/printerlink/$name") ?: error("$name is missing"))
                .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private lateinit var broker: StandInBroker
    private val closeables = ArrayList<Closeable>()
    private val app: SlicyApp get() = ApplicationProvider.getApplicationContext()
    private val checks by lazy { ScreenChecks(rule, { activity }, ::idle) }

    /** The form has closed itself, as it does when it has saved the printer. */
    @Volatile
    private var closed = false

    @Before
    fun setUp() {
        val identity = identity
        assumeTrue("needs the keytool of the JDK to make a certificate for the stand-in printer", identity != null)
        LanGuard.allowLoopback = true
        // at the port of a printer: the form asks there
        val started = StandInIdentity.onFreeAddress { address -> StandInBroker(identity!!.context, address, 8883) }
        assumeTrue("needs the right to listen at the port of a printer (8883)", started != null)
        broker = started!!.also { closeables.add(it) }
        broker.onPublish = { topic, text -> if (topic == "device/$SERIAL/request") answerAsPrinter(text) }
    }

    @After
    fun tearDown() {
        for (printer in app.printers.state.value.printers) app.printers.delete(printer.id)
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
        // not on the thread of the connection: the broker goes on serving it meanwhile
        thread(isDaemon = true) { broker.publish("device/$SERIAL/report", answer) }
    }

    // --- the screen -----------------------------------------------------------------------------

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun exists(matcher: SemanticsMatcher): Boolean = rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun shown(text: String): Boolean = exists(hasText(text, substring = true))

    private fun clickable(label: String): SemanticsMatcher = (hasText(label) or hasContentDescription(label)) and hasClickAction()

    private fun waitFor(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        while (true) {
            idle()
            if (condition()) return
            if (System.nanoTime() > deadline) fail("Timed out waiting for $what. Printers: ${app.printers.state.value.printers.map { it.serial }}")
            Thread.sleep(20)
        }
    }

    private fun press(label: String, inDialog: Boolean = false) {
        val matcher = if (inDialog) clickable(label) and hasAnyAncestor(isDialog()) else clickable(label)
        waitFor("\"$label\" to appear", 40) { exists(matcher) }
        val node = rule.onAllNodes(matcher).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        idle()
    }

    private fun type(labelId: Int, value: String) {
        rule.onNode(hasText(text(labelId)) and hasSetTextAction()).performTextReplacement(value)
        idle()
    }

    private fun openTheForm() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        waitFor("the list of printers") { app.printers.state.value.loaded }
        assertTrue("no printer is set up", app.printers.state.value.printers.isEmpty())
        activity.setContent {
            SlicyTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) { PrinterFormScreen(null, PrintersState(loaded = true), app.printers, app.prefs, onClose = { closed = true }) }
            }
        }
        idle()
        type(R.string.form_ip, broker.address.hostAddress!!)
        type(R.string.form_code, ACCESS_CODE)
    }

    /** Presses the button that checks and saves, and accepts the certificate of the stand-in, which Bambu Lab has not signed. */
    private fun checkAndAcceptTheCertificate() {
        press(text(R.string.form_save))
        press(text(R.string.certificate_accept), inDialog = true)
    }

    @Test
    fun aMistypedSerialNumberIsNotSavedAndTheFormSaysWhatToCheck() {
        openTheForm()
        type(R.string.form_serial, MISTYPED)
        checkAndAcceptTheCertificate()

        // the printer took the login; the form waits for its first report, which never comes
        val line = text(R.string.form_serial_no_report, MISTYPED)
        waitFor("the form to say that nothing comes under this number", 60) { shown(line) }
        assertFalse("the form stays open", closed)
        assertTrue("nothing is saved", app.printers.state.value.printers.isEmpty())
        // what to do about it waits behind the ⓘ of the line
        assertFalse(shown(text(R.string.form_serial_no_report_info)))
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut("form-serial-no-report")
        press(text(R.string.info_description, line))
        waitFor("the explanation") { shown(text(R.string.form_serial_no_report_info)) }
        press(text(R.string.action_close), inDialog = true)

        // with the number of the printer the same form saves it
        type(R.string.form_serial, SERIAL)
        checkAndAcceptTheCertificate()
        waitFor("the printer to be saved", 60) { closed }
        val saved = app.printers.state.value.printers.single()
        assertEquals(SERIAL, saved.serial)
        assertEquals(identity!!.fingerprint.lowercase(), saved.pinnedCertificate?.lowercase())
    }

    @Test
    fun withoutATypedSerialNumberThePrinterIsSavedAsBefore() {
        // the number is taken from the certificate, and the printer reports under it at once
        openTheForm()
        val started = System.nanoTime()
        checkAndAcceptTheCertificate()
        waitFor("the printer to be saved", 60) { closed }
        val took = (System.nanoTime() - started) / 1_000_000
        assertEquals(SERIAL, app.printers.state.value.printers.single().serial)
        // not the time that a printer gets for its first report (15 s): the first report ends the wait
        assertTrue("saving a printer that answers took $took ms", took < 12_000)
    }
}
