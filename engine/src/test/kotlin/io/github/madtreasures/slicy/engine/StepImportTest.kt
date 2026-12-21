package io.github.madtreasures.slicy.engine

import io.github.madtreasures.slicy.engine.EngineTest.Companion.engine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import kotlin.math.sqrt
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/** Only known-good local STEP files are safe to open in this JVM. Use [StepProcess] for all damaged inputs. */
class StepImportTest {
    companion object {
        @BeforeClass
        @JvmStatic
        fun start() = EngineTest.startEngine()

        @AfterClass
        @JvmStatic
        fun close() = EngineTest.removeFiles()
    }

    private val samples = File(System.getProperty("slicy.stepSamples"))
    private val work = EngineTest.model("cube20.stl").parentFile
    private fun sample(name: String) = File(samples, "$name.step")
    private fun result(name: String) = File(work, "$name.slicystep")

    @Before
    fun reset(): Unit = engine {
        clearScene()
        discardPending()
        selectPrinter("Bambu Lab H2D 0.4 nozzle")
        setFilaments(listOf(FilamentChoice("Bambu PLA Basic @BBL H2D", "#00AE42", 2)))
    }

    private data class Part(val name: String, val triangles: Int, val volume: Double?)
    private data class Sample(val file: String, val name: String, val size: Vec3, val parts: List<Part>)

    // Reference values in native/tests/data/step/README.md. OCCT may triangulate the same
    // surface differently on arm64, so compare physical properties rather than face lists.
    private val names = listOf(Part("Würfel", 12, 1000.0), Part("Stift Ø3 – 2 €", 280, 70.594), Part("Smiley 😀", 396, 28.256))
    private val cases = listOf(
        Sample("box", "Box", Vec3(20.0, 30.0, 10.0), listOf(Part("Box", 12, 6000.0))),
        Sample("box-inch", "InchBox", Vec3(25.4, 50.8, 12.7), listOf(Part("InchBox", 12, 16387.063))),
        Sample("cylinder-hole", "CylinderWithHole", Vec3(20.0, 19.998, 20.0), listOf(Part("CylinderWithHole", 1188, 5277.128))),
        Sample("assembly-colors", "Bracket", Vec3(40.0, 30.0, 17.0), listOf(Part("Base", 12, 6000.0), Part("Pin", 456, 602.886))),
        Sample("names-utf8", "Gehäuse", Vec3(26.0, 10.0, 10.0), names),
        Sample("names-escaped", "Gehäuse", Vec3(26.0, 10.0, 10.0), names),
        Sample("open-shell", "OpenBox", Vec3(20.0, 20.0, 10.0), listOf(Part("OpenBox", 10, null))),
    )

    private fun MeshData.checkPart(part: Int, expected: Part) {
        val first = partFirstIndex(part)
        assertEquals(expected.name, expected.triangles.toDouble(), partIndexCount(part) / 3.0, expected.triangles * 0.005)
        var volume = 0.0
        var area = 0.0
        fun coordinate(i: Int, axis: Int) = positions[indices[i] * 3 + axis].toDouble()
        for (i in first until first + partIndexCount(part) step 3) {
            val a = DoubleArray(3) { coordinate(i, it) }
            val u = DoubleArray(3) { coordinate(i + 1, it) - a[it] }
            val v = DoubleArray(3) { coordinate(i + 2, it) - a[it] }
            val x = u[1] * v[2] - u[2] * v[1]
            val y = u[2] * v[0] - u[0] * v[2]
            val z = u[0] * v[1] - u[1] * v[0]
            volume += (x * a[0] + y * a[1] + z * a[2]) / 6
            area += sqrt(x * x + y * y + z * z) / 2
        }
        if (expected.volume == null) assertEquals("Open shell area", 1200.0, area, 0.01)
        else assertEquals(expected.name, expected.volume, volume, 0.02)
    }

    private fun checkImport(file: File, expected: Sample) = engine {
        clearScene()
        val info = openFile(file)
        assertFalse(info.isProject)
        assertEquals(1, info.objects)
        assertEquals("", info.unitHint)
        val scene = importPending()
        assertTrue(scene.allInside)
        val obj = scene.objects.single()
        assertEquals(expected.name, obj.name)
        assertEquals(expected.parts.map { it.name }, obj.parts.map { it.name })
        assertEquals(0.0, obj.instances.single().min.z, 0.001)
        for (axis in 0..2) assertEquals(expected.name, expected.size[axis], obj.size[axis], 0.005)
        val mesh = objectMesh(0)
        assertEquals(info.triangles, mesh.triangleCount.toLong())
        assertEquals(info.triangles, scene.triangles)
        assertEquals(expected.parts.size, mesh.partCount)
        expected.parts.forEachIndexed { index, part -> mesh.checkPart(index, part) }
    }

    @Test
    fun everySampleViaDescriptorsAndCliMatchesItsGeometry() {
        assertEquals(cases.map { it.file }.toSet(), samples.listFiles()!!.filter { it.extension == "step" }.map { it.nameWithoutExtension }.toSet())
        for (child in StepProcess.converters()) for (expected in cases) {
            val output = result(child.name + expected.file)
            child.convert(sample(expected.file), output)
            checkImport(output, expected)
        }
    }

    private fun expectFileError(block: () -> Unit) {
        val exception = assertThrows(EngineException::class.java) { block() }
        assertEquals(exception.message, EngineException.FILE, exception.code)
    }

    @Test
    fun childCrashesOrFileErrorsLeaveTheSceneUntouched() {
        val bad = File(samples, "bad")
        val deep = File(work, "deep.step")
        val generator = ProcessBuilder("sh", File(bad, "deep-nesting.sh").absolutePath).redirectOutput(deep).start()
        assertEquals(0, generator.waitFor())
        assertTrue(deep.length() > 400_000)
        val damaged = bad.listFiles()!!.filter { it.extension == "step" } + deep
        assertTrue(damaged.size >= 3)
        val empty = File(work, "empty.step").apply { writeText("") }
        val broken = File(work, "broken.step").apply { writeText("This is not a STEP file") }
        val before = engine {
            openFile(EngineTest.model("cube20.stl"))
            importPending()
            NativeEngine.nativeScene()
        }
        for (child in StepProcess.converters()) {
            for (input in damaged + listOf(empty, broken)) {
                expectFileError { child.convert(input, result(child.name + input.name), allowCrash = input in damaged) }
                assertEquals(before, engine { NativeEngine.nativeScene() })
            }
            // A missing CLI, broken JNI bridge or process that always fails cannot pass.
            val good = result(child.name + "recovered")
            child.convert(sample("box"), good)
            assertEquals(12L, engine { openFile(good).triangles })
        }
    }

    @Test
    fun convertedAssemblyMatchesDirectImportAndSlices(): Unit = engine {
        val input = sample("assembly-colors").copyTo(File(work, "assembly.StP"))
        val output = result("assembly")
        val direct = openFile(input)
        importPending()
        val description = NativeEngine.nativeScene()
        val original = objectMesh(0)
        clearScene()
        StepConverter.convert(input.path, output.path)
        assertEquals(direct.copy(name = output.name), openFile(output))
        importPending()
        assertEquals(description, NativeEngine.nativeScene())
        val converted = objectMesh(0)
        assertArrayEquals(original.parts, converted.parts)
        assertArrayEquals(original.positions, converted.positions, 0.0001f)
        assertArrayEquals(original.indices, converted.indices)
        val print = slice(File(work, "step.gcode.3mf"))
        assertTrue(print.errors.toString(), print.printable)
        assertTrue(print.layers > 0 && print.weightGrams > 0.0)
    }

    @Test
    fun splitCreatesIndividualObjectsForAssemblyPartsAndCompoundSolids() {
        fun imported(input: File, split: Boolean): List<SceneObject> {
            val output = result("split")
            StepConverter.convert(input.path, output.path, StepOptions(splitCompound = split))
            return engine {
                clearScene()
                val info = openFile(output)
                val scene = importPending()
                assertEquals(info.objects, scene.objects.size)
                assertTrue(scene.allInside)
                scene.objects
            }
        }
        val assembly = sample("assembly-colors")
        assertEquals(2, imported(assembly, false).single().parts.size)
        val separate = imported(assembly, true)
        assertEquals(listOf("Base", "Pin"), separate.map { it.name })
        assertEquals(listOf(12L, 456L), separate.map { it.triangles })

        // Two distinct solids in one shape representation (a compound, not an assembly).
        val compound = File(work, "compound.StEp")
        val cylinder = sample("cylinder-hole").readText()
        val solid = cylinder.substring(cylinder.indexOf("#15 ="), cylinder.indexOf("#197 ="))
        val copy = Regex("#([0-9]+)").replace(solid) { "#" + (it.groupValues[1].toInt() + 200) }
        val translated = Regex("""CARTESIAN_POINT\('',\(([^,)]+),([^,)]+),([^)]+)\)\)""").replace(copy) {
            val (_, x, y, z) = it.groupValues
            "CARTESIAN_POINT('',(" + (x.toDouble() + 24.0) + "," + y + "," + z + "))"
        }
        compound.writeText(cylinder.replace("#11,#15)", "#11,#15,#215)").replace("#197 =", translated + "#197 ="))
        val combined = imported(compound, false).single()
        assertEquals(1, combined.parts.size)
        assertEquals(44.0, combined.size.x, 0.005)
        assertEquals(listOf(1188L, 1188L), imported(compound, true).map { it.triangles })
    }

    /** [texts] as one STEP file, each with ids of its own: bodies side by side, as a CAD program exports them. */
    private fun merged(name: String, vararg texts: String): File {
        val id = Regex("#([0-9]+)")
        val data = StringBuilder()
        var offset = 0
        for (text in texts) {
            val section = text.substring(text.indexOf("DATA;") + 5, text.lastIndexOf("ENDSEC;"))
            data.append(id.replace(section) { "#" + (it.groupValues[1].toInt() + offset) })
            offset += id.findAll(section).maxOf { it.groupValues[1].toInt() } + 10
        }
        val first = texts.first()
        return File(work, name).apply {
            writeText(first.substring(0, first.indexOf("DATA;") + 5) + data + first.substring(first.lastIndexOf("ENDSEC;")))
        }
    }

    /** The open box reduced to its bottom: one planar face, a surface body that has no hull in 3D. */
    private fun flatFace(): String = sample("open-shell").readText()
        .replace("#16 = OPEN_SHELL('',(#17,#57,#97,#119,#141));", "#16 = OPEN_SHELL('',(#17));")
        .replace("'OpenBox'", "'FlatFace'")
        .also { assertTrue(it.contains("OPEN_SHELL('',(#17));")) }

    @Test
    fun aFlatSurfaceBodyIsLeftOutAndTheSolidBesideItIsImported() {
        val face = flatFace()
        val flat = File(work, "flat.step").apply { writeText(face) }
        val both = merged("box-and-face.step", sample("box").readText(), face)
        for (split in listOf(false, true)) {
            val output = result("box-and-face")
            StepConverter.convert(both.path, output.path, StepOptions(splitCompound = split))
            engine {
                clearScene()
                assertEquals(1, openFile(output).objects)
                val obj = importPending().objects.single()
                assertEquals("Box", obj.name)
                assertEquals(listOf("Box"), obj.parts.map { it.name })
                assertEquals(12L, obj.triangles)
            }
            // with nothing printable in it the file stays refused
            expectFileError { StepConverter.convert(flat.path, result("flat").path, StepOptions(splitCompound = split)) }
        }
    }

    @Test
    fun theConversionTellsOfOpenSurfacesAndOfFlatOnesLeftOut() {
        fun report(input: File, split: Boolean = false) =
            StepConverter.convert(input.path, result("report").path, StepOptions(splitCompound = split))
        assertEquals(StepReport(), report(sample("box")))
        assertEquals(StepReport(), report(sample("assembly-colors"), split = true))
        // five faces of a box without its lid: sliced as a solid, as Bambu Studio does after its warning
        val open = sample("open-shell")
        for (split in listOf(false, true)) assertEquals(StepReport(openShells = 1), report(open, split))
        assertEquals(StepReport(leftOut = 1), report(merged("box-and-face.step", sample("box").readText(), flatFace())))
        // a flat surface that is left out is not counted as an open one as well
        assertEquals(StepReport(openShells = 1, leftOut = 1), report(merged("open-and-face.step", open.readText(), flatFace())))
    }

    @Test
    fun smallerDeflectionsGiveMoreTrianglesOnCurvedFaces() {
        val output = result("quality")
        fun triangles(options: StepOptions): Long {
            val progress = mutableListOf<Int>()
            StepConverter.convert(sample("cylinder-hole").path, output.path, options) { percent, _ -> progress.add(percent) }
            assertEquals(100, progress.last())
            assertTrue(progress.any { it in 0..99 })
            assertEquals(progress.sorted(), progress)
            return engine { openFile(output).triangles }
        }
        val counts = listOf(StepOptions.COARSE, StepOptions.NORMAL, StepOptions.FINE).map { triangles(it) }
        println("[STEP] coarse / normal / fine triangle counts $counts")
        assertEquals(1188L, counts[1])
        assertTrue(counts.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun aLongPhaseOfTheReaderStillReportsEveryFewSeconds() {
        // One solid meshed with tiny deflections: on a PC its meshing alone takes seconds without a new percentage.
        // The converter repeats the last one meanwhile, so that the app can tell a slow worker from a hung one.
        val start = System.nanoTime()
        val times = mutableListOf(start)
        val progress = mutableListOf<Int>()
        StepConverter.convert(sample("cylinder-hole").path, result("slow").path, StepOptions(0.000005, 0.003)) { percent, _ ->
            times += System.nanoTime()
            progress += percent
        }
        val longest = times.zipWithNext { a, b -> b - a }.max() / 1_000_000
        println("[STEP] slow conversion: ${(times.last() - start) / 1_000_000} ms, longest silence $longest ms, reports $progress")
        assertEquals(100, progress.last())
        assertEquals(progress.sorted(), progress)
        assertTrue("longest silence $longest ms", longest < 5_000)
    }

    @Test
    fun invalidConversionRequestsCannotOverwriteTheSource() {
        val input = sample("box").copyTo(File(work, "box.StEp"))
        val output = result("invalid")
        expectFileError { StepConverter.convert(input.path, input.path) }
        assertArrayEquals(sample("box").readBytes(), input.readBytes())
        expectFileError { StepConverter.convert(-1, -1) }
        for (options in listOf(StepOptions(linearDeflection = 0.0), StepOptions(angleDeflection = -0.1))) {
            expectFileError { StepConverter.convert(input.path, output.path, options) }
        }
        assertEquals(12L, engine { openFile(input).triangles })
    }

    @Test
    fun damagedIntermediateFilesAreRejectedEvenWithRecomputedChecksums() {
        val file = result("validation")
        StepConverter.convert(sample("box").path, file.path)
        val bytes = file.readBytes()
        assertEquals("SLICYSTP", String(bytes, 0, 8, Charsets.US_ASCII))
        val stored = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(bytes.size - 4)
        assertEquals(stored, CRC32().apply { update(bytes, 0, bytes.size - 4) }.value.toInt())
        fun reject(changed: ByteArray) {
            file.writeBytes(changed)
            expectFileError { engine { openFile(file) } }
            assertTrue(engine { scene().isEmpty })
        }
        reject(bytes.copyOf(0))
        reject(bytes.copyOf(15))
        reject(bytes.copyOf(bytes.size - 1))
        reject(bytes + 0.toByte())
        reject(bytes.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        // Box v1: 16-byte header, 7-byte name, 4-byte part count, 7-byte part name,
        // three doubles, two counts, vertex coordinates, indices and a CRC32 trailer.
        fun change(size: Int = bytes.size, edit: ByteBuffer.() -> Unit) {
            val data = ByteBuffer.wrap(bytes.copyOf(size)).order(ByteOrder.LITTLE_ENDIAN)
            data.edit()
            val crc = CRC32().apply { update(data.array(), 0, size - 4) }
            data.putInt(size - 4, crc.value.toInt())
            reject(data.array())
        }
        change { put(0, 0) }
        change { putInt(8, 2) }
        for (offset in listOf(12, 16, 23, 27, 58, 62)) change { putInt(offset, -1) }
        change { put(20, 0xff.toByte()) }
        change { putDouble(34, Double.POSITIVE_INFINITY) }
        change { putFloat(66, Float.NaN) }
        change { putInt(bytes.size - 8, getInt(58)) }
        // A single triangle lacks a convex hull. A flat part can also have an empty hull.
        change(bytes.size - 11 * 12) { putInt(62, 1) }
        change { repeat(getInt(58)) { putFloat(66 + it * 12 + 8, 0f) } }
        // Unused points cannot supply the 3D hull of an otherwise planar part.
        change {
            val start = 66 + 12 * getInt(58)
            repeat(getInt(62) * 3) { putInt(start + it * 4, it % 3) }
        }
    }

    @Test
    fun cancelDuringTessellationReturnsWithinTwoSeconds() {
        // Grow the Bracket assembly with a grid of cylindrical Pin occurrences. Reuse the
        // original part definition, giving every copy its own placement and transformation.
        val source = sample("assembly-colors").readText()
        val ids = (0 until 1024).map { 300 + 7 * it }
        val placements = ids.joinToString(",") { "#$it" }
        val copies = buildString {
            ids.forEachIndexed { i, id ->
                appendLine("#$id = AXIS2_PLACEMENT_3D('',#${id + 1},#21,#22);")
                appendLine("#${id + 1} = CARTESIAN_POINT('',(${i % 32 * 10 + 50}.,${i / 32 * 10}.,5.));")
                appendLine("#${id + 2} = CONTEXT_DEPENDENT_SHAPE_REPRESENTATION(#${id + 3},#${id + 5});")
                appendLine("#${id + 3} = ( REPRESENTATION_RELATIONSHIP('','',#198,#10)")
                appendLine("REPRESENTATION_RELATIONSHIP_WITH_TRANSFORMATION(#${id + 4}) SHAPE_REPRESENTATION_RELATIONSHIP() );")
                appendLine("#${id + 4} = ITEM_DEFINED_TRANSFORMATION('','',#11,#$id);")
                appendLine("#${id + 5} = PRODUCT_DEFINITION_SHAPE('Placement','',#${id + 6});")
                appendLine("#${id + 6} = NEXT_ASSEMBLY_USAGE_OCCURRENCE('$id','pin$id','',#5,#259,$);")
            }
        }
        val input = File(work, "pins.step")
        input.writeText(source.replace("#15,#19)", "#15,#19,$placements)").replace("#269 =", copies + "#269 ="))
        val output = result("cancel")
        val requested = AtomicLong(0)
        val exception = assertThrows(EngineException::class.java) {
            StepConverter.convert(input.path, output.path, StepOptions.FINE) { progress, _ ->
                if (progress in 41..84 && requested.compareAndSet(0, System.nanoTime())) {
                    StepConverter.cancel()
                    println("[STEP] cancel at $progress%")
                }
            }
        }
        val elapsedMillis = (System.nanoTime() - requested.get()) / 1_000_000.0
        assertEquals(EngineException.CANCELED, exception.code)
        assertTrue(requested.get() != 0L)
        println("[STEP] cancel to return $elapsedMillis ms")
        assertTrue(elapsedMillis < 2000.0)
        StepConverter.convert(sample("box").path, output.path)
        assertEquals(12L, engine { openFile(output).triangles })
    }
}
