package io.github.madtreasures.slicy.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Reading plain G-code files: the tool paths are those of the slice that wrote the file, the project is left alone,
 * files that were cut off or are no G-code at all, a file of more than 100 MB (time and memory) and cancelling. Runs
 * the real engine like [EngineTest] and is skipped unless the engine is given, see build.gradle.kts.
 */
class GcodeLoadingTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File

        private const val H2D = "Bambu Lab H2D 0.4 nozzle"
        private const val X1C = "Bambu Lab X1 Carbon 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"

        /** Files that the tests write; only these are deleted afterwards (the work directory of the engine has links). */
        private val written = mutableListOf<File>()

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                GcodeLoadingTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        fun output(name: String): File = File(work, "out/$name").also { written.add(it) }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-gcode-loading-test").toFile()
            File(work, "out").mkdirs()
            // three threads: the machines that run the tests are shared
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1, threads = 3) }
        }

        @AfterClass
        @JvmStatic
        fun removeLargeFiles() {
            if (!::work.isInitialized) return
            for (file in written) {
                val path = file.toPath()
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Files.delete(path)
            }
            TestFiles.removeWorkDirectory(work.toPath())
        }

        /** The large file, made once for the tests that need it. */
        private var large: LargeGcode? = null
    }

    @Before
    fun cleanState() = engine { reset() }

    private fun EngineSession.reset() {
        clearScene()
        discardPending()
        selectPrinter(H2D)
        resetSettings(EngineSession.SCOPE_PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 1), FilamentChoice(PLA, "#FF0000", 2)))
    }

    private fun EngineSession.add(name: String, options: ImportOptions = ImportOptions()): Scene {
        openFile(model(name))
        return importPending(options)
    }

    private fun extract(archive: File, entry: String, target: File): File {
        ZipFile(archive).use { zip ->
            zip.getInputStream(zip.getEntry(entry) ?: throw AssertionError("no $entry in $archive")).use { input ->
                target.outputStream().use { input.copyTo(it, 1 shl 20) }
            }
        }
        return target
    }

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

    private fun assertRefused(what: String, file: File) {
        try {
            engine { loadGcode(file) }
            fail("expected $what to be refused")
        } catch (e: EngineException) {
            assertEquals("$what: ${e.message}", EngineException.FILE, e.code)
            assertTrue(what, !e.message.isNullOrBlank())
        }
    }

    /** The cube and the T shape with two filaments; returns the slice, its tool paths and its G-code as a file. */
    private fun slicedGcode(name: String): Triple<SliceResult, ToolpathData, File> = engine {
        add("cube20.stl")
        add("tshape.stl")
        setObjectFilament(1, -1, 2)
        val archive = output("$name.gcode.3mf")
        val slice = slice(archive)
        assertTrue(slice.errors.toString(), slice.printable)
        val toolpaths = copyOf(toolpaths())
        Triple(slice, toolpaths, extract(archive, "Metadata/plate_1.gcode", output("$name.gcode")))
    }

    // --- memory ---

    private fun status(key: String): Long =
        File("/proc/self/status").readLines().firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLong()
            ?.times(1024) ?: -1

    /** Time and resident memory of the process while [block] runs (the highest value seen every 5 ms and the kernel's peak). */
    private fun <T> measured(block: () -> T): Measured<T> {
        System.gc()
        val before = status("VmRSS")
        // the kernel's peak counts from here on, where it can be reset
        val peakReset = runCatching { File("/proc/self/clear_refs").writeText("5") }.isSuccess && status("VmHWM") - status("VmRSS") < 64L shl 20
        val highest = AtomicLong(before)
        val done = CountDownLatch(1)
        val sampler = thread(name = "rss-sampler", isDaemon = true) {
            do {
                val rss = status("VmRSS")
                highest.accumulateAndGet(rss, ::maxOf)
            } while (!done.await(5, TimeUnit.MILLISECONDS))
        }
        val start = System.nanoTime()
        val value = try {
            block()
        } finally {
            done.countDown()
            sampler.join()
        }
        val millis = (System.nanoTime() - start) / 1_000_000
        val peak = if (peakReset) maxOf(highest.get(), status("VmHWM")) else highest.get()
        return Measured(value, millis, before, peak, status("VmRSS"))
    }

    private fun mib(bytes: Long) = "%.0f MiB".format(bytes / 1048576.0)

    /** A G-code of more than 100 MB: a cube of 212 mm with layers of 0.08 mm, filled completely. */
    private fun large(): LargeGcode {
        large?.let { return it }
        val archive = output("large.gcode.3mf")
        val slicing = measured {
            engine {
                add("cube20.stl", ImportOptions(scale = 10.6))
                setSetting(EngineSession.SCOPE_PROCESS, "layer_height", "0.08")
                setSetting(EngineSession.SCOPE_PROCESS, "sparse_infill_pattern", "zig-zag")
                setSetting(EngineSession.SCOPE_PROCESS, "sparse_infill_density", "100%")
                slice(archive)
            }
        }
        assertTrue(slicing.value.errors.toString(), slicing.value.printable)
        val gcode = extract(archive, "Metadata/plate_1.gcode", output("large.gcode"))
        if (Files.isRegularFile(archive.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.delete(archive.toPath())
        var lines = 0L
        gcode.inputStream().buffered(1 shl 20).use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                for (i in 0 until n) if (buffer[i] == '\n'.code.toByte()) lines++
            }
        }
        // what the slicer keeps of the slice is freed with a change of printer
        engine {
            releaseToolpaths()
            clearScene()
            selectPrinter(X1C)
            reset()
        }
        return LargeGcode(gcode, lines, slicing.value, slicing).also { large = it }
    }

    // --- tests ---

    @Test
    fun theToolpathsOfAGcodeFileAreThoseOfItsSlice() {
        val (slice, sliced, gcode) = slicedGcode("two-filaments")
        val progress = CopyOnWriteArrayList<Pair<Int, String>>()
        val loaded = engine { loadGcode(gcode) { percent, message -> progress.add(percent to message) } }

        assertSameToolpaths("loaded", sliced, loaded.toolpaths)
        assertEquals(100, progress.last().first)
        assertTrue(progress.toString(), progress.all { it.second == "Loading G-code" })
        assertEquals(progress.map { it.first }.sorted(), progress.map { it.first })

        val summary = loaded.summary
        assertEquals(slice.layers, summary.layers)
        assertEquals(175, summary.layers)
        assertEquals(35.0, summary.height, 1e-4)
        assertEquals(slice.timeSeconds.toDouble(), summary.timeSeconds.toDouble(), slice.timeSeconds * 0.02 + 1)
        assertEquals(slice.weightGrams, summary.weightGrams, slice.weightGrams * 0.02)
        assertEquals(slice.lengthMeters, summary.lengthMeters, slice.lengthMeters * 0.02)
        assertEquals(listOf(0, 1), summary.filaments.map { it.index })
        assertEquals(listOf("PLA", "PLA"), summary.filaments.map { it.type })
        assertEquals(listOf("#00AE42", "#FF0000"), summary.filaments.map { it.color })
        for ((expected, actual) in slice.filaments.zip(summary.filaments))
            assertEquals(expected.usedGrams, actual.usedGrams, expected.usedGrams * 0.02 + 0.01)
        assertTrue(summary.producer, summary.producer.startsWith("BambuStudio"))
        assertEquals("Bambu Lab H2D", summary.printerModel)
        assertEquals(H2D, summary.printer)
        assertEquals(listOf(0.4, 0.4), summary.nozzleDiameters)
        assertEquals(true, summary.complete)
        assertEquals(35.0, summary.max.z, 1e-3)
        assertTrue("${summary.min} ${summary.max}", summary.min.x >= 0 && summary.max.x <= 350 && summary.max.y <= 320)
        // the kinds of line of the slice, with their times
        assertEquals(slice.roles.map { it.id to it.name }, summary.roles.map { it.id to it.name })
        for ((expected, actual) in slice.roles.zip(summary.roles))
            assertEquals(expected.name, expected.timeSeconds, actual.timeSeconds, expected.timeSeconds * 0.02 + 1)
    }

    @Test
    fun loadingAGcodeFileLeavesTheProjectAlone() {
        val (_, _, gcode) = slicedGcode("project")
        engine {
            // a project with two plates, the first one sliced, and a file read but not added yet
            addPlate()
            add("cube20.stl")
            selectPlate(0)
            slice(output("project-again.gcode.3mf"))
            openFile(model("wall.stl"))
            val scene = NativeEngine.nativeScene()
            val plates = NativeEngine.nativePlates()
            val toolpaths = copyOf(toolpaths())

            val loaded = loadGcode(gcode)
            assertEquals(175, loaded.toolpaths.layerCount)

            assertEquals(scene, NativeEngine.nativeScene())
            assertEquals(plates, NativeEngine.nativePlates())
            assertSameToolpaths("the slice's tool paths", toolpaths, toolpaths())
            // the file read before is still waiting to be added
            val objects = scene().objects.size
            assertEquals(objects + 1, importPending().objects.size)
        }
    }

    @Test
    fun aGcodeFileThatWasCutOffIsReadAsFarAsItGoes() {
        val (_, sliced, gcode) = slicedGcode("cut")
        val bytes = gcode.readBytes()

        val half = output("half.gcode").apply { writeBytes(bytes.copyOf(bytes.size / 2)) }
        val first = engine { loadGcode(half) }
        assertEquals(false, first.summary.complete)
        assertTrue("${first.summary.layers}", first.summary.layers in 1 until sliced.layerCount)
        assertTrue(first.toolpaths.vertexCount in 1 until sliced.vertexCount)

        // without the marks at the end it is not complete, even if every layer is there
        val end = output("without-end.gcode").apply { writeBytes(bytes.copyOf(bytes.size - 100)) }
        val second = engine { loadGcode(end) }
        assertEquals(false, second.summary.complete)
        assertEquals(sliced.layerCount, second.summary.layers)

        // cut off in its settings: Bambu Studio's processor refuses it
        assertRefused("a file cut off in its settings", output("head.gcode").apply { writeBytes(bytes.copyOf(2048)) })
    }

    @Test
    fun whatIsNotAGcodeFileIsRefused() {
        val (_, _, gcode) = slicedGcode("refused")
        val archive = File(work, "out/refused.gcode.3mf")
        assertRefused("a picture", extract(archive, "Metadata/plate_1.png", output("picture.png")))
        assertRefused("a print file", archive)
        assertRefused("a text", output("text.txt").apply { writeText("Nothing to print here.\nReally nothing.\n") })
        assertRefused("JSON", output("data.json").apply { writeText("{\"plates\":[1,2,3]}") })
        assertRefused("an empty file", output("empty.gcode").apply { writeBytes(ByteArray(0)) })
        assertRefused("a missing file", File(work, "out/missing.gcode"))
        assertRefused("a directory", File(work, "out"))
        // the engine is fine afterwards
        assertEquals(175, engine { loadGcode(gcode) }.summary.layers)
    }

    @Test
    fun aGcodeFileOfAnotherProgramHasLayersByHeight() {
        // no marks of Bambu Studio: the layers follow the height of the extrusions
        val gcode = output("other.gcode").apply {
            writeText(
                "; a G-code of another program\nG28\nG90\nM83\nG1 Z0.2 F600\nG1 X10 Y10 F3000\nG1 X50 Y10 E2 F1200\nG1 X50 Y50 E2\n" +
                    "G1 Z0.4\nG1 X10 Y50 E2\nG1 X10 Y10 E2\nG1 Z0.6\nG1 X30 Y30 E1\n"
            )
        }
        val loaded = engine { loadGcode(gcode) }
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f), loaded.toolpaths.layerZ, 1e-5f)
        assertEquals(3, loaded.summary.layers)
        assertEquals(0.6, loaded.summary.height, 1e-5)
        assertNull("nothing tells whether it is complete", loaded.summary.complete)
        assertEquals("", loaded.summary.printerModel)
        assertEquals(listOf(0), loaded.summary.filaments.map { it.index })
    }

    @Test
    fun aLargeGcodeFileFitsTheMemoryBudget() {
        val large = large()
        val size = large.gcode.length()
        assertTrue("$size bytes", size >= 100_000_000)

        val load = measured { engine { loadGcode(large.gcode) } }
        val loaded = load.value
        assertEquals(large.slice.layers, loaded.summary.layers)
        assertEquals(large.slice.layers, loaded.toolpaths.layerCount)
        assertEquals(true, loaded.summary.complete)
        val toolpathBytes = loaded.toolpaths.positions.size * 4L + loaded.toolpaths.indices.size * 4L + loaded.toolpaths.vertexCount * 2L
        val slicing = large.slicing
        println(
            "MEMORY | G-code of %.1f MB, %,d lines, %,d layers: loaded in %.1f s, resident memory %s before, peak %s (+%s), %s after; "
                .format(size / 1e6, large.lines, loaded.summary.layers, load.millis / 1000.0, mib(load.before), mib(load.peak), mib(load.peak - load.before), mib(load.after)) +
                "tool paths %,d vertices, %s; slicing the same print: %.1f s, peak %s (+%s)"
                    .format(loaded.toolpaths.vertexCount, mib(toolpathBytes), slicing.millis / 1000.0, mib(slicing.peak), mib(slicing.peak - slicing.before))
        )
        // The budget: less than slicing the same print needs, and less than 2 GiB more for some 100 MB of G-code. (The
        // memory that the slice freed stays with the process and is used again, so the load adds less here than it
        // needs in a process of its own.)
        assertTrue("load peak ${mib(load.peak)}, slice peak ${mib(slicing.peak)}", load.peak < slicing.peak)
        assertTrue("load +${mib(load.peak - load.before)}", load.peak - load.before < 2L * 1024 * 1024 * 1024)
        assertTrue("${load.millis} ms", load.millis < 120_000)
        // the estimate that an app can check beforehand is not below what the load took
        val estimate = engine { gcodeLoadMemory(large.gcode) }
        assertTrue("load +${mib(load.peak - load.before)}, estimate ${mib(estimate)}", load.peak - load.before <= estimate)
    }

    @Test
    fun theMemoryThatLoadingNeedsIsKnownBeforehand() {
        val (_, _, gcode) = slicedGcode("estimate")
        engine {
            val needed = gcodeLoadMemory(gcode)
            assertEquals(gcode.length() * EngineSession.GCODE_LOAD_BYTES_PER_BYTE, needed)
            // with less memory allowed the file is refused before it is read
            val progress = CopyOnWriteArrayList<Int>()
            try {
                loadGcode(gcode, maxMemory = needed - 1) { percent, _ -> progress.add(percent) }
                fail("expected the file to be refused")
            } catch (e: EngineException) {
                assertEquals(EngineException.MEMORY, e.code)
            }
            assertEquals(emptyList<Int>(), progress.toList())
            assertEquals(175, loadGcode(gcode, maxMemory = needed).summary.layers)
        }
    }

    @Test
    fun aLargeGcodeFileOfAnotherProgramCanBeCanceled() {
        val large = large()
        // The same G-code without the name of Bambu Studio: Bambu Studio's processor first reads all of it to find out
        // which program wrote it. That pass reports no progress and cannot be stopped.
        val other = output("large-other.gcode")
        large.gcode.bufferedReader().use { input ->
            other.bufferedWriter().use { out ->
                for (line in input.lineSequence()) {
                    out.write(line.replace("BambuStudio", "OtherSlicer"))
                    out.write("\n")
                }
            }
        }
        // cancel() at the first progress, before that pass
        val canceledAt = AtomicLong()
        val progress = CopyOnWriteArrayList<Int>()
        try {
            engine {
                loadGcode(other) { percent, _ ->
                    progress.add(percent)
                    if (canceledAt.compareAndSet(0, System.nanoTime())) SlicerEngine.cancel()
                }
            }
            fail("expected loading to be canceled")
        } catch (e: EngineException) {
            assertEquals(EngineException.CANCELED, e.code)
        }
        val stopped = (System.nanoTime() - canceledAt.get()) / 1_000_000
        println("CANCEL | loading %.1f MB of G-code of another program stopped %d ms after cancel() before its first pass".format(other.length() / 1e6, stopped))
        assertTrue("stopped $stopped ms after cancel()", stopped < 1000)
        assertEquals(listOf(0), progress.toList())
        // read completely it gives the same layers, without a producer
        val loaded = engine { loadGcode(other) }
        assertEquals("", loaded.summary.producer)
        assertEquals(large.slice.layers, loaded.summary.layers)
    }

    @Test
    fun loadingCanBeCanceled() {
        val large = large()
        // while the file is read, when the reading ends (the processor's last step cannot be stopped), while the tool
        // paths are built
        for (at in listOf(30, 84, 85)) {
            val reached = CountDownLatch(1)
            val canceledAt = AtomicLong()
            val canceller = thread(isDaemon = true) {
                if (reached.await(300, TimeUnit.SECONDS)) {
                    canceledAt.set(System.nanoTime())
                    SlicerEngine.cancel()
                }
            }
            val progress = CopyOnWriteArrayList<Int>()
            try {
                engine {
                    loadGcode(large.gcode) { percent, _ ->
                        progress.add(percent)
                        if (percent >= at) reached.countDown()
                    }
                }
                fail("expected loading to be canceled at $at %")
            } catch (e: EngineException) {
                assertEquals(EngineException.CANCELED, e.code)
            }
            val stopped = (System.nanoTime() - canceledAt.get()) / 1_000_000
            reached.countDown()
            canceller.join()
            println("CANCEL | loading %.1f MB of G-code stopped %d ms after cancel() at %d %%".format(large.gcode.length() / 1e6, stopped, progress.last()))
            assertTrue("stopped $stopped ms after cancel() at $at %", stopped < 1000)
            assertFalse(progress.contains(100))
        }
        // the next call is not canceled; the project was not touched
        assertEquals(0, engine { plates() }.plates.sumOf { it.instances })
        val (_, _, gcode) = slicedGcode("after-cancel")
        assertEquals(175, engine { loadGcode(gcode) }.summary.layers)
    }
}

/** What [block] took: its value, the time and the resident memory of the process before, at most during and after it (bytes). */
private class Measured<T>(val value: T, val millis: Long, val before: Long, val peak: Long, val after: Long)

/** A G-code file of more than 100 MB, the slice that wrote it and what that slice took. */
private class LargeGcode(val gcode: File, val lines: Long, val slice: SliceResult, val slicing: Measured<SliceResult>)
