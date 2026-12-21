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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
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
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterModels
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
    fun oneNozzleOptionsAndRackProtection() {
        start()
        fun show(code: String, kind: Int) {
            val model = PrinterModels.byCode(code)
            val saved = printer.copy(model = code, product = model.name, serial = model.serialPrefix + "000000001")
            val status = idle.copy(
                capabilities = PrinterCapabilities.of(model),
                productName = model.name,
                nozzles = listOf(nozzle(NOZZLE_RIGHT)),
                amsUnits = listOf(spools.first().copy(kind = kind)),
            )
            val slice = result.copy(printerModelId = code, printerModel = model.name, filaments = result.filaments.map { it.copy(extruder = 1) })
            showSend("send-$code", online(status, saved), sliced.copy(slice = SliceOutcome(slice, null, File(slice.output), "Polarwolf", 1L)))
        }
        show("N1", AmsUnit.KIND_AMS_LITE)
        assertShown("AMS lite", text(R.string.send_bed_leveling), text(R.string.send_flow_calibration), text(R.string.option_on))
        assertNotShown(text(R.string.send_nozzle_offset), text(R.string.option_auto))
        assertTrue(canSend())
        show("C11", AmsUnit.KIND_AMS)
        assertNotShown(text(R.string.send_flow_calibration), text(R.string.send_nozzle_offset), text(R.string.option_auto))
        assertTrue(canSend())
        show("N10", AmsUnit.KIND_AMS_3H)
        assertShown(text(R.string.send_rack_blocked))
        assertNotShown(text(R.string.send_rack_blocked_info))
        assertFalse(canSend())
        show("unlisted", AmsUnit.KIND_AMS)
        assertShown(text(R.string.send_unknown_model))
        assertNotShown(text(R.string.send_unknown_model_info))
        assertFalse(canSend())
    }

    @Test
    fun theSendingTellsHowItGoesAndWhyItFailed() {
        start()
        val sending = online()
        showSend("send-uploading", sending.copy(send = SendState(SendPhase.UPLOADING, sent = 1_200_000, total = 2_400_000, fileName = "Polarwolf.gcode.3mf")))
        assertShown(text(R.string.send_uploading), text(R.string.action_cancel))
        assertTrue(rule.onAllNodes(hasText(text(R.string.action_cancel)) and isEnabled()).fetchSemanticsNodes().isNotEmpty())
        // a cancel shows at once, also while the printer still has to confirm what it received
        showSend(
            "send-cancelling",
            sending.copy(send = SendState(SendPhase.UPLOADING, sent = 2_400_000, total = 2_400_000, fileName = "Polarwolf.gcode.3mf", cancelling = true)),
        )
        assertShown(text(R.string.send_uploading), text(R.string.busy_cancelling))
        assertTrue(rule.onAllNodes(hasText(text(R.string.action_cancel)) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty())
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
            SendProblem.SETUP_CHANGED to R.string.send_setup_changed,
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
    fun printerFilamentsNameEachAmsAndEachRackInlet() {
        start()
        val holder = tray(255, 0, "PETG", "PETG HF", "#224466")
        val rack = holder.copy(amsId = 253)
        val units = spools + listOf(
            AmsUnit(16, AmsUnit.KIND_AMS_LITE_A2, null, null, listOf(holder.copy(amsId = 16))),
            AmsUnit(32, AmsUnit.KIND_AMS_3H, null, null, listOf(holder.copy(amsId = 32))),
            AmsUnit(36, AmsUnit.KIND_AMS_3P, null, null, listOf(holder.copy(amsId = 36))),
        )
        val single = PrinterStatus(amsUnits = units, externalSpools = listOf(holder), rackSpools = listOf(rack))
        page = { PrinterFilaments(single) }
        shot("one-nozzle-tray-labels")
        assertShown("AMS 2 Pro A", "AMS HT A", "AMS lite", "AMS 3H", "AMS 3P", text(R.string.tray_external), text(R.string.tray_rack_inlet, 253))
        assertNotShown(text(R.string.tray_external_left), text(R.string.tray_external_right))

        page = { PrinterFilaments(idle.copy(externalSpools = listOf(holder, holder.copy(amsId = 254)))) }
        shot("two-nozzle-tray-labels")
        assertShown(text(R.string.tray_external_left), text(R.string.tray_external_right))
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
        val pick = hasText("Werkstatt") and hasClickAction()
        rule.onNode(pick).assertIsEnabled()
        // Selecting a different address during a login would mix the two devices.
        page = { Discovery(PrintersState(loaded = true, discovered = found), enabled = false) {} }
        rule.onNode(pick).assertIsNotEnabled()
        showFound("discovery-failed", PrintersState(loaded = true, discoveryFailed = true))
        assertShown(text(R.string.discovery_failed))
        assertNotShown(text(R.string.discovery_failed_info))

        // A known non-H2D printer has the same setup flow as the H2D.
        val other = printer.copy(model = "N2S", accessCode = "12345678", product = "")
        page = { PrinterFormScreen(other, online(saved = other), app.printers, app.prefs, onClose = {}) }
        shot("form-other-model")
        assertShown("Bambu Lab A1", text(R.string.form_code_saved))
        assertNotShown("12345678", text(R.string.printer_unknown_model), text(R.string.help_a3_a_info))

        // Unknown codes remain editable. A single warning opens its details on demand.
        val unknown = other.copy(model = "FUTURE", serial = "ZZZ000000001")
        page = { PrinterFormScreen(unknown, online(saved = unknown), app.printers, app.prefs, onClose = {}) }
        shot("form-unknown-model")
        assertShown("FUTURE", text(R.string.printer_unknown_model), text(R.string.form_code_saved), text(R.string.form_save))
        assertNotShown("12345678", text(R.string.printer_unknown_model_info, "FUTURE"))

        // Validation names the problem. The example address and instructions stay behind ⓘ.
        val incomplete = other.copy(ip = "", accessCode = "")
        page = { PrinterFormScreen(incomplete, online(saved = incomplete), app.printers, app.prefs, onClose = {}) }
        val save = hasText(text(R.string.form_save)) and hasClickAction()
        rule.onNode(save).performClick()
        assertShown(text(R.string.form_ip_invalid))
        assertNotShown("192.168.1.50", text(R.string.form_ip_info))
        shot("form-ip-invalid")
        rule.onNode(hasText(text(R.string.form_ip)) and hasSetTextAction()).performTextReplacement("192.168.1.60")
        rule.onNode(save).performClick()
        assertShown(text(R.string.form_code_missing))
        assertNotShown(text(R.string.form_code_info))
        shot("form-code-missing")
    }

    @Test
    fun setupHelpMatchesTheActivePrinterEvenBeforeItConnects() {
        start()
        val title = text(R.string.info_description, text(R.string.printer_help_title))
        fun checkFamily(code: String, lan: Int, camera: Int, medium: Int) {
            val saved = printer.copy(model = code, serial = "ZZZ000000001", product = "", name = "Werkstatt")
            val state = PrintersState(loaded = true, printers = listOf(saved), activeId = saved.id)
            page = { PrinterSettingsScreen(state, app.printers, app.prefs, onBack = {}, onOpen = {}) }
            rule.waitForIdle()
            // The same ⓘ title covers different instructions. Reopen it for each family.
            val family = ScreenChecks(rule, { activity })
            family.assertExplanationsAreHidden()
            family.assertEveryInfoOpens()
            val help = family.boxes.single { it.first == title }.second
            assertTrue("LAN setup for $code", help.contains(text(lan)))
            assertTrue("Camera setup for $code", help.contains(text(camera)))
            assertTrue("Storage for $code", help.contains(text(R.string.help_a3_storage_info, text(medium))))
        }
        checkFamily("C12", R.string.help_a3_p1_info, R.string.help_a3_camera_local_info, R.string.printer_storage_sd)
        checkFamily("N2S", R.string.help_a3_a_info, R.string.help_a3_camera_local_info, R.string.printer_storage_sd)
        checkFamily("BL-P001", R.string.help_a3_x1_info, R.string.help_a3_camera_info, R.string.printer_storage_sd)
        checkFamily("O1D", R.string.help_a3_touch_info, R.string.help_a3_camera_info, R.string.printer_storage_usb)
        checkFamily("FUTURE", R.string.help_a3_unknown_info, R.string.help_a3_camera_info, R.string.printer_storage_generic)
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
