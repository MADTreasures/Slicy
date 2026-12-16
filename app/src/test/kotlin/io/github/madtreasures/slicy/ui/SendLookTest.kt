package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.SendProblem
import io.github.madtreasures.slicy.core.SendState
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.ExtruderInfo
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.DiscoveredPrinter
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What comes after slicing: the result below the preview, the page that sends a print in each state
 * that stands in its way, the dialog of the sending in each of its outcomes, and the form of a
 * printer with the printers found in the network. Each state finds its short line; its explanation
 * waits behind its ⓘ, and the checks of every picture open each ⓘ once and close it again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class SendLookTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})
    private val checks by lazy {
        ScreenChecks(rule, { activity }).apply { names += listOf("Polarwolf", "Bambu Lab H2D", "Werkstatt") }
    }
    private val app: SlicyApp get() = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun assertShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertTrue("\"$text\" is on the page", exists(text))
    }

    private fun assertNotShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertFalse("\"$text\" is not on the page", exists(text))
    }

    /** Whether the button that sends can be pressed. */
    private fun canSend(): Boolean {
        rule.waitForIdle()
        val button = hasText(text(R.string.send_start)) and hasClickAction()
        val enabled = rule.onAllNodes(button and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        val disabled = rule.onAllNodes(button and isNotEnabled()).fetchSemanticsNodes().isNotEmpty()
        assertTrue("the button that sends is there", enabled || disabled)
        return enabled
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("look-$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        checks.assertEveryInfoOpens()
    }

    private fun start() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            SlicyTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) { page() }
            }
        }
    }

    private fun showSend(name: String, printers: PrintersState, engine: EngineState = sliced) {
        page = { SendScreen(SendJob.of(engine), engine.catalog, printers, app.printers, app.prefs, onBack = {}, onOpen = {}, onShowPrinter = {}) }
        shot(name)
    }

    // --- a made-up print and printer ------------------------------------------------------------

    private val result = SliceResult(
        output = "polarwolf.gcode.3mf",
        size = 2_400_000,
        printable = true,
        errors = emptyList(),
        warnings = emptyList(),
        timeSeconds = 2520,
        prepareTimeSeconds = 300,
        firstLayerTimeSeconds = 120,
        weightGrams = 31.5,
        lengthMeters = 10.4,
        cost = 0.8,
        layers = 500,
        height = 100.0,
        // printed by the right nozzle, as the slicer counts: 2
        filaments = listOf(SliceFilament(0, "Bambu PLA Silk @BBL H2D", "PLA", "GFA05", "#8E6BFF", 2, 31.5, 10.4, true, false)),
        filamentChanges = 0,
        roles = emptyList(),
        bedType = "textured_plate",
        nozzleDiameter = 0.4,
        printerModelId = "O1D",
        supportUsed = false,
        wipeTower = false,
    )

    private val sliced = EngineState(status = EngineStatus.READY, busy = null, slice = SliceOutcome(result, null, File("polarwolf.gcode.3mf"), "Polarwolf", 1L))

    private val printer = SavedPrinter(id = "a", name = "", ip = "192.168.1.50", serial = "0948AB000000001", accessCode = "", model = "O1D", product = "Bambu Lab H2D")

    private fun tray(ams: Int, slot: Int, type: String, name: String, color: String?) =
        FilamentTray(ams, slot, color != null, type, "", name, color, if (color != null) 80 else -1)

    private val spools = listOf(
        AmsUnit(0, 3, NOZZLE_RIGHT, 2, listOf(tray(0, 0, "PLA", "PLA Silk", "#8E6BFF"), tray(0, 1, "PLA", "PLA Basic", "#FFFFFF"))),
        AmsUnit(128, 4, NOZZLE_LEFT, 1, listOf(tray(128, 0, "PA", "PAHT-CF", "#303030"))),
    )

    private fun nozzle(id: Int, diameter: Double = 0.4, flow: String = "Standard") = Nozzle(id, diameter, "HS01", flow, 26, 0, null, null)

    /** An H2D that waits for work, with the right spool in its AMS. */
    private val idle = PrinterStatus(
        gcodeState = "IDLE",
        bedTemperature = 24,
        nozzles = listOf(nozzle(NOZZLE_RIGHT), nozzle(NOZZLE_LEFT)),
        activeNozzleId = NOZZLE_RIGHT,
        amsUnits = spools,
        storage = StorageState.NORMAL,
        acceptsLanCommands = true,
        productName = "Bambu Lab H2D",
    )

    private fun online(status: PrinterStatus = idle, saved: SavedPrinter = printer) =
        PrintersState(loaded = true, printers = listOf(saved), activeId = saved.id, link = LinkState.Online, status = status)

    // --- the states -------------------------------------------------------------------------------

    @Test
    fun everyObstacleToSendingFindsItsLine() {
        start()
        val busy = text(R.string.send_printer_busy)
        val offline = text(R.string.send_offline)

        // ready: the spool is found by itself, and nothing stands in the way
        showSend("send-ready", online())
        assertShown("Polarwolf", text(R.string.send_filaments), "PLA Silk", text(R.string.send_options), text(R.string.send_bed_leveling))
        assertNotShown(busy, offline, text(R.string.send_filament_missing))
        assertTrue("a print that is ready can be sent", canSend())

        showSend("send-offline", PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = LinkState.Offline(LinkProblem.UNREACHABLE, "", null, retrying = true)))
        assertShown(offline)
        assertNotShown(text(R.string.send_offline_info))
        assertFalse(canSend())

        showSend("send-busy", online(idle.copy(gcodeState = "RUNNING", percent = 30, jobName = "Würfel")))
        assertShown(busy)
        assertNotShown(text(R.string.send_printer_busy_info))
        assertFalse(canSend())

        showSend("send-not-developer-mode", online(idle.copy(acceptsLanCommands = false)))
        assertShown(text(R.string.printer_not_developer_mode))
        assertFalse(canSend())

        showSend("send-no-storage", online(idle.copy(storage = StorageState.NONE)))
        assertShown(text(R.string.printer_no_storage))
        assertFalse(canSend())

        showSend("send-bad-storage", online(idle.copy(storage = StorageState.READ_ONLY)))
        assertShown(text(R.string.printer_bad_storage))
        assertFalse(canSend())

        // a nozzle of another size: the print would not come out right
        showSend("send-nozzle-size", online(idle.copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.6), nozzle(NOZZLE_LEFT)))))
        assertShown(text(R.string.send_nozzle_size, "0.4", "0.6"))
        assertFalse(canSend())

        // a nozzle of another kind than the slicer assumed: a warning, the print can still go
        val catalog = Catalog.EMPTY.copy(
            extruders = listOf(
                ExtruderInfo(1, 0.4, "Standard", listOf("Standard", "High Flow")),
                ExtruderInfo(2, 0.4, "Standard", listOf("Standard", "High Flow")),
            ),
        )
        showSend("send-nozzle-differs", online(idle.copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, flow = "High Flow"), nozzle(NOZZLE_LEFT)))), sliced.copy(catalog = catalog))
        assertShown(text(R.string.machine_printer_differs))
        assertNotShown(text(R.string.send_nozzle_differs_info))
        assertTrue(canSend())

        // no spool of the material in reach of the nozzle that prints
        showSend("send-filament-missing", online(idle.copy(amsUnits = spools.drop(1))))
        assertShown(text(R.string.send_filament_missing))
        assertFalse(canSend())

        showSend("send-other-model", online(saved = printer.copy(model = "N2S")))
        assertShown(text(R.string.send_other_model, modelName("O1D"), modelName("N2S")))
        assertFalse(canSend())

        showSend("send-no-printer", PrintersState(loaded = true))
        assertShown(text(R.string.printer_none), text(R.string.printer_add))
        assertNotShown(text(R.string.printer_none_info))
    }

    @Test
    fun theSendingTellsHowItGoesAndWhyItFailed() {
        start()
        val sending = online()
        showSend("send-uploading", sending.copy(send = SendState(SendPhase.UPLOADING, sent = 1_200_000, total = 2_400_000, fileName = "Polarwolf.gcode.3mf")))
        assertShown(text(R.string.send_uploading), text(R.string.action_cancel))
        showSend("send-starting", sending.copy(send = SendState(SendPhase.STARTING, fileName = "Polarwolf.gcode.3mf")))
        assertShown(text(R.string.send_starting), text(R.string.send_starting_text))
        showSend("send-done", sending.copy(send = SendState(SendPhase.DONE, fileName = "Polarwolf.gcode.3mf")))
        assertShown(text(R.string.send_done), text(R.string.send_show_printer))
        assertNotShown(text(R.string.send_done_info))

        // each way of failing has its own line; what to do waits behind its ⓘ
        val lines = mapOf(
            SendProblem.ACCESS_CODE to R.string.send_failed_access_code,
            SendProblem.STORAGE to R.string.send_failed_storage,
            SendProblem.CONNECTION to R.string.send_failed_connection,
            SendProblem.NOT_SIGNED to R.string.send_failed_not_signed,
            SendProblem.REFUSED to R.string.send_failed_refused,
            SendProblem.NO_ANSWER to R.string.send_failed_no_answer,
        )
        assertTrue("every way of failing is looked at", lines.keys == SendProblem.entries.toSet())
        for ((problem, line) in lines) {
            showSend(
                "send-failed-" + problem.name.lowercase().replace('_', '-'),
                sending.copy(send = SendState(SendPhase.FAILED, problem = problem, detail = "ftp: 550 permission denied", fileName = "Polarwolf.gcode.3mf")),
            )
            assertShown(text(R.string.send_failed), text(line))
        }
    }

    @Test
    fun theFormFindsPrintersAndTellsWhatItKnows() {
        start()
        val found = listOf(
            DiscoveredPrinter("0948AB000000009", "192.168.1.60", "O1D", "Werkstatt", "lan", "01.02.00.00"),
            DiscoveredPrinter("0948AB000000001", "192.168.1.50", "O1D", "", "cloud", "01.02.00.00"),
        )
        fun showFound(name: String, state: PrintersState) {
            page = { Discovery(state) {} }
            shot(name)
        }
        // while the search runs and nothing has answered, the ⓘ says what to check
        showFound("discovery-searching", PrintersState(loaded = true, discovering = true))
        assertShown(text(R.string.discovery_searching))
        assertNotShown(text(R.string.discovery_searching_info))
        // what was found: a new printer, and one that is set up already and still in the cloud mode
        showFound("discovery-found", PrintersState(loaded = true, printers = listOf(printer), discovered = found))
        assertShown("Werkstatt", "192.168.1.60", text(R.string.discovery_known), text(R.string.discovery_cloud))
        assertNotShown(text(R.string.discovery_pick_info))
        showFound("discovery-failed", PrintersState(loaded = true, discoveryFailed = true))
        assertShown(text(R.string.discovery_failed))
        assertNotShown(text(R.string.discovery_failed_info))

        // a printer of a model that the app does not support yet: the form says so
        val other = printer.copy(model = "N2S", accessCode = "12345678", product = "")
        page = { PrinterFormScreen(other, online(saved = other), app.printers, app.prefs, onClose = {}) }
        shot("form-other-model")
        assertShown(text(R.string.form_other_model, modelName("N2S")), text(R.string.form_code_saved))
        assertNotShown("12345678", text(R.string.form_other_model_info))
    }

    @Test
    fun theResultSaysWhatStandsInTheWay() {
        start()
        val catalog = Catalog.EMPTY.copy(
            extruders = listOf(ExtruderInfo(1, 0.4, "Standard", emptyList()), ExtruderInfo(2, 0.4, "Standard", emptyList())),
        )
        var sent = 0
        fun showResult(name: String, result: SliceResult) {
            val outcome = SliceOutcome(result, null, File("polarwolf.gcode.3mf"), "Polarwolf", 1L)
            page = {
                // at the bottom, below the room of the picture, as on the plate
                Column(Modifier.fillMaxSize()) {
                    Spacer(Modifier.weight(1f))
                    PreviewPanel(outcome, catalog, 1, {}, false, {}, emptySet(), {}, onSend = { sent++ }, onSave = {})
                }
            }
            shot(name)
        }
        val send = hasText(text(R.string.action_send)) and hasClickAction()

        // the tool paths did not fit into memory: the numbers are there, the print file is whole
        showResult("preview-no-paths", result)
        assertShown(Format.duration(result.timeSeconds), Format.grams(result.weightGrams), text(R.string.preview_no_paths))
        assertNotShown(text(R.string.preview_no_paths_info))
        rule.onNode(send).assertIsEnabled().performClick()
        assertEquals(1, sent)

        // the engine refused the plate without saying why
        showResult("preview-not-printable", result.copy(printable = false))
        assertShown(text(R.string.preview_not_printable))
        rule.onNode(send).assertIsNotEnabled()

        // what the engine says comes in its own words: a short message whole, of a long one the first
        // line, with all of it behind the ⓘ
        val error = "Ein Objekt ragt in den Bereich der linken Düse."
        val warning = "Die Stützstrukturen stehen auf schmalen Flächen und könnten beim Druck umfallen.\nAm besten das Objekt drehen."
        checks.names += warning.lineSequence().first()
        showResult("preview-messages", result.copy(printable = false, errors = listOf(error), warnings = listOf(warning)))
        assertShown(error, warning.lineSequence().first())
        assertNotShown(text(R.string.preview_not_printable), "Am besten das Objekt drehen.")
        rule.onNode(send).assertIsNotEnabled()
    }
}
