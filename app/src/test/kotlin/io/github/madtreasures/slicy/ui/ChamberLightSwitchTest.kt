package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The switch of the printer's lamp in the bar of the printer's page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi")
class ChamberLightSwitchTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val printer = SavedPrinter(id = "a", name = "", ip = "192.168.1.50", serial = "0948AB000000001", accessCode = "", model = "O1D", product = "Bambu Lab H2D")

    @Test
    fun theLampShowsWhatThePrinterReportsAndATapSwitchesIt() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val switched = mutableListOf<Boolean>()
        var state by mutableStateOf(
            PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = LinkState.Online, status = PrinterStatus(gcodeState = "IDLE")),
        )
        activity.setContent { SlicyTheme { Dashboard(state, DashboardActions(onChamberLight = { switched += it }), HeroMode.MODEL, {}, {}) } }
        val lamp = hasContentDescription(activity.getString(R.string.printer_lamp)) and isToggleable()

        // a printer that has not said yet whether its lamp is on: the switch offers to turn it on
        rule.onNode(lamp).assertIsOff()
        state = state.copy(status = state.status.copy(chamberLight = true))
        rule.onNode(lamp).assertIsOn()

        // a tap shows the new state at once, before the printer reports it
        rule.onNode(lamp).performClick()
        assertEquals(listOf(false), switched)
        rule.onNode(lamp).assertIsOff()
        state = state.copy(status = state.status.copy(chamberLight = false))
        rule.onNode(lamp).assertIsOff()
        rule.onNode(lamp).performClick()
        assertEquals(listOf(false, true), switched)
        rule.onNode(lamp).assertIsOn()

        // a printer that does not follow: after 8 s the switch shows what the printer reports again
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(9_000)
        rule.mainClock.autoAdvance = true
        rule.onNode(lamp).assertIsOff()

        // a command that did not reach the printer: the switch shows what the printer reports at once
        rule.onNode(lamp).performClick()
        rule.onNode(lamp).assertIsOn()
        state = state.copy(failedCommands = 1)
        rule.onNode(lamp).assertIsOff()
        assertEquals(listOf(false, true, true), switched)

        // without a connection there is nothing to switch
        state = state.copy(link = LinkState.Connecting)
        rule.onAllNodes(lamp).assertCountEquals(0)
        assertEquals(listOf(false, true, true), switched)
    }
}
