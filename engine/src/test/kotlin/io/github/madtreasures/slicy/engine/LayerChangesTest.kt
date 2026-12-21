package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import io.github.madtreasures.slicy.engine.TestProjects.LayerChange

/**
 * What a Bambu Studio project plans at layers of its plates (the layer slider: pause, change of the filament, G-code):
 * the import takes pauses and filament changes over where it is clear what they belong to, the slice applies them
 * as the slicer does, and what is left out is counted for the notice. Runs the real engine like [EngineTest] and is
 * skipped unless the engine is given, see build.gradle.kts.
 */
class LayerChangesTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val X1C = "Bambu Lab X1 Carbon 0.4 nozzle"
        private val PRINTER = TestProjects.Printer(X1C, "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0)
        private val ORANGE = TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000")
        private val BLUE = TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#0080FF")
        private const val FROM_THE_FILE = "M117 FROM-THE-FILE"

        /** What the printer's profile pauses with, after the slicer's mark. */
        private val PAUSE = listOf("; PAUSE_PRINTING", "M400 U1")

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (::work.isInitialized) TestFiles.removeWorkDirectory(work.toPath())
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-layer-changes-test").toFile()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }
    }

    @Before
    fun cleanState() = engine {
        clearScene()
        discardPending()
        selectPrinter(X1C)
        resetSettings(EngineSession.SCOPE_PROCESS)
    }

    private fun entry(file: File, name: String): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry(name)
        assertNotNull("$name in ${file.name}", entry)
        zip.getInputStream(entry).use { String(it.readBytes()) }
    }

    private fun gcode(file: File): List<String> = entry(file, "Metadata/plate_1.gcode").lines()

    /** The line numbers at which the G-code pauses: the slicer's mark with the pause of the printer's profile after it. */
    private fun pauses(gcode: List<String>): List<Int> =
        gcode.indices.filter { gcode[it] == PAUSE[0] }.onEach { assertEquals(PAUSE[1], gcode[it + 1]) }

    /** The line at which layer [layer] of [layers] begins (counted from 1, as the G-code does). */
    private fun layerStart(gcode: List<String>, layer: Int, layers: Int): Int {
        val line = gcode.indexOf("; layer num/total_layer_count: $layer/$layers")
        assertTrue("layer $layer of $layers", line >= 0)
        return line
    }

    /** The lines at which the G-code asks for filament [filament] (1-based), as the profile of the printer changes it. */
    private fun changesTo(gcode: List<String>, filament: Int): List<Int> = gcode.indices.filter { gcode[it] == "M620 S${filament - 1}A" }

    /** A cube of 20 mm with filament 1 on the only plate: a pause at 5 mm, filament 2 from 10 mm on, G-code at 15 mm. */
    private fun onePlate(target: File, changes: List<LayerChange>, filaments: List<TestProjects.Filament> = listOf(ORANGE, BLUE)) =
        TestProjects.project(
            target, PRINTER, filaments, listOf(TestProjects.Cube("cube", 20.0, 128.0, 128.0)),
            layerChanges = mapOf(1 to changes),
        )

    /**
     * Two plates with a copy of the same cube each (one object, as Bambu Studio keeps copies): the first changes to
     * filament 2 at 10 mm, the second pauses at 5 mm.
     */
    private fun twoPlates(target: File) = TestProjects.project(
        target, PRINTER, listOf(ORANGE, BLUE),
        listOf(TestProjects.Cube("cube", 20.0, 128.0, 128.0, copies = listOf(TestProjects.Copy(256.0 * 1.2 + 128.0, 128.0, 2)))),
        plateNames = listOf("change", "pause"),
        layerChanges = mapOf(
            1 to listOf(LayerChange(10.0, LayerChange.FILAMENT_CHANGE, filament = 2)),
            2 to listOf(LayerChange(5.0, LayerChange.PAUSE)),
        ),
    )

    @Test
    fun aProjectKeepsItsPauseAndItsFilamentChangeButNotItsGcode() {
        val project = File(work, "planned.3mf")
        onePlate(
            project,
            listOf(
                LayerChange(5.0, LayerChange.PAUSE),
                LayerChange(10.0, LayerChange.FILAMENT_CHANGE, filament = 2),
                LayerChange(15.0, LayerChange.GCODE, text = FROM_THE_FILE),
            ),
        )
        engine {
            val info = openFile(project)
            assertEquals(2, info.plates.single().layerChanges)
            assertEquals(1, info.plates.single().layerSkipped)
            assertTrue(info.keepsPlates)
            // onto an empty plate only the G-code is lost, onto a used one all three
            assertEquals(1, info.lostLayerChanges(ImportOptions(), targetEmpty = true))
            assertEquals(3, info.lostLayerChanges(ImportOptions(), targetEmpty = false))

            val scene = importPending(ImportOptions())
            // the filament of the change is one of the plate, and the change needs the prime tower
            assertEquals(listOf(1, 2), scene.plates.single().filaments)
            assertNotNull(scene.plates.single().wipeTower)

            val output = File(work, "out/planned.gcode.3mf")
            val result = slice(output)
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(1, result.pauses)
            assertEquals(1, result.filamentChanges)
            assertEquals(listOf(1, 2), result.filaments.map { it.index + 1 })
            assertEquals(100, result.layers)

            val lines = gcode(output)
            // the pause where the layer that ends at 5 mm begins (0.2 mm layers), as the slicer places it
            val pause = pauses(lines).single()
            assertTrue("pause at line $pause", pause > layerStart(lines, 25, 100) && pause < layerStart(lines, 26, 100))
            // filament 2 from the layer that ends at 10 mm on, and nowhere before
            val changes = changesTo(lines, 2)
            assertTrue(changes.toString(), changes.isNotEmpty())
            assertTrue("change at line ${changes.first()}", changes.first() > layerStart(lines, 50, 100) && changes.first() < layerStart(lines, 51, 100))
            // G-code that a file brings along does not reach the printer
            assertFalse(lines.any { "FROM-THE-FILE" in it })

            assertTrue("pause_count", "<metadata key=\"pause_count\" value=\"1\"/>" in entry(output, "Metadata/slice_info.config"))
            // the print file lists what was taken over for its plate 1, as Bambu Studio does
            val listed = entry(output, "Metadata/custom_gcode_per_layer.xml")
            assertTrue(listed, "<plate_info id=\"1\"/>" in listed && "type=\"1\"" in listed && "type=\"2\"" in listed)
            assertFalse(listed, "FROM-THE-FILE" in listed)
        }
    }

    @Test
    fun everyPlateKeepsItsOwnAndOnlyThat() {
        val project = File(work, "two-plates.3mf")
        twoPlates(project)
        engine {
            val info = openFile(project)
            assertEquals(listOf(1, 1), info.plates.map { it.layerChanges })
            assertEquals(0, info.lostLayerChanges(ImportOptions(keepPlates = true), targetEmpty = true))
            val scene = importPending(ImportOptions(keepPlates = true))
            assertEquals(listOf("change", "pause"), scene.plates.map { it.name })
            assertEquals(listOf(listOf(1, 2), listOf(1)), scene.plates.map { it.filaments })

            // One slicer state serves all plates, and both plates hold a copy of the same object: the plan of the
            // plate before must not stay in it.
            selectPlate(0)
            var result = slice(File(work, "out/two-1.gcode.3mf"))
            assertEquals(1, result.filamentChanges)
            assertEquals(0, result.pauses)

            selectPlate(1)
            val second = File(work, "out/two-2.gcode.3mf")
            result = slice(second)
            assertEquals(0, result.filamentChanges)
            assertEquals(1, result.pauses)
            assertEquals(listOf(1), result.filaments.map { it.index + 1 })
            assertEquals(emptyList<Int>(), changesTo(gcode(second), 2))
            // (its print file names it plate 1 and lists its own pause only)
            val listed = entry(second, "Metadata/custom_gcode_per_layer.xml")
            assertTrue(listed, "<plate_info id=\"1\"/>" in listed && "type=\"1\"" in listed && "type=\"2\"" !in listed)

            selectPlate(0)
            val first = File(work, "out/two-1-again.gcode.3mf")
            result = slice(first)
            assertEquals(1, result.filamentChanges)
            assertEquals(0, result.pauses)
            assertEquals(emptyList<Int>(), pauses(gcode(first)))
            // both results stay valid next to each other
            assertEquals(listOf(true, true), plates().plates.map { it.sliced })
        }
    }

    @Test
    fun platesPutTogetherAndAUsedPlateLeaveThemOut() {
        val project = File(work, "two-plates-merged.3mf")
        twoPlates(project)
        engine {
            // everything onto one plate: a pause planned for one plate would hit the objects of the other one too
            var info = openFile(project)
            assertEquals(2, info.lostLayerChanges(ImportOptions(), targetEmpty = true))
            importPending(ImportOptions())
            var result = slice(File(work, "out/merged.gcode.3mf"))
            assertEquals(0, result.pauses)
            assertEquals(0, result.filamentChanges)

            // one plate of the file alone onto an empty plate: its pause goes along
            clearScene()
            info = openFile(project)
            assertEquals(0, info.lostLayerChanges(ImportOptions(plate = 2), targetEmpty = true))
            importPending(ImportOptions(plate = 2))
            result = slice(File(work, "out/second-alone.gcode.3mf"))
            assertEquals(1, result.pauses)

            // the same onto the plate that holds it already: the pause of the first import stays, no second one comes
            info = openFile(project)
            assertEquals(1, info.lostLayerChanges(ImportOptions(plate = 2), targetEmpty = false))
            importPending(ImportOptions(plate = 2))
            assertEquals(2, scene().objects.size)
            val output = File(work, "out/second-twice.gcode.3mf")
            result = slice(output)
            assertEquals(1, result.pauses)
            assertEquals(1, pauses(gcode(output)).size)
        }
    }

    @Test
    fun aChangeWithoutAUsableFilamentStaysOut() {
        // made with one filament; the changes name no filament, one that no project can have, and filament 3
        val project = File(work, "odd-changes.3mf")
        onePlate(
            project,
            listOf(
                LayerChange(4.0, LayerChange.FILAMENT_CHANGE, filament = 0),
                LayerChange(6.0, LayerChange.FILAMENT_CHANGE, filament = 99),
                LayerChange(8.0, LayerChange.COLOR_CHANGE, filament = 0),
                LayerChange(9.0, LayerChange.COLOR_CHANGE, filament = 1, text = FROM_THE_FILE),
                LayerChange(10.0, LayerChange.FILAMENT_CHANGE, filament = 3),
            ),
            filaments = listOf(ORANGE),
        )
        engine {
            val info = openFile(project)
            assertEquals(1, info.plates.single().layerChanges)
            // (the colour change without a text is nothing that this slicer acts on, and nothing that is lost)
            assertEquals(3, info.plates.single().layerSkipped)
            val scene = importPending(ImportOptions())
            // filament 3 of the change is a filament of the project now, like one that an object names
            assertEquals(3, catalog().projectFilaments.size)
            assertEquals(listOf(1, 3), scene.plates.single().filaments)

            val output = File(work, "out/odd-changes.gcode.3mf")
            val result = slice(output)
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(1, result.filamentChanges)
            assertEquals(listOf(1, 3), result.filaments.map { it.index + 1 })
            val lines = gcode(output)
            assertTrue(changesTo(lines, 3).isNotEmpty())
            assertEquals(emptyList<Int>(), changesTo(lines, 2))
            assertFalse(lines.any { "FROM-THE-FILE" in it })
        }
    }

    @Test
    fun aPlateWithoutCopiesLosesWhatWasPlannedForThem() {
        val project = File(work, "pause-only.3mf")
        onePlate(project, listOf(LayerChange(5.0, LayerChange.PAUSE)))
        val cube = File(work, "cube20.stl")
        LayerChangesTest::class.java.getResourceAsStream("/models/cube20.stl")!!.use { input -> cube.outputStream().use { input.copyTo(it) } }
        engine {
            openFile(project)
            importPending(ImportOptions())
            assertEquals(1, slice(File(work, "out/pause-only.gcode.3mf")).pauses)
            // another model on the plate that was emptied is another print
            removeObject(0)
            openFile(cube)
            importPending()
            val output = File(work, "out/other-model.gcode.3mf")
            val result = slice(output)
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(0, result.pauses)
            assertEquals(emptyList<Int>(), pauses(gcode(output)))
        }
    }
}
