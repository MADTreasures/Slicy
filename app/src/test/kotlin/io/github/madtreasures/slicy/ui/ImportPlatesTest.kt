package io.github.madtreasures.slicy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportPlatesTest {
    @Test
    fun keepingPlatesIsIndependentOfSettingsAndFilaments() {
        val keep = importPlateOptions(-1, 1.0, false, true)
        assertTrue(keep.keepPlates)
        assertEquals(0, keep.plate)
        assertFalse(keep.useFilaments)
        assertTrue(keep.useSettings)
        val combine = importPlateOptions(0, 1.0, true, false)
        assertFalse(combine.keepPlates)
        assertEquals(0, combine.plate)
        assertTrue(combine.useFilaments)
        assertFalse(combine.useSettings)
        val second = importPlateOptions(2, 1.0, true, true)
        assertEquals(2, second.plate)
        assertFalse(second.keepPlates)
        val inches = importPlateOptions(0, 25.4, true, true)
        assertEquals(25.4, inches.scale, 0.0)
        assertFalse(inches.keepPlates)
    }
}
