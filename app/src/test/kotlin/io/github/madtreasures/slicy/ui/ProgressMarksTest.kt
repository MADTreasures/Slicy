package io.github.madtreasures.slicy.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** How many marks of the progress bar are lit. */
class ProgressMarksTest {
    @Test
    fun noneBeforeTheStartAndAllOnlyAtTheEnd() {
        assertEquals(0, litMarks(0f, 50))
        assertEquals(0, litMarks(-0.5f, 50))
        assertEquals(0, litMarks(Float.NaN, 50))
        assertEquals(50, litMarks(1f, 50))
        assertEquals(50, litMarks(7f, 50))
        // a print that has begun shows it, and one that is not finished does not look finished
        assertEquals(1, litMarks(0.001f, 50))
        assertEquals(49, litMarks(0.999f, 50))
    }

    @Test
    fun inBetweenTheNearestMark() {
        assertEquals(34, litMarks(0.68f, 50))
        assertEquals(25, litMarks(0.5f, 50))
        assertEquals(68, litMarks(0.68f, 100))
        assertEquals(2, litMarks(0.5f, 4))
    }

    @Test
    fun barsWithoutRoomForMarks() {
        assertEquals(0, litMarks(0.5f, 0))
        assertEquals(0, litMarks(0.5f, -3))
        assertEquals(1, litMarks(0.5f, 1))
        assertEquals(1, litMarks(1f, 1))
    }
}
