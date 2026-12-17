package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.HmsEntry
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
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
 * The printer's page in the states that a printer can be in, drawn from made-up reports: every state
 * has to find its words and its buttons, and the pictures are there for a person to compare with the
 * design. The screen has the size of the picture of the design (880 x 1786 pixels at two pixels per dp).
 */
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi")
class DashboardLookTest : DashboardLook()

/**
 * The printer's page in all its states, on a screen of the size that a subclass sets. On every
 * picture the page is checked: no explanation stands on it unasked, no text is cut off, and every
 * ⓘ opens its box.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class DashboardLook {
    @get:Rule
    val rule = createEmptyComposeRule()

    /** put before the names of the pictures of this size */
    protected open val size: String = ""

    /** The phone is held sideways: the picture stands next to the state, and the buttons come first. */
    protected open val sideways: Boolean = false

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})
    private val checks by lazy {
        ScreenChecks(rule, { activity }).apply { names += listOf("Bambu Lab H2D", "Bambu Lab P1S", "Werkstatt", "Polarwolf") }
    }

    private var paused = 0
    private var resumed = 0
    private var stopped = 0
    private var added = 0
    private var settings = 0
    private var reconnected = 0
    private var edited = 0
    private var accepted = ""
    private var selected = ""
    private var mode by mutableStateOf(HeroMode.MODEL)
    private var fullScreen by mutableStateOf(false)

    private val actions = DashboardActions(
        onOpenSettings = { settings++ },
        onAddPrinter = { added++ },
        onEditPrinter = { edited++ },
        onSelectPrinter = { selected = it },
        onReconnect = { reconnected++ },
        onAcceptCertificate = { accepted = it },
        onPause = { paused++ },
        onResume = { resumed++ },
        onStop = { stopped++ },
    )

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

    /** Fails if a button with exactly this label is offered; words of a state that only begin alike do not count. */
    private fun assertNoButton(vararg labels: String) {
        rule.waitForIdle()
        for (label in labels) assertFalse("there is no button \"$label\"", rule.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
    }

    private fun press(label: String) {
        val node = rule.onNode((hasText(label) or hasContentDescription(label)) and hasClickAction())
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    /** The text is on the screen as it opens, whole: without scrolling, and not cut by an edge. */
    private fun assertInView(text: String) {
        rule.waitForIdle()
        val node = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().firstOrNull()
        assertTrue("\"$text\" is on the page", node != null)
        val shown = node!!.boundsInRoot
        val window = activity.window.decorView
        assertTrue("\"$text\" is in view without scrolling: $shown", shown.height >= node.size.height - 1 && shown.width >= node.size.width - 1 && shown.bottom <= window.height)
    }

    /**
     * The page as the app shows it: below the phone's status bar, above the bar with the four parts.
     * @param localNetworkRefused Android (from version 17 on) does not let the app reach the local network
     */
    private fun show(name: String, state: PrintersState, localNetworkRefused: Boolean = false, scene: JobSceneState? = null) {
        mode = HeroMode.MODEL
        fullScreen = false
        page = {
            val model = dashboardModel(state)
            val threeD: @Composable () -> Unit = {
                if (scene == null) EmptyPlateHero(Modifier.fillMaxSize())
                else DashboardJobHero(scene, JobProgress.NONE, fullScreen, Modifier.fillMaxSize())
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .background(SlicyColors.Background),
            ) {
                // the room that the phone's own bars take in the picture of the design
                Spacer(Modifier.height(if (sideways) 24.dp else 30.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    if (fullScreen) {
                        HeroFullScreen(
                            mode,
                            onMode = { mode = it },
                            onClose = { fullScreen = false },
                            hero3d = threeD,
                            heroLive = { NoCameraHero(Modifier.fillMaxSize()) },
                            model = model,
                        )
                    } else {
                        Dashboard(
                            state,
                            actions,
                            mode,
                            onHeroMode = { mode = it },
                            onHeroFullScreen = { fullScreen = true },
                            hero3d = threeD,
                            localNetworkRefused = localNetworkRefused,
                        )
                    }
                }
                if (!fullScreen) BottomBar(Tab.PRINTER, onSelect = {})
                if (!sideways) Spacer(Modifier.height(31.dp))
            }
        }
        shot(name)
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("look-$size$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(size + name)
        checks.assertEveryInfoOpens()
    }

    // --- made-up printers and reports -----------------------------------------------------------

    private val printer = SavedPrinter(id = "a", name = "", ip = "192.168.1.50", serial = "0948AB000000001", accessCode = "", model = "O1D", product = "Bambu Lab H2D")
    private val second = SavedPrinter(id = "b", name = "Werkstatt", ip = "192.168.1.51", serial = "0948AB000000002", accessCode = "", model = "O1D")

    private fun tray(ams: Int, slot: Int, type: String, name: String, color: String?) =
        FilamentTray(ams, slot, color != null, type, "", name, color, if (color != null) 80 else -1)

    private val spools = listOf(
        AmsUnit(0, 3, NOZZLE_RIGHT, 2, listOf(tray(0, 0, "PLA", "PLA Silk", "#8E6BFF"), tray(0, 1, "PLA", "PLA Basic", "#FFFFFF"), tray(0, 2, "PETG", "PETG HF", "#101010"), tray(0, 3, "", "", null))),
        AmsUnit(128, 4, NOZZLE_LEFT, 1, listOf(tray(128, 0, "PA", "PAHT-CF", "#303030"))),
    )

    private fun nozzle(id: Int, temperature: Int?, ams: Int? = null, slot: Int? = null) = Nozzle(id, 0.4, "HS01", "Standard", temperature, temperature, ams, slot)

    /** What an H2D reports while it prints: two nozzles, the right one at work. */
    private fun report(state: String) = PrinterStatus(
        gcodeState = state,
        percent = 68,
        remainingMinutes = 42,
        layer = 340,
        totalLayers = 500,
        jobName = "Polarwolf",
        bedTemperature = 55,
        chamberTemperature = 38,
        nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, 0, 0), nozzle(NOZZLE_LEFT, 45)),
        activeNozzleId = NOZZLE_RIGHT,
        amsUnits = spools,
        externalSpools = listOf(tray(EXTERNAL_SPOOL_LEFT, 0, "", "", null)),
        storage = StorageState.NORMAL,
        acceptsLanCommands = true,
        firmware = "01.02.00.00",
        productName = "Bambu Lab H2D",
        wifiSignal = "-48dBm",
    )

    private fun online(status: PrinterStatus) = PrintersState(loaded = true, printers = listOf(printer, second), activeId = "a", link = LinkState.Online, status = status)

    private fun link(state: LinkState?) = PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = state)

    // --- the states -------------------------------------------------------------------------------

    @Test
    fun theStopQuestionFollowsProgressButCannotCarryOverToAnotherPrint() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var state by mutableStateOf(online(report("RUNNING").copy(jobId = "17", plateIndex = 1)))
        activity.setContent { SlicyTheme { Dashboard(state, actions, HeroMode.MODEL, {}, {}) } }
        val stop = text(R.string.print_stop_short)
        val question = text(R.string.print_stop_title)
        press(stop)
        state = state.copy(status = state.status.copy(layer = 341, percent = 69, gcodeState = "PAUSE"))
        assertShown(question)
        state = state.copy(status = state.status.copy(jobId = "18"))
        assertNotShown(question)
        press(stop)
        state = state.copy(status = state.status.copy(plateIndex = 2))
        assertNotShown(question)
        press(stop)
        state = state.copy(connectionId = state.connectionId + 1)
        assertNotShown(question)
        press(stop)
        state = state.copy(activeId = second.id)
        assertNotShown(question)
        press(stop)
        state = state.copy(status = state.status.copy(gcodeState = "FINISH"))
        assertNotShown(question)
        assertEquals(0, stopped)
    }

    @Test
    fun everyStateOfThePrinterFindsItsWordsAndButtons() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { SlicyTheme { page() } }
        val pause = text(R.string.print_pause)
        val resume = text(R.string.print_resume)
        val stop = text(R.string.print_stop_short)
        val add = text(R.string.printer_add)

        // no printer yet: the page invites to set one up, and explains nothing unasked
        show("no-printer", PrintersState(loaded = true))
        assertShown(text(R.string.printer_none), add, text(R.string.tab_printer))
        assertNotShown(text(R.string.printer_none_info))
        assertNoButton(pause, stop)
        press(add)
        assertEquals(1, added)
        press(text(R.string.printer_settings))
        assertEquals(1, settings)
        // the ⓘ tells how a printer is found
        press(text(R.string.info_description, text(R.string.printer_none)))
        assertShown(text(R.string.printer_none_info))
        shot("no-printer-info")
        press(text(R.string.action_close))
        assertNotShown(text(R.string.printer_none_info))

        // while the list of printers is read, the page promises nothing
        show("loading", PrintersState())
        assertNotShown(text(R.string.printer_none))
        assertNoButton(add)

        // a printer prints: the picture of the design, with one nozzle as there
        val single = report("RUNNING").copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, 0, 0)), productName = "Bambu Lab P1S")
        show("printing-one-nozzle", online(single).copy(printers = listOf(printer.copy(product = "Bambu Lab P1S"))))
        assertShown(
            "Bambu Lab P1S",
            text(R.string.state_printing),
            "Polarwolf",
            text(R.string.print_remaining, "42 min"),
            "68\u2009%",
            text(R.string.print_layer, 340, 500),
            "PLA Silk",
            text(R.string.machine_nozzle),
            "220 °C",
            text(R.string.print_bed),
            "55 °C",
            text(R.string.print_fan),
            pause,
            stop,
        )
        assertNotShown(text(R.string.print_nozzles))
        assertNoButton(resume)
        rule.onNodeWithText(text(R.string.hero_3d)).assertIsSelected()

        // the H2D has two nozzles: both temperatures stand in the place of the one
        show("printing", online(report("RUNNING")))
        assertShown("Bambu Lab H2D", text(R.string.print_nozzles), "45 · 220 °C", "55 °C", "PLA Silk", pause, stop)
        // what matters most is in view as the page opens, whatever the size of the screen and of the font;
        // held sideways, the buttons as well
        assertInView(text(R.string.state_printing))
        assertInView("Polarwolf")
        assertInView("68\u2009%")
        if (sideways) assertInView(pause)
        // both nozzles hot, and a long name: still nothing is cut off
        val hot = report("RUNNING").copy(
            nozzles = listOf(nozzle(NOZZLE_RIGHT, 245, 0, 0), nozzle(NOZZLE_LEFT, 238)),
            jobName = "Polarwolf mit sehr langem Namen für die Werkstatt",
            remainingMinutes = 1342,
            layer = 1340,
            totalLayers = 15000,
        )
        show("printing-hot", online(hot))
        assertShown("238 · 245 °C", text(R.string.print_layer, 1340, 15000), pause, stop)
        assertShown(text(R.string.printer_filaments), "PAHT-CF", text(R.string.printer_firmware, "01.02.00.00"))
        press(pause)
        assertEquals(1, paused)
        // stopping asks first, and only the answer stops the print
        press(stop)
        assertShown(text(R.string.print_stop_title), "Polarwolf")
        assertNotShown(text(R.string.print_stop_info))
        shot("stop-question")
        assertEquals(0, stopped)
        press(text(R.string.action_cancel))
        assertEquals(0, stopped)
        press(stop)
        press(text(R.string.print_stop))
        assertEquals(1, stopped)
        assertNotShown(text(R.string.print_stop_title))

        // the camera has nothing to show yet and says so; the picture can fill the screen
        press(text(R.string.hero_live))
        assertEquals(HeroMode.LIVE, mode)
        assertShown(text(R.string.hero_no_camera))
        shot("printing-live")
        press(text(R.string.hero_fullscreen))
        assertTrue(fullScreen)
        assertShown(text(R.string.hero_no_camera))
        assertNotShown(text(R.string.tab_files))
        assertNoButton(pause)
        shot("live-full-screen")
        press(text(R.string.hero_3d))
        assertShown(text(R.string.print_layer, 1340, 15000))
        shot("model-full-screen")
        press(text(R.string.hero_fullscreen_close))
        assertFalse(fullScreen)

        // No snapshot, a long estimate and five digits for the layer count must fit together.
        val fans = hot.copy(partFanPercent = 80, auxFanPercent = 30, chamberFanPercent = 65)
        show("missing-3d", online(fans), scene = JobSceneState.Missing)
        assertShown(text(R.string.job_3d_missing), "80 %")
        assertShown(text(R.string.print_aux_fan), "30 %", text(R.string.print_chamber_fan), "65 %")
        assertShown(text(R.string.print_storage_detected))
        assertNotShown(text(R.string.job_3d_missing_info))
        press(text(R.string.hero_fullscreen))
        assertTrue(fullScreen)
        assertShown(text(R.string.job_3d_missing), text(R.string.print_layer, 1340, 15000))
        shot("missing-3d-full-screen")
        press(text(R.string.hero_fullscreen_close))
        assertFalse(fullScreen)

        // the name of the printer opens the list of the printers
        show("printing", online(report("RUNNING")))
        press("Bambu Lab H2D")
        assertShown("Werkstatt", add)
        shot("printers-menu")
        press("Werkstatt")
        assertEquals("b", selected)

        show("paused", online(report("PAUSE")))
        assertShown(text(R.string.state_paused), "68\u2009%", resume, stop)
        assertNoButton(pause)
        press(resume)
        assertEquals(1, resumed)

        // while the printer prepares, there is no number to show, but the job can be stopped
        show("preparing", online(report("PREPARE").copy(percent = 0, layer = 0, remainingMinutes = 0)))
        assertShown(text(R.string.state_preparing), "Polarwolf", stop)
        assertNotShown("%")
        assertNoButton(pause, resume)

        show("idle", online(report("IDLE").copy(percent = 0, layer = 0, totalLayers = 0, remainingMinutes = 0, jobName = "")))
        assertShown(text(R.string.state_idle), text(R.string.dashboard_no_job), "45 · 220 °C")
        assertNotShown("%")
        assertNoButton(pause, resume, stop)

        show("finished", online(report("FINISH").copy(percent = 100, layer = 500, remainingMinutes = 0)))
        assertShown(text(R.string.state_finished), "Polarwolf", "100\u2009%", text(R.string.print_layer, 500, 500))
        assertNoButton(pause, resume, stop)

        show("failed", online(report("FAILED").copy(printError = 0x05004003L)))
        assertShown(text(R.string.state_failed), "Polarwolf", text(R.string.printer_messages, "0500-4003"))
        assertNotShown(text(R.string.printer_messages_info))
        assertNoButton(pause, resume, stop)

        // connected, but the printer has not said anything yet
        show("waiting", online(PrinterStatus()))
        assertShown(text(R.string.state_unknown))
        assertNoButton(pause, stop)

        // what the user must not overlook: one line each, the explanation behind its ⓘ
        val troubled = report("IDLE").copy(acceptsLanCommands = false, storage = StorageState.NONE, hms = listOf(HmsEntry(0x03000100L, 0x00010001L)))
        show("warnings", online(troubled))
        assertShown(text(R.string.printer_not_developer_mode), text(R.string.printer_no_storage), text(R.string.printer_messages, "0300-0100-0001-0001"))
        assertNotShown(text(R.string.printer_not_developer_mode_info), text(R.string.printer_no_storage_info), text(R.string.printer_messages_info))
        press(text(R.string.info_description, text(R.string.printer_no_storage)))
        assertShown(text(R.string.printer_no_storage_info))
        shot("warning-info")
        press(text(R.string.action_close))
        show("storage-defective", online(report("IDLE").copy(storage = StorageState.ABNORMAL)))
        assertShown(text(R.string.printer_bad_storage))

        // --- without a connection ---
        show("connecting", link(LinkState.Connecting))
        assertShown("Bambu Lab H2D", text(R.string.link_connecting))
        assertNotShown(text(R.string.state_idle))
        assertNoButton(pause, stop)

        show("closed", link(LinkState.Closed))
        assertShown(text(R.string.link_closed))
        press(text(R.string.link_connect))
        assertEquals(1, reconnected)

        // that the app keeps trying is a state, and stands in the line of the state
        show("offline", link(LinkState.Offline(LinkProblem.UNREACHABLE, "", null, retrying = true)))
        assertShown(text(R.string.link_closed_retrying), text(R.string.link_unreachable, "192.168.1.50"))
        assertNotShown(text(R.string.link_unreachable_info), text(R.string.link_permission))
        press(text(R.string.link_retry))
        assertEquals(2, reconnected)
        press(text(R.string.info_description, text(R.string.link_unreachable, "192.168.1.50")))
        assertShown(text(R.string.link_unreachable_info))
        shot("offline-info")
        press(text(R.string.action_close))
        show("offline-given-up", link(LinkState.Offline(LinkProblem.UNREACHABLE, "", null, retrying = false)))
        assertShown(text(R.string.link_closed))
        assertNotShown(text(R.string.link_closed_retrying))

        // Android does not let the app reach the local network: its own line says so, before the printer's
        show("offline-no-permission", link(LinkState.Offline(LinkProblem.UNREACHABLE, "", null, retrying = true)), localNetworkRefused = true)
        assertShown(text(R.string.link_permission), text(R.string.link_unreachable, "192.168.1.50"))
        assertNotShown(text(R.string.link_permission_info))
        press(text(R.string.info_description, text(R.string.link_permission)))
        assertShown(text(R.string.link_permission_info))
        press(text(R.string.action_close))
        // the permission only matters while the printer does not answer
        show("offline-access-code-no-permission", link(LinkState.Offline(LinkProblem.ACCESS_CODE, "", null, retrying = false)), localNetworkRefused = true)
        assertNotShown(text(R.string.link_permission))

        show("offline-access-code", link(LinkState.Offline(LinkProblem.ACCESS_CODE, "", null, retrying = false)))
        assertShown(text(R.string.link_access_code))
        press(text(R.string.printer_edit))
        assertEquals(1, edited)

        // a certificate that the app cannot check: the user sees what the device presents and decides
        val certificate = CertificateInfo("ab".repeat(32), "0948AB000000001", "CN=unknown", 0L)
        show("offline-certificate", link(LinkState.Offline(LinkProblem.CERTIFICATE_UNKNOWN, "", certificate, retrying = false)))
        assertShown(text(R.string.link_certificate_unknown))
        press(text(R.string.certificate_show))
        assertShown(text(R.string.certificate_title), text(R.string.certificate_device, "192.168.1.50"), text(R.string.certificate_serial, "0948AB000000001"), "ABAB ABAB")
        assertNotShown(text(R.string.certificate_info, "192.168.1.50"))
        // the fingerprint is there to be compared before the certificate is accepted: it can always be reached
        val fingerprint = rule.onNode(hasText("ABAB ABAB", substring = true))
        fingerprint.performScrollTo()
        fingerprint.assertIsDisplayed()
        shot("certificate")
        press(text(R.string.certificate_accept))
        assertEquals("ab".repeat(32), accepted)

        show("offline-certificate-changed", link(LinkState.Offline(LinkProblem.CERTIFICATE_CHANGED, "", certificate, retrying = false)))
        assertShown(text(R.string.certificate_changed_title))
        // another certificate than the one accepted before: the same data to compare, without the warning about an unknown one
        accepted = ""
        press(text(R.string.certificate_show))
        assertNotShown(text(R.string.link_certificate_unknown), text(R.string.certificate_changed_info, "192.168.1.50"))
        val changed = rule.onNode(hasText("ABAB ABAB", substring = true))
        changed.performScrollTo()
        changed.assertIsDisplayed()
        shot("certificate-changed")
        press(text(R.string.action_cancel))
        assertEquals("cancelling accepts nothing", "", accepted)
        assertNotShown("ABAB ABAB")
        show("offline-other-serial", link(LinkState.Offline(LinkProblem.SERIAL_MISMATCH, "0948XY", null, retrying = false)))
        assertShown(text(R.string.link_serial_mismatch, "0948XY"))
        show("offline-not-local", link(LinkState.Offline(LinkProblem.NOT_LOCAL, "", null, retrying = false)))
        assertShown(text(R.string.link_not_local))
        assertNotShown(text(R.string.link_not_local_info))
        show("offline-connection-lost", link(LinkState.Offline(LinkProblem.CONNECTION_LOST, "", null, retrying = true)))
        assertShown(text(R.string.link_connection_lost), text(R.string.link_closed_retrying))
        show("offline-failed", link(LinkState.Offline(LinkProblem.OTHER, "java.io.IOException: broken pipe", null, retrying = true)))
        assertShown(text(R.string.link_failed))
        assertNotShown("broken pipe")
    }
}
