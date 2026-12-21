package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A printer needs a moment before it reports a pause or a resume. Until then the button waits: a second
 * tap would send the command once more, or, once the report has turned the button over, the opposite one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class PauseWaitTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var state by mutableStateOf(PrintersState())
    private var paused = 0
    private var resumed = 0

    private val printer = SavedPrinter(id = "a", name = "", ip = "192.168.1.50", serial = "0948AB000000001", accessCode = "", model = "O1D", product = "Bambu Lab H2D")

    private fun report(gcodeState: String, job: String = "7") = PrinterStatus(
        gcodeState = gcodeState,
        percent = 40,
        remainingMinutes = 30,
        layer = 100,
        totalLayers = 250,
        jobName = "Polarwolf",
        jobId = job,
        storage = StorageState.NORMAL,
        acceptsLanCommands = true,
        productName = "Bambu Lab H2D",
    )

    private fun online(status: PrinterStatus, connection: Long = 1) =
        PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = LinkState.Online, status = status, connectionId = connection)

    private fun button(id: Int): SemanticsNodeInteraction {
        val node = rule.onNode(hasText(activity.getString(id)) and hasClickAction())
        node.performScrollTo()
        return node
    }

    @Test
    fun aPauseOrAResumeWaitsForThePrintersReport() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        state = online(report("RUNNING"))
        activity.setContent {
            SlicyTheme {
                Dashboard(
                    state,
                    DashboardActions(onPause = { paused++ }, onResume = { resumed++ }),
                    HeroMode.MODEL,
                    onHeroMode = {},
                    onHeroFullScreen = {},
                    localNetworkRefused = false,
                )
            }
        }

        button(R.string.print_pause).assertIsEnabled().performClick()
        assertEquals(1, paused)
        // the printer has not reported the pause yet: a second tap sends nothing
        button(R.string.print_pause).assertIsNotEnabled().performClick()
        assertEquals(1, paused)

        // the report turns the button over, and it is ready at once
        state = online(report("PAUSE"))
        button(R.string.print_resume).assertIsEnabled().performClick()
        assertEquals(1, resumed)
        button(R.string.print_resume).assertIsNotEnabled()

        // no report comes: after some seconds the button is ready again, for a second try
        rule.mainClock.advanceTimeBy(11_000)
        button(R.string.print_resume).assertIsEnabled().performClick()
        assertEquals(2, resumed)

        // a new connection does not wait for what was asked on the old one
        state = online(report("PAUSE"), connection = 2)
        button(R.string.print_resume).assertIsEnabled()
        assertEquals(1, paused)

        // a command that did not reach the printer can be tried again at once
        button(R.string.print_resume).performClick()
        assertEquals(3, resumed)
        button(R.string.print_resume).assertIsNotEnabled()
        state = state.copy(failedCommands = 1)
        button(R.string.print_resume).assertIsEnabled()
    }
}
