package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * How a slice spreads two filaments over the hotends (the fields of Bambu Studio's request for a nozzle mapping) on
 * printers with a rack of hotends (H2C, H3C, P3C), with two nozzles (H2D) and with one (X1C); the same is in the
 * print file, where Bambu Studio's reader finds it. Runs the real engine like [EngineTest] and is skipped unless the
 * engine is given, see build.gradle.kts.
 */
class NozzleGroupingTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                NozzleGroupingTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (::work.isInitialized) TestFiles.removeWorkDirectory(work.toPath())
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-nozzle-grouping-test").toFile()
            File(work, "out").mkdirs()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }
    }

    @Before
    fun cleanState() = engine {
        clearScene()
        discardPending()
    }

    /**
     * Slices the cube (filament 1) and the T shape (filament 2) on [printer], the filaments on the nozzles [extruders]
     * (1 = left), and checks the grouping: filament f is on a hotend of the nozzle [extruders] f - 1 (the slicer's
     * logical extruder), each filament on a hotend of its own where [ownHotends].
     */
    private fun check(printer: String, filament: String, extruders: List<Int>, ownHotends: Boolean = true): NozzleGrouping {
        val file = File(work, "out/${printer.replace(' ', '-')}-${extruders.joinToString("")}.gcode.3mf")
        return engine {
            selectPrinter(printer)
            resetSettings(EngineSession.SCOPE_PRINTER)
            resetSettings(EngineSession.SCOPE_PROCESS)
            setFilaments(listOf(FilamentChoice(filament, "#00AE42", extruders[0]), FilamentChoice(filament, "#FF0000", extruders[1])))
            openFile(model("cube20.stl"))
            importPending()
            openFile(model("tshape.stl"))
            importPending()
            setObjectFilament(1, -1, 2)
            val result = slice(file)
            assertTrue("$printer: ${result.errors}", result.printable)
            assertEquals(extruders, result.filaments.map { it.extruder })

            val grouping = result.nozzleGrouping
            assertNotNull(printer, grouping)
            grouping!!
            assertTrue(grouping.isValid)
            // filaments count from 0 here, as in Bambu Studio's request
            assertEquals(setOf(0, 1), grouping.nozzlesByFilament.keys)
            for ((f, nozzles) in grouping.nozzlesByFilament) {
                val nozzle = nozzles.single()
                assertEquals("$printer, filament $f", extruders[f] - 1, nozzle.extruderId)
                assertEquals("0.4", nozzle.diameter)
                assertEquals(0, nozzle.volumeType) // Standard
                assertTrue("$printer: $nozzle in ${grouping.usedLogicNozzles}", nozzle in grouping.usedLogicNozzles)
            }
            val hotends = grouping.nozzlesByFilament.values.map { it.single().groupId }
            assertEquals(printer, if (ownHotends) 2 else 1, hotends.toSet().size)
            assertEquals(hotends.toSet(), grouping.usedLogicNozzles.map { it.groupId }.toSet())
            // the order in which the filaments are printed
            assertEquals(setOf(0, 1), grouping.filamentChangeSequence.toSet())

            // the plate keeps it with its result
            assertEquals(grouping, plates().current!!.summary!!.nozzleGrouping)

            // the print file has it, as Bambu Studio's reader of print files finds it
            val read = readPrintFile(file).plates.single()
            assertEquals(grouping.usedLogicNozzles, read.nozzles)
            assertEquals(grouping.filamentChangeSequence, read.filamentChangeSequence)
            assertEquals(listOf(0, 1), read.filaments.map { it.index })
            assertEquals(grouping.nozzlesByFilament.toSortedMap().values.map { n -> n.map { it.groupId } }, read.filaments.map { it.groupIds })
            ZipFile(file).use { zip ->
                val info = zip.getInputStream(zip.getEntry("Metadata/slice_info.config")).use { String(it.readBytes()) }
                assertTrue(info, "<metadata key=\"enable_filament_dynamic_map\" value=\"${grouping.supportDynamicNozzleMap}\"/>" in info)
            }
            grouping
        }
    }

    @Test
    fun h2cWithBothFilamentsOnTheRackOfTheRightNozzle() {
        val grouping = check("Bambu Lab H2C 0.4 nozzle", "Bambu PLA Basic @BBL H2C", listOf(2, 2))
        assertEquals(listOf(1, 1), grouping.usedLogicNozzles.map { it.extruderId })
    }

    @Test
    fun h2cWithOneFilamentOnEachNozzle() {
        val grouping = check("Bambu Lab H2C 0.4 nozzle", "Bambu PLA Basic @BBL H2C", listOf(1, 2))
        assertEquals(listOf(0, 1), grouping.usedLogicNozzles.map { it.extruderId })
    }

    @Test
    fun h3cSpreadsTheFilamentsOverItsRack() {
        val grouping = check("Bambu Lab H3C 0.4 nozzle", "Bambu PLA Basic @BBL H3C", listOf(1, 1))
        assertEquals(listOf(0, 0), grouping.usedLogicNozzles.map { it.extruderId })
    }

    @Test
    fun p3cSpreadsTheFilamentsOverItsRack() {
        val grouping = check("Bambu Lab P3C 0.4 nozzle", "Bambu PLA Basic @BBL P3C", listOf(1, 1))
        assertEquals(listOf(0, 0), grouping.usedLogicNozzles.map { it.extruderId })
    }

    @Test
    fun h2dHasOneHotendPerNozzle() {
        val grouping = check("Bambu Lab H2D 0.4 nozzle", "Bambu PLA Basic @BBL H2D", listOf(1, 2))
        assertEquals(listOf(0, 1), grouping.usedLogicNozzles.map { it.extruderId })
    }

    @Test
    fun aPrinterWithOneNozzleHasOneHotend() {
        // Bambu Studio computes the grouping for every printer; with one hotend both filaments are on it
        val grouping = check("Bambu Lab X1 Carbon 0.4 nozzle", "Bambu PLA Basic @BBL X1C", listOf(1, 1), ownHotends = false)
        assertEquals(listOf(SliceNozzle("0.4", 0, 0, 0)), grouping.usedLogicNozzles)
        assertEquals(false, grouping.supportDynamicNozzleMap)
    }
}
