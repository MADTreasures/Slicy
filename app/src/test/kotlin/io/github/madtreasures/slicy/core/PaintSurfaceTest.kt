package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.PaintData
import io.github.madtreasures.slicy.engine.PaintKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintSurfaceTest {
    /** Deliberately sparse chunk ids. The second chunk contains two states sharing vertices. */
    private fun full() = PaintData(
        revision = 7,
        full = true,
        chunks = intArrayOf(3, 0, 3, 19, 3, 4),
        positions = FloatArray(21) { it.toFloat() },
        indices = intArrayOf(0, 2, 1, 3, 4, 5, 6, 5, 4),
        ranges = intArrayOf(3, 0, 1, 0, 3, 19, 0, 1, 3, 3, 19, 0, 2, 6, 3),
    )

    @Test
    fun chunksUseLocalVerticesAndLocalIndexOffsetsWithoutKeepingTheTransferArrays() {
        val data = full()
        val surface = PaintSurface().updated(data)
        data.positions.fill(-1f)
        data.indices.fill(-1)
        assertEquals(7, surface.revision)
        assertEquals(3, surface.triangleCount)
        assertEquals(setOf(3, 19), surface.chunks.keys)
        val second = surface.chunks.getValue(19)
        assertArrayEquals(FloatArray(12) { it + 9f }, second.positions, 0f)
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 2, 1), second.indices)
        assertEquals(listOf(0, 3), second.ranges.map { it.first })
        assertEquals(listOf(1, 2), second.ranges.map { it.state })
        assertTrue(second.ranges.all { it.kind == PaintKind.COLOR && it.count == 3 })
    }

    @Test
    fun onlyChangedChunksAreReplacedAndOnlyListedEmptyOnesAreErased() {
        val before = PaintSurface().updated(full())
        val changed = before.updated(
            PaintData(
                8, false, intArrayOf(19, 0, 3), FloatArray(9) { 8f },
                intArrayOf(2, 0, 1), intArrayOf(19, 0, 4, 0, 3),
            ),
        )
        assertSame(before.chunks[3], changed.chunks[3])
        assertNotSame(before.chunks[19], changed.chunks[19])
        assertEquals(3, before.triangleCount)
        assertEquals(2, changed.triangleCount)
        assertEquals(4, changed.chunks.getValue(19).ranges.single().state)
        val erased = changed.updated(empty(9, chunks = intArrayOf(3, 0, 0)))
        assertFalse(3 in erased.chunks)
        assertSame(changed.chunks[19], erased.chunks[19])
        assertEquals(1, erased.triangleCount)
        assertSame(erased, erased.updated(empty(9)))
        assertSame(erased, erased.updated(empty(8, chunks = intArrayOf(19, 0, 0))))
        val clear = erased.updated(empty(10, full = true))
        assertEquals(0, clear.triangleCount)
        assertTrue(clear.chunks.isEmpty())
        assertEquals(10, clear.revision)
    }

    @Test
    fun marksDiscardBakedColorsAndKeepSupportAndSeamRangesOfTheSamePart() {
        val data = PaintData(
            revision = 12,
            full = true,
            chunks = intArrayOf(0, 0, 3, 1, 3, 9),
            positions = FloatArray(36) { it.toFloat() },
            indices = IntArray(12) { it },
            ranges = intArrayOf(0, 0, 1, 0, 3, 1, 0, 2, 3, 3, 1, 1, 1, 6, 3, 1, 2, 2, 9, 3),
        )
        val marks = PaintSurface().updated(data, includeColors = false)
        assertEquals(setOf(1), marks.chunks.keys)
        val chunk = marks.chunks.getValue(1)
        assertArrayEquals(FloatArray(18) { it + 18f }, chunk.positions, 0f)
        assertArrayEquals(IntArray(6) { it }, chunk.indices)
        assertEquals(2, marks.triangleCount)
        assertEquals(listOf(PaintKind.SUPPORT, PaintKind.SEAM), chunk.ranges.map { it.kind })
        assertEquals(listOf(0, 3), chunk.ranges.map { it.first })
        assertEquals(listOf(1, 2), chunk.ranges.map { it.state })
    }

    private fun empty(revision: Int, full: Boolean = false, chunks: IntArray = IntArray(0)) =
        PaintData(revision, full, chunks, FloatArray(0), IntArray(0), IntArray(0))
}
