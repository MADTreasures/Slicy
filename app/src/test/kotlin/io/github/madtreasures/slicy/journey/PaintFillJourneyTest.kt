package io.github.madtreasures.slicy.journey

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Vec3
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Check the actual triangles returned by the engine, in the cube's local coordinates (±10 mm). */
abstract class PaintFillJourney : PaintJourney() {
    protected fun area(state: Int, y: ClosedRange<Double>? = null, z: ClosedRange<Double>? = null): Double {
        var area = 0.0
        for (chunk in paint.surface.chunks.values) {
            fun vertex(index: Int): Vec3 {
                val at = chunk.indices[index] * 3
                val p = chunk.positions
                val point = Vec3(p[at].toDouble(), p[at + 1].toDouble(), p[at + 2].toDouble())
                if (y != null) assertTrue("$point outside y=$y", point.y in y)
                if (z != null) assertTrue("$point outside z=$z", point.z in z)
                return point
            }
            for (range in chunk.ranges) {
                assertEquals(paint.session.kind, range.kind)
                if (range.state != state) continue
                for (i in range.first until range.first + range.count step 3) {
                    val a = vertex(i)
                    val b = vertex(i + 1)
                    val c = vertex(i + 2)
                    val nx = (b.y - a.y) * (c.z - a.z) - (b.z - a.z) * (c.y - a.y)
                    val ny = (b.z - a.z) * (c.x - a.x) - (b.x - a.x) * (c.z - a.z)
                    val nz = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
                    area += sqrt(nx * nx + ny * ny + nz * nz) / 2
                }
            }
        }
        return area
    }

    protected fun slider(id: Int, value: Float) {
        rule.onNode(hasContentDescription(text(id)) and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        idle()
    }

    protected fun top() = Vec3(front(0.0, 10.0).x, front(0.0, 10.0).y + 10, 20.0)

    protected fun undoRedo(steps: Int, undone: () -> Unit) {
        history(steps)
        val count = paint.surface.triangleCount
        press(R.string.paint_undo)
        history(steps - 1, 1)
        undone()
        press(R.string.paint_redo)
        history(steps)
        assertEquals(count, paint.surface.triangleCount)
    }

    protected fun fillFront(toolLabel: Int, tool: PaintTool, state: Int) {
        press(R.string.paint_more)
        pressInDialog(toolLabel)
        rule.onNode(clickable(text(R.string.paint_fill_gaps))).assertIsNotEnabled()
        slider(R.string.paint_fill_angle, 35f)
        shot("angle")
        pressInDialog(R.string.action_ok)
        assertEquals(tool, paint.brush.tool)
        assertEquals(35.0, paint.brush.fillAngle, 0.001)
        stroke(listOf(front(2.0, 7.0)))
        undoRedo(1) { assertEquals(0, paint.surface.triangleCount) }
        frontOnly(state)
    }

    private fun frontOnly(state: Int) {
        assertEquals(2, paint.surface.triangleCount)
        assertEquals(400.0, area(state, y = -10.0..-10.0), 0.001)
    }

    /** Cut out a small circle or change its state. Both should take the surrounding paint. */
    protected fun fillGap(centreAction: Int, surroundingState: Int) {
        press(R.string.paint_sphere)
        radius(0.6)
        press(centreAction)
        stroke(listOf(front(0.0, 10.0)))
        history(2)
        val remaining = area(surroundingState)
        val gap = 400.0 - remaining
        assertTrue("a small gap of $gap mm²", gap in 0.5..1.5)
        val support = paint.session.kind == PaintKind.SUPPORT
        if (support) assertEquals(gap, area(PaintState.BLOCKER), 0.001)
        press(R.string.paint_more)
        slider(R.string.paint_gap_area, 2f)
        pressInDialog(R.string.paint_fill_gaps)
        undoRedo(3) {
            assertEquals(remaining, area(surroundingState), 0.001)
            if (support) assertEquals(gap, area(PaintState.BLOCKER), 0.001)
        }
        frontOnly(surroundingState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintColorFillJourneyTest : PaintFillJourney() {
    @Test
    fun bucketFillSmallGapsAndHeightBandsFromTouchAndTypedHeight() {
        openCube()
        addColour()
        enter(PaintKind.COLOR)
        fillFront(R.string.paint_bucket, PaintTool.BUCKET_FILL, 2)
        fillGap(R.string.paint_erase, 2)

        // The unpainted region touches five sides. Ignore edges while preserving the orange face.
        press(text(R.string.paint_filament, 1))
        press(R.string.paint_more)
        pressInDialog(R.string.paint_bucket)
        pressInDialog(R.string.paint_same_color)
        pressInDialog(R.string.action_ok)
        assertEquals(Brush.SAME_COLOR, paint.brush.fillAngle, 0.0)
        stroke(listOf(top()))
        undoRedo(4) {
            assertEquals(0.0, area(1), 0.0)
            assertEquals(400.0, area(2), 0.001)
        }
        assertEquals(12, paint.surface.triangleCount)
        assertEquals(2000.0, area(1), 0.001)
        assertEquals(400.0, area(2, y = -10.0..-10.0), 0.001)

        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        history(5)
        press(text(R.string.paint_filament, 2))
        press(R.string.paint_more)
        pressInDialog(R.string.paint_height_range)
        slider(R.string.paint_height, 2f)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("5")
        shot("height")
        pressInDialog(R.string.paint_apply_height)
        undoRedo(6) { assertEquals(0, paint.surface.triangleCount) }
        // Four faces, each 20 mm wide and 2 mm high, at plate heights 5 to 7 mm.
        assertEquals(160.0, area(2, z = -5.05..-2.95), 4.0)

        press(text(R.string.paint_filament, 1))
        press(R.string.paint_more)
        pressInDialog(R.string.paint_height_range)
        slider(R.string.paint_height, 1f)
        pressInDialog(R.string.action_ok)
        assertEquals(PaintTool.HEIGHT_RANGE, paint.brush.tool)
        assertEquals(1.0, paint.brush.height, 0.001)
        // This time drag from 12 to 14 mm. The band extends 1 mm past the highest sample.
        stroke((12..14).map { front(0.0, it.toDouble()) })
        undoRedo(7) {
            assertEquals(0.0, area(1), 0.0)
            assertEquals(160.0, area(2), 4.0)
        }
        assertEquals(240.0, area(1, z = 1.95..5.05), 6.0)
        assertEquals(160.0, area(2, z = -5.05..-2.95), 4.0)
        done()
        assertTrue(engine.scene.objects.single().paint.color)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintSupportFillJourneyTest : PaintFillJourney() {
    @Test
    fun smartFillStopsAtTheFaceEdgesAndGapFillReplacesAnIsolatedBlocker() {
        openCube()
        enter(PaintKind.SUPPORT)
        fillFront(R.string.paint_smart, PaintTool.SMART_FILL, PaintState.ENFORCER)
        fillGap(R.string.paint_block, PaintState.ENFORCER)

        // A 45° overhang filter rejects the upward-facing top, even with smart fill selected.
        press(R.string.paint_more)
        pressInDialog(R.string.paint_smart)
        pressInDialog(R.string.paint_overhangs)
        slider(R.string.paint_overhang_angle, 45f)
        pressInDialog(R.string.action_ok)
        assertEquals(45.0, paint.brush.overhangAngle, 0.001)
        assertEquals(PaintState.BLOCKER, paint.brush.state)
        stroke(listOf(top()))
        history(3)
        assertEquals(0.0, area(PaintState.BLOCKER), 0.0)
        assertEquals(400.0, area(PaintState.ENFORCER, y = -10.0..-10.0), 0.001)
        done()
        assertTrue(engine.scene.objects.single().paint.support)
    }
}
