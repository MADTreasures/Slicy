package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintQueueTest {
    private val brush = Brush(PaintTool.CIRCLE, 1.0, 2)
    private fun ray(x: Int) = Ray(Vec3(x.toDouble(), 0.0, 10.0), Vec3(0.0, 0.0, -1.0))

    private fun options(kind: PaintKind, vararg tools: PaintTool) = checkNotNull(
        PaintSessionInfo.parse(
            """{"kind":"${kind.key}","max_state":2,"radius_min":0.05,"radius_max":8.0,
                "tools":[${tools.joinToString { it.id.toString() }}]}""",
        ),
    )

    @Test
    fun theInitialBrushUsesAnotherFilamentOrAnEnforcer() {
        fun session(kind: PaintKind, max: Int = 2) =
            checkNotNull(PaintSessionInfo.parse("""{"kind":"${kind.key}","max_state":$max}"""))
        assertEquals(brush, session(PaintKind.COLOR).initialBrush(1))
        assertEquals(1, session(PaintKind.COLOR, 4).initialBrush(3).state)
        assertEquals(1, session(PaintKind.COLOR, 1).initialBrush(1).state)
        for (kind in listOf(PaintKind.SEAM, PaintKind.SUPPORT)) {
            assertEquals(brush.copy(state = PaintState.ENFORCER), session(kind).initialBrush(1))
        }
    }

    @Test
    fun extraToolsFollowTheSessionAndTheBucketSettingSurvivesAChangeOfShape() {
        val color = options(PaintKind.COLOR, PaintTool.CIRCLE, PaintTool.BUCKET_FILL, PaintTool.HEIGHT_RANGE)
        val support = options(PaintKind.SUPPORT, PaintTool.CIRCLE, PaintTool.SMART_FILL)
        val seam = options(PaintKind.SEAM, PaintTool.CIRCLE, PaintTool.SPHERE)
        val bucket = brush.copy(tool = PaintTool.BUCKET_FILL, fillAngle = Brush.SAME_COLOR)
        val smart = brush.copy(tool = PaintTool.SMART_FILL, fillAngle = 22.0, overhangAngle = 90.0)
        val band = brush.copy(tool = PaintTool.HEIGHT_RANGE, height = Brush.HEIGHT_MAX)
        assertEquals(bucket, color.checkedBrush(bucket))
        assertEquals(Brush.SAME_COLOR, color.checkedBrush(bucket.copy(tool = PaintTool.CIRCLE))!!.fillAngle, 0.0)
        assertEquals(band, color.checkedBrush(band))
        assertEquals(smart, support.checkedBrush(smart))
        assertNull(support.checkedBrush(bucket))
        assertNull(support.checkedBrush(band))
        assertNull(color.checkedBrush(smart))
        assertNull(color.checkedBrush(brush.copy(overhangAngle = 22.0)))
        assertNull(seam.checkedBrush(smart))
        assertNull(seam.checkedBrush(bucket))
        for (session in listOf(color, support, seam)) {
            val triangle = brush.copy(tool = PaintTool.TRIANGLE, state = PaintState.NONE)
            assertEquals(triangle, session.checkedBrush(triangle))
        }
    }

    @Test
    fun invalidAndNonFiniteOptionsNeverReachTheEngine() {
        val session = options(PaintKind.SUPPORT, PaintTool.CIRCLE, PaintTool.SMART_FILL)
        val smart = brush.copy(tool = PaintTool.SMART_FILL)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, 91.0)) {
            assertNull(session.checkedBrush(smart.copy(overhangAngle = bad)))
            assertNull(session.checkedBrush(smart.copy(fillAngle = bad)))
            assertNull(session.checkedBrush(smart.copy(height = bad)))
        }
        assertNull(session.checkedBrush(brush.copy(radius = Double.NaN)))
        assertNull(session.checkedBrush(brush.copy(state = -1)))
        assertNull(session.checkedBrush(brush.copy(state = 3)))
        assertEquals(session.radiusMax, session.checkedBrush(brush.copy(radius = 12.0))!!.radius, 0.0)
    }

    @Test
    fun aHeightBandOrGapFillKeepsItsPositionBetweenTouchEdits() {
        val queue = PaintQueue()
        val first = PaintEdit.Samples(listOf(ray(1)), brush, start = true, end = false)
        val last = PaintEdit.Samples(listOf(ray(2)), brush, start = false, end = true)
        val band = PaintEdit.HeightRange(19.0, brush.copy(tool = PaintTool.HEIGHT_RANGE, height = 2.4))
        val gap = PaintEdit.FillGaps(1.2)
        val edits = listOf(first, band, last, first, gap, last)
        edits.forEach(queue::add)
        assertEquals(edits, List(edits.size) { queue.take() })
    }

    @Test
    fun delayedFramesAreBatchedIncludingTheFinalEmptyUpEvent() {
        val queue = PaintQueue()
        queue.add(PaintEdit.Samples(listOf(ray(0)), brush, start = true, end = false))
        queue.add(PaintEdit.Samples(listOf(ray(1), ray(2)), brush, start = false, end = false))
        queue.add(PaintEdit.Samples(emptyList(), brush, start = false, end = true))
        assertEquals(PaintEdit.Samples(List(3, ::ray), brush, start = true, end = true), queue.take())
        assertFalse(queue.hasEdits())
    }

    @Test
    fun noJoiningAcrossGesturesBrushChangesOrHistoryOperations() {
        val queue = PaintQueue()
        val first = PaintEdit.Samples(listOf(ray(1)), brush, start = true, end = false)
        val second = PaintEdit.Samples(listOf(ray(2)), brush, start = true, end = false)
        val eraser = PaintEdit.Samples(listOf(ray(3)), brush.copy(state = PaintState.NONE), start = false, end = false)
        val last = eraser.copy(rays = listOf(ray(4)), end = true)
        val edits = listOf(first, second, eraser, PaintEdit.Undo, PaintEdit.Redo, PaintEdit.Clear, last)
        edits.forEach(queue::add)
        for (expected in edits) assertEquals(expected, queue.take())
        assertFalse(queue.hasEdits())
    }

    @Test
    fun splittingLongInputRetainsEachSampleExactlyOnceAndOnlyOneDownAndUp() {
        val queue = PaintQueue()
        val rays = List(PaintQueue.MAX_BATCH * 2 + 1, ::ray)
        queue.add(PaintEdit.Samples(rays, brush, start = true, end = true))
        val batches = buildList {
            while (queue.hasEdits()) add(queue.take() as PaintEdit.Samples)
        }
        assertEquals(rays, batches.flatMap { it.rays })
        assertTrue(batches.all { it.rays.size <= PaintQueue.MAX_BATCH })
        assertEquals(listOf(true, false, false), batches.map { it.start })
        assertEquals(listOf(false, false, true), batches.map { it.end })
    }
}
