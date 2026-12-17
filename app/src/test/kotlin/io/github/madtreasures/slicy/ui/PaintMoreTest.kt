package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaintMoreTest {
    @Test
    fun offerRegionToolsReportedByTheSession() {
        val colour = checkNotNull(PaintSessionInfo.parse("""{"kind":"color","tools":[0,1,2,5,4],"gap_fill":true}"""))
        val support = checkNotNull(PaintSessionInfo.parse("""{"kind":"support","tools":[0,1,3],"gap_fill":true}"""))
        val seam = checkNotNull(PaintSessionInfo.parse("""{"kind":"seam","tools":[0,1]}"""))
        assertEquals(listOf(R.string.paint_height_range, R.string.paint_bucket), colour.tools.mapNotNull { it.regionLabel })
        assertEquals(listOf(R.string.paint_smart), support.tools.mapNotNull { it.regionLabel })
        assertTrue(colour.hasMore)
        assertTrue(support.hasMore)
        assertFalse(seam.hasMore)
    }

    @Test
    fun overhangsUseAnEditedValueThenTheNativeThresholdOrTheFallback() {
        val brush = Brush(PaintTool.CIRCLE, 1.0, 1)
        val on = checkNotNull(PaintSessionInfo.parse("""{"kind":"support","overhang_angle":33}"""))
        val off = checkNotNull(PaintSessionInfo.parse("""{"kind":"support","overhang_angle":0}"""))
        assertEquals(33.0, on.initialOverhang(brush), 0.0)
        assertEquals(62.0, on.initialOverhang(brush.copy(overhangAngle = 62.0)), 0.0)
        assertEquals(45.0, off.initialOverhang(brush), 0.0)
    }

    @Test
    fun aBandMustTouchTheSelectedCopyAtPlateHeight() {
        val range = 4.0..16.0
        assertEquals(4.25, paintBottom(" 4,25 ", 0.5, range))
        assertEquals(3.5, paintBottom("3.5", 0.5, range))
        assertEquals(16.0, paintBottom("16", 1.0, range))
        for (invalid in listOf("", "NaN", "Infinity", "1e400", "4,,1", "3.4", "16.1")) {
            assertNull(invalid, paintBottom(invalid, 0.5, range))
        }
    }
}
