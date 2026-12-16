package io.github.madtreasures.slicy.engine

import io.github.madtreasures.slicy.engine.PaintTest.Companion.down
import io.github.madtreasures.slicy.engine.PaintTest.Companion.engine
import io.github.madtreasures.slicy.engine.PaintTest.Companion.model
import io.github.madtreasures.slicy.engine.PaintTest.Companion.signature
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlinx.serialization.json.jsonObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/** Exercises the same native session across plate, painting and print-file operations. */
class PlatesPaintTest {
    companion object {
        private const val PRINTER = "Bambu Lab H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"
        private val colors = listOf(
            FilamentChoice(PLA, "#00AE42", 1),
            FilamentChoice(PLA, "#FF0000", 2),
            FilamentChoice(PLA, "#0000FF", 1),
        )

        @BeforeClass
        @JvmStatic
        fun start() = PaintTest.startEngine()

        @AfterClass
        @JvmStatic
        fun close() = PaintTest.removeFiles()
    }

    private fun output(name: String) = File(model("cube20.stl").parentFile, "$name.gcode.3mf")

    @Before
    fun reset(): Unit = engine {
        endPainting(false)
        clearScene()
        discardPending()
        selectPrinter(PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(colors.take(2))
    }

    private fun EngineSession.add(name: String = "cube20.stl") {
        openFile(model(name))
        importPending()
    }

    private fun EngineSession.band(obj: Int, filament: Int) {
        beginPainting(obj, PaintKind.COLOR)
        assertTrue(paintHeightRange(0, 5.0, 8.0, filament))
        assertTrue(endPainting(true))
    }

    @Test
    fun onlyNonDestructivePlateOperationsAreAllowedWhilePainting(): Unit = engine {
        add()
        beginPainting(0, PaintKind.COLOR)
        assertTrue(paintHeightRange(0, 5.0, 8.0, 2))
        val before = signature(paintDisplay())
        addPlate()
        renamePlate(1, "spare")
        selectPlate(0)
        assertEquals(2, plates().plates.size)
        plateThumbnail(0, 64, 64)
        openFile(model("cube20.stl"))
        fun refused(block: () -> Unit) {
            try {
                block()
                fail("operation should have refused the open session")
            } catch (e: EngineException) {
                assertEquals(EngineException.PAINT_SESSION, e.code)
            }
            assertEquals(before, signature(paintDisplay()))
        }
        refused { removePlate(0) }
        refused { moveToPlate(0, 0, 1) }
        refused { arrangeAll() }
        refused { moveOutsideToNewPlates() }
        refused { importPending(ImportOptions(keepPlates = true)) }
        refused { sliceAll() }
        refused { exportPlates(output("refused")) }
        assertTrue(endPainting(true))
        assertEquals(2, importPending().objects.size)
    }

    @Test
    fun plateLocalRayPaintsBothCopiesAndFollowsTheSurvivor(): Unit = engine {
        add()
        setInstanceCount(0, 2)
        moveToPlate(0, 1)
        val copy = scene().objects.single().instances[1]
        assertEquals(0, scene().currentPlate)
        beginPainting(0, PaintKind.COLOR)
        paintStroke(1, down(copy.offset.x, copy.offset.y), Brush(PaintTool.CIRCLE, 4.0, 2), start = true)
        assertTrue(endStroke())
        val display = signature(paintDisplay())
        assertTrue(endPainting(true))
        assertEquals(display, signature(objectPaint(0)))
        assertTrue(PaintTest.meshAreas(objectMesh(0)).getValue(2) > 1.0)
        for (plate in plates().plates) {
            assertEquals(listOf(1, 2), plate.filaments)
            val rgba = plateThumbnail(plate.index, 512, 512, EngineSession.VIEW_TOP).rgba
            assertTrue(rgba.indices.step(4).any { (rgba[it].toInt() and 255) > 100 && rgba[it + 1] == 0.toByte() })
        }
        removePlate(0)
        assertEquals(display, signature(objectPaint(0)))
        moveToPlate(0)
        assertEquals(display, signature(objectPaint(0)))
        assertTrue(arrangeAll())
        assertEquals(display, signature(objectPaint(0)))
    }

    @Test
    fun aPaintedObjectAloneOnPlateOneChangesToolsAndSurvivesRemapping(): Unit = engine {
        setFilaments(colors)
        add()
        band(0, 3)
        addPlate()
        add()
        band(1, 2)
        val expected = listOf(listOf(1, 3), listOf(1, 2))
        assertEquals(expected, plates().plates.map { it.filaments })
        assertNotNull(plates().plates[1].wipeTower)
        val sliced = sliceAll()
        assertEquals(listOf(0, 1), sliced.printable)
        assertEquals(listOf(0, 1), sliced.plates[1].summary!!.filaments.map { it.index }.sorted())
        val summary = sliced.plates[1].summary!!
        assertTrue(summary.filamentChanges > 0)
        assertEquals(setOf(0, 1), summary.nozzleGrouping!!.nozzlesByFilament.keys)
        assertEquals(listOf(1, 2), summary.filaments.sortedBy { it.index }.map { it.extruder })
        val file = output("colors")
        exportPlates(file)
        assertEquals(expected, readPrintFile(file).plates.map { p -> p.filaments.map { it.index + 1 }.sorted() })
        val gcode = File(file.parentFile, "plate-2.gcode")
        ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry("Metadata/plate_2.gcode")).use { input ->
                gcode.outputStream().use { input.copyTo(it) }
            }
        }
        val tools = gcode.useLines { lines ->
            lines.map { it.substringBefore(' ').trim() }.filter { it == "T0" || it == "T1" }.toSet()
        }
        assertEquals(setOf("T0", "T1"), tools)
        beginPainting(1, PaintKind.COLOR)
        val snapshot = signature(paintDisplay())
        assertTrue(loadGcode(gcode).toolpaths.layerCount > 0)
        assertEquals(snapshot, signature(paintDisplay()))
        endPainting(false)
        reorderFilaments(listOf(1, 3, 2))
        assertEquals(expected.reversed(), plates().plates.map { it.filaments })
        assertTrue(plates().plates.none { it.sliced })
        removeFilament(2)
        assertEquals(listOf(listOf(1), listOf(1, 2)), plates().plates.map { it.filaments })
        assertEquals(listOf(false, true), plates().plates.map { it.wipeTower != null })
    }

    @Test
    fun removingTheFirstPlateShiftsBothKindsOfFilamentChanges() {
        val output = PaintTest.runCli(
            "printer", PRINTER, "filaments", PaintToolsTest.filamentsJson(*colors.toTypedArray()),
            "filament-change", "1", "1", "plate-add", "filament-change", "2", "3", "color",
            "plate-add", "filament-change", "3", "3", "plate-remove", "0", "remove-filament", "2", "0",
            "filament-changes",
        )
        val items = parseArray(output.last { it.startsWith("[") }).map { it.jsonObject }
        assertEquals(listOf(0, 1), items.map { it.int("plate") })
        assertEquals(listOf(2.0, 3.0), items.map { it.double("z") })
        assertEquals(listOf(2, 2), items.map { it.int("extruder") })
    }

    @Test
    fun colorsSupportsAndSeamsAreSlicedAndReimportedTogether(): Unit = engine {
        setSetting(EngineSession.SCOPE_PROCESS, "enable_support", "1")
        setSetting(EngineSession.SCOPE_PROCESS, "support_type", "normal(manual)")
        add()
        band(0, 2)
        addPlate()
        add("tshape.stl")
        beginPainting(1, PaintKind.SUPPORT)
        paintStroke(0, listOf(159.0, 162.0, 166.0).map { PaintToolsTest.up(it, 160.0) },
            Brush(PaintTool.CIRCLE, 4.0, PaintState.ENFORCER), start = true)
        endStroke()
        assertTrue(endPainting(true))
        addPlate()
        add()
        beginPainting(2, PaintKind.SEAM)
        paintStroke(0, (1..19 step 2).map { PaintTest.towards(Vec3(175.0, 150.0, it.toDouble()), Vec3(0.0, 1.0, 0.0)) },
            Brush(PaintTool.CIRCLE, 2.0, PaintState.ENFORCER), start = true)
        endStroke()
        assertTrue(endPainting(true))
        val before = scene().objects
        val paint = before.indices.map { signature(objectPaint(it)) }
        assertTrue(paint.all { it.isNotEmpty() })
        val sliced = sliceAll()
        assertEquals(listOf(0, 1, 2), sliced.printable)
        assertEquals(listOf(0, 1), sliced.plates[0].summary!!.filaments.map { it.index }.sorted())
        val file = output("three")
        exportPlates(file, withModel = true)
        assertEquals(listOf(true, true, true), readPrintFile(file).plates.map { it.hasGcode })
        val support = PaintToolsTest.supportExtrusions(file, 1)
        assertTrue(support.size > 100 && support.all { it.x in 150.0..172.5 && it.z <= 30.0 })
        val seams = PaintToolsTest.seams(file, 2)
        assertTrue(seams.size >= 90 && seams.all { abs(it.x - 175.0) <= 2 && abs(it.y - 150.0) <= 0.5 })
        clearScene()
        openFile(file)
        val after = importPending(ImportOptions(keepPlates = true))
        assertEquals(3, after.plates.size)
        assertEquals(before.map { it.plates }, after.objects.map { it.plates })
        assertEquals(before.map { it.paint }, after.objects.map { it.paint })
        assertEquals(paint, after.objects.indices.map { signature(objectPaint(it)) })
        for ((old, new) in before.zip(after.objects)) {
            val a = old.instances.single().offset
            val b = new.instances.single().offset
            assertEquals(a.x, b.x, 0.001)
            assertEquals(a.y, b.y, 0.001)
            assertEquals(a.z, b.z, 0.001)
        }
    }
}
