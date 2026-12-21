package io.github.madtreasures.slicy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the size dialog takes for a copy, in percent of the size in its file. */
class ScaleLimitsTest {
    private fun taken(text: String, current: Double): Boolean = parsePercent(text)?.let { it in scaleLimits(current) } == true

    @Test
    fun aCopyOfUsualSizeKeepsTheLimitsItAlwaysHad() {
        for (current in listOf(100.0, 10.0, 50.0, 1000.0)) {
            val limits = scaleLimits(current)
            assertEquals(1.0, limits.start, 0.0)
            assertEquals(10000.0, limits.endInclusive, 0.0)
        }
        assertTrue(taken("1", 100.0))
        assertTrue(taken("10000", 100.0))
        assertTrue(taken("33,3", 100.0))
        assertFalse(taken("0.9", 100.0))
        assertFalse(taken("10001", 100.0))
        assertFalse(taken("0", 100.0))
        assertFalse(taken("-50", 100.0))
    }

    /** The factor 1000 of the import stays with the copy: the dialog opens with 100000 %. */
    @Test
    fun aModelConvertedFromMetresCanKeepItsSizeGrowAndShrink() {
        assertTrue("the value that the dialog opens with", taken("100000", 100000.0))
        assertTrue("ten percent larger", taken("110000", 100000.0))
        assertTrue("twice the size", taken("200000", 100000.0))
        assertTrue("half the size", taken("50000", 100000.0))
        assertTrue("down to what any copy can have", taken("1", 100000.0))
        assertFalse(taken("0", 100000.0))
        assertFalse("two noughts too many", taken("10000000", 100000.0))
    }

    @Test
    fun aModelConvertedFromInchesCanGrowTenfold() {
        assertTrue(taken("2540", 2540.0))
        assertTrue(taken("25400", 2540.0))
        assertFalse(taken("25401", 2540.0))
    }

    /** A project file can hold a copy that is smaller than the usual limit. */
    @Test
    fun aCopyBelowTheUsualLimitCanKeepItsSize() {
        assertTrue(taken("0.5", 0.5))
        assertTrue(taken("0,05", 0.5))
        assertFalse(taken("0.04", 0.5))
        assertTrue(taken("10000", 0.5))
    }

    /** Near a limit the room is the same as far beyond it: a tenth and ten times of what the copy has. */
    @Test
    fun theLimitsGiveWayBeforeTheCopyReachesThem() {
        assertEquals(0.1, scaleLimits(1.0).start, 1e-9)
        assertEquals(0.5, scaleLimits(5.0).start, 1e-9)
        assertEquals(10000.0, scaleLimits(5.0).endInclusive, 0.0)
        assertEquals(50000.0, scaleLimits(5000.0).endInclusive, 0.0)
        assertEquals(1.0, scaleLimits(5000.0).start, 0.0)
    }

    @Test
    fun whatIsNoNumberIsNotTaken() {
        for (text in listOf("", "abc", "12 %", "1.2.3", "NaN", "Infinity")) assertFalse(text, taken(text, 100.0))
        assertNull(parsePercent(""))
        assertEquals(12.5, parsePercent("12,5")!!, 0.0)
        assertEquals(12.5, parsePercent("12.5")!!, 0.0)
    }

    /** A size that is no size (the engine never reports one) leaves the usual limits. */
    @Test
    fun aBrokenSizeLeavesTheUsualLimits() {
        for (current in listOf(0.0, -100.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val limits = scaleLimits(current)
            assertEquals(1.0, limits.start, 0.0)
            assertEquals(10000.0, limits.endInclusive, 0.0)
        }
    }
}
