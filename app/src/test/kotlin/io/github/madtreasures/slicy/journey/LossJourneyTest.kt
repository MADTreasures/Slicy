package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.gl.GlRig
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What cannot be brought back is not taken away by one tap: where more goes than the thing that was
 * tapped, the app asks first and says behind the ⓘ what goes with it. Where nothing else is lost, it
 * does not ask.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LossJourneyTest : PaintJourney() {
    private fun question(title: String) = hasText(title) and hasAnyAncestor(isDialog())

    private fun openFilaments() {
        openTab(R.string.tab_profile)
        press(R.string.filaments_title)
        assertShown(text(R.string.filament_add))
    }

    @Test
    fun aFilamentInUseIsOnlyRemovedAfterAQuestion() {
        GlRig.assumeAvailable()
        openCube()
        addColour()
        enter(PaintKind.COLOR)
        stripe()
        history(1)
        done()
        assertTrue(engine.scene.objects.single().paint.color)
        assertEquals(setOf(1, 2), engine.scene.objects.single().filaments.toSet())

        // the stripe is painted with the last filament: removing that one asks first
        openFilaments()
        val title = text(R.string.filament_remove_title, 2)
        press(R.string.filament_remove_last)
        waitFor("the question before the painted filament goes", 15) { exists(question(title)) }
        shot("filament-remove-question")
        readInfo(title, text(R.string.filament_remove_info))
        pressInDialog(R.string.action_cancel)
        waitFor("the question to close") { !exists(question(title)) && engine.busy == null }
        assertEquals("nothing is removed without the answer", 2, engine.catalog.projectFilaments.size)
        assertTrue(engine.scene.objects.single().paint.color)

        press(R.string.filament_remove_last)
        waitFor("the question again", 15) { exists(question(title)) }
        pressInDialog(R.string.action_remove)
        waitFor("the filament to go", 60) { engine.busy == null && engine.catalog.projectFilaments.size == 1 }
        // (the engine goes on calling the cube painted: its triangles stay split where the stripe was)
        assertEquals("the stripe is printed with the filament of the cube again", listOf(1), engine.scene.objects.single().filaments)

        // a filament that nothing is printed with goes at once, as it always did
        press(R.string.filament_add)
        waitFor("a second filament", 60) { engine.busy == null && engine.catalog.projectFilaments.size == 2 }
        press(R.string.filament_remove_last)
        waitFor("the unused filament to go", 60) { engine.busy == null && engine.catalog.projectFilaments.size == 1 }
        assertFalse(exists(isDialog()))

        // an object that is printed with the last filament keeps it until the question is answered
        press(R.string.filament_add)
        waitFor("a second filament", 60) { engine.busy == null && engine.catalog.projectFilaments.size == 2 }
        openTab(R.string.tab_files)
        selectCube()
        press(text(R.string.filament_number, 2))
        waitFor("the cube in the second filament", 60) { engine.busy == null && engine.scene.objects.single().filament == 2 }
        openFilaments()
        press(R.string.filament_remove_last)
        waitFor("the question before the cube's filament goes", 15) { exists(question(title)) }
        assertEquals(2, engine.catalog.projectFilaments.size)
        pressInDialog(R.string.action_remove)
        waitFor("the filament to go", 60) { engine.busy == null && engine.catalog.projectFilaments.size == 1 }
        assertEquals(1, engine.scene.objects.single().filament)
    }
}
