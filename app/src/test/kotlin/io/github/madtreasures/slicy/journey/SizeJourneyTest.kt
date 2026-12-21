package io.github.madtreasures.slicy.journey

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The size of an object on the plate, typed in percent of the size in its file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SizeJourneyTest : Journey() {
    private val dialog = hasAnyAncestor(isDialog())
    private val field = hasSetTextAction() and dialog

    private fun width(): Double = engine.scene.objects.single().size.x

    private fun typed(): String =
        rule.onNode(field).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun openSize() {
        press(R.string.object_scale)
        waitFor("the question for the size", 15) { exists(field) }
    }

    private fun closed(): Boolean = !exists(isDialog())

    /**
     * A file that is drawn in metres is converted when it is opened, and the factor 1000 stays with
     * the copy: it stands at 100000 % of its file. The size dialog used to refuse everything above
     * 10000 %, also the value that it opened with.
     */
    @Test
    fun aModelConvertedFromMetresCanBeResized() {
        launchWith(File(folder.root, "Halter in Metern.stl").also { TestModels.cube(it, 0.04f) })
        waitFor("the question about the unit", 60) { engine.pendingImport != null }
        assertShown(text(R.string.import_unit_meters))
        pressInDialog(R.string.action_add)
        waitFor("the model on the plate", 60) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == 1 }
        checks.names += "Halter in Metern"
        assertEquals(40.0, width(), 0.01)
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected") { engine.selectedObject == 0 }

        // the dialog takes the size that it opens with; why that number is so large waits behind its ⓘ
        openSize()
        assertEquals("100000", typed())
        readInfo(text(R.string.object_scale), "100000 Prozent")
        pressInDialog(R.string.action_ok)
        waitFor("the dialog to close", 15) { closed() && engine.busy == null }
        assertEquals(40.0, width(), 0.01)

        // larger and smaller than the copy is
        openSize()
        rule.onNode(field).performTextReplacement("150000")
        pressInDialog(R.string.action_ok)
        waitFor("a holder of 60 mm", 60) { closed() && engine.busy == null && abs(width() - 60.0) < 0.01 }
        openSize()
        assertEquals("150000", typed())
        rule.onNode(field).performTextReplacement("50000")
        pressInDialog(R.string.action_ok)
        waitFor("a holder of 20 mm", 60) { closed() && engine.busy == null && abs(width() - 20.0) < 0.01 }

        // what is no size is still refused, and the dialog names the sizes that it takes for this copy
        openSize()
        rule.onNode(field).performTextReplacement("0")
        pressInDialog(R.string.action_ok)
        waitFor("the sizes that the dialog takes", 15) { exists(hasText("1 – 500000 %") and dialog) }
        shot("size-refused")
        pressInDialog(R.string.action_cancel)
        assertTrue(closed())
        assertEquals(20.0, width(), 0.01)

        // a size that the dialog can only show rounded: "OK" on it leaves the copy as it is, and its slice with it
        openSize()
        rule.onNode(field).performTextReplacement("33333,3333")
        pressInDialog(R.string.action_ok)
        waitFor("a holder of a third of 40 mm", 60) { closed() && engine.busy == null && abs(width() - 40.0 / 3) < 0.001 }
        press(R.string.action_deselect)
        press(R.string.action_slice)
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        press(R.string.action_back)
        waitFor("the set-up of the plate") { exists(clickable(text(R.string.action_show_result))) }
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected again") { engine.selectedObject == 0 }
        openSize()
        assertEquals("33333,3", typed())
        pressInDialog(R.string.action_ok)
        waitFor("the dialog to close", 15) { closed() && engine.busy == null }
        assertNotNull("the slice stays", engine.slice)
        assertEquals(40.0 / 3, width(), 0.0001)
    }
}
