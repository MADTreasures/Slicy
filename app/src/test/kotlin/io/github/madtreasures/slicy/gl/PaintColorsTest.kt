package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import org.junit.Assert.assertEquals
import org.junit.Test

class PaintColorsTest {
    @Test
    fun colorStatesUseOneBasedFilamentsWithTheSameTintAsTheBaseMesh() {
        val filaments = intArrayOf(0xFFDDEEFF.toInt(), 0xFF223344.toInt(), 0xFF6789AB.toInt())
        for ((index, value) in filaments.withIndex()) {
            assertEquals(Palette.mix(value, 0xFF808080.toInt(), 0.12f), PaintColors.of(PaintKind.COLOR, index + 1, filaments))
        }
    }

    @Test
    fun marksMatchTheToolSwatchesEvenWhenTheObjectHasNoFilamentColors() {
        val colors = listOf(PaintKind.SUPPORT, PaintKind.SEAM).flatMap { kind ->
            listOf(PaintState.ENFORCER, PaintState.BLOCKER).map { PaintColors.of(kind, it, IntArray(0)) }
        }
        assertEquals(
            listOf(PaintColors.SUPPORT_ENFORCER, PaintColors.SUPPORT_BLOCKER, PaintColors.SEAM_ENFORCER, PaintColors.SEAM_BLOCKER),
            colors,
        )
        assertEquals(4, colors.distinct().size)
    }
}
