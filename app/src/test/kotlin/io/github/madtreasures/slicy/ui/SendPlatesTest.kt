package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.NozzleGrouping
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ScenePlate
import io.github.madtreasures.slicy.engine.SliceNozzle
import io.github.madtreasures.slicy.engine.SliceResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SendPlatesTest {
    private val file = File("plates.gcode.3mf")
    private val nozzle = SliceNozzle("0.4", 0, 1, 0)
    private val grouping = NozzleGrouping(listOf(nozzle), mapOf(0 to listOf(nozzle)), listOf(0), false)
    private val scene = Scene(
        Bed.DEFAULT, emptyList(), true, emptyList(), 0, null,
        plates = List(4) { ScenePlate(it, "", 1, 1, emptyList(), true, null, it != 2) },
        currentPlate = 1,
    )

    private fun plate(index: Int, printable: Boolean = true, size: Long = 500L): SliceOutcome {
        val result = SliceResult.parse("{}").copy(
            size = size,
            printable = printable,
            weightGrams = 1.0 + index,
            timeSeconds = (index + 1) * 100L,
            nozzleGrouping = if (index == 1) grouping else null,
        )
        return SliceOutcome(result, null, file, "Plates", 7L, index)
    }

    private val slices = mapOf(0 to plate(0), 1 to plate(1), 3 to plate(3, printable = false))
    private val state = EngineState(scene = scene, slices = slices, slice = slices[1])

    @Test
    fun selectingAnExportedPlateChangesTheEstimateAndNotTheArchive() {
        val current = checkNotNull(SendJob.of(state))
        val first = checkNotNull(SendJob.of(state, 0))
        assertEquals(2, current.plate)
        assertEquals(2, current.details.plate)
        assertEquals(200L, current.details.estimate.timeSeconds)
        assertEquals(grouping, current.details.estimate.nozzleGrouping)
        assertEquals(1, first.plate)
        assertEquals(1, first.details.plate)
        assertEquals(1.0, first.weightGrams, 0.0)
        assertNull(first.details.estimate.nozzleGrouping)
        assertNotEquals(first.key, current.key)
        assertSame(current.file, first.file)
    }

    @Test
    fun onlyPrintablePlatesInTheExportAreSelectable() {
        assertTrue(SendJob.selectable(state, 1))
        assertEquals(1, SendJob.selectedPlate(state, 1))
        assertEquals(0, SendJob.selectedPlate(state, 0))
        for (i in listOf(-1, 2, 3, 4)) {
            assertFalse(SendJob.selectable(state, i))
            assertNull(SendJob.of(state, i))
            assertEquals(1, SendJob.selectedPlate(state, i))
        }
        val incomplete = state.copy(slices = slices + (1 to plate(1, size = 0)))
        assertEquals(0, SendJob.selectedPlate(incomplete, 1))
        assertNull(SendJob.selectedPlate(incomplete.copy(slices = emptyMap()), 1))
    }

    @Test
    fun aSinglePlateStillUsesTheCurrentSlice() {
        val single = EngineState(slice = plate(0))
        val job = checkNotNull(SendJob.of(single))
        assertEquals(1, job.plate)
        assertSame(file, job.file)
        assertNull(SendJob.of(single, 1))
    }
}
