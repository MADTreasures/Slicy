package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Runs the real engine (built for this PC by native/scripts/build-host.sh) through the same
 * Kotlin classes that the app uses. Skipped unless the engine is given, see build.gradle.kts.
 */
class EngineTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File
        private const val PRINTER = "Bambu Lab H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"
        private const val PETG = "Bambu PETG HF @BBL H2D 0.4 nozzle"

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                EngineTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-engine-test").toFile()
            engine {
                assertFalse(isInitialized)
                initialize(File(resources!!), File(work, "data"), "de", logLevel = 1)
                assertTrue(isInitialized)
            }
        }

        /** Removes the work directory without following the links to the shared profiles (see [TestFiles]). */
        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (::work.isInitialized) TestFiles.removeWorkDirectory(work.toPath())
        }
    }

    @Before
    fun cleanState() = engine {
        clearScene()
        discardPending()
        selectPrinter(PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 2)))
        setLanguage("de")
    }

    @Test
    fun catalogListsTheH2d() {
        val catalog = engine { catalog() }
        assertEquals(listOf("0.2", "0.4", "0.6", "0.8"), catalog.printers.map { it.nozzle })
        assertTrue(catalog.printers.all { it.model == "Bambu Lab H2D" })
        assertEquals(PRINTER, catalog.printer)
        assertEquals("O1D", catalog.printerModelId)
        assertEquals("0.20mm Standard @BBL H2D", catalog.process)
        assertEquals(0.2, catalog.currentProcess!!.layerHeight, 1e-9)
        assertTrue(catalog.processes.size >= 5)
        assertTrue(catalog.filaments.size > 50)
        val pla = catalog.filamentPreset(PLA)!!
        assertEquals("PLA", pla.type)
        assertEquals("GFA00", pla.id)
        assertEquals(2, catalog.extruders.size)
        assertEquals(listOf(1, 2), catalog.extruders.map { it.index })
        assertTrue("Standard" in catalog.extruders[0].nozzleTypes)
        assertTrue(catalog.bedTypes.any { it.key == catalog.bedType })
        assertEquals(1, catalog.projectFilaments.size)
        assertEquals("#00AE42", catalog.projectFilaments[0].color)
        assertEquals(2, catalog.projectFilaments[0].extruder)
        assertEquals(engine { engineVersion }, catalog.engineVersion)
    }

    @Test
    fun everyOptionOfTheLayoutExists() {
        val missing = mutableListOf<String>()
        engine {
            for (page in SettingsLayout.process) {
                val found = describeSettings(EngineSession.SCOPE_PROCESS, page.keys).map { it.key }.toSet()
                missing += page.keys.filter { it !in found }.map { "process/${page.title}: $it" }
            }
            val essentialKeys = SettingsLayout.essentials.flatMap { it.keys }
            val essentials = describeSettings(EngineSession.SCOPE_PROCESS, essentialKeys)
            missing += essentialKeys.filter { key -> essentials.none { it.key == key } }.map { "essentials: $it" }
            for (page in SettingsLayout.filament) {
                val found = describeSettings(EngineSession.filamentScope(0), page.keys).map { it.key }.toSet()
                missing += page.keys.filter { it !in found }.map { "filament/${page.title}: $it" }
            }
            for (bed in catalog().bedTypes) {
                val keys = SettingsLayout.bedTemperatureKeys(bed.key)
                assertEquals("bed temperature options of ${bed.key}", 2, keys.size)
                val found = describeSettings(EngineSession.filamentScope(0), keys)
                missing += keys.filter { key -> found.none { it.key == key } }.map { "bed ${bed.key}: $it" }
            }
        }
        assertEquals("options that the engine does not know", emptyList<String>(), missing)
        val all = SettingsLayout.process.flatMap { it.keys }
        assertEquals("an option appears twice", all.size, all.toSet().size)
    }

    @Test
    fun optionsAreDescribedInTheSelectedLanguage() {
        val german = engine { describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height", "support_type", "enable_support")) }
        assertEquals(listOf("layer_height", "support_type", "enable_support"), german.map { it.key })
        val height = german[0]
        assertEquals("Schichthöhe", height.label)
        assertEquals(SettingType.FLOAT, height.type)
        assertEquals("0.2", height.value)
        assertEquals("mm", height.unit)
        assertFalse(height.modified)
        val support = german[1]
        assertEquals(SettingType.ENUM, support.type)
        assertEquals(support.enumValues.size, support.enumLabels.size)
        assertTrue("tree(auto)" in support.enumValues)
        assertEquals("Baum (auto)", support.displayValue("tree(auto)"))
        assertEquals(SettingType.BOOL, german[2].type)
        assertFalse(german[2].isOn)

        val english = engine {
            setLanguage("en")
            describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height"))
        }
        assertEquals("Layer height", english[0].label)
    }

    @Test
    fun groupTitlesAreTranslated() {
        val titles = (SettingsLayout.process + SettingsLayout.filament).flatMap { page -> listOf(page.title) + page.groups.map { it.title } } +
            SettingsLayout.BED_TEMPERATURE_TITLE
        val untranslated = engine { titles.distinct().filter { localize(it) == it } }
        // spelled the same in German
        assertEquals(emptyList<String>(), untranslated - setOf("Filament", "Support"))
        assertEquals("Schichthöhe", engine { localize("Layer height") })
    }

    @Test
    fun changedSettingsAreMarkedAndCanBeReset() {
        engine {
            setSetting(EngineSession.SCOPE_PROCESS, "layer_height", "0.16")
            setSetting(EngineSession.SCOPE_PROCESS, "enable_support", "1")
            val changed = describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height", "enable_support", "wall_loops"))
            assertEquals("0.16", changed[0].value)
            assertEquals("0.2", changed[0].default)
            assertTrue(changed[0].modified)
            assertTrue(changed[1].isOn)
            assertFalse(changed[2].modified)
            assertTrue(catalog().processModified)

            resetSettings(EngineSession.SCOPE_PROCESS)
            val reset = describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height", "enable_support"))
            assertEquals("0.2", reset[0].value)
            assertFalse(reset[0].modified)
            assertFalse(reset[1].isOn)
            assertFalse(catalog().processModified)
        }
    }

    @Test
    fun invalidValuesAreRefused() {
        try {
            engine { setSetting(EngineSession.SCOPE_PROCESS, "layer_height", "abc") }
            fail("expected an error")
        } catch (e: EngineException) {
            assertTrue(e.code.isNotEmpty())
        }
        assertEquals("0.2", engine { describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height")) }[0].value)
    }

    /**
     * A number that Bambu Studio does not take is refused and changes nothing. With a layer height of zero, which
     * was taken and saved, the next slice used up the memory.
     */
    @Test
    fun numbersThatASettingDoesNotTakeAreRefused() {
        fun refused(scope: String, key: String, value: String) {
            val before = engine { describeSettings(scope, listOf(key)) }.single()
            try {
                engine { setSetting(scope, key, value) }
                fail("$key took $value")
            } catch (e: EngineException) {
                assertEquals("$key = $value", EngineException.OUT_OF_RANGE, e.code)
            }
            assertEquals("$key after $value", before, engine { describeSettings(scope, listOf(key)) }.single())
        }
        val process = EngineSession.SCOPE_PROCESS
        val filament = EngineSession.filamentScope(0)
        // what Bambu Studio sets back with a message
        refused(process, "layer_height", "0")
        refused(process, "initial_layer_print_height", "0")
        refused(filament, "filament_max_volumetric_speed", "0")
        refused(filament, "filament_max_volumetric_speed", "0.4")
        // outside the limits that its input fields hold a number to
        refused(process, "layer_height", "-0.2")
        refused(process, "sparse_infill_density", "150%")
        refused(process, "wall_loops", "-3")
        refused(filament, "filament_max_volumetric_speed", "250")
        assertFalse(engine { catalog() }.processModified)
        assertFalse(engine { catalog() }.projectFilaments[0].modified)
        // the limit that is shown is the one that holds
        assertEquals(0.5, engine { describeSettings(filament, listOf("filament_max_volumetric_speed")) }.single().min!!, 1e-9)
    }

    /** What Bambu Studio takes is taken, also where it makes little sense, and a setting can always be set back. */
    @Test
    fun numbersThatBambuStudioTakesAreTaken() {
        fun taken(scope: String, key: String, value: String) {
            val before = engine { describeSettings(scope, listOf(key)) }.single()
            assertFalse("$key is untouched", before.modified)
            engine { setSetting(scope, key, value) }
            val changed = engine { describeSettings(scope, listOf(key)) }.single()
            assertEquals(key, value, changed.value)
            assertTrue("$key = $value", changed.modified)
            engine { setSetting(scope, key, before.default) }
            assertEquals("$key set back", before, engine { describeSettings(scope, listOf(key)) }.single())
        }
        val process = EngineSession.SCOPE_PROCESS
        val filament = EngineSession.filamentScope(0)
        taken(process, "layer_height", "0.12")
        taken(process, "initial_layer_print_height", "0.3")
        taken(process, "sparse_infill_density", "100%")
        taken(process, "wall_loops", "0")
        taken(filament, "filament_max_volumetric_speed", "0.5")
        taken(filament, "filament_max_volumetric_speed", "200")
        // no lower limit in Bambu Studio, and above the upper one it asks and then takes the value
        taken(filament, "filament_flow_ratio", "0")
        taken(filament, "filament_flow_ratio", "2.5")
        // zero is inside the limits
        taken(process, "wall_transition_length", "0%")
        // a list of choices that also takes typed numbers is not held to the limits
        taken(process, "support_interface_bottom_layers", "-5")
    }

    @Test
    fun filamentsCanBeChosenPerNozzle() {
        val catalog = engine {
            setFilaments(listOf(FilamentChoice(PLA, "#FF0000", 2), FilamentChoice(PETG, "#0000FF", 1)))
            catalog()
        }
        assertEquals(2, catalog.projectFilaments.size)
        assertEquals(listOf("#FF0000", "#0000FF"), catalog.projectFilaments.map { it.color })
        assertEquals(listOf(2, 1), catalog.projectFilaments.map { it.extruder })
        assertEquals(listOf("PLA", "PETG"), catalog.projectFilaments.map { it.type })

        val temperature = engine { describeSettings(EngineSession.filamentScope(1), listOf("nozzle_temperature")) }
        assertEquals(1, temperature.size)
        assertTrue(temperature[0].value.toInt() >= 230)
    }

    @Test
    fun modelsAreImportedPlacedAndCopied() {
        val info = engine { openFile(model("cube20.stl")) }
        assertFalse(info.isProject)
        assertEquals(1, info.objects)
        assertEquals(12L, info.triangles)
        assertEquals("", info.unitHint)

        var scene = engine { importPending() }
        assertEquals(1, scene.objects.size)
        val cube = scene.objects[0]
        assertEquals("cube20.stl", cube.name)
        assertEquals(Vec3(20.0, 20.0, 20.0), cube.size)
        assertEquals(1, cube.instances.size)
        assertTrue(scene.allInside)
        assertEquals(0.0, cube.instances[0].min.z, 1e-6)
        assertEquals(350.0, scene.bed.width, 1e-6)
        assertEquals(320.0, scene.bed.depth, 1e-6)
        assertEquals(2, scene.bed.extruderAreas.size)
        assertNull(scene.wipeTower)

        val mesh = engine { objectMesh(0) }
        assertEquals(12, mesh.triangleCount)
        assertEquals(1, mesh.partCount)
        assertEquals(36, mesh.partIndexCount(0))
        assertEquals(1, mesh.partFilament(0))
        assertTrue(mesh.indices.all { it in 0 until mesh.vertexCount })

        // a second model is put beside the first one, copies beside their original
        scene = engine {
            openFile(model("tshape.stl"))
            importPending()
            assertEquals(5, setInstanceCount(0, 5))
            scene()
        }
        assertEquals(2, scene.objects.size)
        assertEquals(5, scene.objects[0].instances.size)
        assertTrue(scene.allInside)
        val boxes = scene.objects.flatMap { o -> o.instances.map { it.min to it.max } }
        for (a in boxes.indices) for (b in a + 1 until boxes.size) {
            val (amin, amax) = boxes[a]
            val (bmin, bmax) = boxes[b]
            val overlap = amin.x < bmax.x - 1e-6 && bmin.x < amax.x - 1e-6 && amin.y < bmax.y - 1e-6 && bmin.y < amax.y - 1e-6
            assertFalse("copies $a and $b overlap", overlap)
        }

        // far more copies than fit: as many as possible are made
        val made = engine { setInstanceCount(0, 200) }
        assertTrue("copies made: $made", made in 100..199)
        assertTrue(engine { scene() }.allInside)

        scene = engine {
            assertEquals(1, setInstanceCount(0, 1))
            rotateObject(1, 0, Math.PI / 2)
            setInstanceTransform(0, 0, Vec3(60.0, 70.0, 10.0), Vec3.ZERO, Vec3(2.0, 2.0, 2.0))
            dropToBed(0)
            scene()
        }
        assertEquals(Vec3(40.0, 40.0, 40.0), scene.objects[0].size.let { Vec3(Math.round(it.x).toDouble(), Math.round(it.y).toDouble(), Math.round(it.z).toDouble()) })
        assertEquals(60.0, scene.objects[0].instances[0].offset.x, 1e-6)
        assertEquals(0.0, scene.objects[0].instances[0].min.z, 1e-6)
        assertEquals(10.0, scene.objects[1].size.z, 1e-6)

        scene = engine {
            removeObject(0)
            assertTrue(arrange())
            scene()
        }
        assertEquals(listOf("tshape.stl"), scene.objects.map { it.name })
    }

    @Test
    fun twoFilamentsNeedAPrimeTower() {
        val scene = engine {
            setFilaments(listOf(FilamentChoice(PLA, "#FF0000", 2), FilamentChoice(PETG, "#0000FF", 1)))
            openFile(model("cube20.stl"))
            importPending()
            openFile(model("tshape.stl"))
            importPending()
            setObjectFilament(1, -1, 2)
            scene()
        }
        assertEquals(listOf(1, 2), scene.filamentsUsed)
        assertEquals(2, scene.objects[1].filament)
        assertNotNull(scene.wipeTower)
        assertTrue(scene.wipeTower!!.width > 5)
    }

    @Test
    fun slicingWritesAPrintFileAndToolpaths() {
        val output = File(work, "out/cube.gcode.3mf")
        val percents = mutableListOf<Int>()
        val result = engine {
            openFile(model("cube20.stl"))
            importPending()
            slice(output) { percent, _ -> synchronized(percents) { percents += percent } }
        }
        assertTrue(result.errors.toString(), result.printable)
        assertEquals(output.absolutePath, result.output)
        assertTrue(output.length() > 10_000)
        assertEquals(output.length(), result.size)
        assertEquals(100, result.layers)
        assertEquals(20.0, result.height, 1e-6)
        assertTrue(result.timeSeconds in 300..7200)
        assertTrue(result.weightGrams in 2.0..12.0)
        assertEquals("O1D", result.printerModelId)
        assertEquals(0.4, result.nozzleDiameter, 1e-9)
        assertEquals(1, result.filaments.size)
        assertEquals("PLA", result.filaments[0].type)
        assertEquals(2, result.filaments[0].extruder)
        assertTrue(result.filaments[0].usedGrams > 1)
        assertTrue(result.roles.isNotEmpty())
        assertFalse(result.wipeTower)
        assertTrue(result.bedType.isNotEmpty())
        assertTrue(synchronized(percents) { percents.toList() }.any { it >= 90 })

        // the print file is a zip archive with the G-code of plate 1
        java.util.zip.ZipFile(output).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertTrue(names.toString(), "Metadata/plate_1.gcode" in names)
            assertTrue(names.toString(), "Metadata/plate_1.gcode.md5" in names)
        }

        val paths = engine { toolpaths() }
        assertEquals(100, paths.layerCount)
        assertTrue(paths.vertexCount > 1000)
        assertEquals(paths.vertexCount, paths.roles.size)
        assertEquals(paths.vertexCount, paths.filaments.size)
        assertEquals(paths.indices.size, paths.layerIndexEnd.last())
        assertTrue(paths.indices.any { it == ToolpathData.RESTART_INDEX })
        assertTrue(paths.indices.all { it == ToolpathData.RESTART_INDEX || it in 0 until paths.vertexCount })
        assertTrue(paths.layerZ.toList().zipWithNext().all { (a, b) -> b > a })
        assertTrue(paths.roles.all { role -> result.roles.any { it.id == role.toInt() } })
        engine { releaseToolpaths() }
        assertEquals(0, engine { toolpaths() }.vertexCount)
    }

    @Test
    fun errorsCarryACode() {
        try {
            engine { slice(File(work, "out/empty.gcode.3mf")) }
            fail("expected an error")
        } catch (e: EngineException) {
            assertEquals(EngineException.EMPTY_PLATE, e.code)
        }
        try {
            engine { openFile(File(work, "does-not-exist.stl")) }
            fail("expected an error")
        } catch (e: EngineException) {
            assertEquals(EngineException.FILE, e.code)
            assertTrue(e.message!!.isNotEmpty())
        }
        val broken = File(work, "broken.stl").apply { writeText("this is not a model") }
        try {
            engine { openFile(broken) }
            fail("expected an error")
        } catch (e: EngineException) {
            assertEquals(EngineException.FILE, e.code)
        }
        try {
            engine {
                openFile(model("cube20.stl"))
                importPending()
                // half of the cube sticks out over the right edge
                setInstanceTransform(0, 0, Vec3(350.0, 160.0, 10.0), Vec3.ZERO, Vec3.ONE)
                assertFalse(scene().allInside)
                slice(File(work, "out/outside.gcode.3mf"))
            }
            fail("expected an error")
        } catch (e: EngineException) {
            assertEquals(EngineException.OUTSIDE_PLATE, e.code)
        }
    }

    /**
     * What the engine says itself comes in the language of the app, like what the slicer says: the app shows it below
     * a title of its own. These sentences were English in every language.
     */
    @Test
    fun theEnginesOwnMessagesComeInTheSelectedLanguage() {
        fun message(block: EngineSession.() -> Unit): String {
            try {
                engine { block() }
            } catch (e: EngineException) {
                return e.message!!
            }
            throw AssertionError("expected an error")
        }
        val out = File(work, "out/none.gcode.3mf")
        assertEquals("Die Druckplatte ist leer.", message { slice(out) })
        assertEquals("Ungültiger Wert „abc“ für die Einstellung wall_loops", message { setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "abc") })
        assertEquals("Die letzte Platte kann nicht entfernt werden.", message { removePlate(0) })
        assertEquals("Es wurde noch keine Platte gesliced.", message { exportPlates(out) })
        assertEquals("Platte 1: nicht gesliced.", message { exportPlates(out, plates = listOf(0)) })
        val full = message { repeat(EngineSession.MAX_PLATES) { addPlate() } }
        assertEquals("Ein Projekt kann höchstens ${EngineSession.MAX_PLATES} Platten haben.", full)
        // English is as it was
        engine { setLanguage("en") }
        assertEquals("The plate is empty.", message { slice(out) })
        assertEquals("Invalid value \"abc\" for setting wall_loops", message { setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "abc") })
        assertEquals("No plate has been sliced.", message { exportPlates(out) })
        assertEquals("Plate 1: not sliced.", message { exportPlates(out, plates = listOf(0)) })
        assertEquals("A project can have at most ${EngineSession.MAX_PLATES} plates.", message { addPlate() })
    }

    @Test
    fun slicingCanBeCancelled() {
        val calls = AtomicInteger()
        try {
            engine {
                openFile(model("cube20.stl"))
                importPending()
                slice(File(work, "out/cancelled.gcode.3mf")) { percent, _ ->
                    calls.incrementAndGet()
                    if (percent >= 10) SlicerEngine.cancel()
                }
            }
            fail("expected the slicing to be cancelled")
        } catch (e: EngineException) {
            assertEquals(EngineException.CANCELED, e.code)
        }
        assertTrue(calls.get() > 0)
        // the engine is usable afterwards
        val result = engine { slice(File(work, "out/after-cancel.gcode.3mf")) }
        assertTrue(result.printable)
    }

    @Test
    fun aFailingListenerDoesNotBreakSlicing() {
        val result = engine {
            openFile(model("cube20.stl"))
            importPending()
            slice(File(work, "out/listener.gcode.3mf")) { _, _ -> throw IllegalStateException("listener failed") }
        }
        assertTrue(result.printable)
    }
}
