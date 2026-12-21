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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.engine.SliceWarning
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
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
 * The slicer says on every plate of a printer with a moving bed and no prime tower that a timelapse can mark the
 * surface, whether the print is filmed or not. Bambu Studio says it where a print is started with a timelapse; so
 * does the app: not below the result, but below the switch of the timelapse while it is on. What the slicer says
 * about the plate itself stays below the result.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class TimelapseWarningTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})
    private val app: SlicyApp get() = ApplicationProvider.getApplicationContext()

    // the first as the engine says it in German on every plate of an A1 mini
    private val traditional = "Die Aktivierung der Sofortzeitrafferfotografie kann zu Oberflächenfehlern führen. Es wird empfohlen, in den Smooth-Modus zu wechseln."
    private val smooth = "Der Smooth-Modus für Zeitraffer ist aktiviert, aber der Reinigungsturm ist ausgeschaltet."
    private val plate = "Die Stützen stehen auf schmalen Flächen."

    private val checks by lazy { ScreenChecks(rule, { activity }).apply { names += listOf("Würfel", "Bambu Lab A1 mini", traditional, smooth) } }

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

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

    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("timelapse-$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        checks.assertEveryInfoOpens()
    }

    /** A cube for the A1 mini, sliced without a prime tower. */
    private val result = SliceResult(
        output = "wuerfel.gcode.3mf",
        size = 300_000,
        printable = true,
        errors = emptyList(),
        warnings = listOf(traditional, plate),
        timeSeconds = 1500,
        prepareTimeSeconds = 300,
        firstLayerTimeSeconds = 60,
        weightGrams = 6.2,
        lengthMeters = 2.1,
        cost = 0.1,
        layers = 100,
        height = 20.0,
        filaments = listOf(SliceFilament(0, "Bambu PLA Basic @BBL A1M", "PLA", "GFA00", "#00AE42", 1, 6.2, 2.1, true, false)),
        filamentChanges = 0,
        roles = emptyList(),
        bedType = "textured_plate",
        nozzleDiameter = 0.4,
        printerModelId = "N1",
        supportUsed = false,
        wipeTower = false,
        printerModel = "Bambu Lab A1 mini",
        warningDetails = listOf(SliceWarning(traditional, "not_support_traditional_timelapse", "10018003"), SliceWarning(plate)),
    )

    private fun outcome(result: SliceResult) = SliceOutcome(result, null, File("wuerfel.gcode.3mf"), "Würfel", 1L)

    private fun showResult(name: String, result: SliceResult) {
        page = {
            Column(Modifier.fillMaxSize()) {
                Spacer(Modifier.weight(1f))
                PreviewPanel(outcome(result), Catalog.EMPTY, 1, {}, false, {}, emptySet(), {}, onSend = {}, onSave = {})
            }
        }
        shot(name)
    }

    @Test
    fun theResultLeavesTheWarningsAboutATimelapseToTheSendScreen() {
        start()
        showResult("result", result)
        assertTrue("what the slicer says about the plate stays", exists(plate))
        assertFalse("the timelapse is chosen on the send screen", exists(traditional))

        val both = result.copy(
            warnings = listOf(traditional, smooth),
            warningDetails = listOf(
                SliceWarning(traditional, "not_support_traditional_timelapse", "10018003"),
                SliceWarning(smooth, "smooth_timelapse_without_prime_tower", "10018004"),
            ),
        )
        showResult("result-without-warnings", both)
        assertFalse(exists(traditional))
        assertFalse(exists(smooth))
        assertTrue(exists(text(R.string.preview_time)))

        // a result that says nothing of what its warnings are keeps all of them where they always were
        showResult("result-without-keys", result.copy(warnings = listOf(traditional), warningDetails = listOf(SliceWarning(traditional))))
        assertTrue(exists(traditional))

        assertEquals(listOf(plate), result.plateWarnings())
        assertEquals(listOf(traditional), result.timelapseWarnings())
        assertEquals(listOf(traditional, smooth), both.timelapseWarnings())
        assertEquals(emptyList<String>(), both.plateWarnings())
    }

    private fun text(id: Int): String = activity.getString(id)

    @Test
    fun theSendScreenSaysThemWhileTheTimelapseIsOn() {
        app.prefs.setSendOption("timelapse", "off")
        start()
        val engine = EngineState(status = EngineStatus.READY, busy = null, slice = outcome(result))
        val printer = SavedPrinter(id = "a", name = "", ip = "192.168.1.51", serial = "0300AA000000001", accessCode = "", model = "N1", product = "Bambu Lab A1 mini")
        val printers = PrintersState(loaded = true, printers = listOf(printer), activeId = printer.id)
        page = {
            SendScreen(
                SendJob.of(engine), engine.catalog, printers, app.printers, app.prefs,
                onBack = {}, onOpen = {}, onShowPrinter = {}, engineState = engine,
            )
        }
        shot("send-off")
        assertFalse("no timelapse, no warning about it", exists(traditional))
        assertFalse("what concerns the plate was said with the result", exists(plate))

        val switch = rule.onNode(hasText(text(R.string.send_timelapse)) and hasClickAction())
        switch.performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue("the print is filmed: the warning stands below the switch", exists(traditional))
        assertFalse(exists(plate))
        shot("send-on")

        switch.performScrollTo().performClick()
        rule.waitForIdle()
        assertFalse(exists(traditional))

        // a job of the history comes without the slice: nothing to say, nothing that fails
        assertEquals(emptyList<String>(), engine.timelapseWarnings(3))
    }
}
