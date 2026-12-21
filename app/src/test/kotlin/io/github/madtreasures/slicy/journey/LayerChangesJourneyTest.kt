package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.isDialog
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.TestProjects
import io.github.madtreasures.slicy.engine.TestProjects.LayerChange
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A project that plans a pause and G-code at layers (Bambu Studio's layer slider). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayerChangesJourneyTest : Journey() {
    /** The pause goes along and shows in the result; what is left out is counted before the import. */
    @Test
    fun aPlannedPauseIsKeptAndWhatIsLeftOutIsCounted() {
        val project = File(folder.root, "Pause.3mf").also {
            TestProjects.project(
                it,
                TestProjects.Printer("Bambu Lab X1 Carbon 0.4 nozzle", "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0),
                listOf(TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000")),
                listOf(TestProjects.Cube("Halter", 20.0, 128.0, 128.0)),
                layerChanges = mapOf(1 to listOf(LayerChange(5.0, LayerChange.PAUSE), LayerChange(8.0, LayerChange.GCODE, text = "M117 X"))),
                layerChangeMode = "SingleExtruder",
            )
        }
        launchWith(project)
        waitFor("the question about the project", 120) { engine.pendingImport != null }
        // onto the empty plate the pause goes along; G-code of a file never does
        assertShown(text(R.string.import_layer_changes_warning, 1))
        shot("layer-changes-question")
        pressInDialog(R.string.action_add)
        waitFor("the project on the plate", 120) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == 1 }

        press(R.string.action_slice)
        waitFor("slicing to end", 900) { engine.busy == null && (engine.slice != null || exists(isDialog())) }
        val outcome = engine.slice
        assertNotNull("the project can be sliced", outcome)
        assertTrue(outcome!!.result.errors.toString(), outcome.result.printable)
        assertEquals(1, outcome.result.pauses)
        assertShown(text(R.string.preview_pauses, 1))

        // the same file onto the plate that is in use now: its pause would hit what lies there, so nothing is kept,
        // and the app says so instead of importing without a word
        deliver(view(project))
        waitFor("the question about the second import", 120) { engine.pendingImport != null }
        assertShown(text(R.string.import_layer_changes_warning, 2))
    }
}
