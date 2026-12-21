package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.SettingInfo
import io.github.madtreasures.slicy.engine.SettingType
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.journey.Screens
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Numbers for which tenths are too coarse: the limits that the dialog of a setting checks, and the heights of thin
 * layers in the preview.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class NumberTextsTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})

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

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun exists(text: String): Boolean {
        rule.waitForIdle()
        return rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("numbers-$name", root.width, root.height)
    }

    /** An option as the engine describes it (slicy_cli describe process print_flow_ratio,wipe_speed). */
    private fun option(key: String, type: SettingType, value: String, min: Double?, max: Double?, unit: String = "") =
        SettingInfo(key, key, "", unit, type, value, value, false, false, min, max, emptyList(), emptyList())

    private fun typeAndConfirm(input: String) {
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(input)
        rule.onNode(hasText(text(R.string.action_ok)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()
    }

    @Test
    fun theDialogOfASettingNamesTheLimitsThatItChecks() {
        start()
        val changes = ArrayList<String>()
        var info by mutableStateOf(option("print_flow_ratio", SettingType.FLOAT, "1", 0.01, 2.0))
        page = { SettingDialog(info, onDismiss = {}, onChange = { changes += it }) }
        // the lower limit is 0.01, not 0, written like the value in the field
        assertTrue(exists(text(R.string.settings_range, "0.01", "2")))
        shot("flow-ratio")
        typeAndConfirm("0")
        assertTrue(exists(text(R.string.settings_out_of_range)))
        assertTrue("the limits stay beside the refusal", exists(text(R.string.settings_range, "0.01", "2")))
        assertEquals(emptyList<String>(), changes)
        // what the note names is taken
        typeAndConfirm("0,01")
        assertEquals(listOf("0.01"), changes)

        info = option("wipe_speed", SettingType.PERCENT, "80%", 0.01, null, "%")
        assertTrue(exists(text(R.string.settings_min, "0.01")))
    }

    /** A plate sliced with 0.08 mm layers: the first at 0.2 mm, then every 0.08 mm. */
    private val thin = floatArrayOf(0.2f, 0.28f, 0.36f, 0.44f, 0.52f)

    private fun paths(heights: FloatArray): ToolpathData {
        // one short line per layer
        val positions = FloatArray(heights.size * 6) { i -> if (i % 3 == 2) heights[i / 6] else (i % 6 / 3) * 10f }
        return ToolpathData(
            positions = positions,
            roles = ByteArray(heights.size * 2) { 2 },
            filaments = ByteArray(heights.size * 2),
            indices = IntArray(heights.size * 3) { i -> if (i % 3 == 2) ToolpathData.RESTART_INDEX else i / 3 * 2 + i % 3 },
            layerIndexEnd = IntArray(heights.size) { (it + 1) * 3 },
            layerZ = heights,
        )
    }

    private val result = SliceResult(
        output = "wuerfel.gcode.3mf",
        size = 300_000,
        printable = true,
        errors = emptyList(),
        warnings = emptyList(),
        timeSeconds = 1500,
        prepareTimeSeconds = 300,
        firstLayerTimeSeconds = 60,
        weightGrams = 6.2,
        lengthMeters = 2.1,
        cost = 0.1,
        layers = thin.size,
        height = 0.52,
        filaments = listOf(SliceFilament(0, "Bambu PLA Basic @BBL H2D", "PLA", "GFA00", "#00AE42", 1, 6.2, 2.1, true, false)),
        filamentChanges = 0,
        roles = emptyList(),
        bedType = "textured_plate",
        nozzleDiameter = 0.4,
        printerModelId = "O1D",
        supportUsed = false,
        wipeTower = false,
        printerModel = "Bambu Lab H2D",
    )

    @Test
    fun thinLayersReadApartInThePreview() {
        start()
        val outcome = SliceOutcome(result, paths(thin), File("wuerfel.gcode.3mf"), "Würfel", 1L)
        var layers by mutableIntStateOf(thin.size)
        page = {
            Column(Modifier.fillMaxSize()) {
                Spacer(Modifier.weight(1f))
                PreviewPanel(outcome, Catalog.EMPTY, layers, { layers = it }, false, {}, emptySet(), {}, onSend = {}, onSave = {})
            }
        }
        val seen = ArrayList<String>()
        for (layer in thin.size downTo 1) {
            layers = layer
            val label = text(R.string.preview_layer, layer, thin.size, listOf("0,2", "0,28", "0,36", "0,44", "0,52")[layer - 1])
            assertTrue(label, exists(label))
            seen += label
        }
        shot("layers")
        assertEquals("every layer has a height of its own", thin.size, seen.toSet().size)
    }
}
