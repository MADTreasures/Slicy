package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintData
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.gl.PaintColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintToolsTest {
    private fun session(
        undo: Boolean = false,
        redo: Boolean = false,
        modified: Boolean = false,
        stroke: Boolean = false,
    ) = checkNotNull(
        PaintSessionInfo.parse(
            """{"kind":"color","radius_min":0.05,"radius_max":8,"max_state":3,
                "can_undo":$undo,"can_redo":$redo,"modified":$modified,"stroke":$stroke}""",
        ),
    )

    @Test
    fun shapeLabelsAndRadiusUseTheEnginesUnits() {
        assertEquals(
            listOf(PaintTool.CIRCLE to R.string.paint_circle, PaintTool.SPHERE to R.string.paint_sphere, PaintTool.TRIANGLE to R.string.paint_triangle),
            paintShapes,
        )
        val info = session()
        assertEquals(0.05, info.brushRadius(0f), 0.0001)
        assertEquals(0.1, info.brushRadius(0.09f), 0.0001)
        assertEquals(5.25, info.brushRadius(5.26f), 0.0001)
        assertEquals(8.0, info.brushRadius(10f), 0.0001)
    }

    @Test
    fun differentFilamentsKeepTheirNumbersEvenWhenColoursMatch() {
        val colors = intArrayOf(0xFF112233.toInt(), 0xFF112233.toInt(), 0xFFDDFF55.toInt())
        val choices = paintChoices(PaintKind.COLOR, colors)
        assertEquals(listOf(1, 2, 3), choices.map { it.state })
        assertEquals(colors.toList(), choices.map { it.color })
        assertTrue(choices.all { it.label == R.string.paint_filament })
    }

    @Test
    fun enforcersAndBlockersMatchTheMarksOnTheObject() {
        for (kind in listOf(PaintKind.SUPPORT, PaintKind.SEAM)) {
            val choices = paintChoices(kind, intArrayOf())
            assertEquals(listOf(PaintState.ENFORCER, PaintState.BLOCKER), choices.map { it.state })
            assertEquals(listOf(R.string.paint_enforce, R.string.paint_block), choices.map { it.label })
            assertEquals(
                if (kind == PaintKind.SUPPORT) listOf(PaintColors.SUPPORT_ENFORCER, PaintColors.SUPPORT_BLOCKER)
                else listOf(PaintColors.SEAM_ENFORCER, PaintColors.SEAM_BLOCKER),
                choices.map { it.color },
            )
        }
    }

    @Test
    fun undoRedoClearAndDiscardFollowTheSessionAndPendingWork() {
        val marks = PaintSurface().updated(
            PaintData(
                1, true, intArrayOf(0, 0, 3), FloatArray(9), intArrayOf(0, 1, 2),
                intArrayOf(0, PaintKind.COLOR.id, 2, 0, 3),
            ),
        )
        val paint = Painting(session(), 0, Brush(PaintTool.CIRCLE, 1.0, 2), marks)
        val existing = PaintActions(paint)
        assertTrue(existing.clear)
        assertFalse(existing.undo)
        assertFalse(existing.redo)
        assertFalse(existing.confirmDiscard)

        val changed = PaintActions(paint.copy(session = session(undo = true, modified = true)))
        assertTrue(changed.undo)
        assertFalse(changed.redo)
        assertTrue(changed.confirmDiscard)
        val undone = PaintActions(paint.copy(session = session(redo = true)))
        assertTrue(undone.redo)
        assertFalse(undone.confirmDiscard)
        assertFalse(PaintActions(paint.copy(surface = PaintSurface())).clear)

        for (inFlight in listOf(paint.copy(pending = true), paint.copy(session = session(undo = true, stroke = true)))) {
            val actions = PaintActions(inFlight)
            assertTrue(actions.confirmDiscard)
            assertFalse(actions.undo)
            assertFalse(actions.redo)
            assertFalse(actions.clear)
        }
    }
}
