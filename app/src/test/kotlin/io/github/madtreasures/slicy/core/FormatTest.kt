package io.github.madtreasures.slicy.core

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class FormatTest {
    private lateinit var saved: Locale

    @Before
    fun english() {
        saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After
    fun restore() {
        Locale.setDefault(saved)
    }

    @Test
    fun durations() {
        assertEquals("0 s", Format.duration(-5))
        assertEquals("45 s", Format.duration(45))
        assertEquals("2 min", Format.duration(125))
        assertEquals("1 h 23 min", Format.duration(3600 + 23 * 60 + 59))
        assertEquals("1 d 2 h", Format.duration(26 * 3600L + 120))
        assertEquals("1 h 30 min", Format.minutes(90))
    }

    @Test
    fun amounts() {
        assertEquals("12.3 g", Format.grams(12.34))
        assertEquals("1.23 kg", Format.grams(1234.0))
        assertEquals("4.57 m", Format.meters(4.567))
        assertEquals("12", Format.mm(12.0))
        assertEquals("12.5", Format.mm(12.54))
        assertEquals("0", Format.mm(0.04))
        assertEquals("1,234,567", Format.number(1234567))
        assertEquals("512 B", Format.fileSize(512))
        assertEquals("2 kB", Format.fileSize(2048))
        assertEquals("5.0 MB", Format.fileSize(5L * 1024 * 1024))
    }

    @Test
    fun amountsFollowTheLanguage() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("12,3 g", Format.grams(12.34))
        assertEquals("12,5", Format.mm(12.54))
        assertEquals("1.234.567", Format.number(1234567))
    }

    @Test
    fun colours() {
        assertEquals(0xFFFF8000.toInt(), Format.parseColor("#FF8000"))
        assertEquals(0xFFFF8000.toInt(), Format.parseColor(" ff8000FF "))
        for (bad in listOf(null, "", "abc", "#GGGGGG", "#12")) assertEquals(0xFF808080.toInt(), Format.parseColor(bad))
        assertEquals("#00FF7F", Format.colorToHex(0xFF00FF7F.toInt()))
        assertEquals("#000000", Format.colorToHex(0))
        // also where the language writes digits differently
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))
        assertEquals("#00FF7F", Format.colorToHex(0x8000FF7F.toInt()))
    }
}
