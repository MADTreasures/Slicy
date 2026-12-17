package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.gl.GlRig
import io.github.madtreasures.slicy.gl.Mat4
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintColorJourneyTest : PaintJourney() {
    @Test
    fun aStrokeSurvivesEditingChangingThePrinterAndMovingTheObject() {
        GlRig.assumeAvailable()
        openCube()
        addColour()
        enter(PaintKind.COLOR)
        assertEquals(PaintTool.CIRCLE, paint.brush.tool)
        assertEquals(2, paint.brush.state)
        press(text(R.string.paint_filament, 1))
        assertEquals(1, paint.brush.state)
        press(text(R.string.paint_filament, 2))
        radius(2.0)
        rule.onNode(clickable(text(R.string.paint_undo))).assertIsNotEnabled()
        stripe("color")
        history(1)
        checks.assertEveryInfoOpens()
        val triangles = paint.surface.triangleCount
        assertTrue(triangles > 2)
        assertTrue(paint.session.modified)

        // All eleven touch samples belong to one edit. The redo stack survives recreation.
        press(R.string.paint_undo)
        history(0, 1)
        assertEquals(0, paint.surface.triangleCount)
        rebuild()
        history(0, 1)
        rule.onNode(clickable(text(R.string.paint_redo))).assertIsEnabled()
        press(R.string.paint_redo)
        history(1)
        assertEquals(triangles, paint.surface.triangleCount)
        done()
        assertTrue(engine.scene.objects.single().paint.color)
        assertEquals(setOf(1, 2), engine.scene.objects.single().filaments.toSet())

        // A discarded clear does not affect the saved colour.
        enter(PaintKind.COLOR)
        assertEquals(triangles, paint.surface.triangleCount)
        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        history(1)
        assertEquals(0, paint.surface.triangleCount)
        systemBack()
        assertShown(text(R.string.paint_discard_title))
        pressInDialog(R.string.paint_discard)
        waitFor("the original colour") { engine.busy == null && engine.paint == null }
        assertTrue(engine.scene.objects.single().paint.color)

        selectCube()
        press(R.string.plate_move)
        pressInDialog(R.string.plate_new)
        waitFor("the painted block on the new plate") { engine.busy == null && engine.scene.objects.single().plates == listOf(1) }
        assertTrue(engine.scene.objects.single().paint.color)
        press(text(R.string.plate_number, 2))
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        openTab(R.string.tab_profile)
        press(R.string.machine_title)
        press(R.string.machine_model)
        press("A1 mini")
        waitFor("the A1 mini") { engine.busy == null && engine.catalog.printerModelId == "N1" }
        assertTrue(engine.scene.objects.single().paint.color)
        assertEquals(2, engine.catalog.projectFilaments.size)

        openTab(R.string.tab_files)
        press(R.string.plate_slice)
        waitFor("the two-colour print", 900) { engine.busy == null && engine.slice != null }
        val outcome = engine.slice!!
        assertEquals(1, outcome.plateIndex)
        assertTrue(outcome.result.errors.toString(), outcome.result.printable)
        assertEquals(setOf(0, 1), outcome.result.filaments.filter { it.forObject }.map { it.index }.toSet())
        assertPrintedStripe()
        val colorByFilament = text(R.string.preview_color_by_filament)
        press(colorByFilament)
        rule.onNode(clickable(colorByFilament)).assertIsOn()
        press(colorByFilament)
        rule.onNode(clickable(colorByFilament)).assertIsOff()
    }

    private fun assertPrintedStripe() {
        // The tool paths use plate coordinates. Check the front wall in the original cube's space,
        // even if moving the object or changing printer turned it or shifted it to another corner.
        val inverse = checkNotNull(Mat4.invert(engine.scene.objects.single().instances.single().matrix))
        val paths = checkNotNull(engine.slice!!.toolpaths)
        val outerWall = 2 // libslic3r erExternalPerimeter
        var coloured = 0
        var plain = 0
        for (i in 0 until paths.vertexCount) {
            if (paths.roles[i].toInt() != outerWall) continue
            val xyz = Mat4.transform(inverse, paths.positions[i * 3], paths.positions[i * 3 + 1], paths.positions[i * 3 + 2])
            if (abs(xyz[1] + 10f) > 0.5f || abs(xyz[0]) > 10f) continue
            if (paths.filaments[i].toInt() == 1) {
                assertTrue("filament 2 outside the painted stripe: ${xyz.contentToString()}", abs(xyz[2]) < 4f && abs(xyz[0]) < 9f)
                coloured++
            } else if (abs(xyz[2]) > 5f) {
                assertEquals(0, paths.filaments[i].toInt())
                plain++
            }
        }
        assertTrue("$coloured orange outer wall points", coloured > 10)
        assertTrue("$plain green outer wall points", plain > 10)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintMarksJourneyTest : PaintJourney() {
    @Test
    fun eraseAndClearAffectOnlyTheKindBeingEdited() {
        GlRig.assumeAvailable()
        openCube()
        enter(PaintKind.SUPPORT)
        press(R.string.paint_sphere)
        assertEquals(PaintTool.SPHERE, paint.brush.tool)
        press(R.string.paint_block)
        radius(2.0)
        stripe("support")
        history(1)
        checks.assertEveryInfoOpens()
        val blocked = paint.surface.triangleCount
        assertEquals(setOf(PaintState.BLOCKER), states())

        radius(4.0)
        press(R.string.paint_erase)
        assertEquals(PaintState.NONE, paint.brush.state)
        stripe()
        history(2)
        assertEquals(0, paint.surface.triangleCount)
        press(R.string.paint_undo)
        history(1, 1)
        assertEquals(blocked, paint.surface.triangleCount)
        press(R.string.paint_clear)
        assertShown(text(R.string.paint_clear_title))
        pressInDialog(R.string.paint_clear)
        history(2)
        assertEquals(0, paint.surface.triangleCount)

        press(R.string.paint_enforce)
        press(R.string.paint_triangle)
        assertEquals(PaintTool.TRIANGLE, paint.brush.tool)
        stroke(listOf(front(5.0, 5.0)))
        history(3)
        assertEquals(1, paint.surface.triangleCount)
        assertEquals(setOf(PaintState.ENFORCER), states())
        done()
        assertTrue(engine.scene.objects.single().paint.support)
        assertEquals(1, engine.meshes.single().marks!!.triangleCount)

        enter(PaintKind.SEAM)
        assertEquals(0, paint.surface.triangleCount)
        radius(2.0)
        stripe("seam")
        history(1)
        checks.assertEveryInfoOpens()
        assertEquals(setOf(PaintState.ENFORCER), states())
        press(R.string.paint_block)
        stroke(listOf(front(-3.0, 16.0)))
        history(2)
        assertEquals(setOf(PaintState.ENFORCER, PaintState.BLOCKER), states())
        done()
        assertTrue(engine.scene.objects.single().paint.seam)
        assertTrue(engine.scene.objects.single().paint.support)
        val marked = engine.meshes.single().marks!!.triangleCount
        assertTrue(marked > 1)

        enter(PaintKind.SEAM)
        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        history(1)
        press(R.string.action_cancel)
        assertShown(text(R.string.paint_discard_title))
        pressInDialog(R.string.paint_discard)
        waitFor("both markings restored") { engine.paint == null && engine.busy == null }
        assertEquals(marked, engine.meshes.single().marks!!.triangleCount)
        enter(PaintKind.SEAM)
        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        history(1)
        done()
        assertFalse(engine.scene.objects.single().paint.seam)
        assertTrue(engine.scene.objects.single().paint.support)
        assertEquals(1, engine.meshes.single().marks!!.triangleCount)
    }

    private fun states(): Set<Int> =
        paint.surface.chunks.values.flatMap { chunk -> chunk.ranges.map { it.state } }.toSet()
}
