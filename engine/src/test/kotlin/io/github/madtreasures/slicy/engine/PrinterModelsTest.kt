package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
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
 * The engine with every printer model of the profiles: selection, slicing, changing the printer with a project on
 * the plate. Runs the real engine like [EngineTest] and is skipped unless the engine is given, see build.gradle.kts.
 */
class PrinterModelsTest {
    /** What the profiles say about a model. */
    private data class Expected(
        val name: String,
        val modelId: String,
        val width: Double,
        val depth: Double,
        val height: Double,
        val nozzleSlots: List<Int>,
        val mainExtruder: Int,
        val structure: String = "corexy",
    )

    /** The space that tool paths take up. */
    private class Extent {
        val min = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        val max = doubleArrayOf(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        var vertices = 0

        fun add(x: Double, y: Double, z: Double) {
            val p = doubleArrayOf(x, y, z)
            for (axis in 0..2) {
                if (p[axis] < min[axis]) min[axis] = p[axis]
                if (p[axis] > max[axis]) max[axis] = p[axis]
            }
            vertices++
        }

        override fun toString(): String =
            if (vertices == 0) "none" else String.format(Locale.ROOT, "x %.1f..%.1f y %.1f..%.1f z %.1f..%.1f", min[0], max[0], min[1], max[1], min[2], max[2])
    }

    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val H2D = "Bambu Lab H2D 0.4 nozzle"
        private const val A1_MINI = "Bambu Lab A1 mini 0.4 nozzle"
        private const val PROCESS_H2D = "0.20mm Standard @BBL H2D"
        private const val PLA_H2D = "Bambu PLA Basic @BBL H2D"
        private const val PETG_H2D = "Bambu PETG HF @BBL H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic"
        private const val PETG = "Bambu PETG HF"

        private val MODELS = listOf(
            Expected("Bambu Lab X1 Carbon", "BL-P001", 256.0, 256.0, 250.0, listOf(1), 1),
            Expected("Bambu Lab X1", "BL-P002", 256.0, 256.0, 250.0, listOf(1), 1),
            Expected("Bambu Lab X1E", "C13", 256.0, 256.0, 250.0, listOf(1), 1),
            Expected("Bambu Lab P1P", "C11", 256.0, 256.0, 250.0, listOf(1), 1),
            Expected("Bambu Lab P1S", "C12", 256.0, 256.0, 250.0, listOf(1), 1),
            Expected("Bambu Lab A1 mini", "N1", 180.0, 180.0, 180.0, listOf(1), 1, "i3"),
            Expected("Bambu Lab A1", "N2S", 256.0, 256.0, 256.0, listOf(1), 1, "i3"),
            Expected("Bambu Lab H2D", "O1D", 350.0, 320.0, 325.0, listOf(1, 1), 2),
            Expected("Bambu Lab H2D Pro", "O1E", 350.0, 320.0, 325.0, listOf(1, 1), 2),
            Expected("Bambu Lab H2S", "O1S", 340.0, 320.0, 340.0, listOf(1), 1),
            Expected("Bambu Lab P2S", "N7", 256.0, 256.0, 256.0, listOf(1), 1),
            Expected("Bambu Lab H2C", "O1C2", 330.0, 320.0, 325.0, listOf(1, 6), 2),
            Expected("Bambu Lab X2D", "N6", 256.0, 256.0, 261.0, listOf(1, 1), 1),
            Expected("Bambu Lab A2L", "N9", 330.0, 320.0, 325.0, listOf(1), 1, "i3"),
            Expected("Bambu Lab H3C", "N10", 330.0, 320.0, 325.0, listOf(9), 1),
            Expected("Bambu Lab P3C", "N11", 256.0, 256.0, 260.0, listOf(7), 1),
        )

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                PrinterModelsTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-models-test").toFile()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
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
        selectPrinter(H2D)
        resetSettings(EngineSession.SCOPE_PRINTER)
        selectProcess(PROCESS_H2D)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA_H2D, "#00AE42", 2)))
        resetSettings(EngineSession.filamentScope(0))
        setBedType("Textured PEI Plate")
    }

    private fun EngineSession.addCube(): Scene {
        openFile(model("cube20.stl"))
        return importPending()
    }

    /** The filament preset of the selected printer for a material ("Bambu PLA Basic"). */
    private fun EngineSession.preset(label: String): String =
        catalog().filaments.firstOrNull { it.label == label }?.name ?: throw AssertionError("no filament \"$label\" for ${catalog().printer}")

    private fun extent(paths: ToolpathData, accept: (role: Int) -> Boolean): Extent {
        val out = Extent()
        for (v in 0 until paths.vertexCount)
            if (accept(paths.roles[v].toInt()))
                out.add(paths.positions[3 * v].toDouble(), paths.positions[3 * v + 1].toDouble(), paths.positions[3 * v + 2].toDouble())
        return out
    }

    /**
     * Everything that is printed lies on the plate, below the height of the printer and where the nozzle of its
     * filament reaches. The start sequence of the printer (its own kind of line) is not part of this: several printers
     * purge the nozzle in front of the printable area.
     *
     * @param extruders per project filament the nozzle that prints it (1-based)
     * @param minVertices how many points the lines of the print have at least
     */
    private fun assertPrintedInside(what: String, paths: ToolpathData, scene: Scene, extruders: List<Int>, minVertices: Int = 100): Extent {
        class Limits(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double, val maxZ: Double) {
            override fun toString() = "x $minX..$maxX y $minY..$maxY z 0..$maxZ"
        }
        val bed = scene.bed
        val limits = extruders.map { nozzle ->
            val reach = bed.extruderAreas.getOrNull(nozzle - 1)?.takeIf { it.size >= 3 }
            Limits(
                minX = maxOf(bed.min.x, reach?.minOf { it.x } ?: bed.min.x),
                minY = maxOf(bed.min.y, reach?.minOf { it.y } ?: bed.min.y),
                maxX = minOf(bed.max.x, reach?.maxOf { it.x } ?: bed.max.x),
                maxY = minOf(bed.max.y, reach?.maxOf { it.y } ?: bed.max.y),
                maxZ = minOf(bed.height, bed.extruderHeights.getOrNull(nozzle - 1)?.takeIf { it > 0 } ?: bed.height),
            )
        }
        val printed = Extent()
        val tolerance = 1e-3
        var outside = 0
        var first = ""
        for (v in 0 until paths.vertexCount) {
            if (paths.roles[v].toInt() == SliceResult.ROLE_CUSTOM) continue
            val x = paths.positions[3 * v].toDouble()
            val y = paths.positions[3 * v + 1].toDouble()
            val z = paths.positions[3 * v + 2].toDouble()
            printed.add(x, y, z)
            val filament = paths.filaments[v].toInt()
            val limit = limits.getOrNull(filament) ?: throw AssertionError("$what: tool path of filament $filament, which the project does not have")
            val inside = x >= limit.minX - tolerance && x <= limit.maxX + tolerance && y >= limit.minY - tolerance && y <= limit.maxY + tolerance &&
                z > 0 && z <= limit.maxZ + tolerance
            if (!inside) {
                if (outside == 0) first = "($x, $y, $z) with filament ${filament + 1}, allowed $limit"
                outside++
            }
        }
        assertTrue("$what: the lines of the print have ${printed.vertices} points", printed.vertices >= minVertices)
        assertEquals("$what: points of the tool paths outside of what the printer reaches, the first one $first", 0, outside)
        return printed
    }

    private fun assertNear(what: String, expected: Point2, actual: Vec3, tolerance: Double = 1e-6) =
        assertTrue("$what: expected $expected, found $actual", abs(expected.x - actual.x) <= tolerance && abs(expected.y - actual.y) <= tolerance)

    /** Per filament of the print file the kind of hotend that prints it, as the file tells the printer. */
    private fun hotendKinds(file: File): List<String> = ZipFile(file).use { zip ->
        val info = zip.getInputStream(zip.getEntry("Metadata/slice_info.config")).readBytes().toString(Charsets.UTF_8)
        Regex("<filament [^>]*>").findAll(info).map { Regex("volume_type=\"([^\"]*)\"").find(it.value)?.groupValues?.get(1) ?: "" }.toList()
    }

    /** The slice is refused before anything is written, with [message]. */
    private fun EngineSession.assertRefused(message: String, output: File) {
        try {
            slice(output)
            fail("expected the slice to be refused: $message")
        } catch (e: EngineException) {
            assertEquals(message, EngineException.VALIDATION, e.code)
            assertEquals(message, e.message)
        }
        assertFalse(output.exists())
    }

    /** Whether a copy lies on one of the rectangles that the printer needs for itself. */
    private fun onExcludedPlace(bed: Bed, instance: SceneInstance): Boolean = bed.exclude.chunked(4).any { corners ->
        instance.min.x < corners.maxOf { it.x } && instance.max.x > corners.minOf { it.x } &&
            instance.min.y < corners.maxOf { it.y } && instance.max.y > corners.minOf { it.y }
    }

    @Test
    fun theCatalogListsEveryModelOfTheProfiles() {
        val (models, catalog) = engine { printerModels() to catalog() }
        assertEquals(models, catalog.printerModels)
        assertEquals(MODELS.map { it.name }, models.map { it.name })
        for ((expected, model) in MODELS.zip(models)) {
            val name = model.name
            assertEquals(name, expected.modelId, model.modelId)
            assertEquals(name, expected.nozzleSlots.size, model.nozzleCount)
            assertEquals(name, expected.nozzleSlots, model.nozzleSlots)
            assertEquals(name, expected.mainExtruder, model.mainExtruder)
            assertEquals(name, expected.width, model.bed.width, 1e-6)
            assertEquals(name, expected.depth, model.bed.depth, 1e-6)
            assertEquals(name, expected.height, model.bed.height, 1e-6)
            assertEquals(name, Point2(0.0, 0.0), model.bed.min)
            assertEquals(name, expected.structure, model.structure)
            assertEquals(name, listOf("0.2", "0.4", "0.6", "0.8"), model.nozzleDiameters)
            assertEquals(name, "0.4", model.defaultNozzle)
            assertEquals(name, model.nozzleDiameters, model.presets.map { it.nozzle })
            for (preset in model.presets) {
                assertEquals("$name ${preset.nozzle} nozzle", preset.name)
                assertEquals(preset.name, model.presetFor(preset.nozzle))
            }
            assertEquals(name, "Textured PEI Plate", model.defaultBedType)
            assertTrue(name, model.defaultBedType in model.bedTypes)
            assertEquals(name, expected.nozzleSlots.any { it > 1 }, model.hasNozzleRack)
        }
        assertEquals(64, models.sumOf { it.presets.size })
        assertEquals(64, models.flatMap { model -> model.presets.map { it.name } }.toSet().size)
        assertEquals(listOf("X1", "X1", "X1", "P1", "P1", "A1", "A1", "H2", "H2", "H2", "P2", "H2", "X2", "A2", "H3", "P3"), models.map { it.series })
        assertEquals("A1 mini", models[5].shortName)
        assertNull(models[5].presetFor("1.0"))
        // build plates: the profiles exclude some per model
        val beds = models.associate { it.shortName to it.bedTypes }
        assertEquals(listOf("High Temp Plate", "Textured PEI Plate", "Supertack Plate"), beds["A1 mini"])
        assertEquals(listOf("Cool Plate", "Engineering Plate", "High Temp Plate", "Textured PEI Plate", "Supertack Plate"), beds["P1S"])
        assertEquals(listOf("Engineering Plate", "High Temp Plate", "Textured PEI Plate", "Supertack Plate"), beds["H2D"])
        for (model in listOf("H2C", "H3C", "P3C"))
            assertEquals(model, listOf("Engineering Plate", "Textured PEI Plate", "Supertack Plate"), beds[model])

        // nothing chosen yet: the H2D with its 0.4 mm nozzles
        assertEquals(H2D, catalog.printer)
        assertEquals("Bambu Lab H2D", catalog.printerModel)
        assertEquals("O1D", catalog.currentModel!!.modelId)
        assertEquals(listOf(1, 1), catalog.extruders.map { it.nozzleSlots })
        assertEquals(listOf(1, 1), catalog.extruders.map { it.nozzleCount })
        assertEquals("Bambu Lab A1 mini", catalog.printerModelById("N1")!!.name)
        assertNull(catalog.printerModelById("unknown"))

        // the list of printer presets holds those of the selected model, its nozzle sizes, as when there was one model only
        assertEquals(catalog.currentModel!!.presets.map { PrinterPreset(it.name, "Bambu Lab H2D", it.nozzle) }, catalog.printers)
        assertEquals(H2D, catalog.currentPrinter!!.name)
        val mini = engine {
            selectPrinter(A1_MINI)
            catalog()
        }
        assertEquals(mini.currentModel!!.presets.map { PrinterPreset(it.name, "Bambu Lab A1 mini", it.nozzle) }, mini.printers)
        assertEquals(listOf("0.2", "0.4", "0.6", "0.8"), mini.printers.map { it.nozzle })
        assertEquals("0.4", mini.currentPrinter!!.nozzle)
        assertEquals(models, mini.printerModels)
    }

    @Test
    fun modelsAreReadFromJsonWithAndWithoutTheNewFields() {
        // a catalogue of an engine that knows no models yet
        val old = Catalog.parse("""{"printer":"P","printers":[{"name":"P","model":"M","nozzle":"0.4"}],"extruders":[{"index":1,"nozzle_diameter":0.4,"nozzle_type":"Standard"}]}""")
        assertEquals(emptyList<PrinterModel>(), old.printerModels)
        assertEquals("", old.printerModel)
        assertNull(old.currentModel)
        assertEquals(1, old.extruders.single().nozzleSlots)
        assertEquals(1, old.extruders.single().nozzleCount)
        assertEquals(emptyMap<String, Int>(), old.extruders.single().nozzleKinds)
        assertEquals("", SliceResult.parse("""{"printable":true}""").printerModel)
        // warnings of an engine that gives only their texts
        val plain = SliceResult.parse("""{"printable":true,"warnings":["a","b"]}""")
        assertEquals(listOf(SliceWarning("a"), SliceWarning("b")), plain.warningDetails)
        val coded = SliceResult.parse(
            """{"printable":true,"warnings":["Timelapse"],"warning_details":[{"text":"Timelapse","key":"not_support_traditional_timelapse","code":"10018003"}]}"""
        )
        assertEquals(listOf(SliceWarning("Timelapse", "not_support_traditional_timelapse", "10018003")), coded.warningDetails)
        val rack = Catalog.parse(
            """{"extruders":[{"index":1,"nozzle_type":"Hybrid","nozzle_types":["Standard","TPU285","Hybrid"],"nozzle_slots":9,"nozzle_count":9,
                |"nozzle_kinds":{"Standard":8,"TPU285":1}}]}""".trimMargin()
        ).extruders.single()
        assertEquals(mapOf("Standard" to 8, "TPU285" to 1), rack.nozzleKinds)

        val models = PrinterModel.parseList(
            """[{"name":"Bambu Lab Test","model_id":"T1","series":"T","nozzle_diameters":["0.4","0.6"],"default_nozzle":"0.4",
                |"presets":[{"nozzle":"0.4","name":"Bambu Lab Test 0.4 nozzle"},{"nozzle":"0.6","name":"Bambu Lab Test 0.6 nozzle"}],
                |"nozzle_count":2,"nozzle_slots":[1,6],"main_extruder":2,"bed":{"width":330,"depth":320,"height":325,"min":[0,0]},
                |"structure":"corexy","bed_types":["Textured PEI Plate"],"default_bed_type":"Textured PEI Plate"},{"name":"Bare"}]""".trimMargin()
        )
        assertEquals(2, models.size)
        val model = models[0]
        assertEquals("Test", model.shortName)
        assertEquals("T1", model.modelId)
        assertEquals(listOf("0.4", "0.6"), model.nozzleDiameters)
        assertEquals("Bambu Lab Test 0.6 nozzle", model.presetFor("0.6"))
        assertEquals(listOf(1, 6), model.nozzleSlots)
        assertTrue(model.hasNozzleRack)
        assertEquals(2, model.mainExtruder)
        assertEquals(BedSize(330.0, 320.0, 325.0), model.bed)
        // without the ids of the network the model id is the only one
        assertEquals(listOf("T1"), model.modelIds)
        assertEquals(emptyList<String>(), model.serialPrefixes)
        assertTrue(model.hasId("T1"))
        val announced = PrinterModel.parseList("""[{"name":"N","model_id":"T2","model_ids":["T2","T2-V2"],"serial_prefixes":["0AB"]}]""").single()
        assertEquals(listOf("T2", "T2-V2"), announced.modelIds)
        assertEquals(listOf("0AB"), announced.serialPrefixes)
        assertTrue(announced.hasId("T2-V2"))
        assertFalse(announced.hasId(""))
        // what is missing gets a harmless value
        val bare = models[1]
        assertEquals(1, bare.nozzleCount)
        assertEquals(listOf(1), bare.nozzleSlots)
        assertEquals("0.4", bare.defaultNozzle)
        assertFalse(bare.hasNozzleRack)
        assertNull(bare.presetFor("0.4"))
    }

    @Test
    fun everyModelSlicesACubeInsideItsBed() {
        val table = mutableListOf<String>()
        for (expected in MODELS) engine {
            val model = printerModels().first { it.name == expected.name }
            clearScene()
            selectPrinter(model)
            val catalog = catalog()
            val name = model.name
            assertEquals("$name 0.4 nozzle", catalog.printer)
            assertEquals(name, catalog.printerModel)
            assertEquals(name, model.modelId, catalog.printerModelId)
            assertEquals(name, model, catalog.currentModel)
            assertEquals(name, model.presets.map { it.name }, catalog.printers.map { it.name })
            assertEquals(name, model.bedTypes, catalog.bedTypes.map { it.key })
            assertEquals(name, model.mainExtruder, catalog.mainExtruder)
            assertEquals(name, model.nozzleSlots, catalog.extruders.map { it.nozzleSlots })
            assertTrue(name, catalog.extruders.all { it.nozzleDiameter == 0.4 })
            assertTrue(name, catalog.currentProcess!!.isDefault)
            assertEquals(name, 0.2, catalog.currentProcess!!.layerHeight, 1e-9)
            // the filament came along as the same material, on the nozzle that prints by default
            val filament = catalog.projectFilaments.single()
            assertEquals(name, PLA, filament.label)
            assertEquals(name, "GFA00", filament.id)
            assertEquals(name, "#00AE42", filament.color)
            assertEquals(name, model.mainExtruder, filament.extruder)

            val scene = addCube()
            assertTrue(name, scene.allInside)
            assertEquals(name, expected.width, scene.bed.width, 1e-6)
            assertEquals(name, expected.depth, scene.bed.depth, 1e-6)
            assertEquals(name, expected.height, scene.bed.height, 1e-6)
            assertEquals(name, if (model.nozzleCount > 1) model.nozzleCount else 0, scene.bed.extruderAreas.count { it.size >= 3 })
            val cube = scene.objects.single().instances.single()

            val output = File(work, "out/${model.modelId}.gcode.3mf")
            val result = slice(output)
            assertTrue("$name: ${result.errors}", result.printable)
            assertEquals(name, emptyList<String>(), result.errors)
            assertEquals(name, 100, result.layers)
            assertEquals(name, 20.0, result.height, 1e-6)
            assertTrue("$name: ${result.timeSeconds} s", result.timeSeconds in 600..2400)
            assertTrue("$name: ${result.weightGrams} g", result.weightGrams in 3.0..5.0)
            assertEquals(name, model.modelId, result.printerModelId)
            assertEquals(name, name, result.printerModel)
            assertEquals(name, catalog.printer, result.printer)
            assertEquals(name, 0.4, result.nozzleDiameter, 1e-9)
            assertEquals(name, model.mainExtruder, result.filaments.single().extruder)
            assertFalse(name, result.wipeTower)
            assertTrue(name, output.length() > 10_000)

            val paths = toolpaths()
            assertEquals(name, 100, paths.layerCount)
            val printed = assertPrintedInside(name, paths, scene, listOf(model.mainExtruder))
            // the lines of the print are where the scene shows the cube
            assertTrue("$name: printed $printed, cube ${cube.min}..${cube.max}", printed.min[0] >= cube.min.x - 0.5 && printed.max[0] <= cube.max.x + 0.5)
            assertTrue("$name: printed $printed, cube ${cube.min}..${cube.max}", printed.min[1] >= cube.min.y - 0.5 && printed.max[1] <= cube.max.y + 0.5)
            assertTrue("$name: printed $printed", printed.max[0] - printed.min[0] > 19 && printed.max[1] - printed.min[1] > 19)
            assertEquals(name, 20.0, printed.max[2], 1e-3)
            val startSequence = extent(paths) { it == SliceResult.ROLE_CUSTOM }
            releaseToolpaths()
            table += String.format(
                Locale.ROOT, "%-19s | %-7s | %-9s | %4d s | %3d | %.2f g | %.0f x %.0f x %.0f | %s | %s",
                name, model.modelId, if (result.printable) "printable" else "NOT", result.timeSeconds, result.layers, result.weightGrams,
                scene.bed.width, scene.bed.depth, scene.bed.height, printed, startSequence,
            )
        }
        assertEquals(MODELS.size, table.size)
        println("PRINTER TABLE | model | id | result | time | layers | filament | bed | printed lines | start sequence of the printer")
        table.forEach { println("PRINTER TABLE | $it") }
    }

    @Test
    fun otherNozzleSizesSlice() {
        for ((name, nozzle) in listOf("Bambu Lab A1 mini" to "0.2", "Bambu Lab P1S" to "0.6", "Bambu Lab H2D" to "0.8")) engine {
            val model = printerModels().first { it.name == name }
            clearScene()
            selectPrinter(model, nozzle)
            val what = "$name $nozzle"
            val catalog = catalog()
            assertEquals("$name $nozzle nozzle", catalog.printer)
            assertEquals(what, nozzle, catalog.currentPrinter!!.nozzle)
            assertTrue(what, catalog.extruders.all { it.nozzleDiameter == nozzle.toDouble() })
            // the process that the profiles suggest for this nozzle, not one of the previous nozzle
            val process = catalog.currentProcess!!
            assertTrue(what, process.isDefault)
            assertEquals(what, nozzle.toDouble() / 2, process.layerHeight, 1e-9)
            assertEquals(what, PLA, catalog.projectFilaments.single().label)

            val scene = addCube()
            val result = slice(File(work, "out/${model.modelId}-$nozzle.gcode.3mf"))
            assertTrue("$what: ${result.errors}", result.printable)
            assertEquals(what, nozzle.toDouble(), result.nozzleDiameter, 1e-9)
            assertEquals(what, model.modelId, result.printerModelId)
            assertEquals(what, ceil(20.0 / process.layerHeight - 1e-6).toInt(), result.layers)
            assertTrue("$what: ${result.timeSeconds} s", result.timeSeconds in 300..3600)
            assertTrue("$what: ${result.weightGrams} g", result.weightGrams in 3.0..6.0)
            assertPrintedInside(what, toolpaths(), scene, listOf(model.mainExtruder))
            releaseToolpaths()
            println("NOZZLE TABLE | $what | ${process.name} | ${result.timeSeconds} s | ${result.layers} layers | ${result.weightGrams} g")
        }
        try {
            engine { selectPrinter(printerModels().first(), "1.0") }
            fail("expected an error")
        } catch (e: EngineException) {
            assertEquals(EngineException.ERROR, e.code)
        }
        try {
            engine { selectPrinter("Bambu Lab H2D 1.0 nozzle") }
            fail("expected an error")
        } catch (e: EngineException) {
            assertTrue(e.code.isNotEmpty())
        }
        assertEquals("Bambu Lab H2D 0.8 nozzle", engine { catalog() }.printer)
    }

    @Test
    fun everyNozzleSizeOfEveryModelSlices() {
        val table = mutableListOf<String>()
        for (model in engine { printerModels() }) for (preset in model.presets.filter { it.nozzle != "0.4" }) engine {
            clearScene()
            selectPrinter(model, preset.nozzle)
            val what = "${model.name} ${preset.nozzle}"
            val catalog = catalog()
            assertEquals(what, preset.name, catalog.printer)
            assertEquals(what, model.modelId, catalog.printerModelId)
            // the nozzle sizes to choose from are those of this model
            assertEquals(what, model.presets.map { PrinterPreset(it.name, model.name, it.nozzle) }, catalog.printers)
            assertTrue(what, catalog.extruders.all { it.nozzleDiameter == preset.nozzle.toDouble() })
            val process = catalog.currentProcess!!
            assertTrue(what, process.isDefault)
            assertEquals(what, preset.nozzle.toDouble() / 2, process.layerHeight, 1e-9)
            val filament = catalog.projectFilaments.single()
            assertEquals(what, PLA, filament.label)
            assertEquals(what, model.mainExtruder, filament.extruder)

            val scene = addCube()
            assertTrue(what, scene.allInside)
            val result = slice(File(work, "out/${model.modelId}-${preset.nozzle}.gcode.3mf"))
            assertTrue("$what: ${result.errors}", result.printable)
            assertEquals(what, preset.nozzle.toDouble(), result.nozzleDiameter, 1e-9)
            assertEquals(what, model.modelId, result.printerModelId)
            assertEquals(what, preset.name, result.printer)
            assertEquals(what, ceil(20.0 / process.layerHeight - 1e-6).toInt(), result.layers)
            assertTrue("$what: ${result.timeSeconds} s", result.timeSeconds in 300..4500)
            assertTrue("$what: ${result.weightGrams} g", result.weightGrams in 3.0..7.0)
            assertPrintedInside(what, toolpaths(), scene, listOf(model.mainExtruder))
            releaseToolpaths()
            table += String.format(
                Locale.ROOT, "%-21s | %-35s | %4d s | %3d layers | %.2f g",
                "${model.shortName} ${preset.nozzle}", process.name, result.timeSeconds, result.layers, result.weightGrams,
            )
        }
        assertEquals(48, table.size)
        table.forEach { println("ALL NOZZLES | $it") }
    }

    @Test
    fun aSingleNozzlePrinterPrintsTwoFilaments() {
        engine {
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            setFilaments(listOf(FilamentChoice(preset(PLA), "#FF0000", 1), FilamentChoice(preset(PETG), "#0000FF", 1)))
            addCube()
            addCube()
            assertNull(scene().wipeTower)
            val one = slice(File(work, "out/a1-one-filament.gcode.3mf"))
            assertTrue(one.errors.toString(), one.printable)
            assertFalse(one.wipeTower)
            assertEquals(0, one.filamentChanges)
            assertEquals(listOf(0), one.filaments.map { it.index })

            setObjectFilament(1, -1, 2)
            val scene = scene()
            assertEquals(listOf(1, 2), scene.filamentsUsed)
            val tower = scene.wipeTower
            assertNotNull(tower)
            assertTrue(scene.allInside)
            val two = slice(File(work, "out/a1-two-filaments.gcode.3mf"))
            assertTrue(two.errors.toString(), two.printable)
            assertEquals("N2S", two.printerModelId)
            assertTrue(two.wipeTower)
            // a change in every layer, and the nozzle is flushed at every one of them
            assertTrue("changes: ${two.filamentChanges}", two.filamentChanges >= 99)
            assertEquals(listOf(0, 1), two.filaments.map { it.index })
            assertEquals(listOf("PLA", "PETG"), two.filaments.map { it.type })
            assertEquals(listOf(1, 1), two.filaments.map { it.extruder })
            assertTrue(two.filaments.all { it.usedGrams > 3.5 })
            assertTrue("one filament ${one.weightGrams} g, two ${two.weightGrams} g", two.weightGrams > one.weightGrams + 10)

            val paths = toolpaths()
            assertPrintedInside("A1 with two filaments", paths, scene, listOf(1, 1))
            // the prime tower stands where the scene announced it
            var inTower = 0
            for (v in 0 until paths.vertexCount) {
                val x = paths.positions[3 * v]
                val y = paths.positions[3 * v + 1]
                if (x >= tower!!.x - 1 && x <= tower.x + tower.width + 1 && y >= tower.y - 1 && y <= tower.y + tower.depth + 1) inTower++
            }
            assertTrue("tool path points in the prime tower: $inTower", inTower > 1000)
            releaseToolpaths()
            println("TWO FILAMENTS | A1 | one filament ${one.weightGrams} g ${one.timeSeconds} s | two ${two.weightGrams} g ${two.timeSeconds} s, ${two.filamentChanges} changes")
        }
    }

    @Test
    fun theH2dPrintsTwoFilamentsWithTwoNozzles() {
        engine {
            setFilaments(listOf(FilamentChoice(PLA_H2D, "#FF0000", 2), FilamentChoice(PETG_H2D, "#0000FF", 1)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            val scene = scene()
            assertNotNull(scene.wipeTower)
            assertTrue(scene.allInside)
            val result = slice(File(work, "out/h2d-two-filaments.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals("O1D", result.printerModelId)
            assertTrue(result.wipeTower)
            assertEquals(listOf(0, 1), result.filaments.map { it.index })
            assertEquals(listOf(2, 1), result.filaments.map { it.extruder })
            assertEquals(listOf("PLA", "PETG"), result.filaments.map { it.type })
            assertTrue(result.filaments.all { it.usedGrams > 3.5 })
            // every filament has a nozzle of its own: nothing is flushed
            assertTrue("${result.weightGrams} g", result.weightGrams < 25)
            assertPrintedInside("H2D with two filaments", toolpaths(), scene, listOf(2, 1))
            releaseToolpaths()
            println("TWO FILAMENTS | H2D | ${result.weightGrams} g ${result.timeSeconds} s, ${result.filamentChanges} changes")
        }
    }

    @Test
    fun aPrinterWhoseMainNozzleIsTheLeftOnePrintsWithBoth() {
        engine {
            selectPrinter("Bambu Lab X2D 0.4 nozzle")
            assertEquals(1, catalog().mainExtruder)
            assertEquals(listOf(1), catalog().projectFilaments.map { it.extruder })
            val pla = preset(PLA)
            setFilaments(listOf(FilamentChoice(pla, "#FF0000", 1), FilamentChoice(pla, "#0000FF", 2)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            val scene = scene()
            assertEquals(2, scene.bed.extruderAreas.size)
            assertNotNull(scene.wipeTower)
            assertTrue(scene.allInside)
            val result = slice(File(work, "out/x2d-two-nozzles.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals("N6", result.printerModelId)
            assertTrue(result.wipeTower)
            assertEquals(listOf(0, 1), result.filaments.map { it.index })
            assertEquals(listOf(1, 2), result.filaments.map { it.extruder })
            // every filament has a nozzle of its own: nothing is flushed
            assertTrue("${result.weightGrams} g", result.weightGrams < 25)
            assertPrintedInside("X2D with two nozzles", toolpaths(), scene, listOf(1, 2))
            releaseToolpaths()
            println("TWO FILAMENTS | X2D | ${result.weightGrams} g ${result.timeSeconds} s, ${result.filamentChanges} changes")
        }
    }

    @Test
    fun changingThePrinterTakesTheProjectAlong() {
        val settingKeys = listOf("layer_height", "sparse_infill_density", "enable_support")
        fun EngineSession.processValues() = describeSettings(EngineSession.SCOPE_PROCESS, settingKeys)
        fun EngineSession.temperature() = describeSettings(EngineSession.filamentScope(0), listOf("nozzle_temperature")).single().value
        fun EngineSession.retraction() = describeSettings(EngineSession.SCOPE_PRINTER, listOf("retraction_length")).single()
        engine {
            setFilaments(listOf(FilamentChoice(PLA_H2D, "#FF0000", 2), FilamentChoice(PETG_H2D, "#0000FF", 1)))
            addCube()
            openFile(model("tshape.stl"))
            importPending()
            setObjectFilament(1, -1, 2)
            setSetting(EngineSession.SCOPE_PROCESS, "layer_height", "0.16")
            setSetting(EngineSession.SCOPE_PROCESS, "sparse_infill_density", "25%")
            setSetting(EngineSession.SCOPE_PROCESS, "enable_support", "1")
            setSetting(EngineSession.filamentScope(0), "nozzle_temperature", "215")
            setSetting(EngineSession.SCOPE_PRINTER, "retraction_length", "1.7")
            assertTrue(retraction().modified)
            val before = scene()
            assertTrue(before.allInside)
            val places = before.objects.map { it.instances[0].offset }
            assertTrue(slice(File(work, "out/change-h2d.gcode.3mf")).printable)
            assertTrue(toolpaths().vertexCount > 0)

            // --- to the small printer with one nozzle ---
            selectPrinter(A1_MINI)
            assertEquals("the slice result belongs to the other printer", 0, toolpaths().vertexCount)
            var catalog = catalog()
            assertEquals(A1_MINI, catalog.printer)
            assertEquals("N1", catalog.printerModelId)
            assertEquals("0.20mm Standard", catalog.currentProcess!!.label)
            assertTrue(catalog.processModified)
            assertEquals(listOf("0.16", "25%", "1"), processValues().map { it.value })
            assertTrue(processValues().all { it.modified })
            assertEquals(listOf(PLA, PETG), catalog.projectFilaments.map { it.label })
            assertEquals(listOf("PLA", "PETG"), catalog.projectFilaments.map { it.type })
            assertEquals(listOf("#FF0000", "#0000FF"), catalog.projectFilaments.map { it.color })
            assertEquals(listOf(1, 1), catalog.projectFilaments.map { it.extruder })
            assertTrue(catalog.projectFilaments.all { p -> catalog.filaments.any { it.name == p.preset } })
            assertTrue(catalog.projectFilaments.none { it.preset == PLA_H2D || it.preset == PETG_H2D })
            // the changed temperature belongs to the material and came along; the retraction belonged to the H2D
            assertEquals(listOf(true, false), catalog.projectFilaments.map { it.modified })
            assertEquals("215", temperature())
            assertFalse(retraction().modified)

            var scene = scene()
            assertEquals(180.0, scene.bed.width, 1e-6)
            assertEquals(2, scene.objects.size)
            assertTrue(scene.allInside)
            assertEquals(listOf(1, 2), scene.objects.map { it.filament })
            // the layout was moved as a whole
            val small = scene.objects.map { it.instances[0].offset }
            assertEquals(places[1].x - places[0].x, small[1].x - small[0].x, 1e-6)
            assertEquals(places[1].y - places[0].y, small[1].y - small[0].y, 1e-6)
            assertTrue(abs(small[0].x - places[0].x) > 1)
            val tower = scene.wipeTower!!
            assertTrue(tower.x >= 0 && tower.y >= 0 && tower.x + tower.width <= 180 && tower.y + tower.depth <= 180)
            val onMini = slice(File(work, "out/change-a1mini.gcode.3mf"))
            assertTrue(onMini.errors.toString(), onMini.printable)
            assertEquals("N1", onMini.printerModelId)
            assertEquals(listOf(1, 1), onMini.filaments.map { it.extruder })
            // the T shape is 35 mm high: a first layer of 0.2 mm and 218 of 0.16 mm
            assertEquals(35.0, before.objects[1].size.z, 1e-6)
            assertEquals(219, onMini.layers)
            assertTrue(onMini.supportUsed)
            assertPrintedInside("A1 mini after the change", toolpaths(), scene, listOf(1, 1))

            // --- and back ---
            selectPrinter(H2D)
            assertEquals(0, toolpaths().vertexCount)
            catalog = catalog()
            assertEquals(PROCESS_H2D, catalog.process)
            assertEquals(listOf(PLA_H2D, PETG_H2D), catalog.projectFilaments.map { it.preset })
            assertEquals(listOf("#FF0000", "#0000FF"), catalog.projectFilaments.map { it.color })
            // a printer with one nozzle does not know which filament was on the left: both are on the main nozzle
            assertEquals(listOf(2, 2), catalog.projectFilaments.map { it.extruder })
            assertEquals(listOf("0.16", "25%", "1"), processValues().map { it.value })
            assertEquals("215", temperature())
            assertFalse(retraction().modified)
            scene = scene()
            assertTrue(scene.allInside)
            // what is on the plate stays where it is
            for (i in small.indices) assertNear("object $i", Point2(small[i].x, small[i].y), scene.objects[i].instances[0].offset)
            val back = slice(File(work, "out/change-h2d-again.gcode.3mf"))
            assertTrue(back.errors.toString(), back.printable)
            assertEquals("O1D", back.printerModelId)
            assertPrintedInside("H2D after the change", toolpaths(), scene, listOf(2, 2))

            // --- another nozzle size: what depends on it is not taken along ---
            selectPrinter("Bambu Lab H2D 0.2 nozzle")
            catalog = catalog()
            assertEquals(0.1, catalog.currentProcess!!.layerHeight, 1e-9)
            assertEquals(listOf("0.1", "25%", "1"), processValues().map { it.value })
            assertEquals(listOf(false, true, true), processValues().map { it.modified })
            assertEquals(listOf(PLA, PETG), catalog.projectFilaments.map { it.label })
            assertEquals("215", temperature())
            val fine = slice(File(work, "out/change-h2d-02.gcode.3mf"))
            assertTrue(fine.errors.toString(), fine.printable)
            assertEquals(0.2, fine.nozzleDiameter, 1e-9)
            releaseToolpaths()
        }
    }

    @Test
    fun aMaterialThatTheNewPrinterLacksIsReplaced() {
        engine {
            val h2d = catalog().filaments
            val tpu = h2d.first { it.label == "Bambu TPU 85A" }
            val abs = h2d.first { it.label == "Bambu ABS" }
            setFilaments(listOf(FilamentChoice(tpu.name, "#123456", 2), FilamentChoice(abs.name, "#654321", 1)))
            setSetting(EngineSession.filamentScope(0), "nozzle_temperature", "233")
            setSetting(EngineSession.filamentScope(1), "nozzle_temperature", "263")
            assertEquals(listOf(true, true), catalog().projectFilaments.map { it.modified })

            selectPrinter(A1_MINI)
            val catalog = catalog()
            assertTrue(catalog.filaments.none { it.label == tpu.label || it.label == abs.label })
            assertTrue(catalog.filaments.none { it.type == "ABS" })
            val now = catalog.projectFilaments
            assertEquals(2, now.size)
            assertTrue(now.all { p -> catalog.filaments.any { it.name == p.preset } })
            // another flexible material of the same vendor
            assertEquals("TPU", now[0].type)
            assertEquals("Bambu Lab", catalog.filamentPreset(now[0].preset)!!.vendor)
            // the A1 mini prints no ABS at all: the material that the printer starts with takes its place
            assertEquals(PLA, now[1].label)
            assertEquals(listOf("#123456", "#654321"), now.map { it.color })
            assertEquals(listOf(1, 1), now.map { it.extruder })
            // what was changed for the previous materials does not apply to other ones
            assertEquals(listOf(false, false), now.map { it.modified })
            println("FILAMENTS | ${tpu.label} and ${abs.label} of the H2D became ${now[0].label} and ${now[1].label} on the A1 mini")
        }
    }

    @Test
    fun anObjectThatOnlyFitsTheBiggerBedIsPutBesideThePlate() {
        engine {
            addCube()
            // a slab of 200 x 200 x 2 mm
            setInstanceTransform(0, 0, Vec3(175.0, 160.0, 1.0), Vec3.ZERO, Vec3(10.0, 10.0, 0.1))
            dropToBed(0)
            assertTrue(scene().allInside)

            selectPrinter(A1_MINI)
            val small = scene()
            assertEquals(180.0, small.bed.width, 1e-6)
            assertFalse(small.allInside)
            val slab = small.objects.single().instances.single()
            assertFalse(slab.inside)
            assertEquals(200.0, slab.max.x - slab.min.x, 1e-6)
            assertEquals(200.0, slab.max.y - slab.min.y, 1e-6)
            assertTrue("the slab lies at x ${slab.min.x}..${slab.max.x}", slab.min.x >= small.bed.max.x)
            try {
                slice(File(work, "out/too-large.gcode.3mf"))
                fail("expected an error")
            } catch (e: EngineException) {
                assertEquals(EngineException.OUTSIDE_PLATE, e.code)
            }

            selectPrinter(H2D)
            val large = scene()
            assertTrue(large.allInside)
            val again = large.objects.single().instances.single()
            assertTrue(again.inside)
            assertEquals(200.0, again.max.x - again.min.x, 1e-6)
            assertEquals(200.0, again.max.y - again.min.y, 1e-6)
            assertEquals(2.0, again.max.z - again.min.z, 1e-6)
            assertEquals(0.0, again.min.z, 1e-6)
            val result = slice(File(work, "out/slab-h2d.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(10, result.layers)
            assertPrintedInside("slab on the H2D", toolpaths(), large, listOf(2))
            releaseToolpaths()
        }
    }

    @Test
    fun objectsThatTheNewNozzleDoesNotReachAreMoved() {
        engine {
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            addCube()
            // at the left edge of the plate
            setInstanceTransform(0, 0, Vec3(12.0, 128.0, 10.0), Vec3.ZERO, Vec3.ONE)
            assertTrue(scene().allInside)
            // the main nozzle of the H2D is the right one, which does not reach the left 25 mm of the plate
            selectPrinter(H2D)
            assertEquals(listOf(2), catalog().projectFilaments.map { it.extruder })
            val scene = scene()
            assertTrue(scene.allInside)
            val cube = scene.objects.single().instances.single()
            val reach = scene.bed.extruderAreas[1]
            assertEquals(25.0, reach.minOf { it.x }, 1e-6)
            assertTrue("the cube lies at x ${cube.min.x}..${cube.max.x}", cube.min.x >= reach.minOf { it.x } && cube.max.x <= reach.maxOf { it.x })
            val result = slice(File(work, "out/moved-into-reach.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertPrintedInside("cube moved into reach", toolpaths(), scene, listOf(2))
            releaseToolpaths()
        }
    }

    @Test
    fun switchingBackAndForthKeepsTheProject() {
        val route = listOf(
            A1_MINI, H2D, "Bambu Lab H3C 0.4 nozzle", "Bambu Lab X2D 0.6 nozzle", "Bambu Lab H2C 0.4 nozzle", "Bambu Lab P1S 0.2 nozzle",
            "Bambu Lab A2L 0.8 nozzle", "Bambu Lab P3C 0.4 nozzle", A1_MINI, H2D,
        )
        val sliceOn = setOf(A1_MINI, "Bambu Lab H3C 0.4 nozzle", "Bambu Lab X2D 0.6 nozzle", H2D)
        engine {
            setFilaments(listOf(FilamentChoice(PLA_H2D, "#FF0000", 2), FilamentChoice(PETG_H2D, "#0000FF", 1)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "3")
            repeat(2) { round ->
                for (printer in route) {
                    selectPrinter(printer)
                    val what = "round $round, $printer"
                    val catalog = catalog()
                    assertEquals(what, printer, catalog.printer)
                    assertEquals(what, listOf("PLA", "PETG"), catalog.projectFilaments.map { it.type })
                    assertEquals(what, listOf("#FF0000", "#0000FF"), catalog.projectFilaments.map { it.color })
                    assertTrue(what, catalog.projectFilaments.all { it.extruder in 1..catalog.extruders.size })
                    assertTrue(what, catalog.projectFilaments.all { p -> catalog.filaments.any { it.name == p.preset } })
                    assertTrue(what, catalog.processes.any { it.name == catalog.process })
                    assertTrue(what, catalog.bedTypes.any { it.key == catalog.bedType })
                    assertEquals(what, "3", describeSettings(EngineSession.SCOPE_PROCESS, listOf("wall_loops")).single().value)
                    val scene = scene()
                    assertEquals(what, 2, scene.objects.size)
                    assertTrue(what, scene.allInside)
                    assertEquals(what, listOf(1, 2), scene.filamentsUsed)
                    assertEquals(what, 0, toolpaths().vertexCount)
                    if (printer in sliceOn) {
                        val result = slice(File(work, "out/route-$round.gcode.3mf"))
                        assertTrue("$what: ${result.errors}", result.printable)
                        assertEquals(what, catalog.printerModelId, result.printerModelId)
                        assertEquals(what, listOf(0, 1), result.filaments.map { it.index })
                        assertPrintedInside(what, toolpaths(), scene, catalog.projectFilaments.map { it.extruder })
                    }
                }
            }
        }
    }

    @Test
    fun buildPlatesFollowThePrinter() {
        engine {
            setBedType("High Temp Plate")
            assertEquals("High Temp Plate", catalog().bedType)
            // the H2C cannot use it: the plate that it is delivered with takes its place
            selectPrinter("Bambu Lab H2C 0.4 nozzle")
            val h2c = catalog()
            assertEquals("Textured PEI Plate", h2c.bedType)
            assertEquals(listOf("Engineering Plate", "Textured PEI Plate", "Supertack Plate"), h2c.bedTypes.map { it.key })
            try {
                setBedType("High Temp Plate")
                fail("expected an error")
            } catch (e: EngineException) {
                assertEquals(EngineException.ERROR, e.code)
            }
            setBedType("Engineering Plate")
            // a plate that the next printer can use as well stays
            selectPrinter("Bambu Lab P1S 0.4 nozzle")
            assertEquals("Engineering Plate", catalog().bedType)
            selectPrinter(A1_MINI)
            assertEquals("Textured PEI Plate", catalog().bedType)
        }
    }

    @Test
    fun aNozzleRackHoldsSeveralHotends() {
        engine {
            selectPrinter("Bambu Lab H2C 0.4 nozzle")
            assertEquals(listOf(1, 6), catalog().extruders.map { it.nozzleSlots })
            assertEquals(listOf(1, 6), catalog().extruders.map { it.nozzleCount })
            assertEquals(2, catalog().mainExtruder)
            val pla = preset(PLA)
            setFilaments(listOf(FilamentChoice(pla, "#FF0000", 2), FilamentChoice(pla, "#0000FF", 2)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            val scene = scene()
            try {
                val full = slice(File(work, "out/h2c-rack.gcode.3mf"))
                assertTrue(full.errors.toString(), full.printable)
                assertEquals("O1C2", full.printerModelId)
                assertEquals(listOf(2, 2), full.filaments.map { it.extruder })
                assertPrintedInside("H2C with a full rack", toolpaths(), scene, listOf(2, 2))

                // a single hotend on the right: both filaments go through it and it is flushed at every change
                setNozzleCount(2, 1)
                assertEquals(listOf(1, 1), catalog().extruders.map { it.nozzleCount })
                val one = slice(File(work, "out/h2c-one-hotend.gcode.3mf"))
                assertTrue(one.errors.toString(), one.printable)
                assertTrue("full rack ${full.weightGrams} g, one hotend ${one.weightGrams} g", one.weightGrams > full.weightGrams + 20)
                setNozzleCount(2, 2)
                val two = slice(File(work, "out/h2c-two-hotends.gcode.3mf"))
                assertEquals(full.weightGrams, two.weightGrams, 0.01)
                println("NOZZLE RACK | H2C, two filaments on the right | 6 hotends ${full.weightGrams} g ${full.timeSeconds} s | 1 hotend ${one.weightGrams} g ${one.timeSeconds} s")

                for ((extruder, count) in listOf(2 to 0, 2 to 7, 1 to 1, 3 to 1)) {
                    try {
                        setNozzleCount(extruder, count)
                        fail("expected an error for nozzle $extruder, $count hotends")
                    } catch (e: EngineException) {
                        assertEquals(EngineException.ERROR, e.code)
                    }
                }
                assertEquals(listOf(1, 2), catalog().extruders.map { it.nozzleCount })
                // the kind of hotend applies to the whole rack and keeps the number
                setNozzleVolumeType(2, "High Flow")
                assertEquals(listOf("Standard", "High Flow"), catalog().extruders.map { it.nozzleType })
                assertEquals(listOf(1, 2), catalog().extruders.map { it.nozzleCount })
                assertTrue(slice(File(work, "out/h2c-high-flow.gcode.3mf")).printable)
            } finally {
                // the engine remembers the hotends of a model for as long as it runs
                setNozzleCount(2, 6)
                setNozzleVolumeType(2, "Standard")
            }
            assertEquals(listOf("Standard", "Standard"), catalog().extruders.map { it.nozzleType })
            assertEquals(listOf(1, 6), catalog().extruders.map { it.nozzleCount })

            // a printer without a rack
            selectPrinter(H2D)
            try {
                setNozzleCount(2, 2)
                fail("expected an error")
            } catch (e: EngineException) {
                assertEquals(EngineException.ERROR, e.code)
            }
        }
    }

    @Test
    fun aSettingSetBackToItsDefaultGivesEveryKindOfHotendItsOwnValueAgain() {
        /** What the G-code says it was made with, one value per nozzle. */
        fun speeds(file: File): String = ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry("Metadata/plate_1.gcode")).bufferedReader().useLines { lines ->
                lines.first { it.startsWith("; outer_wall_speed = ") }.substringAfter(" = ")
            }
        }
        val scope = EngineSession.SCOPE_PROCESS
        val key = listOf("outer_wall_speed")
        engine {
            try {
                // A standard hotend on the left, a high flow one on the right, which prints the first filament: the
                // profile has a speed for each kind, and the settings show that of the right one.
                setNozzleVolumeType(2, "High Flow")
                addCube()
                val untouched = File(work, "out/speeds-profile.gcode.3mf")
                slice(untouched)
                val profile = speeds(untouched)
                val (standard, highFlow) = profile.split(",")
                assertTrue("the profile has a speed for each kind of hotend: $profile", standard != highFlow)
                val shown = describeSettings(scope, key).single()
                assertEquals(highFlow, shown.default)
                assertFalse(shown.modified)

                // a value of the user applies to both kinds
                setSetting(scope, key.single(), "150")
                assertTrue(describeSettings(scope, key).single().modified)
                assertTrue(catalog().processModified)
                // A single setting is reset by setting the default that was shown. That is the value of one kind
                // only: the other one must get its own back, not this one.
                setSetting(scope, key.single(), shown.default)
                assertFalse(describeSettings(scope, key).single().modified)
                assertFalse(catalog().processModified)
                val reset = File(work, "out/speeds-reset.gcode.3mf")
                slice(reset)
                assertEquals(profile, speeds(reset))
            } finally {
                setNozzleVolumeType(2, "Standard")
            }
        }
    }

    /**
     * A printer profile lists the kinds of hotend that it has parameters for. Not all of them are made in every
     * nozzle size: 0.2 mm comes as Standard only, the E3D high flow hotend in 0.4 and 0.6 mm only (Bambu Studio's
     * nozzle_variant_exists()). Such a kind was offered, and choosing it did nothing.
     */
    @Test
    fun onlyKindsOfHotendThatAreMadeInTheNozzleSizeAreOffered() {
        fun made(nozzle: String, kind: String) = when {
            kind == "E3D High Flow" -> nozzle == "0.4" || nozzle == "0.6"
            nozzle == "0.2" -> kind == "Standard"
            else -> true
        }
        engine {
            val offered = LinkedHashMap<String, List<List<String>>>()
            for (model in printerModels()) for (preset in model.presets) {
                selectPrinter(preset.name)
                val extruders = catalog().extruders
                offered[preset.name] = extruders.map { it.nozzleTypes }
                for (extruder in extruders) {
                    assertTrue("${preset.name}: ${extruder.nozzleTypes}", extruder.nozzleTypes.isNotEmpty() && extruder.nozzleType in extruder.nozzleTypes)
                    for (kind in extruder.nozzleTypes) assertTrue("${preset.name}: $kind", made(preset.nozzle, kind))
                }
            }
            assertEquals(64, offered.size)
            // what is made stays offered
            assertEquals(listOf(listOf("Standard", "High Flow", "E3D High Flow"), listOf("Standard", "High Flow", "TPU High Flow", "E3D High Flow")), offered[H2D])
            assertEquals(listOf(listOf("Standard", "High Flow"), listOf("Standard", "High Flow")), offered["Bambu Lab H2D 0.8 nozzle"])
            assertEquals(listOf(listOf("Standard"), listOf("Standard")), offered["Bambu Lab H2D 0.2 nozzle"])

            // and a kind that is not offered is refused, on a single nozzle and on a rack
            for ((printer, extruder) in listOf("Bambu Lab X1 Carbon 0.2 nozzle" to 1, "Bambu Lab H2D 0.2 nozzle" to 2, "Bambu Lab H2C 0.2 nozzle" to 2)) {
                selectPrinter(printer)
                val before = catalog().extruders
                try {
                    setNozzleVolumeType(extruder, "High Flow")
                    fail("$printer took a high flow hotend")
                } catch (e: EngineException) {
                    assertEquals(EngineException.ERROR, e.code)
                }
                assertEquals(printer, before, catalog().extruders)
            }
        }
    }

    @Test
    fun theHotendsOfARackFollowTheNozzleSize() {
        engine {
            selectPrinter("Bambu Lab H2C 0.4 nozzle")
            addCube()
            try {
                setNozzleCount(2, 3)
                setNozzleVolumeType(2, "High Flow")
                // 0.2 mm hotends are not made for high flow: there the rack holds standard ones, and keeps them
                val route = listOf("0.6" to "High Flow", "0.2" to "Standard", "0.4" to "Standard", "0.8" to "Standard")
                for ((nozzle, kind) in route) {
                    selectPrinter("Bambu Lab H2C $nozzle nozzle")
                    val extruders = catalog().extruders
                    assertEquals(nozzle, listOf(1, 3), extruders.map { it.nozzleCount })
                    assertEquals(nozzle, listOf("Standard", kind), extruders.map { it.nozzleType })
                    assertTrue(nozzle, extruders.all { it.nozzleDiameter == nozzle.toDouble() })
                    val result = slice(File(work, "out/h2c-rack-$nozzle.gcode.3mf"))
                    assertTrue("$nozzle: ${result.errors}", result.printable)
                    assertEquals(nozzle, nozzle.toDouble(), result.nozzleDiameter, 1e-9)
                }
                // also after another printer was selected in between
                selectPrinter(A1_MINI)
                selectPrinter("Bambu Lab H2C 0.2 nozzle")
                assertEquals(listOf(1, 3), catalog().extruders.map { it.nozzleCount })
                assertTrue(slice(File(work, "out/h2c-rack-again.gcode.3mf")).printable)
            } finally {
                selectPrinter("Bambu Lab H2C 0.4 nozzle")
                setNozzleCount(2, 6)
                setNozzleVolumeType(2, "Standard")
            }
            assertEquals(listOf(1, 6), catalog().extruders.map { it.nozzleCount })
        }
    }

    @Test
    fun printersWithAHotendPerFilamentSlice() {
        for ((printer, slots) in listOf("Bambu Lab H3C 0.4 nozzle" to 9, "Bambu Lab P3C 0.4 nozzle" to 7)) engine {
            clearScene()
            selectPrinter(printer)
            val catalog = catalog()
            val extruder = catalog.extruders.single()
            assertEquals(printer, slots, extruder.nozzleSlots)
            assertEquals(printer, slots, extruder.nozzleCount)
            assertTrue(printer, "Standard" in extruder.nozzleTypes)
            val pla = preset(PLA)
            setFilaments(listOf(FilamentChoice(pla, "#FF0000", 1), FilamentChoice(pla, "#0000FF", 1)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            val scene = scene()
            assertTrue(printer, scene.allInside)
            val result = slice(File(work, "out/rack-${catalog.printerModelId}.gcode.3mf"))
            assertTrue("$printer: ${result.errors}", result.printable)
            assertEquals(printer, catalog.printerModelId, result.printerModelId)
            assertEquals(printer, listOf(1, 1), result.filaments.map { it.extruder })
            assertTrue(printer, result.wipeTower)
            // every filament has a hotend of its own: nothing is flushed
            assertTrue("$printer: ${result.weightGrams} g", result.weightGrams < 25)
            assertPrintedInside(printer, toolpaths(), scene, listOf(1, 1))
            releaseToolpaths()
            println("NOZZLE RACK | $printer, two filaments | ${result.weightGrams} g ${result.timeSeconds} s, hotends: ${extruder.nozzleType}")
        }
    }

    @Test
    fun aProjectWithSeveralPlatesIsImportedForAnyPrinter() {
        val project = File(work, "two-plates.3mf").also { TestProjects.twoPlates(it) }
        engine {
            // --- on the printer that the project was made for ---
            val info = openFile(project)
            assertTrue(info.isProject)
            assertEquals(2, info.objects)
            assertEquals(listOf("first", "second"), info.plates.map { it.name })
            assertEquals(listOf(1, 1), info.plates.map { it.objects })
            assertEquals(listOf("#FF8000", "#0080FF"), info.filaments.map { it.color })
            assertEquals(listOf("PLA", "PETG"), info.filaments.map { it.type })
            assertEquals(H2D, info.printer)
            assertEquals(0.16, info.layerHeight!!, 1e-9)
            assertEquals(listOf("sparse_infill_density"), info.settings.map { it.key })

            var scene = importPending(ImportOptions(plate = 2))
            assertEquals(listOf("cube30"), scene.objects.map { it.name })
            assertEquals(2, scene.objects[0].filament)
            assertTrue(scene.allInside)
            // the same plate: the object keeps its place on it
            assertNear("cube30 on the H2D", Point2(TestProjects.PLATE_WIDTH / 2, TestProjects.PLATE_DEPTH / 2), scene.objects[0].instances[0].offset, 1e-3)
            var catalog = catalog()
            assertEquals(listOf(PLA_H2D, PETG_H2D), catalog.projectFilaments.map { it.preset })
            assertEquals(listOf("#FF8000", "#0080FF"), catalog.projectFilaments.map { it.color })
            assertEquals(listOf(2, 1), catalog.projectFilaments.map { it.extruder })
            assertEquals("0.16mm Standard @BBL H2D", catalog.process)
            assertEquals("30%", describeSettings(EngineSession.SCOPE_PROCESS, listOf("sparse_infill_density")).single().value)

            // --- everything at once ---
            clearScene()
            openFile(project)
            scene = importPending()
            assertEquals(listOf("cube20", "cube30"), scene.objects.map { it.name })
            assertEquals(listOf(1, 2), scene.objects.map { it.filament })
            assertTrue(scene.allInside)

            // --- on a printer with another plate and one nozzle ---
            clearScene()
            selectPrinter("Bambu Lab P1S 0.4 nozzle")
            resetSettings(EngineSession.SCOPE_PROCESS)
            assertEquals(2, openFile(project).plates.size)
            scene = importPending(ImportOptions(plate = 2))
            assertEquals(listOf("cube30"), scene.objects.map { it.name })
            assertTrue(scene.allInside)
            assertNear("cube30 on the P1S", Point2(128.0, 128.0), scene.objects[0].instances[0].offset, 1e-3)
            catalog = catalog()
            assertEquals(listOf(PLA, PETG), catalog.projectFilaments.map { it.label })
            assertEquals(listOf("#FF8000", "#0080FF"), catalog.projectFilaments.map { it.color })
            assertEquals(listOf(1, 1), catalog.projectFilaments.map { it.extruder })
            assertEquals(0.16, catalog.currentProcess!!.layerHeight, 1e-9)
            assertEquals("30%", describeSettings(EngineSession.SCOPE_PROCESS, listOf("sparse_infill_density")).single().value)
            val result = slice(File(work, "out/project-plate2-p1s.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals("C12", result.printerModelId)
            assertEquals(listOf(1), result.filaments.map { it.index })
            assertEquals("PETG", result.filaments.single().type)
            // a first layer of 0.2 mm and 186 of 0.16 mm; the rest of 0.04 mm is too thin for a layer
            assertEquals(187, result.layers)
            assertPrintedInside("plate 2 on the P1S", toolpaths(), scene, listOf(1, 1))
            releaseToolpaths()
        }
    }

    @Test
    fun aSampleProjectOfBambuStudioIsImportedForAnyPrinter() {
        // a calibration project of Bambu Studio for the H2D (eight filaments), from the resources of its sources
        val sample = model("auto_pa_line_dual.3mf")
        for (printer in listOf(H2D, "Bambu Lab A1 0.4 nozzle", "Bambu Lab H3C 0.4 nozzle")) engine {
            clearScene()
            selectPrinter(printer)
            resetSettings(EngineSession.SCOPE_PROCESS)
            val info = openFile(sample)
            assertTrue(info.isProject)
            assertEquals(8, info.objects)
            assertEquals(1, info.plates.size)
            assertEquals(8, info.filaments.size)
            assertEquals(H2D, info.printer)
            val scene = importPending()
            assertEquals(printer, 8, scene.objects.size)
            assertTrue(printer, scene.allInside)
            assertEquals(printer, (1..8).toList(), scene.filamentsUsed)
            val catalog = catalog()
            assertEquals(printer, info.filaments.map { it.color }, catalog.projectFilaments.map { it.color })
            assertTrue(printer, catalog.projectFilaments.all { it.label == PLA })
            assertTrue(printer, catalog.projectFilaments.all { p -> catalog.filaments.any { it.name == p.preset } })
            // the project puts all of its filaments on the left nozzle
            assertEquals(printer, List(8) { 1 }, catalog.projectFilaments.map { it.extruder })
            val result = slice(File(work, "out/sample-${catalog.printerModelId}.gcode.3mf"))
            assertTrue("$printer: ${result.errors}", result.printable)
            assertEquals(printer, catalog.printerModelId, result.printerModelId)
            assertEquals(printer, 8, result.filaments.size)
            // eight lines of one layer
            assertEquals(printer, 1, result.layers)
            assertPrintedInside(printer, toolpaths(), scene, List(8) { 1 }, minVertices = 16)
            releaseToolpaths()
        }
    }
    @Test
    fun printersAreFoundByTheIdsTheyReport() {
        val catalog = engine { catalog() }
        fun byId(id: String) = catalog.printerModelById(id)?.name
        // the X1 models report a type of their own, later revisions a suffix, the H2C also an earlier id
        assertEquals("Bambu Lab X1 Carbon", byId("BL-P001"))
        assertEquals("Bambu Lab X1 Carbon", byId("3DPrinter-X1-Carbon"))
        assertEquals("Bambu Lab X1", byId("3DPrinter-X1"))
        assertEquals("Bambu Lab H2D", byId("O1D"))
        assertEquals("Bambu Lab H2D", byId("O1D-V2"))
        assertEquals("Bambu Lab H2D Pro", byId("O1E"))
        assertEquals("Bambu Lab H2C", byId("O1C2"))
        assertEquals("Bambu Lab H2C", byId("O1C"))
        assertEquals("Bambu Lab P3C", byId("N11-V2"))
        // a printer that the profiles do not have
        assertNull(byId("N8"))
        assertNull(byId(""))
        for (model in catalog.printerModels) {
            assertEquals(model.name, model.modelId, model.modelIds.first())
            assertEquals(model.name, model, catalog.printerModelById(model.modelId))
            assertEquals(model.name, 1, model.serialPrefixes.size)
            assertEquals(model.name, model, catalog.printerModelBySerial(model.serialPrefixes.single() + "9A123456789"))
        }
        // no id and no serial number leads to two models
        val ids = catalog.printerModels.flatMap { it.modelIds }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(16, catalog.printerModels.map { it.serialPrefixes.single() }.toSet().size)
        assertEquals("Bambu Lab H2D", catalog.printerModelBySerial("0948AB123456789")?.name)
        assertEquals("Bambu Lab A1 mini", catalog.printerModelBySerial("0309DA123456789")?.name)
        assertNull(catalog.printerModelBySerial("ZZZ123"))
        assertNull(catalog.printerModelBySerial("09"))
    }

    @Test
    fun aRackWithHotendsOfSeveralKindsGivesEachFilamentOneThatFits() {
        engine {
            selectPrinter("Bambu Lab H3C 0.4 nozzle")
            // the H3C comes with eight standard hotends and one for TPU of 2.85 mm
            var extruder = catalog().extruders.single()
            assertEquals("Hybrid", extruder.nozzleType)
            assertEquals(mapOf("Standard" to 8, "TPU285" to 1), extruder.nozzleKinds)
            assertTrue(extruder.nozzleTypes.toString(), "Hybrid" in extruder.nozzleTypes)
            val tpu = preset("Bambu TPU 75A(2.85mm)")
            setFilaments(listOf(FilamentChoice(preset(PLA), "#FF0000", 1), FilamentChoice(tpu, "#0000FF", 1)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            try {
                val mixed = File(work, "out/h3c-tpu285.gcode.3mf")
                val result = slice(mixed)
                assertTrue(result.errors.toString(), result.printable)
                // the thick TPU goes through the hotend that is made for it, the PLA through a standard one
                assertEquals(listOf("Standard", "TPU285"), hotendKinds(mixed))
                assertPrintedInside("H3C with PLA and TPU", toolpaths(), scene(), listOf(1, 1))
                releaseToolpaths()

                // the number that is there already changes nothing
                setNozzleCount(1, 9)
                extruder = catalog().extruders.single()
                assertEquals("Hybrid", extruder.nozzleType)
                assertEquals(mapOf("Standard" to 8, "TPU285" to 1), extruder.nozzleKinds)
                // with fewer hotends the standard ones go, the one for TPU stays; with more they come back
                setNozzleCount(1, 2)
                assertEquals(mapOf("Standard" to 1, "TPU285" to 1), catalog().extruders.single().nozzleKinds)
                val two = File(work, "out/h3c-two-hotends.gcode.3mf")
                assertTrue(slice(two).printable)
                assertEquals(listOf("Standard", "TPU285"), hotendKinds(two))
                // another nozzle size: no TPU hotend is made for 0.2 mm, but the mix comes back with 0.4 mm
                selectPrinter("Bambu Lab H3C 0.2 nozzle")
                assertEquals(mapOf("Standard" to 2), catalog().extruders.single().nozzleKinds)
                // (nor is there TPU of 2.85 mm for 0.2 mm nozzles: the project got another filament there)
                assertTrue(catalog().projectFilaments.none { it.label == "Bambu TPU 75A(2.85mm)" })
                selectPrinter("Bambu Lab H3C 0.4 nozzle")
                assertEquals(mapOf("Standard" to 1, "TPU285" to 1), catalog().extruders.single().nozzleKinds)
                setFilaments(listOf(FilamentChoice(preset(PLA), "#FF0000", 1), FilamentChoice(tpu, "#0000FF", 1)))
                setNozzleCount(1, 9)
                assertEquals(mapOf("Standard" to 8, "TPU285" to 1), catalog().extruders.single().nozzleKinds)

                // a rack of standard hotends only cannot print it, as in Bambu Studio
                setNozzleVolumeType(1, "Standard")
                extruder = catalog().extruders.single()
                assertEquals("Standard", extruder.nozzleType)
                assertEquals(mapOf("Standard" to 9), extruder.nozzleKinds)
                assertRefused("The Standard nozzle can not print Bambu TPU 75A(2.85mm).", File(work, "out/h3c-standard-tpu.gcode.3mf"))
                // the printer's own mix again
                setNozzleVolumeType(1, "Hybrid")
                extruder = catalog().extruders.single()
                assertEquals("Hybrid", extruder.nozzleType)
                assertEquals(mapOf("Standard" to 8, "TPU285" to 1), extruder.nozzleKinds)
                val again = File(work, "out/h3c-tpu285-again.gcode.3mf")
                assertTrue(slice(again).printable)
                assertEquals(listOf("Standard", "TPU285"), hotendKinds(again))
            } finally {
                selectPrinter("Bambu Lab H3C 0.4 nozzle")
                setNozzleVolumeType(1, "Hybrid")
                setNozzleCount(1, 9)
            }
            // a rack with one kind only has no mix of its own
            selectPrinter("Bambu Lab P3C 0.4 nozzle")
            assertFalse("Hybrid" in catalog().extruders.single().nozzleTypes)
            try {
                setNozzleVolumeType(1, "Hybrid")
                fail("expected an error")
            } catch (e: EngineException) {
                assertEquals(EngineException.ERROR, e.code)
            }
        }
    }

    @Test
    fun aFilamentThatNoHotendOfItsNozzleCanPrintIsRefused() {
        engine {
            // the P3C comes with standard hotends only
            selectPrinter("Bambu Lab P3C 0.4 nozzle")
            assertEquals(mapOf("Standard" to 7), catalog().extruders.single().nozzleKinds)
            val tpu = preset("Bambu TPU 75A(2.85mm)")
            setFilaments(listOf(FilamentChoice(tpu, "#0000FF", 1)))
            addCube()
            assertRefused("The Standard nozzle can not print Bambu TPU 75A(2.85mm).", File(work, "out/p3c-standard-tpu.gcode.3mf"))
            try {
                setNozzleVolumeType(1, "TPU285")
                val thick = File(work, "out/p3c-tpu285.gcode.3mf")
                assertTrue(slice(thick).printable)
                assertEquals(listOf("TPU285"), hotendKinds(thick))
                // and nothing else goes through the hotends for TPU of 2.85 mm
                setFilaments(listOf(FilamentChoice(preset(PLA), "#FF0000", 1)))
                assertRefused("The TPU285 nozzle can not print Bambu PLA Basic.", File(work, "out/p3c-tpu285-pla.gcode.3mf"))
            } finally {
                setNozzleVolumeType(1, "Standard")
            }
            assertTrue(slice(File(work, "out/p3c-pla.gcode.3mf")).printable)

            // the H2D prints its TPU 85A only on the right nozzle, with a hotend for TPU
            clearScene()
            selectPrinter(H2D)
            val tpu85 = preset("Bambu TPU 85A")
            setFilaments(listOf(FilamentChoice(tpu85, "#00FF00", 2)))
            addCube()
            assertRefused("The Standard nozzle can not print Bambu TPU 85A.", File(work, "out/h2d-standard-tpu85.gcode.3mf"))
            setFilaments(listOf(FilamentChoice(tpu85, "#00FF00", 1)))
            assertRefused("The left nozzle can not print Bambu TPU 85A.", File(work, "out/h2d-left-tpu85.gcode.3mf"))
            try {
                setNozzleVolumeType(2, "TPU High Flow")
                setFilaments(listOf(FilamentChoice(tpu85, "#00FF00", 2)))
                val flexible = File(work, "out/h2d-tpu85.gcode.3mf")
                val result = slice(flexible)
                assertTrue(result.errors.toString(), result.printable)
                assertEquals(listOf("TPU High Flow"), hotendKinds(flexible))
            } finally {
                setNozzleVolumeType(2, "Standard")
            }
        }
    }

    @Test
    fun aSingleNozzleOfAPrinterWithARackKeepsItsKindPerNozzleSize() {
        engine {
            selectPrinter("Bambu Lab H2C 0.4 nozzle")
            try {
                setNozzleVolumeType(1, "High Flow")
                assertEquals(listOf("High Flow", "Standard"), catalog().extruders.map { it.nozzleType })
                selectPrinter("Bambu Lab H2C 0.2 nozzle")
                assertEquals(listOf("Standard", "Standard"), catalog().extruders.map { it.nozzleType })
                selectPrinter("Bambu Lab H2C 0.4 nozzle")
                assertEquals(listOf("High Flow", "Standard"), catalog().extruders.map { it.nozzleType })
                // a size that the kind was not chosen for has the printer's default, as on the H2D
                selectPrinter("Bambu Lab H2C 0.6 nozzle")
                assertEquals(listOf("Standard", "Standard"), catalog().extruders.map { it.nozzleType })
                selectPrinter(H2D)
                selectPrinter("Bambu Lab H2C 0.4 nozzle")
                assertEquals(listOf("High Flow", "Standard"), catalog().extruders.map { it.nozzleType })
                setFilaments(listOf(FilamentChoice(preset(PLA), "#FF0000", 1)))
                addCube()
                val output = File(work, "out/h2c-left-high-flow.gcode.3mf")
                val result = slice(output)
                assertTrue(result.errors.toString(), result.printable)
                assertEquals(listOf(1), result.filaments.map { it.extruder })
                assertEquals(listOf("High Flow"), hotendKinds(output))
            } finally {
                selectPrinter("Bambu Lab H2C 0.4 nozzle")
                setNozzleVolumeType(1, "Standard")
            }
        }
    }

    @Test
    fun filamentsKeepTheirNozzlesFromOneDualNozzlePrinterToAnother() {
        engine {
            setFilaments(listOf(FilamentChoice(PLA_H2D, "#FF0000", 2), FilamentChoice(PETG_H2D, "#0000FF", 1)))
            addCube()
            addCube()
            setObjectFilament(1, -1, 2)
            assertTrue(scene().allInside)
            // the main nozzle is the right one on the H2D and the H2C, the left one on the X2D
            val route = listOf(
                "Bambu Lab X2D 0.4 nozzle" to listOf(1, 2),
                "Bambu Lab H2C 0.4 nozzle" to listOf(2, 1),
                "Bambu Lab H2D Pro 0.4 nozzle" to listOf(2, 1),
                "Bambu Lab X2D 0.4 nozzle" to listOf(1, 2),
                H2D to listOf(2, 1),
            )
            for ((printer, nozzles) in route) {
                selectPrinter(printer)
                val catalog = catalog()
                assertEquals(printer, listOf("PLA", "PETG"), catalog.projectFilaments.map { it.type })
                assertEquals(printer, nozzles, catalog.projectFilaments.map { it.extruder })
                // nothing about the process was changed
                assertFalse(printer, catalog.processModified)
                val scene = scene()
                assertTrue(printer, scene.allInside)
                val result = slice(File(work, "out/dual-${catalog.printerModelId}.gcode.3mf"))
                assertTrue("$printer: ${result.errors}", result.printable)
                assertEquals(printer, nozzles, result.filaments.map { it.extruder })
                assertPrintedInside(printer, toolpaths(), scene, nozzles)
                releaseToolpaths()
            }
        }
    }

    @Test
    fun objectsOnAPlaceThatTheNewPrinterNeedsForItselfAreMoved() {
        engine {
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            addCube()
            addCube()
            // one cube in the front left corner, one in the middle
            setInstanceTransform(0, 0, Vec3(12.0, 14.0, 10.0), Vec3.ZERO, Vec3.ONE)
            setInstanceTransform(1, 0, Vec3(128.0, 128.0, 10.0), Vec3.ZERO, Vec3.ONE)
            assertTrue(scene().allInside)
            // the X1 Carbon keeps the corner free for itself
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            val scene = scene()
            assertTrue(scene.bed.exclude.isNotEmpty())
            assertTrue(scene.allInside)
            val corner = scene.objects[0].instances.single()
            assertFalse("the cube lies at x ${corner.min.x}..${corner.max.x}, y ${corner.min.y}..${corner.max.y}", onExcludedPlace(scene.bed, corner))
            // the layout was moved as a whole
            val offsets = scene.objects.map { it.instances.single().offset }
            assertEquals(116.0, offsets[1].x - offsets[0].x, 1e-6)
            assertEquals(114.0, offsets[1].y - offsets[0].y, 1e-6)
            val result = slice(File(work, "out/moved-out-of-the-corner.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertPrintedInside("X1 Carbon", toolpaths(), scene, listOf(1))
            releaseToolpaths()
        }
    }

    @Test
    fun objectsOnThePlaceOfTheClumpingCheckAreMovedWhenTheCheckIsOn() {
        val p2s = "Bambu Lab P2S 0.4 nozzle"
        // where the P2S checks the nozzle for clumped filament (x 153..216, y 235..256 in its printer profile)
        fun onCheckedPlace(instance: SceneInstance) = instance.min.x < 216.0 && instance.max.x > 153.0 && instance.max.y > 235.0
        engine {
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            addCube()
            setInstanceTransform(0, 0, Vec3(185.0, 245.0, 10.0), Vec3.ZERO, Vec3.ONE)
            // with the check off (as the printer profiles have it) that place is free
            selectPrinter(p2s)
            assertNear("cube on the P2S", Point2(185.0, 245.0), scene().objects[0].instances[0].offset)
            // with the check on the slicer refuses an object there
            setSetting(EngineSession.SCOPE_PROCESS, "enable_wrapping_detection", "1")
            val refused = File(work, "out/on-the-clumping-check.gcode.3mf")
            try {
                slice(refused)
                fail("expected the slice to be refused")
            } catch (e: EngineException) {
                assertEquals(EngineException.VALIDATION, e.code)
                assertEquals(
                    "cube20.stl is too close to clumping detection area, there may be collisions when printing.",
                    e.message?.trimEnd(),
                )
            }
            assertFalse(refused.exists())
            fun checkIsOn() = describeSettings(EngineSession.SCOPE_PROCESS, listOf("enable_wrapping_detection")).single().value == "1"
            // the A1 has no such place: the cube stays, and the check goes off, as Bambu Studio switches it off there
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            assertNear("cube back on the A1", Point2(185.0, 245.0), scene().objects[0].instances[0].offset)
            assertFalse(checkIsOn())
            // so back on the P2S the place is free again
            selectPrinter(p2s)
            assertFalse(checkIsOn())
            assertNear("cube back on the P2S", Point2(185.0, 245.0), scene().objects[0].instances[0].offset)
            // with the check on, another printer with that place (the P2S with another nozzle) keeps the check, and
            // the cube is moved off the place
            setSetting(EngineSession.SCOPE_PROCESS, "enable_wrapping_detection", "1")
            selectPrinter("Bambu Lab P2S 0.6 nozzle")
            assertTrue(checkIsOn())
            val scene = scene()
            assertTrue(scene.allInside)
            val cube = scene.objects[0].instances.single()
            assertFalse("the cube lies at x ${cube.min.x}..${cube.max.x}, y ${cube.min.y}..${cube.max.y}", onCheckedPlace(cube))
        }
    }

    @Test
    fun anObjectThatIsOnlyTooTallLeavesTheLayoutAlone() {
        engine {
            addCube()
            addCube()
            // a column of 20 x 20 x 200 mm and a cube beside it
            setInstanceTransform(0, 0, Vec3(100.0, 100.0, 100.0), Vec3.ZERO, Vec3(1.0, 1.0, 10.0))
            setInstanceTransform(1, 0, Vec3(150.0, 120.0, 10.0), Vec3.ZERO, Vec3.ONE)
            val before = scene()
            assertTrue(before.allInside)
            // the A1 mini is 180 mm high: no place on its plate helps the column
            selectPrinter(A1_MINI)
            val scene = scene()
            assertFalse(scene.allInside)
            assertFalse(scene.objects[0].instances.single().inside)
            assertTrue(scene.objects[1].instances.single().inside)
            for (i in 0..1)
                assertNear("object $i", Point2(before.objects[i].instances[0].offset.x, before.objects[i].instances[0].offset.y), scene.objects[i].instances[0].offset)
            try {
                slice(File(work, "out/too-tall.gcode.3mf"))
                fail("expected an error")
            } catch (e: EngineException) {
                assertEquals(EngineException.OUTSIDE_PLATE, e.code)
            }
        }
    }

    @Test
    fun aProjectForAnotherPrinterIsPlacedWhereThisOneCanPrintIt() {
        // made for the A1, with a cube in the front left corner
        val project = File(work, "a1-corner.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer("Bambu Lab A1 0.4 nozzle", "Bambu Lab A1", "0.4", 1, "0.20mm Standard @BBL A1", "0.2", 256.0, 256.0, 256.0),
            listOf(TestProjects.Filament("Bambu PLA Basic @BBL A1", "PLA", "#FF8000")),
            listOf(TestProjects.Cube("corner", 20.0, 12.0, 14.0), TestProjects.Cube("middle", 20.0, 128.0, 128.0)),
        )
        engine {
            // on the A1 itself the layout stays
            selectPrinter("Bambu Lab A1 0.4 nozzle")
            openFile(project)
            var scene = importPending()
            assertTrue(scene.allInside)
            assertNear("corner on the A1", Point2(12.0, 14.0), scene.objects[0].instances[0].offset)
            assertNear("middle on the A1", Point2(128.0, 128.0), scene.objects[1].instances[0].offset)

            // the X1 Carbon has a plate of the same size, but needs the corner for itself
            clearScene()
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            openFile(project)
            scene = importPending()
            assertTrue(scene.allInside)
            for (obj in scene.objects)
                assertFalse("${obj.name} lies at x ${obj.instances[0].min.x}, y ${obj.instances[0].min.y}", onExcludedPlace(scene.bed, obj.instances[0]))
            val result = slice(File(work, "out/a1-project-on-x1c.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertPrintedInside("A1 project on the X1 Carbon", toolpaths(), scene, listOf(1))
            releaseToolpaths()
        }
    }

    @Test
    fun objectSettingsThatDependOnTheNozzleSizeAreDropped() {
        // made for the H2D with 0.4 mm nozzles: one cube with layers of 0.28 mm, both cubes with their own infill
        val project = File(work, "own-layer-height.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer(H2D, "Bambu Lab H2D", "0.4", 2, PROCESS_H2D, "0.2", 350.0, 320.0, 325.0),
            listOf(TestProjects.Filament(PLA_H2D, "PLA", "#FF8000", 2)),
            listOf(
                TestProjects.Cube("coarse", 20.0, 160.0, 160.0, settings = mapOf("layer_height" to "0.28", "sparse_infill_density" to "40%")),
                TestProjects.Cube("plain", 20.0, 200.0, 160.0, settings = mapOf("sparse_infill_density" to "40%")),
            ),
        )
        engine {
            openFile(project)
            importPending()
            val coarse = slice(File(work, "out/own-layer-height-04.gcode.3mf"))
            assertTrue(coarse.errors.toString(), coarse.printable)
            // the layers of the process (0.2 mm) and those of the cube with its own height in between
            assertTrue("${coarse.layers} layers", coarse.layers > 100)
            val weight04 = coarse.weightGrams

            // 0.2 mm nozzles do not print layers of 0.28 mm: the cube gets those of the process
            selectPrinter("Bambu Lab H2D 0.2 nozzle")
            val fine = slice(File(work, "out/own-layer-height-02.gcode.3mf"))
            assertTrue(fine.errors.toString(), fine.printable)
            assertEquals(200, fine.layers)
            assertEquals(0.2, fine.nozzleDiameter, 1e-9)

            // the same project opened with 0.2 mm nozzles
            clearScene()
            openFile(project)
            importPending()
            val opened = slice(File(work, "out/own-layer-height-opened-02.gcode.3mf"))
            assertTrue(opened.errors.toString(), opened.printable)
            assertEquals(200, opened.layers)
            assertEquals(fine.weightGrams, opened.weightGrams, 0.01)

            // the infill of the cubes stays theirs: the same cubes without it weigh less
            clearScene()
            addCube()
            addCube()
            setInstanceTransform(0, 0, Vec3(160.0, 160.0, 10.0), Vec3.ZERO, Vec3.ONE)
            setInstanceTransform(1, 0, Vec3(200.0, 160.0, 10.0), Vec3.ZERO, Vec3.ONE)
            val ordinary = slice(File(work, "out/ordinary-infill-02.gcode.3mf"))
            assertTrue(ordinary.errors.toString(), ordinary.printable)
            assertEquals(200, ordinary.layers)
            assertTrue("own infill ${fine.weightGrams} g, ordinary ${ordinary.weightGrams} g", fine.weightGrams > ordinary.weightGrams + 0.5)
            println("OWN SETTINGS | H2D 0.4: ${coarse.layers} layers ${weight04} g | 0.2: ${fine.layers} layers ${fine.weightGrams} g, without own infill ${ordinary.weightGrams} g")
        }
    }

    @Test
    fun warningsCarryTheirCode() {
        engine {
            selectPrinter(A1_MINI)
            addCube()
            val result = slice(File(work, "out/warning-a1mini.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(result.warnings, result.warningDetails.map { it.text })
            val timelapse = result.warningDetails.single { it.key == "not_support_traditional_timelapse" }
            assertEquals("10018003", timelapse.code)
            assertTrue(timelapse.text, timelapse.text.startsWith("Enabling instant timelapse photography"))
            // the H2D has no such warning
            clearScene()
            selectPrinter(H2D)
            addCube()
            val h2d = slice(File(work, "out/warning-h2d.gcode.3mf"))
            assertTrue(h2d.printable)
            assertTrue(h2d.warningDetails.toString(), h2d.warningDetails.none { it.key == "not_support_traditional_timelapse" })
        }
    }

    /** Heights of the layers of the last slice that lie above [from] and up to [to] mm, with the one below them first. */
    private fun layerHeights(paths: ToolpathData, from: Double, to: Double): List<Double> {
        val z = paths.layerZ.map { it.toDouble() }.sorted()
        return z.zipWithNext().filter { (below, top) -> below >= from - 1e-3 && top <= to + 1e-3 }.map { (below, top) -> top - below }
    }

    @Test
    fun heightRangesAreBroughtIntoTheLimitsOfTheNozzle() {
        // made for the H2D with 0.4 mm nozzles: a cube with height ranges of 0.28, 0.24 and 0.12 mm layers
        val project = File(work, "height-ranges.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer(H2D, "Bambu Lab H2D", "0.4", 2, PROCESS_H2D, "0.2", 350.0, 320.0, 325.0),
            listOf(TestProjects.Filament(PLA_H2D, "PLA", "#FF8000", 2)),
            listOf(
                TestProjects.Cube(
                    "ranged", 20.0, 175.0, 160.0,
                    ranges = listOf(TestProjects.Range(2.0, 6.0, 0.28), TestProjects.Range(8.0, 12.0, 0.24), TestProjects.Range(14.0, 18.0, 0.12)),
                ),
            ),
        )
        engine {
            openFile(project)
            var scene = importPending()
            // the 0.4 mm nozzles print all of them as they are
            assertEquals(emptyList<LayerRangeChange>(), scene.rangeChanges)
            val coarse = slice(File(work, "out/ranges-04.gcode.3mf"))
            assertTrue(coarse.errors.toString(), coarse.printable)
            var paths = toolpaths()
            assertTrue(layerHeights(paths, 2.3, 6.0).toString(), layerHeights(paths, 2.3, 6.0).any { abs(it - 0.28) < 0.005 })
            assertTrue(layerHeights(paths, 8.3, 12.0).toString(), layerHeights(paths, 8.3, 12.0).any { abs(it - 0.24) < 0.005 })
            releaseToolpaths()

            // the printer allows 0.04 to 0.14 mm for 0.2 mm nozzles: a range of 0.28 mm would make the slice fail,
            // one of 0.24 mm would print layers thicker than the nozzle
            selectPrinter("Bambu Lab H2D 0.2 nozzle")
            scene = scene()
            val expected = listOf(
                LayerRangeChange(0, "ranged", 2.0, 6.0, 0.28, 0.14),
                LayerRangeChange(0, "ranged", 8.0, 12.0, 0.24, 0.14),
            )
            assertEquals(expected, scene.rangeChanges)
            val fine = slice(File(work, "out/ranges-02.gcode.3mf"))
            assertTrue(fine.errors.toString(), fine.printable)
            paths = toolpaths()
            for ((from, to) in listOf(2.3 to 6.0, 8.3 to 12.0)) {
                val heights = layerHeights(paths, from, to)
                assertTrue("$from..$to: $heights", heights.isNotEmpty() && heights.all { it <= 0.14 + 1e-3 } && heights.any { abs(it - 0.14) < 0.005 })
            }
            // the range of 0.12 mm stays
            assertTrue(layerHeights(paths, 14.3, 18.0).toString(), layerHeights(paths, 14.3, 18.0).any { abs(it - 0.12) < 0.005 })
            releaseToolpaths()

            // the same when the project is opened with 0.2 mm nozzles
            clearScene()
            assertEquals(emptyList<LayerRangeChange>(), scene().rangeChanges)
            openFile(project)
            scene = importPending()
            assertEquals(expected, scene.rangeChanges)
            val opened = slice(File(work, "out/ranges-opened-02.gcode.3mf"))
            assertTrue(opened.errors.toString(), opened.printable)
            assertEquals(fine.layers, opened.layers)

            // 0.8 mm nozzles print layers of 0.16 mm at least
            clearScene()
            selectPrinter(H2D)
            openFile(project)
            importPending()
            selectPrinter("Bambu Lab H2D 0.8 nozzle")
            assertEquals(listOf(LayerRangeChange(0, "ranged", 14.0, 18.0, 0.12, 0.16)), scene().rangeChanges)
            assertTrue(slice(File(work, "out/ranges-08.gcode.3mf")).printable)
        }
    }

    @Test
    fun anObjectWhoseOutlineIsClearOfAnExcludedCornerKeepsItsPlace() {
        // made for the X1 Carbon: a cube turned by 45 degrees near the front left corner that the printer needs for
        // itself, and a cube in the middle
        fun project(name: String, x: Double, y: Double) = File(work, name).also {
            TestProjects.onePlate(
                it,
                TestProjects.Printer("Bambu Lab X1 Carbon 0.4 nozzle", "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0),
                listOf(TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000")),
                listOf(TestProjects.Cube("diamond", 20.0, x, y, rotation = 45.0), TestProjects.Cube("middle", 20.0, 128.0, 128.0)),
            )
        }
        fun middleOf(instance: SceneInstance) = Point2((instance.min.x + instance.max.x) / 2, (instance.min.y + instance.max.y) / 2)
        // The turned cube is a square with its corners 10 * sqrt(2) mm from its middle along the axes: it touches a
        // rectangle where the nearest point of the rectangle is nearer than that (measured along the axes).
        fun outlineOnExcludedPlace(bed: Bed, middle: Point2): Boolean = bed.exclude.chunked(4).any { corners ->
            val x = middle.x.coerceIn(corners.minOf { it.x }, corners.maxOf { it.x })
            val y = middle.y.coerceIn(corners.minOf { it.y }, corners.maxOf { it.y })
            abs(middle.x - x) + abs(middle.y - y) < 10.0 * sqrt(2.0)
        }
        engine {
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            // its box reaches into the corner, its outline does not: the layout stays
            openFile(project("x1c-turned-clear.3mf", 30.0, 40.0))
            var scene = importPending()
            assertTrue(scene.bed.exclude.isNotEmpty())
            val clear = scene.objects[0].instances.single()
            assertTrue("box x ${clear.min.x}..${clear.max.x}, y ${clear.min.y}..${clear.max.y}", onExcludedPlace(scene.bed, clear))
            assertFalse(outlineOnExcludedPlace(scene.bed, middleOf(clear)))
            assertNear("turned cube", Point2(30.0, 40.0), clear.offset, 1e-3)
            assertNear("cube in the middle", Point2(128.0, 128.0), scene.objects[1].instances.single().offset, 1e-3)
            val result = slice(File(work, "out/x1c-turned-clear.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)

            // a little nearer the corner its outline reaches into it: the plate is arranged anew
            clearScene()
            openFile(project("x1c-turned-corner.3mf", 24.0, 33.0))
            scene = importPending()
            assertTrue(scene.allInside)
            val moved = scene.objects[0].instances.single()
            assertTrue("the turned cube lies at ${middleOf(moved)}", abs(moved.offset.x - 24.0) > 1.0 || abs(moved.offset.y - 33.0) > 1.0)
            assertFalse("the turned cube lies at ${middleOf(moved)}", outlineOnExcludedPlace(scene.bed, middleOf(moved)))
        }
    }

    @Test
    fun theNozzlesOfAPrinterAreNamedAsBambuStudioNamesThem() {
        engine {
            val models = printerModels()
            assertEquals(listOf("main", "auxiliary"), models.single { it.name == "Bambu Lab X2D" }.nozzleNames)
            for (name in listOf("Bambu Lab H2D", "Bambu Lab H2D Pro", "Bambu Lab H2C"))
                assertEquals(name, listOf("left", "right"), models.single { it.name == name }.nozzleNames)
            for (model in models.filter { it.nozzleCount == 1 })
                assertEquals(model.name, emptyList<String>(), model.nozzleNames)
            assertEquals(emptyList<String>(), PrinterModel.parseList("""[{"name":"Bare"}]""").single().nozzleNames)

            // PLA Aero goes through the main nozzle of the X2D only
            selectPrinter("Bambu Lab X2D 0.4 nozzle")
            val aero = preset("Bambu PLA Aero")
            setFilaments(listOf(FilamentChoice(aero, "#FFFFFF", 2)))
            addCube()
            assertRefused("The auxiliary nozzle can not print Bambu PLA Aero.", File(work, "out/x2d-auxiliary-aero.gcode.3mf"))
            setFilaments(listOf(FilamentChoice(aero, "#FFFFFF", 1)))
            val result = slice(File(work, "out/x2d-main-aero.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
        }
    }

    /** The filaments (0-based) of the lines of the objects, not those of the prime tower, above [from] and up to [to] mm. */
    private fun objectFilaments(paths: ToolpathData, result: SliceResult, from: Double, to: Double): Set<Int> {
        val tower = result.roles.filter { it.name == "Prime tower" }.map { it.id }.toSet()
        val out = mutableSetOf<Int>()
        for (v in 0 until paths.vertexCount) {
            val role = paths.roles[v].toInt()
            val z = paths.positions[3 * v + 2].toDouble()
            if (role != SliceResult.ROLE_CUSTOM && role !in tower && z > from && z <= to) out.add(paths.filaments[v].toInt())
        }
        return out
    }

    @Test
    fun heightRangesKeepTheirOwnLayerHeightForTheNextNozzle() {
        // made for the H2D with 0.4 mm nozzles: a cube with ranges of 0.28 mm and of 0.24 mm layers, the latter printed
        // with a filament of its own (PETG, left nozzle)
        val project = File(work, "height-ranges-round-trip.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer(H2D, "Bambu Lab H2D", "0.4", 2, PROCESS_H2D, "0.2", 350.0, 320.0, 325.0),
            listOf(TestProjects.Filament(PLA_H2D, "PLA", "#FF8000", 2), TestProjects.Filament(PETG_H2D, "PETG", "#0080FF", 1)),
            listOf(
                TestProjects.Cube(
                    "ranged", 20.0, 175.0, 160.0,
                    ranges = listOf(TestProjects.Range(2.0, 6.0, 0.28), TestProjects.Range(8.0, 12.0, 0.24, filament = 2)),
                ),
            ),
        )
        fun EngineSession.assertOwnHeights(result: SliceResult) {
            assertTrue(result.errors.toString(), result.printable)
            val paths = toolpaths()
            assertTrue(layerHeights(paths, 2.3, 6.0).toString(), layerHeights(paths, 2.3, 6.0).any { abs(it - 0.28) < 0.005 })
            assertTrue(layerHeights(paths, 8.3, 12.0).toString(), layerHeights(paths, 8.3, 12.0).any { abs(it - 0.24) < 0.005 })
            assertEquals(setOf(0), objectFilaments(paths, result, 2.3, 6.0))
            assertEquals(setOf(1), objectFilaments(paths, result, 8.3, 12.0))
            releaseToolpaths()
        }
        engine {
            openFile(project)
            assertEquals(emptyList<LayerRangeChange>(), importPending().rangeChanges)
            val process = catalog().process
            val original = slice(File(work, "out/round-trip-04.gcode.3mf"))
            assertOwnHeights(original)

            // 0.2 mm nozzles print them with layers of 0.14 mm; the range keeps its filament
            selectPrinter("Bambu Lab H2D 0.2 nozzle")
            assertEquals(
                listOf(LayerRangeChange(0, "ranged", 2.0, 6.0, 0.28, 0.14), LayerRangeChange(0, "ranged", 8.0, 12.0, 0.24, 0.14)),
                scene().rangeChanges,
            )
            val fine = slice(File(work, "out/round-trip-02.gcode.3mf"))
            assertTrue(fine.errors.toString(), fine.printable)
            var paths = toolpaths()
            for ((from, to) in listOf(2.3 to 6.0, 8.3 to 12.0)) {
                val heights = layerHeights(paths, from, to)
                assertTrue("$from..$to: $heights", heights.isNotEmpty() && heights.all { it <= 0.14 + 1e-3 })
            }
            assertEquals(setOf(1), objectFilaments(paths, fine, 8.3, 12.0))
            releaseToolpaths()

            // back to 0.4 mm nozzles: the ranges have their own heights again, the slice is the one of before
            selectPrinter(H2D)
            assertEquals(process, catalog().process)
            assertEquals(emptyList<LayerRangeChange>(), scene().rangeChanges)
            val again = slice(File(work, "out/round-trip-04-again.gcode.3mf"))
            assertOwnHeights(again)
            assertEquals(original.layers, again.layers)
            assertEquals(original.weightGrams, again.weightGrams, 0.01)
        }
    }

    @Test
    fun aHeightRangeWithoutLayerHeightIsPrintedWithThatOfItsObject() {
        // made for the A1 mini: a cube of 20 mm with more walls near its top, in a height range that does not say its
        // layer height (Bambu Studio always writes one; the slicer used to crash on such a range)
        val project = File(work, "range-without-layer-height.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer(A1_MINI, "Bambu Lab A1 mini", "0.4", 1, "0.20mm Standard @BBL A1M", "0.2", 180.0, 180.0, 180.0),
            listOf(TestProjects.Filament("Bambu PLA Basic @BBL A1M", "PLA", "#FF8000")),
            listOf(
                TestProjects.Cube(
                    "walls", 20.0, 90.0, 90.0,
                    ranges = listOf(TestProjects.Range(18.0, 19.0, null, options = mapOf("wall_loops" to "4"))),
                ),
            ),
        )
        engine {
            selectPrinter(A1_MINI)
            openFile(project)
            assertEquals(emptyList<LayerRangeChange>(), importPending().rangeChanges)
            val result = slice(File(work, "out/range-without-layer-height.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(100, result.layers)
            val paths = toolpaths()
            val heights = layerHeights(paths, 17.0, 20.0)
            assertTrue(heights.toString(), heights.isNotEmpty() && heights.all { abs(it - 0.2) < 0.005 })
            releaseToolpaths()
            // a nozzle of 0.2 mm: the layers of its process
            selectPrinter("Bambu Lab A1 mini 0.2 nozzle")
            assertEquals(emptyList<LayerRangeChange>(), scene().rangeChanges)
            val fine = slice(File(work, "out/range-without-layer-height-02.gcode.3mf"))
            assertTrue(fine.errors.toString(), fine.printable)
            assertEquals(200, fine.layers)
        }
    }

    @Test
    fun anObjectPrintedByObjectKeepsItsWholeOutlineClearOfAnExcludedCorner() {
        // made for the X1 Carbon: an object of two cubes of 10 mm, with the front left corner that the printer needs for
        // itself between them: each cube is clear of the corner, the outline of the whole object is not
        fun project(name: String, settings: Map<String, String>) = File(work, name).also {
            TestProjects.project(
                it,
                TestProjects.Printer("Bambu Lab X1 Carbon 0.4 nozzle", "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0),
                listOf(TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000")),
                listOf(TestProjects.Cube("pair", 10.0, 30.0, 12.0, parts = listOf(TestProjects.Part(-20.0, 30.0)))),
                settings = settings,
            )
        }
        engine {
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            // printed layer by layer, the parts count: the object keeps its place
            openFile(project("x1c-pair.3mf", emptyMap()))
            var scene = importPending()
            assertEquals(listOf(2), scene.objects.map { it.parts.size })
            var pair = scene.objects.single().instances.single()
            assertNear("lower left corner", Point2(5.0, 7.0), pair.min, 1e-3)
            assertNear("upper right corner", Point2(35.0, 47.0), pair.max, 1e-3)
            assertTrue(onExcludedPlace(scene.bed, pair))
            val layered = slice(File(work, "out/x1c-pair-layers.gcode.3mf"))
            assertTrue(layered.errors.toString(), layered.printable)

            // printed object by object, Bambu Studio checks the outline of the whole object: it gets another place
            clearScene()
            openFile(project("x1c-pair-by-object.3mf", mapOf("print_sequence" to "by object")))
            scene = importPending()
            assertEquals("by object", describeSettings(EngineSession.SCOPE_PROCESS, listOf("print_sequence")).single().value)
            pair = scene.objects.single().instances.single()
            assertTrue(scene.allInside)
            assertFalse("the object lies at x ${pair.min.x}..${pair.max.x}, y ${pair.min.y}..${pair.max.y}", onExcludedPlace(scene.bed, pair))
            val sequential = slice(File(work, "out/x1c-pair-by-object.gcode.3mf"))
            assertTrue(sequential.errors.toString(), sequential.printable)
        }
    }

    @Test
    fun anObjectWhoseOutlineIsClearOfThePrimeTowerKeepsItsPlace() {
        // made for the X1 Carbon with two filaments: a cube turned by 45 degrees and a cube of the other filament
        val printer = TestProjects.Printer(
            "Bambu Lab X1 Carbon 0.4 nozzle", "Bambu Lab X1 Carbon", "0.4", 1, "0.20mm Standard @BBL X1C", "0.2", 256.0, 256.0, 250.0,
        )
        val filaments = listOf(
            TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#FF8000"),
            TestProjects.Filament("Bambu PLA Basic @BBL X1C", "PLA", "#0080FF"),
        )
        fun project(name: String, x: Double, y: Double) = File(work, name).also {
            TestProjects.onePlate(
                it, printer, filaments,
                listOf(TestProjects.Cube("diamond", 20.0, x, y, filament = 1, rotation = 45.0), TestProjects.Cube("other", 20.0, 100.0, 60.0, filament = 2)),
            )
        }
        engine {
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            // where the printer puts the prime tower
            openFile(project("x1c-tower.3mf", 60.0, 60.0))
            val tower = importPending().wipeTower!!

            // the turned cube 9 mm to the left of and below the room that is kept around the tower (its brim and 2 mm):
            // its box reaches into that room, its outline (corners 14.1 mm from its middle) does not
            val gap = tower.brim + 2.0
            val x = tower.x - gap - 9.0
            val y = tower.y - gap - 9.0
            clearScene()
            openFile(project("x1c-near-tower.3mf", x, y))
            val scene = importPending()
            assertEquals(tower, scene.wipeTower)
            val diamond = scene.objects[0].instances.single()
            assertTrue("box x ${diamond.min.x}..${diamond.max.x}, y ${diamond.min.y}..${diamond.max.y}", diamond.max.x > tower.x - gap && diamond.max.y > tower.y - gap)
            assertNear("turned cube", Point2(x, y), diamond.offset, 1e-3)
            assertNear("other cube", Point2(100.0, 60.0), scene.objects[1].instances.single().offset, 1e-3)
            val result = slice(File(work, "out/x1c-near-tower.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            assertTrue(result.wipeTower)
        }
    }

    @Test
    fun theResultCheckNamesTheNozzlesOfTheX2dAsBambuStudioDoes() {
        engine {
            selectPrinter("Bambu Lab X2D 0.4 nozzle")
            val pla = preset("Bambu PLA Basic")
            setFilaments(listOf(FilamentChoice(pla, "#FFFFFF", 2)))
            addCube()
            // the auxiliary nozzle does not reach the left 20.5 mm of the plate: the cube lies within its reach, a skirt
            // around it does not
            setInstanceTransform(0, 0, Vec3(31.0, 128.0, 10.0), Vec3.ZERO, Vec3.ONE)
            assertTrue(scene().allInside)
            setSetting(EngineSession.SCOPE_PROCESS, "skirt_loops", "2")
            setSetting(EngineSession.SCOPE_PROCESS, "skirt_distance", "2")
            val refused = slice(File(work, "out/x2d-auxiliary-skirt.gcode.3mf"))
            assertFalse(refused.printable)
            assertEquals(
                listOf("Filament 1 is placed in the auxiliary nozzle, but the generated G-code path exceeds the printable range of the auxiliary nozzle."),
                refused.errors,
            )
            // the main nozzle reaches the whole plate
            setFilaments(listOf(FilamentChoice(pla, "#FFFFFF", 1)))
            val result = slice(File(work, "out/x2d-main-skirt.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
        }
    }
}
