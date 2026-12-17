package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ToolpathData
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateResultsTest {
    private val output = File("job.gcode.3mf")

    private fun paths(height: Float) = ToolpathData(
        FloatArray(0), ByteArray(0), ByteArray(0), IntArray(0), intArrayOf(0), floatArrayOf(height),
    )

    @Test
    fun selectionUsesGlobalIndicesButOnlyForCopiesOnTheCurrentPlate() {
        val state = EngineState(
            scene = Scene.parse(
                """{"current_plate":1,"objects":[
                    {"index":0,"instances":[{"index":0,"plate":0}]},
                    {"index":1,"instances":[{"index":0,"plate":0},{"index":1,"plate":1},{"index":2,"plate":1}]}
                ]}""",
            ),
        )
        assertEquals(-1, state.selectCopy(0, 0).selectedObject)
        val selected = state.selectCopy(1, 0)
        assertEquals(1, selected.selectedObject)
        assertEquals(1, selected.selectedInstance)
        assertEquals(2, selected.selectCopy(1, 2).selectedInstance)
        assertEquals(1, selected.selectCopy(1, 99).selectedInstance)
        assertEquals(-1, selected.selectCopy(-1, 0).selectedObject)
    }

    @Test
    fun emptyPlateGivesWayToTheFirstResultButAFailedPlateStaysSelected() {
        fun scene(index: Int) = Scene.parse(
            """{"current_plate":$index,"plates":[
                {"index":0,"instances":1,"slice_error":{"code":"validation","message":"too tall"}},
                {"index":1,"instances":1,"sliced":true,"summary":{"printable":true}},
                {"index":2,"instances":0}
            ]}""",
        )
        assertEquals(0, scene(0).plateAfterSliceAll())
        assertEquals(1, scene(1).plateAfterSliceAll())
        assertEquals(1, scene(2).plateAfterSliceAll())
        assertEquals(0, Scene.EMPTY.plateAfterSliceAll())
    }

    @Test
    fun switchingPreviewsKeepsOnlyTheNewPathsAndReusesHeightsEvenWhenPlatesAreRenumbered() {
        fun scene(index: Int) = Scene.parse(
            """{"current_plate":$index,"plates":[
                {"index":0,"instances":1,"sliced":true,"summary":{"height":5,"printable":true}},
                {"index":1,"instances":1,"sliced":true,"summary":{"height":8,"printable":true}}
            ]}""",
        )
        val first = paths(5f)
        val second = paths(8f)
        val initial = scene(0).sliceOutcomes(emptyMap(), -1, output, 100, "Boxes", 1) { if (it == 0) first else second }
        assertSame(first, initial.getValue(0).toolpaths)
        assertNull(initial.getValue(1).toolpaths)
        assertSame(second.layerZ, initial.getValue(1).layerHeights)
        val switched = scene(1).sliceOutcomes(initial, -1, output, 100, "Boxes", 1) {
            assertEquals(1, it)
            second
        }
        assertSame(second, switched.getValue(1).toolpaths)
        assertNull(switched.getValue(0).toolpaths)
        assertSame(first.layerZ, switched.getValue(0).layerHeights)
        val remaining = Scene.parse("""{"plates":[{"index":0,"instances":1,"sliced":true,"summary":{"height":8,"printable":true}}]}""")
        val outcome = remaining.sliceOutcomes(switched, 0, output, 65, "Boxes", 1) { error("preview already loaded") }.values.single()
        assertSame(second, outcome.toolpaths)
        assertEquals(0, outcome.plateIndex)
        assertEquals(1L, outcome.serial)
        assertEquals(65L, outcome.result.size)
        assertEquals(output.absolutePath, outcome.result.output)
    }

    @Test
    fun cancellationCanKeepOnlyAnArchiveWithTheSamePrintablePlatesAndResults() {
        fun scene(first: Boolean = true, second: Boolean = false, height: Int = 7) = Scene.parse(
            """{"plates":[
                {"index":0,"instances":1,"sliced":$first,"summary":{"height":$height,"printable":true}},
                {"index":1,"instances":1,"sliced":$second,"summary":{"height":7,"printable":true}}
            ]}""",
        )
        val previous = scene().sliceOutcomes(emptyMap(), -1, output, 500, "Plate", 1) { paths(7f) }
        assertTrue(scene().matchesArchive(previous, 500))
        assertFalse(scene().matchesArchive(previous, 0))
        assertFalse(scene().matchesArchive(previous, 300))
        assertFalse(scene(first = false).matchesArchive(previous, 500))
        assertFalse(scene(first = false, second = true).matchesArchive(previous, 500))
        assertFalse(scene(second = true).matchesArchive(previous, 500))
        assertFalse(scene(height = 8).matchesArchive(previous, 500))
    }

    @Test
    fun invalidatedPlatesDisappearAndLargeHistoryArraysAreSkipped() {
        val scene = Scene.parse(
            """{"current_plate":0,"plates":[
                {"index":0,"instances":1,"sliced":false},
                {"index":1,"instances":1,"sliced":true,"summary":{"printable":false}},
                {"index":2,"instances":1,"sliced":true,"summary":{"layers":${JobSnapshot.MAX_LAYERS + 1}}}
            ]}""",
        )
        val slices = scene.sliceOutcomes(emptyMap(), -1, output, 0, "Parts", 2) {
            assertEquals(1, it)
            null
        }
        assertEquals(setOf(1, 2), slices.keys)
        assertFalse(slices.getValue(1).result.printable)
        assertNull(slices.getValue(2).layerHeights)
    }
}
