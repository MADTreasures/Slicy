package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.engine.EngineException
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
    fun aFileWithAnOlderModelIsKnownByItsPlatesAndNoPlateWithAResultIsOnTheScreenMeanwhile() {
        fun scene(current: Int = 1, first: Boolean = true, second: Boolean = false, height: Int = 7) = Scene.parse(
            """{"current_plate":$current,"plates":[
                {"index":0,"instances":1,"sliced":$first,"summary":{"height":$height,"printable":true}},
                {"index":1,"instances":1,"sliced":$second,"summary":{"height":7,"printable":false}},
                {"index":2,"instances":0}
            ]}""",
        )
        val written = scene().sliceOutcomes(emptyMap(), -1, output, 500, "Plate", 1) { paths(7f) }
        // After an edit beside the results these are shown as before, but as results in no file.
        val waiting = scene().sliceOutcomes(written, -1, output, 0, "Plate", 1) { error("nothing new is read") }
        assertEquals(setOf(0), waiting.keys)
        assertEquals(0L, waiting.getValue(0).result.size)
        assertEquals("", waiting.getValue(0).result.output)
        assertSame(written.getValue(0).layerHeights, waiting.getValue(0).layerHeights)
        // A selection or a cancel cannot take the file for the one of these results ...
        assertFalse(scene().matchesArchive(waiting, 500))
        // ... the next edit can, as long as the file is there and holds the same plates with the same results.
        assertTrue(scene().matchesArchive(waiting, 500, sized = false))
        assertTrue(scene(current = 2).matchesArchive(waiting, 500, sized = false))
        assertFalse(scene().matchesArchive(waiting, 0, sized = false))
        assertFalse(scene(first = false).matchesArchive(waiting, 500, sized = false))
        assertFalse(scene(height = 8).matchesArchive(waiting, 500, sized = false))
        assertFalse(scene().matchesArchive(emptyMap(), 500, sized = false))
        val third = Scene.parse(
            """{"current_plate":1,"plates":[
                {"index":0,"instances":1,"sliced":true,"summary":{"height":7,"printable":true}},
                {"index":1,"instances":1},
                {"index":2,"instances":1,"sliced":true,"summary":{"height":7,"printable":true}}
            ]}""",
        )
        assertFalse(third.matchesArchive(waiting, 500, sized = false))
        // A plate that has come to another number is not the plate of the file, even with the same result.
        val renumbered = Scene.parse(
            """{"current_plate":0,"plates":[
                {"index":0,"instances":1},
                {"index":1,"instances":1,"sliced":true,"summary":{"height":7,"printable":true}}
            ]}""",
        )
        assertFalse(renumbered.matchesArchive(waiting, 500, sized = false))

        // The plate on the screen has a result, which may be one that cannot be printed, or it has none.
        assertFalse(scene().showsResult())
        assertTrue(scene(current = 0).showsResult())
        assertTrue(scene(second = true).showsResult())
        assertFalse(scene(current = 0, first = false).showsResult())
        assertFalse(scene(current = 2).showsResult())
        assertFalse(Scene.EMPTY.showsResult())
    }

    @Test
    fun aFileThatACancelLeftBehindStaysOnlyWhileAllThatItHoldsIsValid() {
        fun scene(first: Boolean = true, second: Boolean = true, third: Boolean = false, height: Int = 7) = Scene.parse(
            """{"plates":[
                {"index":0,"instances":1,"sliced":$first,"summary":{"height":$height,"printable":true}},
                {"index":1,"instances":1,"sliced":$second,"summary":{"height":9,"printable":false}},
                {"index":2,"instances":1,"sliced":$third,"summary":{"height":5,"printable":true}}
            ]}""",
        )
        // The file holds the first plate; the second cannot be printed and is in no file.
        val previous = scene().sliceOutcomes(emptyMap(), -1, output, 500, "Plate", 1) { paths(7f) }
        assertEquals(setOf(0, 1), previous.keys)
        // A plate that has been sliced since does not count, and neither does one that is in no file.
        assertTrue(scene(third = true).keepsArchive(previous, 500))
        assertFalse(scene(third = true).matchesArchive(previous, 500))
        assertTrue(scene(second = false, third = true).keepsArchive(previous, 500))
        // What the file holds is not valid anymore, or it is not that file.
        assertFalse(scene(first = false, third = true).keepsArchive(previous, 500))
        assertFalse(scene(height = 8, third = true).keepsArchive(previous, 500))
        assertFalse(scene(third = true).keepsArchive(previous, 300))
        assertFalse(scene(third = true).keepsArchive(previous, 0))
        assertFalse(scene(third = true).keepsArchive(emptyMap(), 500))
        // Nothing of the old results is in a file: there is none to keep.
        val unwritten = scene().sliceOutcomes(emptyMap(), -1, output, 0, "Plate", 1) { paths(7f) }
        assertFalse(scene(third = true).keepsArchive(unwritten, 500))
        assertFalse(Scene.parse("""{"plates":[]}""").keepsArchive(previous, 500))
    }

    @Test
    fun behindAFileOnlyTheResultsOfBeforeAreShownAndOfThoseToPrintOnlyTheOnesInTheFile() {
        val scene = Scene.parse(
            """{"current_plate":2,"plates":[
                {"index":0,"instances":1,"sliced":true,"summary":{"height":7,"printable":true}},
                {"index":1,"instances":1,"sliced":true,"summary":{"height":9,"printable":false}},
                {"index":2,"instances":1,"sliced":true,"summary":{"height":5,"printable":true}},
                {"index":3,"instances":1,"sliced":true,"summary":{"height":6,"printable":false}}
            ]}""",
        )
        val before = Scene.parse(
            """{"plates":[
                {"index":0,"instances":1,"sliced":true,"summary":{"height":7,"printable":true}},
                {"index":1,"instances":1,"sliced":true,"summary":{"height":9,"printable":false}},
                {"index":2,"instances":1,"sliced":false},
                {"index":3,"instances":1,"sliced":false}
            ]}""",
        )
        val previous = before.sliceOutcomes(emptyMap(), -1, output, 500, "Plate", 1) { paths(7f) }
        // The file of before was kept: the plates sliced since have no result, whether they can be printed or not.
        val kept = scene.sliceOutcomes(previous, -1, output, 500, "Plate", 1, behind = true) { error("nothing new is read") }
        assertEquals(setOf(0, 1), kept.keys)
        assertEquals(500L, kept.getValue(0).result.size)
        assertSame(previous.getValue(0).layerHeights, kept.getValue(0).layerHeights)
        // No file: what could be printed has nothing to show, what could not is shown with its reason as before.
        val gone = scene.sliceOutcomes(previous, -1, output, 0, "Plate", 1, behind = true) { error("nothing new is read") }
        assertEquals(setOf(1), gone.keys)
        assertFalse(gone.getValue(1).result.printable)
        // Another file than the one the results of before were in holds none of them.
        val other = scene.sliceOutcomes(previous, -1, output, 300, "Plate", 1, behind = true) { error("nothing new is read") }
        assertEquals(setOf(1), other.keys)
        // Without a cancel in the way every sliced plate has its result.
        assertEquals(setOf(0, 1, 2, 3), scene.sliceOutcomes(previous, -1, output, 600, "Plate", 2) { paths(5f) }.keys)
    }

    @Test
    fun aPreviewThatACancelStoppedIsReadOnceMoreAndOnlyOtherFailuresLeaveNone() {
        val read = paths(3f)
        var calls = 0
        assertSame(read, previewOrNull { calls++; read })
        assertEquals(1, calls)

        calls = 0
        val again = previewOrNull {
            if (calls++ == 0) throw EngineException(EngineException.CANCELED, "Loading was canceled.")
            read
        }
        assertSame(read, again)
        assertEquals(2, calls)

        calls = 0
        assertNull(previewOrNull { calls++; throw EngineException(EngineException.MEMORY, "Out of memory") })
        assertEquals(1, calls)
        assertNull(previewOrNull { throw OutOfMemoryError() })
        assertNull(previewOrNull { throw EngineException(EngineException.NOT_SLICED, "") })

        calls = 0
        assertNull(previewOrNull { calls++; throw EngineException(EngineException.CANCELED, "") })
        assertEquals(2, calls)
        calls = 0
        assertNull(
            previewOrNull {
                if (calls++ == 0) throw EngineException(EngineException.CANCELED, "")
                throw OutOfMemoryError()
            },
        )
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
