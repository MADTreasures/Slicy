package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.w3c.dom.Element

/**
 * Slicing all plates of a project: the result of every plate, when it stays valid, cancelling, the tool paths of any
 * sliced plate, print files with several plates (also read by Bambu Studio's own reader), a project written with its
 * plates and read back, and the print file of one plate compared with the one of version 1.0.0. Runs the real engine
 * like [EngineTest] and is skipped unless the engine is given, see build.gradle.kts.
 */
class PlateSlicingTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val H2D = "Bambu Lab H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"
        private const val TPU = "Bambu TPU 85A @BBL H2D 0.4 nozzle"

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                PlateSlicingTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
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
            work = Files.createTempDirectory("slicy-plate-slicing-test").toFile()
            File(work, "out").mkdirs()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }
    }

    @Before
    fun cleanState() = engine {
        clearScene()
        discardPending()
        selectPrinter(H2D)
        resetSettings(EngineSession.SCOPE_PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 2), FilamentChoice(PLA, "#FF0000", 1)))
    }

    private fun EngineSession.add(name: String, options: ImportOptions = ImportOptions()): Scene {
        openFile(model(name))
        return importPending(options)
    }

    /**
     * A cube (filament 1) on plate 0 and the T shape (filament 2) on plate 1; with [tpu] also a cube with TPU on the
     * right nozzle on plate 2, which the standard hotend of the H2D cannot print (it fails validation). Plate 0 is the
     * current plate afterwards.
     */
    private fun EngineSession.threePlates(tpu: Boolean = true) {
        if (tpu)
            setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 2), FilamentChoice(PLA, "#FF0000", 1), FilamentChoice(TPU, "#0000FF", 2)))
        add("cube20.stl")
        addPlate()
        add("tshape.stl")
        setObjectFilament(1, -1, 2)
        if (tpu) {
            addPlate()
            add("cube20.stl")
            setObjectFilament(2, -1, 3)
        }
        selectPlate(0)
    }

    private fun sliced(list: PlateList) = list.plates.map { it.sliced }

    private fun copyOf(t: ToolpathData) =
        ToolpathData(t.positions.copyOf(), t.roles.copyOf(), t.filaments.copyOf(), t.indices.copyOf(), t.layerIndexEnd.copyOf(), t.layerZ.copyOf())

    private fun assertSameToolpaths(what: String, expected: ToolpathData, actual: ToolpathData) {
        assertEquals("$what: layers", expected.layerCount, actual.layerCount)
        assertEquals("$what: vertices", expected.vertexCount, actual.vertexCount)
        assertArrayEquals("$what: layer heights", expected.layerZ, actual.layerZ, 0f)
        assertArrayEquals("$what: layer ends", expected.layerIndexEnd, actual.layerIndexEnd)
        assertArrayEquals("$what: strips", expected.indices, actual.indices)
        assertArrayEquals("$what: positions", expected.positions, actual.positions, 0f)
        assertArrayEquals("$what: kinds of line", expected.roles, actual.roles)
        assertArrayEquals("$what: filaments", expected.filaments, actual.filaments)
    }

    // --- archive helpers ---

    private fun ZipFile.text(name: String): String = getInputStream(getEntry(name) ?: throw AssertionError("no entry $name")).use { String(it.readBytes()) }

    private fun ZipFile.md5(name: String): String {
        val digest = MessageDigest.getInstance("MD5")
        getInputStream(getEntry(name)).use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02X".format(it) }
    }

    private fun xml(text: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(text.byteInputStream()).documentElement

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    private fun Element.metadata(key: String): String? = children("metadata").firstOrNull { it.getAttribute("key") == key }?.getAttribute("value")

    /** What the G-code of a plate says about itself in its header. */
    private fun ZipFile.gcodeHeader(name: String): Map<String, String> =
        getInputStream(getEntry(name)).bufferedReader().useLines { lines ->
            lines.take(40).filter { it.startsWith("; ") && ": " in it }.associate { line ->
                line.substring(2).substringBefore(": ").trim() to line.substringAfter(": ").trim()
            }
        }

    // --- tests ---

    @Test
    fun allPlatesAreSlicedInOneCallAndKeepTheirResults() {
        engine {
            threePlates()
            val progress = CopyOnWriteArrayList<Pair<Int, String>>()
            val result = sliceAll { percent, message -> progress.add(percent to message) }

            assertEquals(listOf(0, 1, 2), result.plates.map { it.plate })
            assertEquals(listOf(0, 1), result.printable)
            val (first, second, third) = result.plates
            assertNull(first.error)
            assertEquals(100, first.summary!!.layers) // 20 mm in layers of 0.2 mm
            assertEquals(175, second.summary!!.layers) // 35 mm
            assertEquals(listOf(0), first.summary!!.filaments.map { it.index })
            assertEquals(listOf(1), second.summary!!.filaments.map { it.index })
            assertTrue(first.printable && second.printable)
            // the plate that cannot be printed does not stop the others and says why
            assertNull(third.summary)
            assertFalse(third.printable)
            assertEquals(EngineException.VALIDATION, third.error!!.code)
            assertTrue(third.error!!.message, "TPU" in third.error!!.message)

            // the progress is that of all plates together: plate k of 3 moves within its third
            for (k in 1..3) {
                val own = progress.filter { it.second.startsWith("Slicing Plate $k ($k/3)") }
                assertTrue("plate $k: $progress", own.isNotEmpty())
                for ((percent, message) in own)
                    if (percent >= 0) assertTrue("$percent: $message", percent in (k - 1) * 100 / 3..k * 100 / 3)
            }
            assertTrue(progress.any { it.second.startsWith("Slicing Plate 2 (2/3): ") })
            assertEquals(100, progress.last { it.first >= 0 }.first)

            // the results stay with the plates
            val plates = plates()
            assertEquals(listOf(true, true, false), sliced(plates))
            assertEquals(first.summary, plates.plates[0].summary)
            assertEquals(second.summary, plates.plates[1].summary)
            assertNull(plates.plates[2].summary)
            assertEquals(listOf(null, null, third.error), plates.plates.map { it.sliceError })
            // the tool paths in memory are those of the current plate, sliced in this call
            assertEquals(0, plates.currentPlate)
            assertEquals(0, plates.toolpathsPlate)
            assertEquals(100, toolpaths().layerCount)
            // the scene reports the same plates
            assertEquals(plates.plates, scene().plates)

            // slicing all plates again slices nothing: every result is still valid, also the failed one
            val again = CopyOnWriteArrayList<String>()
            val repeated = sliceAll { _, message -> again.add(message) }
            assertEquals(result, repeated)
            assertTrue(again.toString(), again.none { ": " in it })
        }
    }

    @Test
    fun aChangeOfAPlateInvalidatesThatPlateOnly() {
        engine {
            threePlates()
            sliceAll()
            assertEquals(listOf(true, true, false), sliced(plates()))
            val firstSummary = plates().plates[0].summary

            // moving the copy on plate 1 changes that plate only (selecting a plate changes nothing)
            selectPlate(1)
            val copy = scene().objects[1].instances.single()
            setInstanceTransform(1, 0, Vec3(copy.offset.x + 10, copy.offset.y, copy.offset.z), copy.rotation, copy.scale)
            var plates = plates()
            assertEquals(listOf(true, false, false), sliced(plates))
            assertNull(plates.plates[1].summary)
            assertNull(plates.plates[1].sliceError)
            assertEquals(EngineException.VALIDATION, plates.plates[2].sliceError?.code)
            assertEquals(firstSummary, plates.plates[0].summary)

            // slicing all plates now slices plate 1 only
            val messages = CopyOnWriteArrayList<String>()
            val result = sliceAll { _, message -> messages.add(message) }
            assertEquals(listOf(0, 1), result.printable)
            assertTrue(messages.toString(), messages.any { it.startsWith("Slicing Plate 2 (2/3): ") })
            assertTrue(messages.toString(), messages.none { it.startsWith("Slicing Plate 1 (1/3): ") || it.startsWith("Slicing Plate 3 (3/3): ") })
            assertEquals(firstSummary, result.plates[0].summary)
            // plate 1 is the current plate now: its tool paths stay in memory
            assertEquals(1, plates().toolpathsPlate)

            // the filament of an object belongs to it: a plate where it has no copy keeps its result
            setObjectFilament(1, -1, 1)
            assertEquals(listOf(true, false, false), sliced(plates()))
            sliceAll()

            // removing a plate takes its result and its tool paths along, the plates after it keep the results of their
            // slices; a kept reason why a plate cannot be sliced goes (it may name the plate by its old number)
            val reason = plates().plates[2].sliceError
            assertEquals(EngineException.VALIDATION, reason?.code)
            loadPlateToolpaths(0)
            assertEquals(0, plates().toolpathsPlate)
            removePlate(0)
            plates = plates()
            assertEquals(listOf(true, false), sliced(plates))
            assertEquals(175, plates.plates[0].summary!!.layers)
            assertNull(plates.plates[1].sliceError)
            assertEquals(-1, plates.toolpathsPlate)
            assertEquals(0, toolpaths().vertexCount)
            // the slice of a plate does not depend on its number: its G-code is still there
            loadPlateToolpaths(0)
            assertEquals(175, toolpaths().layerCount)
            // two plates now: the result of the first one is still valid and is not made again, the other one is
            // checked again and fails the same way
            val twoMessages = CopyOnWriteArrayList<String>()
            val two = sliceAll { _, message -> twoMessages.add(message) }
            assertEquals(listOf(0, 1), two.plates.map { it.plate })
            assertEquals(listOf(0), two.printable)
            assertEquals(plates.plates[0].summary, two.plates[0].summary)
            assertTrue(twoMessages.toString(), twoMessages.none { it.startsWith("Slicing Plate 1 (1/2): ") })
            assertEquals(reason, two.plates[1].error)
            assertNull(two.plates[1].summary)
            plates = plates()
            assertEquals(reason, plates.plates[1].sliceError)
            // now both results are valid: nothing is made again
            assertEquals(two, sliceAll())

            // a change of the configuration drops every result, also the failed ones
            setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "3")
            plates = plates()
            assertEquals(listOf(false, false), sliced(plates))
            assertEquals(listOf(null, null), plates.plates.map { it.sliceError })
            assertEquals(listOf(null, null), plates.plates.map { it.summary })
        }
    }

    @Test
    fun theFirstSliceOfAPlateOnItsOwnIsPlate1OfItsFile() {
        engine {
            threePlates(tpu = false)
            selectPlate(1)
            val file = File(work, "out/second-plate.gcode.3mf")
            val result = slice(file)
            assertTrue(result.errors.toString(), result.printable)
            assertEquals(file.absolutePath, result.output)
            // the result belongs to plate 1 of the project, and is plate 1 of the file
            val plates = plates()
            assertEquals(listOf(false, true), sliced(plates))
            assertEquals(1, plates.toolpathsPlate)
            assertEquals(result.copy(output = "", size = 0), plates.plates[1].summary)
            ZipFile(file).use { zip ->
                assertNotNull(zip.getEntry("Metadata/plate_1.gcode"))
                assertNull(zip.getEntry("Metadata/plate_2.gcode"))
                assertEquals("175", zip.gcodeHeader("Metadata/plate_1.gcode")["total layer number"])
                // the file lists that plate only, as plate 1, with its objects and filaments
                val info = xml(zip.text("Metadata/slice_info.config")).children("plate")
                assertEquals(listOf("1"), info.map { it.metadata("index") })
                assertEquals(listOf(listOf("tshape.stl")), info.map { p -> p.children("object").map { it.getAttribute("name") } })
                assertEquals(listOf(listOf("2")), info.map { p -> p.children("filament").map { it.getAttribute("id") } })
                val settings = xml(zip.text("Metadata/model_settings.config")).children("plate")
                assertEquals(listOf("1"), settings.map { it.metadata("plater_id") })
                assertEquals(listOf("Metadata/plate_1.gcode"), settings.map { it.metadata("gcode_file") })
                assertTrue(zip.text("Metadata/plate_1.json"), "\"tshape.stl\"" in zip.text("Metadata/plate_1.json"))
            }
            // the other plate is plate 1 of its own file as well
            selectPlate(0)
            val first = File(work, "out/first-plate.gcode.3mf")
            assertTrue(slice(first).printable)
            assertEquals(listOf(true, true), sliced(plates()))
            assertEquals(0, plates().toolpathsPlate)
            ZipFile(first).use { zip -> assertEquals("100", zip.gcodeHeader("Metadata/plate_1.gcode")["total layer number"]) }
        }
    }

    @Test
    fun aPlateWhoseHeightRangesAreFittedForTheSliceKeepsItsResult() {
        // a height range without a layer height of its own gets one for the slice; the object keeps the range as it is
        val project = File(work, "ranges.3mf")
        TestProjects.onePlate(
            project,
            TestProjects.Printer(H2D, "Bambu Lab H2D", "0.4", 2, "0.20mm Standard @BBL H2D", "0.2", 350.0, 320.0, 325.0),
            listOf(TestProjects.Filament(PLA, "PLA", "#FF8000", 2)),
            listOf(TestProjects.Cube("ranged", 20.0, 175.0, 160.0, ranges = listOf(TestProjects.Range(8.0, 12.0, null, options = mapOf("wall_loops" to "4"))))),
        )
        engine {
            openFile(project)
            importPending()
            val result = slice(File(work, "out/ranges.gcode.3mf"))
            assertTrue(result.errors.toString(), result.printable)
            // the result is valid afterwards: it is written again, its tool paths are read again, it is not made again
            assertEquals(listOf(true), sliced(plates()))
            assertEquals(listOf(0), exportPlates(File(work, "out/ranges-export.gcode.3mf")).plates)
            releaseToolpaths()
            loadPlateToolpaths(0)
            assertEquals(result.layers, toolpaths().layerCount)
            val messages = CopyOnWriteArrayList<String>()
            assertEquals(listOf(0), sliceAll { _, message -> messages.add(message) }.printable)
            assertTrue(messages.toString(), messages.none { ": " in it })
        }
    }

    @Test
    fun slicingAllPlatesCanBeCanceled() {
        val secondPlate = CountDownLatch(1)
        val canceledAt = AtomicLong()
        engine {
            // two plates with an object large enough to take a while
            add("cube20.stl", ImportOptions(scale = 4.0))
            addPlate()
            add("cube20.stl", ImportOptions(scale = 4.0))
            selectPlate(0)
        }
        val canceller = thread(isDaemon = true) {
            if (secondPlate.await(120, TimeUnit.SECONDS)) {
                canceledAt.set(System.nanoTime())
                SlicerEngine.cancel()
            }
        }
        try {
            engine { sliceAll { _, message -> if (message.startsWith("Slicing Plate 2 (2/2): ")) secondPlate.countDown() } }
            fail("expected the slice to be canceled")
        } catch (e: EngineException) {
            assertEquals(EngineException.CANCELED, e.code)
        }
        val stopped = (System.nanoTime() - canceledAt.get()) / 1_000_000
        secondPlate.countDown()
        canceller.join()
        println("CANCEL | slicing all plates stopped $stopped ms after cancel()")
        assertTrue("stopped $stopped ms after cancel()", stopped < 1000)
        engine {
            // the plate done before keeps its result, the canceled one has none (and no error)
            val plates = plates()
            assertEquals(listOf(true, false), sliced(plates))
            assertEquals(listOf(null, null), plates.plates.map { it.sliceError })
            // the next call is not canceled
            val result = sliceAll()
            assertEquals(listOf(0, 1), result.printable)
        }
    }

    @Test
    fun theToolpathsOfAnySlicedPlateAreReadAgainOnRequest() {
        engine {
            threePlates()
            sliceAll()
            assertEquals(0, plates().toolpathsPlate)
            assertEquals(100, toolpaths().layerCount)

            // a plate that is not the current one: its G-code is read again
            val progress = CopyOnWriteArrayList<Int>()
            loadPlateToolpaths(1) { percent, _ -> progress.add(percent) }
            assertEquals(100, progress.last())
            assertEquals(1, plates().toolpathsPlate)
            assertEquals(0, plates().currentPlate)
            val read = copyOf(toolpaths())
            assertEquals(175, read.layerCount)
            assertEquals(35f, read.layerZ.last(), 1e-4f)
            // again: nothing to do
            loadPlateToolpaths(1)
            assertSameToolpaths("loaded twice", read, toolpaths())

            // the same as the slicer gives them for the same G-code
            selectPlate(1)
            slice(File(work, "out/plate-1.gcode.3mf"))
            val direct = copyOf(toolpaths())
            releaseToolpaths()
            assertEquals(-1, plates().toolpathsPlate)
            loadPlateToolpaths(1)
            assertSameToolpaths("plate 1 read again", direct, toolpaths())

            // a plate without a valid result of a successful slice
            for (plate in listOf(2)) {
                try {
                    loadPlateToolpaths(plate)
                    fail("expected an error for plate $plate")
                } catch (e: EngineException) {
                    assertEquals(EngineException.NOT_SLICED, e.code)
                }
            }
            try {
                loadPlateToolpaths(7)
                fail("expected an error for a plate that does not exist")
            } catch (e: EngineException) {
                assertEquals(EngineException.ERROR, e.code)
            }
            // a plate that has changed since
            rotateObject(1, 2, Math.PI / 2)
            try {
                loadPlateToolpaths(1)
                fail("expected an error for a plate that has changed")
            } catch (e: EngineException) {
                assertEquals(EngineException.NOT_SLICED, e.code)
            }
            // the tool paths in memory were those of the old slice of the plate: they stay until asked otherwise
            assertEquals(1, plates().toolpathsPlate)
        }
    }

    @Test
    fun theSlicedPlatesAreWrittenToOnePrintFileLikeBambuStudioDoes() {
        engine {
            threePlates()
            renamePlate(1, "second")
            val summaries = sliceAll().plates.map { it.summary }
            val file = File(work, "out/plates.gcode.3mf")
            val progress = CopyOnWriteArrayList<Int>()
            val export = exportPlates(file) { percent, _ -> progress.add(percent) }
            assertEquals(listOf(0, 1), export.plates)
            assertEquals(file.absolutePath, export.output)
            assertEquals(file.length(), export.size)
            assertFalse(export.withModel)
            assertEquals("Metadata/plate_2.gcode", export.gcodeEntry(1))
            assertTrue(progress.isNotEmpty())

            ZipFile(file).use { zip ->
                val names = zip.entries().toList().map { it.name }
                // per written plate: G-code with its checksum, pictures, the boxes of the first layer
                for (n in 1..2) {
                    for (entry in listOf("plate_$n.gcode", "plate_$n.gcode.md5", "plate_$n.png", "plate_${n}_small.png", "plate_no_light_$n.png",
                        "top_$n.png", "pick_$n.png", "plate_$n.json"))
                        assertTrue("Metadata/$entry in $names", "Metadata/$entry" in names)
                    assertEquals("plate $n", zip.md5("Metadata/plate_$n.gcode"), zip.text("Metadata/plate_$n.gcode.md5").trim().uppercase())
                }
                assertTrue(names.toString(), names.none { "_3." in it || "plate_3" in it })
                // the G-code of each plate is that plate's
                assertEquals("100", zip.gcodeHeader("Metadata/plate_1.gcode")["total layer number"])
                assertEquals("175", zip.gcodeHeader("Metadata/plate_2.gcode")["total layer number"])
                // both G-codes are parts of the package
                val rels = zip.text("Metadata/_rels/model_settings.config.rels")
                assertTrue(rels, "/Metadata/plate_1.gcode" in rels && "/Metadata/plate_2.gcode" in rels)

                // every plate of the project is listed, with its name; G-code and pictures for the written ones
                val settings = xml(zip.text("Metadata/model_settings.config")).children("plate")
                assertEquals(listOf("1", "2", "3"), settings.map { it.metadata("plater_id") })
                assertEquals(listOf("", "second", ""), settings.map { it.metadata("plater_name") })
                assertEquals(listOf("Metadata/plate_1.gcode", "Metadata/plate_2.gcode", ""), settings.map { it.metadata("gcode_file") })
                assertEquals(listOf("Metadata/plate_1.png", "Metadata/plate_2.png", null), settings.map { it.metadata("thumbnail_file") })
                assertEquals(listOf("2 1 2", "2 1 2", "2 1 2"), settings.map { it.metadata("filament_maps") })

                // what was sliced, per written plate: objects, filaments, printer, time
                val info = xml(zip.text("Metadata/slice_info.config")).children("plate")
                assertEquals(listOf("1", "2"), info.map { it.metadata("index") })
                assertEquals(listOf(listOf("cube20.stl"), listOf("tshape.stl")), info.map { p -> p.children("object").map { it.getAttribute("name") } })
                assertEquals(listOf(listOf("1"), listOf("2")), info.map { p -> p.children("filament").map { it.getAttribute("id") } })
                assertEquals(listOf(listOf("#00AE42"), listOf("#FF0000")), info.map { p -> p.children("filament").map { it.getAttribute("color") } })
                assertEquals(listOf("O1D", "O1D"), info.map { it.metadata("printer_model_id") })
                assertEquals(listOf("0.4,0.4", "0.4,0.4"), info.map { it.metadata("nozzle_diameters") })
                // (Bambu Studio cuts the seconds off, the summary rounds them)
                for ((summary, plate) in summaries.zip(info))
                    assertEquals(summary!!.timeSeconds.toDouble(), plate.metadata("prediction")!!.toDouble(), 1.0)
                // the hotends of each plate, as the slicer grouped the filaments
                assertTrue(info.all { it.children("nozzle").isNotEmpty() })

                // the boxes of the first layer name the objects of the plate and its own filaments
                val box2 = zip.text("Metadata/plate_2.json")
                assertTrue(box2, "\"tshape.stl\"" in box2 && "\"cube20.stl\"" !in box2)
                assertTrue(box2, "\"filament_colors\":[\"#FF0000\"]" in box2)
                // the order of the filaments of every plate
                val sequence = zip.text("Metadata/filament_sequence.json")
                assertTrue(sequence, "\"plate_1\"" in sequence && "\"plate_2\"" in sequence)
            }

            // Bambu Studio's reader of print files sees every plate with its G-code
            val read = readPrintFile(file)
            assertEquals("Bambu Lab H2D", read.printerModel)
            assertEquals(H2D, read.printerSettings)
            assertEquals(listOf(1, 2, 3), read.plates.map { it.plate })
            assertEquals(listOf("Metadata/plate_1.gcode", "Metadata/plate_2.gcode", ""), read.plates.map { it.gcode })
            assertEquals(listOf(true, true, false), read.plates.map { it.hasGcode })
            assertEquals(listOf(true, true, null), read.plates.map { it.md5Matches })
            for ((summary, plate) in summaries.zip(read.plates).take(2))
                assertEquals(summary!!.timeSeconds.toDouble(), plate.predictionSeconds!!.toDouble(), 1.0)
            assertNull(read.plates[2].predictionSeconds)
            assertEquals(listOf(listOf(0), listOf(1), emptyList()), read.plates.map { p -> p.filaments.map { it.index } })
            assertEquals(listOf("O1D", "O1D", ""), read.plates.map { it.printerModelId })
            assertEquals(summaries.take(2).map { it!!.nozzleGrouping!!.filamentChangeSequence }, read.plates.take(2).map { it.filamentChangeSequence })
            assertEquals(summaries.take(2).map { it!!.nozzleGrouping!!.usedLogicNozzles }, read.plates.take(2).map { it.nozzles })

            // only some plates: plate 2 alone is plate 2 of the file, and its picture is the cover
            val second = File(work, "out/plate-2-only.gcode.3mf")
            assertEquals(listOf(1), exportPlates(second, plates = listOf(1)).plates)
            ZipFile(second).use { zip ->
                val names = zip.entries().toList().map { it.name }
                assertTrue(names.toString(), "Metadata/plate_2.gcode" in names && "Metadata/plate_1.gcode" !in names)
                assertTrue(zip.text("_rels/.rels"), "/Metadata/plate_2.png" in zip.text("_rels/.rels"))
            }
            assertEquals(listOf(false, true, false), readPrintFile(second).plates.map { it.hasGcode })

            // plates that cannot be written
            for ((plates, code) in listOf(listOf(2) to EngineException.VALIDATION, emptyList<Int>() to EngineException.NOT_SLICED)) {
                try {
                    exportPlates(File(work, "out/refused.gcode.3mf"), plates = plates)
                    fail("expected an error for $plates")
                } catch (e: EngineException) {
                    assertEquals("$plates", code, e.code)
                }
            }
            assertFalse(File(work, "out/refused.gcode.3mf").exists())
            setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "3")
            try {
                exportPlates(File(work, "out/refused.gcode.3mf"))
                fail("expected an error without a valid slice")
            } catch (e: EngineException) {
                assertEquals(EngineException.NOT_SLICED, e.code)
            }
            // what is not a print file
            try {
                readPrintFile(model("cube20.stl"))
                fail("expected an error for a model file")
            } catch (e: EngineException) {
                assertEquals(EngineException.FILE, e.code)
            }
        }
    }

    @Test
    fun aPrintFileWithTheModelOpensWithItsPlatesAgain() {
        engine {
            threePlates()
            renamePlate(1, "second")
            // a second copy of the T shape on plate 1, turned
            selectPlate(1)
            assertEquals(2, setInstanceCount(1, 2))
            rotateObject(1, 2, Math.PI / 2)
            selectPlate(0)
            sliceAll()
            val before = scene()
            val file = File(work, "out/project.gcode.3mf")
            val export = exportPlates(file, withModel = true)
            assertTrue(export.withModel)
            assertEquals(listOf(0, 1), export.plates)

            clearScene()
            val info = openFile(file)
            assertTrue(info.isProject)
            assertEquals(3, info.objects)
            assertEquals(listOf("", "second", ""), info.plates.map { it.name })
            assertEquals(listOf(1, 1, 1), info.plates.map { it.objects })
            val after = importPending(ImportOptions(keepPlates = true))
            assertEquals(3, after.plates.size)
            assertEquals(listOf("", "second", ""), after.plates.map { it.name })
            fun placements(scene: Scene) = scene.objects.flatMap { o ->
                o.instances.map { i ->
                    listOf(o.name, i.plate, Math.round(i.offset.x * 1000), Math.round(i.offset.y * 1000), Math.round(i.offset.z * 1000),
                        Math.round(i.rotation.z * 1e5))
                }
            }.sortedBy { it.toString() }
            assertEquals(placements(before), placements(after))
            assertEquals(before.plates.map { it.instances }, after.plates.map { it.instances })
            assertEquals(before.plates.map { it.wipeTower }, after.plates.map { it.wipeTower })
            // and slices the same way
            val again = sliceAll()
            assertEquals(listOf(0, 1), again.printable)
            assertEquals(EngineException.VALIDATION, again.plates[2].error?.code)
        }
    }

    @Test
    fun thePrintFileOfOnePlateHasTheStructureOfVersion100() {
        // the reference: what slicy 1.0.0 wrote for this project (its G-code and pictures emptied to keep it small)
        val reference = File(work, "plate1-1.0.0.gcode.3mf")
        PlateSlicingTest::class.java.getResourceAsStream("/reference/plate1-1.0.0.gcode.3mf")!!.use { input ->
            reference.outputStream().use { input.copyTo(it) }
        }
        val file = File(work, "out/one-plate.gcode.3mf")
        val exported = File(work, "out/one-plate-export.gcode.3mf")
        engine {
            add("cube20.stl")
            add("tshape.stl")
            setObjectFilament(1, -1, 2)
            assertTrue(slice(file).printable)
            // exporting the only plate writes the same
            assertEquals(listOf(0), exportPlates(exported).plates)
        }
        // The G-code (and with it its checksum, times and weights) differs from slice to slice in some digits, the ids
        // of the objects are those of the process that wrote the file, and the model carries the date; everything else
        // must be as 1.0.0 wrote it.
        fun normalized(zip: ZipFile, name: String): String {
            val text = zip.text(name)
            return when (name) {
                "3D/3dmodel.model" -> text.replace(Regex("\\d{4}-\\d{2}-\\d{2}"), "DATE")
                "Metadata/slice_info.config" -> text
                    .replace(Regex("(<metadata key=\"(prediction|weight|first_layer_time)\" value=\")[^\"]*\""), "$1#\"")
                    .replace(Regex("( (identify_id|used_m|used_g|total_load_time|total_unload_time)=\")[^\"]*\""), "$1#\"")
                "Metadata/plate_1.json" -> {
                    val json = Json.parseToJsonElement(text).jsonObject
                    val objects = json.getValue("bbox_objects").jsonArray.map { item ->
                        val o = item.jsonObject
                        if (o["name"]?.jsonPrimitive?.content == "wipe_tower") o else JsonObject(o + ("id" to JsonPrimitive(0)))
                    }
                    JsonObject(json + mapOf("bbox_objects" to JsonArray(objects), "first_layer_time" to JsonPrimitive(0))).toString()
                }
                else -> text
            }
        }
        ZipFile(reference).use { ref ->
            for (candidate in listOf(file, exported)) ZipFile(candidate).use { zip ->
                val expected = ref.entries().toList()
                val actual = zip.entries().toList()
                assertEquals(candidate.name, expected.map { it.name }, actual.map { it.name })
                assertEquals(candidate.name, expected.map { it.method }, actual.map { it.method })
                for (entry in expected.map { it.name }.filterNot { it.endsWith(".gcode") || it.endsWith(".png") || it.endsWith(".md5") })
                    assertEquals("${candidate.name}: $entry", normalized(ref, entry), normalized(zip, entry))
                assertEquals(zip.md5("Metadata/plate_1.gcode"), zip.text("Metadata/plate_1.gcode.md5").trim().uppercase())
            }
        }
    }

    // --- failures ---

    /** The G-code files of the slices in the engine's temporary directory, by their number. */
    private fun sliceFiles(): Map<Int, File> =
        File(work, "data/tmp").listFiles()!!.mapNotNull { f ->
            Regex("slice_(\\d+)\\.gcode").matchEntire(f.name)?.let { it.groupValues[1].toInt() to f }
        }.toMap()

    @Test
    fun aSliceThatFailedForAReasonThatMayPassIsMadeAgain() {
        val tmp = File(work, "data/tmp").toPath()
        engine {
            threePlates(tpu = false)
            sliceAll()
            val last = sliceFiles().keys.maxOf { it }
            setSetting(EngineSession.SCOPE_PROCESS, "wall_loops", "3")
            // The slicer cannot write the G-code of the next slices (as on a full disk): the files that it writes first
            // are taken by directories. (Only these empty directories are made here, and removed again without
            // following links.)
            val blocked = (last + 1..last + 10).map { tmp.resolve("slice_$it.gcode.tmp") }
            for (dir in blocked) Files.createDirectory(dir)
            val failed = try {
                sliceAll()
            } finally {
                for (dir in blocked)
                    if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) Files.delete(dir)
            }
            assertEquals(listOf(0, 1), failed.plates.map { it.plate })
            assertEquals(emptyList<Int>(), failed.printable)
            for (outcome in failed.plates) {
                assertEquals(outcome.toString(), EngineException.SLICING, outcome.error?.code)
                assertTrue(outcome.error!!.message, "Cannot open the file for writing" in outcome.error!!.message)
            }
            // the plates do not keep that reason: it may pass
            var plates = plates()
            assertEquals(listOf(false, false), sliced(plates))
            assertEquals(listOf(null, null), plates.plates.map { it.sliceError })
            // once it has, the next call slices them
            val again = sliceAll()
            assertEquals(listOf(0, 1), again.printable)
            assertEquals(listOf(null, null), again.plates.map { it.error })
            plates = plates()
            assertEquals(listOf(true, true), sliced(plates))
        }
    }

    @Test
    fun aSliceWhoseGcodeFileHasGoneIsMadeAgain() {
        engine {
            threePlates(tpu = false)
            sliceAll()
            // the G-code of plate 0 (100 layers; one of the two newest files) goes, from outside the engine
            val gcode = sliceFiles().entries.sortedByDescending { it.key }.take(2).map { it.value }
                .single { f -> f.useLines { lines -> lines.take(40).any { it == "; total layer number: 100" } } }
                .toPath()
            assertTrue(Files.isRegularFile(gcode, LinkOption.NOFOLLOW_LINKS))
            Files.delete(gcode)
            // the plate has no valid slice anymore: it can be neither written nor shown
            assertEquals(listOf(false, true), sliced(plates()))
            for (call in listOf<EngineSession.() -> Unit>({ exportPlates(File(work, "out/gone.gcode.3mf"), plates = listOf(0)) }, { loadPlateToolpaths(0) })) {
                try {
                    this.call()
                    fail("expected an error without the G-code of the slice")
                } catch (e: EngineException) {
                    assertEquals(EngineException.NOT_SLICED, e.code)
                }
            }
            // the next call slices that plate again, and only that one
            val messages = CopyOnWriteArrayList<String>()
            val again = sliceAll { _, message -> messages.add(message) }
            assertEquals(listOf(0, 1), again.printable)
            assertTrue(messages.toString(), messages.any { it.startsWith("Slicing Plate 1 (1/2): ") })
            assertTrue(messages.toString(), messages.none { it.startsWith("Slicing Plate 2 (2/2): ") })
            assertEquals(listOf(0, 1), exportPlates(File(work, "out/gone.gcode.3mf")).plates)
        }
    }

    @Test
    fun aSliceStaysWithThePlateWhenItsPrintFileCannotBeWritten() {
        engine {
            threePlates(tpu = false)
            // the path of the print file is that of a directory with something in it
            val taken = File(work, "out/taken.gcode.3mf")
            File(taken, "inside").mkdirs()
            try {
                slice(taken)
                fail("expected an error for a print file that cannot be written")
            } catch (e: EngineException) {
                assertEquals(EngineException.EXPORT, e.code)
                // (the reason is that of the failed write)
                assertFalse(e.message, e.message!!.endsWith("Success"))
            }
            // the slice is done and stays with the plate, which is not marked as failed; exportPlates writes it
            val plates = plates()
            assertEquals(listOf(true, false), sliced(plates))
            assertNull(plates.plates[0].sliceError)
            assertEquals(100, plates.plates[0].summary!!.layers)
            assertEquals(0, plates.toolpathsPlate)
            assertEquals(listOf(0), exportPlates(File(work, "out/written-later.gcode.3mf"), plates = listOf(0)).plates)
            // the same for an export to such a path
            try {
                exportPlates(taken, plates = listOf(0))
                fail("expected an error for a print file that cannot be written")
            } catch (e: EngineException) {
                assertEquals(EngineException.EXPORT, e.code)
                assertFalse(e.message, e.message!!.endsWith("Success"))
            }
            assertFalse(File(work, "out/taken.gcode.3mf.part").exists())
        }
    }

    @Test
    fun aSliceIsNotCanceledWhileItWritesItsPrintFile() {
        engine {
            add("cube20.stl")
            val file = File(work, "out/not-canceled.gcode.3mf")
            val canceled = AtomicBoolean(false)
            val result = slice(file) { _, message ->
                if (message == "Exporting 3mf file" && canceled.compareAndSet(false, true)) SlicerEngine.cancel()
            }
            // as in version 1.0.0: the slice was done, the file is written
            assertTrue(canceled.get())
            assertTrue(result.errors.toString(), result.printable)
            assertTrue(file.isFile)
            assertEquals(file.length(), result.size)
            assertEquals(listOf(true), sliced(plates()))
            // the next call is not canceled
            assertEquals(listOf(0), exportPlates(File(work, "out/not-canceled-export.gcode.3mf")).plates)
        }
    }

    @Test
    fun anExportCanBeCanceled() {
        engine {
            threePlates(tpu = false)
            sliceAll()
            val file = File(work, "out/canceled-export.gcode.3mf")
            try {
                exportPlates(file) { percent, _ -> if (percent >= 0) SlicerEngine.cancel() }
                fail("expected the export to be canceled")
            } catch (e: EngineException) {
                assertEquals(EngineException.CANCELED, e.code)
                assertEquals("Export was canceled.", e.message)
            }
            assertFalse(file.exists())
            assertFalse(File(work, "out/canceled-export.gcode.3mf.part").exists())
            // the slices stay; the next export is not canceled, and its progress goes through the steps of the writer
            assertEquals(listOf(true, true), sliced(plates()))
            val progress = CopyOnWriteArrayList<Int>()
            assertEquals(listOf(0, 1), exportPlates(file) { percent, _ -> progress.add(percent) }.plates)
            assertTrue(progress.toString(), progress.containsAll(listOf(0, 80, 85, 95, 100)))
            assertEquals(progress.sorted(), progress.toList())
        }
    }

    @Test
    fun theReasonWhyAPlateCannotBeSlicedNamesItsCurrentNumberOnce() {
        engine {
            // the X1C cannot print PETG on the cool plate: the slicer names the plate in its reason
            selectPrinter("Bambu Lab X1 Carbon 0.4 nozzle")
            setFilaments(listOf(FilamentChoice("Bambu PLA Basic @BBL X1C", "#00AE42", 1), FilamentChoice("Bambu PETG HF @BBL X1C", "#FF0000", 1)))
            setBedType("Cool Plate")
            add("cube20.stl")
            addPlate()
            add("tshape.stl")
            addPlate()
            add("cube20.stl")
            setObjectFilament(2, -1, 2)
            selectPlate(0)
            val result = sliceAll()
            assertEquals(listOf(0, 1), result.printable)
            val error = result.plates[2].error!!
            assertEquals(EngineException.VALIDATION, error.code)
            assertTrue(error.message, error.message.startsWith("Plate 3: "))
            try {
                exportPlates(File(work, "out/petg.gcode.3mf"), plates = listOf(2))
                fail("expected an error for the plate that cannot be sliced")
            } catch (e: EngineException) {
                assertEquals(EngineException.VALIDATION, e.code)
                // (the plate once)
                assertEquals(error.message.trim(), e.message!!.trim())
            }

            // after the first plate is removed, it is plate 2
            removePlate(0)
            assertNull(plates().plates[1].sliceError)
            val again = sliceAll()
            assertEquals(listOf(0), again.printable)
            assertEquals(error.message.replace("Plate 3: ", "Plate 2: "), again.plates[1].error!!.message)
            assertEquals(again.plates[1].error, plates().plates[1].sliceError)
            try {
                exportPlates(File(work, "out/petg.gcode.3mf"), plates = listOf(1))
                fail("expected an error for the plate that cannot be sliced")
            } catch (e: EngineException) {
                assertEquals(EngineException.VALIDATION, e.code)
                assertEquals(again.plates[1].error!!.message.trim(), e.message!!.trim())
            }
        }
    }
}
