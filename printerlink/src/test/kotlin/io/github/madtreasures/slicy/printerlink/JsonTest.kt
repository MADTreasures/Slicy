package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun lenientAccessorsAcceptNumbersAndStrings() {
        val o = TestData.parse("""{"a":"12","b":12,"c":"12.7","d":true,"e":"1","f":null,"g":"x","h":-3.9}""")
        assertEquals(12, o.int("a"))
        assertEquals(12, o.int("b"))
        assertEquals(12, o.int("c"))
        assertEquals(12.7, o.double("c")!!, 1e-9)
        assertEquals(true, o.bool("d"))
        assertEquals(true, o.bool("e"))
        assertNull(o.str("f"))
        assertNull(o.int("g"))
        assertNull(o.bool("g"))
        assertEquals(-3, o.int("h"))
        assertNull(o.int("missing"))
    }

    @Test
    fun mergeReplacesValuesAndArraysButMergesObjects() {
        val base = TestData.parse("""{"a":1,"o":{"x":1,"y":{"p":1,"q":2}},"list":[1,2,3],"keep":"k"}""")
        val patch = TestData.parse("""{"a":2,"o":{"y":{"q":3},"z":9},"list":[4],"new":true}""")
        val merged = mergeJson(base, patch)
        assertEquals(TestData.parse("""{"a":2,"o":{"x":1,"y":{"p":1,"q":3},"z":9},"list":[4],"keep":"k","new":true}"""), merged)
        // the inputs are not changed
        assertEquals(1, base.int("a"))
    }

    @Test
    fun mergeReplacesObjectByValueAndValueByObject() {
        val merged = mergeJson(TestData.parse("""{"a":{"x":1},"b":5}"""), TestData.parse("""{"a":7,"b":{"y":2}}"""))
        assertEquals(TestData.parse("""{"a":7,"b":{"y":2}}"""), merged)
    }

    @Test
    fun hexBitsOfLongBitFields() {
        // 60 bit value, as the newer printers send in "fun"
        val value = "4023FF18FFF9CB3"
        assertTrue(hexBit(value, 0))
        assertTrue(hexBit(value, 1))
        assertFalse(hexBit(value, 2))
        assertFalse(hexBit(value, 3))
        assertFalse(hexBit(value, 29))
        assertTrue(hexBit(value, 58))
        assertFalse(hexBit(value, 59))
        assertFalse(hexBit(value, 200))
        assertTrue(hexBit("1AFFF9CFF", 29))
        assertFalse(hexBit("18FFF9CFF", 29))
        assertFalse(hexBit(null, 0))
        assertFalse(hexBit("zz", 0))
        assertEquals(1, hexBits("2001004", 12, 2))
        assertEquals(0, hexBits("2000004", 12, 2))
        assertEquals(3, hexBits("2103", 0, 4))
        assertEquals(1, hexBits("2103", 8, 4))
    }
}
