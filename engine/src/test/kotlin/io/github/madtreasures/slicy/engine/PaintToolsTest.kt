package io.github.madtreasures.slicy.engine

import io.github.madtreasures.slicy.engine.PaintTest.Companion.area
import io.github.madtreasures.slicy.engine.PaintTest.Companion.boxTriangles
import io.github.madtreasures.slicy.engine.PaintTest.Companion.down
import io.github.madtreasures.slicy.engine.PaintTest.Companion.linesWith
import io.github.madtreasures.slicy.engine.PaintTest.Companion.ms
import io.github.madtreasures.slicy.engine.PaintTest.Companion.ray
import io.github.madtreasures.slicy.engine.PaintTest.Companion.signature
import io.github.madtreasures.slicy.engine.PaintTest.Companion.totalArea
import io.github.madtreasures.slicy.engine.PaintTest.Companion.towards
import io.github.madtreasures.slicy.engine.PaintTest.Companion.transform
import io.github.madtreasures.slicy.engine.PaintTest.Companion.triangles
import io.github.madtreasures.slicy.engine.PaintTest.Companion.wedgeTriangles
import io.github.madtreasures.slicy.engine.PaintTest.Companion.writeSphere
import io.github.madtreasures.slicy.engine.PaintTest.Companion.writeStl
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * The fill and range tools of painting (smart fill, bucket fill, height range, gap fill, "on overhangs only"), the
 * rules that Bambu Studio applies to painted objects (filaments that are removed or reordered, support enforcers
 * without supports, parts that are not painted) and the proof by slicing that colour, support and seam paint reach
 * the print. On the real engine built for this PC.
 *
 * cube20.stl lies in the middle of the H2D plate: plate x 165..185, y 150..170, z 0..20; object coordinates -10..10
 * on every axis. tshape.stl is a stem (x 15..25, z 0..30) under a bar (x 0..40, z 30..35), 10 mm deep; on the plate
 * x 155..195, y 155..165, so the underside of its left arm is plate x 155..170 at z 30.
 */
class PaintToolsTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private lateinit var work: File
        private const val PRINTER = "Bambu Lab H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"
        private val GREEN = FilamentChoice(PLA, "#00AE42", 1)
        private val RED = FilamentChoice(PLA, "#FF0000", 2)
        private val BLUE = FilamentChoice(PLA, "#0000FF", 1)

        // ExtrusionRole ids of the tool paths (the names are those of SliceResult.roles)
        private const val ROLE_OUTER_WALL = 2
        private const val ROLE_SKIRT = 12
        private const val ROLE_BRIM = 13
        private const val ROLE_SUPPORT = 14 // then support interface, support transition, support ironing
        private const val ROLE_WIPE_TOWER = 18
        private const val ROLE_FLUSH = 20
        private val SUPPORT_ROLES = ROLE_SUPPORT..ROLE_SUPPORT + 3

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-paint-tools-test").toFile()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }

        /** Removes the work directory without following the links to the shared profiles (see [TestFiles]). */
        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (::work.isInitialized) TestFiles.removeWorkDirectory(work.toPath())
        }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                PaintToolsTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        /** Runs slicy_cli of the same build (see [PaintTest.cli]) with its own data directory; returns its output lines. */
        fun runCli(vararg args: String): List<String> {
            val errors = File(work, "cli-errors.txt")
            val command = listOf(PaintTest.cli().path, "--resources", resources!!, "--data", File(work, "cli-data").path, "--quiet") + args
            val process = ProcessBuilder(command).redirectError(errors).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("slicy_cli failed: ${errors.readText()}", 0, process.waitFor())
            return output.lines()
        }

        fun filamentsJson(vararg filaments: FilamentChoice): String =
            filaments.joinToString(",", "[", "]") { """{"preset":"${it.preset}","color":"${it.color}","extruder":${it.extruder}}""" }

        /** A ray from below the plate straight up. */
        fun up(x: Double, y: Double) = Ray(Vec3(x, y, -100.0), Vec3(0.0, 0.0, 1.0))

        /**
         * A roof along y over x -10..10, 20 mm long: two slopes that meet at the ridge with [ridgeAngle] degrees between
         * their normals, two gables and the bottom. Faces counter-clockwise seen from outside.
         */
        fun roofTriangles(ridgeAngle: Double): List<DoubleArray> {
            val h = 10.0 * tan(Math.toRadians(ridgeAngle / 2))
            val l0 = doubleArrayOf(-10.0, -10.0, 0.0)
            val r0 = doubleArrayOf(10.0, -10.0, 0.0)
            val t0 = doubleArrayOf(0.0, -10.0, h)
            val l1 = doubleArrayOf(-10.0, 10.0, 0.0)
            val r1 = doubleArrayOf(10.0, 10.0, 0.0)
            val t1 = doubleArrayOf(0.0, 10.0, h)
            return listOf(
                listOf(l0, r0, t0), listOf(l1, t1, r1), listOf(l0, l1, r1), listOf(l0, r1, r0),
                listOf(r0, r1, t1), listOf(r0, t1, t0), listOf(l0, t0, t1), listOf(l0, t1, l1),
            ).map { t -> t.flatMap { it.toList() }.toDoubleArray() }
        }

        /**
         * An arch in one piece, 10 mm deep (y 0..10): two legs (x 0..10 and 30..40, z 0..20) under a bar (z 20..30).
         * Its faces that look down are the underside of the arch (x 10..30 at z 20, 200 mm²) and the bottoms of the
         * legs (100 mm² each); the inner walls of the legs join them. Faces counter-clockwise seen from outside.
         */
        fun archTriangles(): List<DoubleArray> {
            // the outline in (x, z), counter-clockwise, swept along y
            val outline = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 20.0, 30.0 to 20.0, 30.0 to 0.0, 40.0 to 0.0, 40.0 to 30.0, 0.0 to 30.0)
            fun at(i: Int, y: Double) = doubleArrayOf(outline[i].first, y, outline[i].second)
            val caps = listOf(intArrayOf(0, 1, 2), intArrayOf(0, 2, 7), intArrayOf(2, 3, 6), intArrayOf(2, 6, 7), intArrayOf(3, 4, 5), intArrayOf(3, 5, 6))
            val out = ArrayList<List<DoubleArray>>()
            for (c in caps) {
                out += listOf(at(c[0], 0.0), at(c[1], 0.0), at(c[2], 0.0))
                out += listOf(at(c[0], 10.0), at(c[2], 10.0), at(c[1], 10.0))
            }
            for (i in outline.indices) {
                val j = (i + 1) % outline.size
                out += listOf(at(i, 0.0), at(j, 10.0), at(j, 0.0))
                out += listOf(at(i, 0.0), at(i, 10.0), at(j, 10.0))
            }
            return out.map { t -> t.flatMap { it.toList() }.toDoubleArray() }
        }

        /** Painted area per (state, side of the cube: "+x", "-y", "+z" ...) of display data in object coordinates, rounded to 0.1 mm². */
        fun sideAreas(data: PaintData): Map<Pair<Int, String>, Double> {
            val out = HashMap<Pair<Int, String>, Double>()
            for (r in 0 until data.rangeCount) for (t in triangles(data, r)) {
                val ux = (t[3] - t[0]).toDouble()
                val uy = (t[4] - t[1]).toDouble()
                val uz = (t[5] - t[2]).toDouble()
                val vx = (t[6] - t[0]).toDouble()
                val vy = (t[7] - t[1]).toDouble()
                val vz = (t[8] - t[2]).toDouble()
                val n = doubleArrayOf(uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
                val axis = (0 until 3).maxByOrNull { abs(n[it]) }!!
                val side = (if (n[axis] > 0) "+" else "-") + "xyz"[axis]
                val key = data.rangeState(r) to side
                out[key] = (out[key] ?: 0.0) + area(t)
            }
            return out.mapValues { Math.round(it.value * 10) / 10.0 }
        }

        /** Start points of the outer walls in the G-code of a print file: where the first extrusion after "; FEATURE: Outer wall" begins. */
        fun seams(file: File, plate: Int = 0): List<Vec3> = ZipFile(file).use { zip ->
            val text = zip.getInputStream(zip.getEntry("Metadata/plate_${plate + 1}.gcode")).bufferedReader().readText()
            val out = ArrayList<Vec3>()
            var x = 0.0
            var y = 0.0
            var z = 0.0
            var outerWall = false
            for (line in text.lineSequence()) {
                if (line.startsWith("; FEATURE:")) {
                    outerWall = line.trim() == "; FEATURE: Outer wall"
                    continue
                }
                val words = line.substringBefore(';').trim().split(' ', '\t').filter { it.isNotEmpty() }
                if (words.isEmpty() || words[0] !in setOf("G0", "G1", "G2", "G3")) continue
                fun value(axis: Char) = words.drop(1).firstOrNull { it[0] == axis }?.substring(1)?.toDoubleOrNull()
                val nx = value('X')
                val ny = value('Y')
                val e = value('E')
                if (outerWall && (nx != null || ny != null) && e != null && e > 0) {
                    out += Vec3(x, y, z)
                    outerWall = false
                }
                x = nx ?: x
                y = ny ?: y
                z = value('Z') ?: z
            }
            out
        }

        /** Points of support lines. */
        fun supportPoints(paths: ToolpathData): List<Vec3> = (0 until paths.vertexCount).filter { paths.roles[it].toInt() in SUPPORT_ROLES }.map {
            Vec3(paths.positions[3 * it].toDouble(), paths.positions[3 * it + 1].toDouble(), paths.positions[3 * it + 2].toDouble())
        }

        fun distance2d(a: Vec3, b: Vec3) = hypot(a.x - b.x, a.y - b.y)

        /**
         * Points where support is extruded in the G-code of a print file: the ends of the extrusion moves with X or Y in
         * the sections "; FEATURE: Support ..." (an un-retraction moves no head and is no point).
         */
        fun supportExtrusions(file: File, plate: Int = 0): List<Vec3> = ZipFile(file).use { zip ->
            val text = zip.getInputStream(zip.getEntry("Metadata/plate_${plate + 1}.gcode")).bufferedReader().readText()
            val out = ArrayList<Vec3>()
            var x = 0.0
            var y = 0.0
            var z = 0.0
            var support = false
            for (line in text.lineSequence()) {
                if (line.startsWith("; FEATURE:")) {
                    support = line.substringAfter(':').trim().startsWith("Support")
                    continue
                }
                val words = line.substringBefore(';').trim().split(' ', '\t').filter { it.isNotEmpty() }
                if (words.isEmpty() || words[0] !in setOf("G0", "G1", "G2", "G3")) continue
                fun value(axis: Char) = words.drop(1).firstOrNull { it[0] == axis }?.substring(1)?.toDoubleOrNull()
                val nx = value('X')
                val ny = value('Y')
                val e = value('E')
                x = nx ?: x
                y = ny ?: y
                z = value('Z') ?: z
                if (support && (nx != null || ny != null) && e != null && e > 0) out += Vec3(x, y, z)
            }
            out
        }

        /** Resident memory of this test process in MB (Linux): now and the peak since [resetPeakMemory]; NaN elsewhere. */
        fun memoryMb(): Pair<Double, Double> {
            val status = runCatching { File("/proc/self/status").readLines() }.getOrNull() ?: return Double.NaN to Double.NaN
            fun mb(key: String) = (status.firstOrNull { it.startsWith(key) }?.split(Regex("\\s+"))?.getOrNull(1)?.toDoubleOrNull() ?: Double.NaN) / 1024
            return mb("VmRSS:") to mb("VmHWM:")
        }

        /** Starts a new peak of [memoryMb] (Linux). */
        fun resetPeakMemory() = runCatching { File("/proc/self/clear_refs").writeText("5") }.isSuccess

        /** Median, p90 and maximum of call times. */
        fun stats(times: List<Double>): Triple<Double, Double, Double> {
            val sorted = times.sorted()
            return Triple(sorted[sorted.size / 2], sorted[sorted.size * 9 / 10], sorted.last())
        }

        /**
         * A ray against the face of a copy whose centre and outward normal in object coordinates are [face]: it meets
         * the centre from outside. For matrices that turn and mirror.
         */
        fun aim(m: FloatArray, face: Pair<Vec3, Vec3>): Ray {
            val p = transform(m, face.first)
            val q = transform(m, Vec3(face.first.x + face.second.x, face.first.y + face.second.y, face.first.z + face.second.z))
            return towards(p, Vec3(p.x - q.x, p.y - q.y, p.z - q.z))
        }

        /** Normal of a triangle (9 floats) as its corners turn counter-clockwise, not normalized. */
        fun normal(t: FloatArray): Vec3 {
            val ux = (t[3] - t[0]).toDouble()
            val uy = (t[4] - t[1]).toDouble()
            val uz = (t[5] - t[2]).toDouble()
            val vx = (t[6] - t[0]).toDouble()
            val vy = (t[7] - t[1]).toDouble()
            val vz = (t[8] - t[2]).toDouble()
            return Vec3(uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
        }

        fun centroid(t: FloatArray) = Vec3((t[0] + t[3] + t[6]) / 3.0, (t[1] + t[4] + t[7]) / 3.0, (t[2] + t[5] + t[8]) / 3.0)

        /** All triangles of display data. */
        fun allTriangles(data: PaintData): List<FloatArray> = (0 until data.rangeCount).flatMap { triangles(data, it) }
    }

    @Before
    fun cleanState(): Unit = engine {
        endPainting(false)
        clearScene()
        discardPending()
        selectPrinter(PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(GREEN, RED))
    }

    private fun EngineSession.add(name: String): SceneObject {
        openFile(model(name))
        return importPending().objects.last()
    }

    /** One gesture, as an app sends it: finger down with the first ray, one call per ray, finger up. Returns whether it changed the paint. */
    private fun EngineSession.stroke(brush: Brush, vararg rays: Ray, instance: Int = 0): Boolean {
        for ((i, r) in rays.withIndex()) paintStroke(instance, r, brush, start = i == 0)
        return endStroke()
    }

    private fun EngineSession.undoSteps(): Int = paintState()!!.undoSteps

    private fun expectError(code: String = EngineException.ERROR, block: () -> Unit) {
        try {
            block()
            fail("the call was accepted")
        } catch (e: EngineException) {
            assertEquals(e.message, code, e.code)
        }
    }

    /** Front of the cube (y = 150) at plate x, z, seen from the front. */
    private fun front(x: Double, z: Double) = towards(Vec3(x, 150.0, z), Vec3(0.0, 1.0, 0.0))

    // --- the tools ------------------------------------------------------------------------------

    @Test
    fun smartFillStopsAtTheEdgesOfAFace(): Unit = engine {
        add("cube20.stl")
        beginPainting(0, PaintKind.COLOR)
        // the edges of the cube are 90 degrees, sharper than the default 30
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 2), down(175.0, 160.0)))
        assertEquals(mapOf((2 to "+z") to 400.0), sideAreas(paintDisplay()))
        assertEquals(1, undoSteps())
        // a stroke fills the face under every sample: the top again and the front
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 1), down(175.0, 160.0), front(175.0, 10.0)))
        assertEquals(mapOf((1 to "+z") to 400.0, (1 to "-y") to 400.0), sideAreas(paintDisplay()))
        assertEquals("one undo step per stroke", 2, undoSteps())
        // whatever paint is there: a brush stroke on the top is filled over
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(178.0, 163.0)))
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 1), down(172.0, 157.0)))
        assertEquals(mapOf((1 to "+z") to 400.0, (1 to "-y") to 400.0), sideAreas(paintDisplay()))
        // 90 degrees crosses the edges of the cube: all of it
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 2, fillAngle = 90.0), down(175.0, 160.0)))
        assertEquals(2400.0, area(paintDisplay(), 2), 1e-3)
        assertEquals(5, undoSteps())
        assertTrue(paintUndo())
        assertEquals(mapOf((1 to "+z") to 400.0, (1 to "-y") to 400.0), sideAreas(paintDisplay()))
        endPainting(false)
    }

    @Test
    fun smartFillFollowsItsAngle(): Unit = engine {
        // a roof whose slopes meet at 45 degrees
        val roof = File(work, "roof45.stl")
        writeStl(roof, roofTriangles(45.0))
        openFile(roof)
        importPending()
        val slope = 20 * hypot(10.0, 10 * tan(Math.toRadians(22.5)))
        beginPainting(0, PaintKind.SUPPORT)
        // the right slope (plate x 175 .. 185); 44 degrees stop at the ridge
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 44.0), down(180.0, 160.0)))
        assertEquals(slope, area(paintDisplay(), PaintState.ENFORCER), 1e-3)
        // 46 degrees cross it, but not the edges to the gables and the bottom (90 degrees and more)
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.BLOCKER, fillAngle = 46.0), down(180.0, 160.0)))
        var data = paintDisplay()
        assertEquals(2 * slope, area(data, PaintState.BLOCKER), 1e-3)
        assertEquals(0.0, area(data, PaintState.ENFORCER), 1e-9)
        // the angle of the options is checked: 0 .. 90 degrees
        for (angle in listOf(-1.0, 90.5, Double.NaN)) {
            expectError { paintStroke(0, down(180.0, 160.0), Brush(PaintTool.SMART_FILL, 0.0, 1, fillAngle = angle), start = true) }
        }
        endStroke()
        data = paintDisplay()
        assertEquals(2 * slope, area(data, PaintState.BLOCKER), 1e-3)
        assertEquals(2, undoSteps())
        endPainting(false)
    }

    @Test
    fun bucketFillTakesTheTouchingPaintOfItsState(): Unit = engine {
        add("cube20.stl")
        beginPainting(0, PaintKind.COLOR)
        // a stripe of filament 2 across the top, plate y 159 .. 161
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 1.0, 2), *(0..10).map { down(165.5 + 1.9 * it, 160.0) }.toTypedArray()))
        val stripe = area(paintDisplay(), 2)
        assertTrue("stripe $stripe", stripe > 35 && stripe < 45)
        // the unpainted surface behind the stripe, up to the edges of the top (sharper than the default 30 degrees)
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, 1), down(175.0, 165.0)))
        var data = paintDisplay()
        assertEquals("half of the top besides the stripe", (400 - stripe) / 2, area(data, 1), 3.0)
        assertEquals(stripe, area(data, 2), 1e-6)
        for (r in 0 until data.rangeCount) {
            if (data.rangeState(r) != 1) continue
            for (t in triangles(data, r)) for (c in 0 until 3) {
                assertEquals("on the top", 10.0, t[c * 3 + 2].toDouble(), 1e-4)
                assertTrue("behind the stripe: ${t[c * 3 + 1]}", t[c * 3 + 1] > 0.5)
            }
        }
        assertEquals(2, undoSteps())
        // the state that is there already: nothing to do, no undo step
        assertFalse(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, 1), down(175.0, 165.0)))
        assertEquals(2, undoSteps())
        // without edge detection the fill goes on over the edges: all unpainted surface that touches the front half
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, 1, fillAngle = Brush.SAME_COLOR), down(175.0, 155.0)))
        data = paintDisplay()
        assertEquals(2400 - stripe, area(data, 1), 1e-3)
        assertEquals(stripe, area(data, 2), 1e-6)
        // the stripe: the paint of filament 2 that touches the sample
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, 1), down(175.0, 160.0)))
        assertEquals(2400.0, area(paintDisplay(), 1), 1e-3)
        assertEquals(4, undoSteps())
        assertTrue(paintUndo())
        assertEquals(stripe, area(paintDisplay(), 2), 1e-6)
        endPainting(false)
    }

    @Test
    fun heightRangePaintsABandOfPlateHeights(): Unit = engine {
        add("cube20.stl")
        beginPainting(0, PaintKind.COLOR)
        // a typed bottom: plate z 5 .. 7 all around (object z -5 .. -3)
        assertTrue(paintHeightRange(0, 5.0, 2.0, 2))
        var data = paintDisplay()
        assertEquals("four sides, 20 x 2 mm each", 160.0, area(data, 2), 4.0)
        for (r in 0 until data.rangeCount) for (t in triangles(data, r)) for (c in 0 until 3) {
            assertTrue("z ${t[c * 3 + 2]}", t[c * 3 + 2] > -5.05 && t[c * 3 + 2] < -2.95)
        }
        assertEquals(1, undoSteps())
        // a stroke: from the lowest to the highest touched point and the height above, plate z 12 .. 15
        assertTrue(stroke(Brush(PaintTool.HEIGHT_RANGE, 0.0, 1, height = 1.0), front(175.0, 12.0), front(175.0, 14.0)))
        data = paintDisplay()
        assertEquals(240.0, area(data, 1), 6.0)
        assertEquals(160.0, area(data, 2), 4.0)
        for (r in 0 until data.rangeCount) {
            if (data.rangeState(r) != 1) continue
            for (t in triangles(data, r)) for (c in 0 until 3) assertTrue("z ${t[c * 3 + 2]}", t[c * 3 + 2] > 1.95 && t[c * 3 + 2] < 5.05)
        }
        assertEquals("one undo step per stroke", 2, undoSteps())
        // on overhangs only: the sides look sideways, nothing changes
        assertFalse(paintHeightRange(0, 1.0, 2.0, 1, overhangAngle = 45.0))
        assertEquals(2, undoSteps())
        // the height: 0.1 .. 8 mm
        for (height in listOf(0.05, 8.5, Double.NaN)) expectError { paintHeightRange(0, 1.0, height, 1) }
        expectError { paintHeightRange(0, Double.NaN, 1.0, 1) }
        expectError { paintStroke(0, front(175.0, 5.0), Brush(PaintTool.HEIGHT_RANGE, 0.0, 1, height = 9.0), start = true) }
        assertTrue(paintUndo())
        assertEquals(0.0, area(paintDisplay(), 1), 1e-9)
        endPainting(false)
    }

    @Test
    fun gapFillGivesSmallAreasThePaintAroundThem(): Unit = engine {
        add("cube20.stl")
        beginPainting(0, PaintKind.COLOR)
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 2), down(175.0, 160.0)))
        assertTrue("a hole", stroke(Brush(PaintTool.CIRCLE, 1.0, PaintState.NONE), down(175.0, 160.0)))
        assertTrue("a speck", stroke(Brush(PaintTool.CIRCLE, 0.8, 1), down(180.0, 165.0)))
        val before = paintDisplay()
        val speck = area(before, 1)
        val hole = 400 - area(before, 2) - speck
        assertTrue("hole $hole, speck $speck", hole in 2.0..3.5 && speck in 1.2..2.2)
        // the preview: both are below 5 mm² and get the paint around them; the sides of the cube are large
        var gaps = paintGaps(5.0)
        assertEquals(setOf(2), (0 until gaps.rangeCount).map { gaps.rangeState(it) }.toSet())
        assertEquals(listOf(0), (0 until gaps.chunkCount).map { gaps.chunkId(it) })
        assertEquals(hole + speck, totalArea(gaps), 1e-3)
        // below 2 mm² only the speck
        gaps = paintGaps(2.0)
        assertEquals(speck, totalArea(gaps), 1e-3)
        assertEquals(0, paintGaps(0.0).triangleCount)
        assertEquals("the preview changes nothing", signature(before), signature(paintDisplay()))
        assertEquals(3, undoSteps())
        // filling: one undo step
        assertTrue(fillGaps(5.0))
        assertEquals(mapOf((2 to "+z") to 400.0), sideAreas(paintDisplay()))
        assertEquals(4, undoSteps())
        assertFalse("nothing left to fill", fillGaps(5.0))
        assertEquals(4, undoSteps())
        assertTrue(paintUndo())
        assertEquals(signature(before), signature(paintDisplay()))
        assertTrue(paintRedo())
        assertEquals(mapOf((2 to "+z") to 400.0), sideAreas(paintDisplay()))
        // the area: 0 .. 5 mm²
        for (bad in listOf(-1.0, 5.5, Double.NaN)) {
            expectError { paintGaps(bad) }
            expectError { fillGaps(bad) }
        }
        endPainting(false)
    }

    @Test
    fun gapFillOfSupportPaint(): Unit = engine {
        add("cube20.stl")
        beginPainting(0, PaintKind.SUPPORT)
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 4.0, PaintState.ENFORCER), down(175.0, 160.0)))
        assertTrue("a blocker within the enforcer", stroke(Brush(PaintTool.CIRCLE, 0.6, PaintState.BLOCKER), down(176.0, 160.0)))
        assertTrue("an enforcer on its own", stroke(Brush(PaintTool.CIRCLE, 0.6, PaintState.ENFORCER), down(181.0, 153.0)))
        val before = paintDisplay()
        val blocker = area(before, PaintState.BLOCKER)
        val gaps = paintGaps(2.0)
        // the blocker takes the enforcer around it, the lone enforcer the unpainted surface (state 0: removed)
        assertEquals(blocker, area(gaps, PaintState.ENFORCER), 1e-3)
        val lone = area(gaps, PaintState.NONE)
        assertTrue("lone enforcer $lone", lone > 0.5 && lone < 2.0)
        assertEquals(blocker + lone, totalArea(gaps), 1e-3)
        assertTrue(fillGaps(2.0))
        val after = paintDisplay()
        assertEquals(0.0, area(after, PaintState.BLOCKER), 1e-9)
        assertEquals(area(before, PaintState.ENFORCER) + blocker - lone, area(after, PaintState.ENFORCER), 1e-3)
        assertTrue(paintUndo())
        assertEquals(signature(before), signature(paintDisplay()))
        endPainting(false)
    }

    @Test
    fun onOverhangsOnlyAt45And60Degrees(): Unit = engine {
        // a box 20 x 20 x 10 mm turned by 50 degrees around x: two of its faces look down
        val a = Math.toRadians(50.0)
        val file = File(work, "tilted-box.stl")
        writeStl(file, boxTriangles(20.0, 20.0, 10.0, a))
        openFile(file)
        val m = importPending().objects.last().instances[0].matrix
        // centre and normal in object coordinates: the former bottom (400 mm²) is tilted 50 degrees from horizontal,
        // the former front (200 mm²) 40 degrees
        val steep = Vec3(0.0, 5 * sin(a), -5 * cos(a)) to Vec3(0.0, sin(a), -cos(a))
        val flat = Vec3(0.0, -10 * cos(a), -10 * sin(a)) to Vec3(0.0, -cos(a), -sin(a))
        fun at(face: Pair<Vec3, Vec3>) = towards(transform(m, face.first), Vec3(-face.second.x, -face.second.y, -face.second.z))
        beginPainting(0, PaintKind.SUPPORT)
        fun fill(overhang: Double): Double {
            paintClear()
            stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = overhang), at(flat))
            return area(paintDisplay(), PaintState.ENFORCER)
        }
        assertEquals("45 degrees: the flatter face", 200.0, fill(45.0), 1e-3)
        assertEquals("60 degrees: both", 600.0, fill(60.0), 1e-3)
        assertEquals("without the option the whole box", 1600.0, fill(0.0), 1e-3)
        // a facet that is no overhang starts nothing
        paintClear()
        assertFalse(stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = 45.0), at(steep)))
        // the brushes and the bucket fill too
        assertFalse(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.ENFORCER, overhangAngle = 45.0), at(steep)))
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.ENFORCER, overhangAngle = 60.0), at(steep)))
        val circle = area(paintDisplay(), PaintState.ENFORCER)
        assertTrue("circle $circle", circle > 0.85 * PI * 9 && circle <= PI * 9 + 1e-3)
        paintClear()
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, PaintState.BLOCKER, fillAngle = Brush.SAME_COLOR, overhangAngle = 45.0), at(flat)))
        assertEquals(200.0, area(paintDisplay(), PaintState.BLOCKER), 1e-3)
        // the angle: 0 .. 90 degrees
        for (angle in listOf(-1.0, 91.0)) {
            expectError { paintStroke(0, at(flat), Brush(PaintTool.CIRCLE, 1.0, 1, overhangAngle = angle), start = true) }
        }
        endPainting(false)
    }

    @Test
    fun bucketFillOnOverhangsOnlyStaysOnTheTouchedOverhang(): Unit = engine {
        // the arch lies on the plate at x 155..195, y 155..165; object coordinates x -20..20, z -15..15. Its underside
        // is plate z 20 (object z 5, x -10..10); the bottoms of the legs (plate z 0) are overhangs too, but they are
        // reached from the underside only over the inner walls of the legs, which are no overhangs
        val file = File(work, "arch.stl")
        writeStl(file, archTriangles())
        openFile(file)
        importPending()
        beginPainting(0, PaintKind.SUPPORT)
        val fills = listOf(
            Brush(PaintTool.BUCKET_FILL, 0.0, PaintState.ENFORCER, fillAngle = Brush.SAME_COLOR, overhangAngle = 45.0),
            Brush(PaintTool.BUCKET_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = 45.0),
            Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = 45.0),
        )
        for (brush in fills) {
            paintClear()
            assertTrue(stroke(brush, up(175.0, 160.0)))
            // the underside of the arch only
            val data = paintDisplay()
            assertEquals("$brush", 200.0, area(data, PaintState.ENFORCER), 1e-3)
            for (t in allTriangles(data)) for (c in 0 until 3) {
                assertEquals("$brush", 5.0, t[c * 3 + 2].toDouble(), 1e-4)
                assertTrue("$brush: x ${t[c * 3]}", t[c * 3] in -10.0001f..10.0001f)
            }
        }
        // a tap on the bottom of the left leg takes that bottom only
        paintClear()
        assertTrue(stroke(fills[0], up(160.0, 160.0)))
        assertEquals(100.0, area(paintDisplay(), PaintState.ENFORCER), 1e-3)
        // without the option the bucket takes all of the arch
        paintClear()
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, PaintState.ENFORCER, fillAngle = Brush.SAME_COLOR), up(175.0, 160.0)))
        assertEquals(3400.0, area(paintDisplay(), PaintState.ENFORCER), 1e-3)
        endPainting(false)
    }

    @Test
    fun onOverhangsOnlyFollowsTheTurnOfTheCopy(): Unit = engine {
        add("cube20.stl")
        // the copy turned by 50 degrees around x: its front looks down, 40 degrees from horizontal, its bottom 50 degrees
        val a = Math.toRadians(50.0)
        setInstanceTransform(0, 0, Vec3(175.0, 160.0, 20.0), Vec3(a, 0.0, 0.0), Vec3(1.0, 1.0, 1.0))
        val m = scene().objects[0].instances[0].matrix
        val front = Vec3(0.0, -10.0, 0.0) to Vec3(0.0, -1.0, 0.0)
        val bottom = Vec3(0.0, 0.0, -10.0) to Vec3(0.0, 0.0, -1.0)
        assertEquals(-cos(Math.toRadians(40.0)), normalOnPlate(m, front).z, 1e-6)
        assertEquals(-cos(a), normalOnPlate(m, bottom).z, 1e-6)
        beginPainting(0, PaintKind.SUPPORT)
        fun fill(overhang: Double): Double {
            paintClear()
            stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = overhang), aim(m, front))
            return area(paintDisplay(), PaintState.ENFORCER)
        }
        assertEquals("45 degrees: the front", 400.0, fill(45.0), 1e-3)
        assertEquals("60 degrees: the front and the bottom", 800.0, fill(60.0), 1e-3)
        assertEquals("without the option the whole cube", 2400.0, fill(0.0), 1e-3)
        paintClear()
        assertFalse(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.ENFORCER, overhangAngle = 45.0), aim(m, bottom)))
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.ENFORCER, overhangAngle = 60.0), aim(m, bottom)))
        paintClear()
        assertTrue(stroke(Brush(PaintTool.BUCKET_FILL, 0.0, PaintState.BLOCKER, fillAngle = Brush.SAME_COLOR, overhangAngle = 45.0), aim(m, front)))
        assertEquals(400.0, area(paintDisplay(), PaintState.BLOCKER), 1e-3)
        // the height range: plate z 11 .. 13 crosses the front and the bottom in strips of 2 mm / sin(tilt) by 20 mm
        val onFront = 20 * 2 / sin(Math.toRadians(40.0))
        val onBottom = 20 * 2 / sin(a)
        paintClear()
        assertTrue(paintHeightRange(0, 11.0, 2.0, PaintState.ENFORCER, overhangAngle = 45.0))
        assertEquals(onFront, area(paintDisplay(), PaintState.ENFORCER), 0.02 * onFront)
        paintClear()
        assertTrue(paintHeightRange(0, 11.0, 2.0, PaintState.ENFORCER, overhangAngle = 60.0))
        assertEquals(onFront + onBottom, area(paintDisplay(), PaintState.ENFORCER), 0.02 * (onFront + onBottom))
        endPainting(false)
    }

    /** Normal of a face of a copy on the plate (unit length), for matrices that turn and mirror. */
    private fun normalOnPlate(m: FloatArray, face: Pair<Vec3, Vec3>): Vec3 {
        val p = transform(m, face.first)
        val q = transform(m, Vec3(face.first.x + face.second.x, face.first.y + face.second.y, face.first.z + face.second.z))
        val n = Vec3(q.x - p.x, q.y - p.y, q.z - p.z)
        val l = sqrt(n.x * n.x + n.y * n.y + n.z * n.z)
        return Vec3(n.x / l, n.y / l, n.z / l)
    }

    @Test
    fun onOverhangsOnlyOnMirroredCopies(): Unit = engine {
        // the box turned by 50 degrees around x of the test above; its faces in object coordinates: centre, outward normal
        val a = Math.toRadians(50.0)
        val file = File(work, "tilted-box-mirrored.stl")
        writeStl(file, boxTriangles(20.0, 20.0, 10.0, a))
        openFile(file)
        val offset = importPending().objects.last().instances[0].offset
        val front = Vec3(0.0, -10 * cos(a), -10 * sin(a)) to Vec3(0.0, -cos(a), -sin(a)) // 200 mm², looks down
        val back = Vec3(0.0, 10 * cos(a), 10 * sin(a)) to Vec3(0.0, cos(a), sin(a)) // 200 mm², looks up
        fun fill(face: Pair<Vec3, Vec3>, overhang: Double): Double {
            paintClear()
            stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.ENFORCER, fillAngle = 90.0, overhangAngle = overhang), aim(scene().objects[0].instances[0].matrix, face))
            return area(paintDisplay(), PaintState.ENFORCER)
        }
        // mirrored in x: what looks down stays so
        setInstanceTransform(0, 0, offset, Vec3.ZERO, Vec3(-1.0, 1.0, 1.0))
        beginPainting(0, PaintKind.SUPPORT)
        assertEquals(200.0, fill(front, 45.0), 1e-3)
        assertEquals(600.0, fill(front, 60.0), 1e-3)
        endPainting(false)
        // mirrored in z: the faces that looked up look down, the back 40 degrees from horizontal and the top 50 degrees
        setInstanceTransform(0, 0, offset, Vec3.ZERO, Vec3(1.0, 1.0, -1.0))
        assertEquals(-sin(a), normalOnPlate(scene().objects[0].instances[0].matrix, back).z, 1e-6)
        beginPainting(0, PaintKind.SUPPORT)
        assertEquals(200.0, fill(back, 45.0), 1e-3)
        assertEquals(600.0, fill(back, 60.0), 1e-3)
        assertEquals("the front looks up now", 0.0, fill(front, 60.0), 1e-9)
        assertEquals(1600.0, fill(front, 0.0), 1e-3)
        endPainting(false)
    }

    @Test
    fun theHeightRangeOfAStretchedCopyIsMeasuredOnThePlate(): Unit = engine {
        add("cube20.stl")
        assertEquals(2, setInstanceCount(0, 2))
        // copy 1 stretched to 40 mm in z, standing on the plate
        val o = scene().objects[0].instances[1].offset
        setInstanceTransform(0, 1, Vec3(o.x, o.y, 20.0), Vec3.ZERO, Vec3(1.0, 1.0, 2.0))
        val m = scene().objects[0].instances[1].matrix
        beginPainting(0, PaintKind.COLOR)
        fun check(bottom: Double, top: Double, state: Int) {
            val data = paintDisplay()
            // object z = (plate z - 20) / 2; four sides of 20 mm in object coordinates
            assertEquals(4 * 20 * (top - bottom) / 2, area(data, state), 2.0)
            for (t in allTriangles(data)) for (c in 0 until 3) {
                val p = Vec3(t[c * 3].toDouble(), t[c * 3 + 1].toDouble(), t[c * 3 + 2].toDouble())
                assertTrue("object z ${p.z}", p.z >= (bottom - 20) / 2 - 0.05 && p.z <= (top - 20) / 2 + 0.05)
                val z = transform(m, p).z
                assertTrue("plate z $z", z >= bottom - 0.1 && z <= top + 0.1)
            }
        }
        // plate z 5 .. 7 on the stretched copy: object z -7.5 .. -6.5, 2.5 .. 3.5 mm above the object's bottom
        assertTrue(paintHeightRange(1, 5.0, 2.0, 2))
        check(5.0, 7.0, 2)
        assertTrue(paintUndo())
        // a stroke on its front from plate z 9 to 11, 0.2 mm high: plate z 9 .. 11.2
        val f1 = transform(m, Vec3(0.0, -10.0, (9.0 - 20) / 2))
        val f2 = transform(m, Vec3(0.0, -10.0, (11.0 - 20) / 2))
        assertTrue(stroke(Brush(PaintTool.HEIGHT_RANGE, 0.0, 1), towards(f1, Vec3(0.0, 1.0, 0.0)), towards(f2, Vec3(0.0, 1.0, 0.0)), instance = 1))
        check(9.0, 11.2, 1)
        endPainting(false)
    }

    @Test
    fun gapFillMeasuresAreasOnTheMesh(): Unit = engine {
        add("cube20.stl")
        // the copy three times as large: 60 mm on the plate
        setInstanceTransform(0, 0, Vec3(175.0, 160.0, 30.0), Vec3.ZERO, Vec3(3.0, 3.0, 3.0))
        beginPainting(0, PaintKind.COLOR)
        // a speck of 2.4 mm radius on the plate: about 18 mm² there, 2 mm² on the mesh
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 2.4, 2), down(175.0, 160.0)))
        val speck = area(paintDisplay(), 2)
        assertTrue("speck $speck", speck > 0.85 * PI * 0.64 && speck <= PI * 0.64 + 1e-3)
        assertEquals(speck, totalArea(paintGaps(2.5)), 1e-3)
        assertEquals(0, paintGaps(1.5).triangleCount)
        endPainting(false)
    }

    @Test
    fun gapsComeInObjectCoordinatesOnMirroredCopiesAndParts() {
        // a copy mirrored in x: a speck painted on it lies where the object has it, and faces outwards
        engine {
            add("cube20.stl")
            setInstanceTransform(0, 0, Vec3(175.0, 160.0, 10.0), Vec3.ZERO, Vec3(-1.0, 1.0, 1.0))
            beginPainting(0, PaintKind.COLOR)
            assertTrue(stroke(Brush(PaintTool.CIRCLE, 0.8, 2), down(178.0, 163.0)))
            val speck = area(paintDisplay(), 2)
            val gaps = paintGaps(5.0)
            assertEquals(speck, totalArea(gaps), 1e-3)
            for (t in allTriangles(gaps)) {
                val g = centroid(t)
                assertTrue("speck at object x -3, y 3 on the top: $g", abs(g.x + 3) < 1 && abs(g.y - 3) < 1 && abs(g.z - 10) < 1e-4)
                assertTrue("counter-clockwise seen from above", normal(t).z > 0)
            }
            endPainting(false)
        }
        // a part mirrored within its object (in a project file): the triangles of the gaps face outwards
        val wedge = File(work, "wedge.stl")
        writeStl(wedge, wedgeTriangles())
        val project = File(work, "mirrored-part.3mf")
        runCli("printer", PRINTER, "filaments", filamentsJson(GREEN, RED), "add", wedge.path, "mirror-part", "0", "0", "x", "save-project", project.path)
        engine {
            clearScene()
            openFile(project)
            importPending()
            val m = scene().objects[0].instances[0].matrix
            val mesh = objectMesh(0)
            var inside = Vec3.ZERO
            for (i in 0 until mesh.positions.size / 3) {
                inside = Vec3(inside.x + mesh.positions[i * 3], inside.y + mesh.positions[i * 3 + 1], inside.z + mesh.positions[i * 3 + 2])
            }
            val count = mesh.positions.size / 3.0
            inside = Vec3(inside.x / count, inside.y / count, inside.z / count)
            beginPainting(0, PaintKind.COLOR)
            val target = transform(m, Vec3(0.0, 0.0, 0.0))
            assertTrue(stroke(Brush(PaintTool.CIRCLE, 0.8, 2), down(target.x, target.y)))
            val speck = area(paintDisplay(), 2)
            val gaps = paintGaps(5.0)
            assertEquals(speck, totalArea(gaps), 1e-3)
            assertTrue(gaps.triangleCount > 0)
            for (t in allTriangles(gaps)) {
                val g = centroid(t)
                val n = normal(t)
                assertTrue("triangle ${t.toList()} is not counter-clockwise from outside", n.x * (g.x - inside.x) + n.y * (g.y - inside.y) + n.z * (g.z - inside.z) > 0)
            }
            endPainting(false)
        }
    }

    @Test
    fun aHeightRangeDragPaintsTheBandOfAllItsSamples(): Unit = engine {
        val sphere = File(work, "sphere6.stl")
        writeSphere(sphere, 6, 50.0)
        openFile(sphere)
        val c = transform(importPending().objects[0].instances[0].matrix, Vec3.ZERO)
        fun fromLeft(z: Double, y: Double = c.y) = Ray(Vec3(c.x - 125.0, y, z), Vec3(1.0, 0.0, 0.0))
        beginPainting(0, PaintKind.COLOR)
        // the reference: all samples in one call, whose band is painted at once at its end
        fun once(rays: List<Ray>, brush: Brush): List<String> {
            paintStroke(0, rays, brush, start = true)
            assertTrue(endStroke())
            val out = signature(paintDisplay())
            assertTrue(paintUndo())
            return out
        }
        // a drag: one sample a call, each call paints what the band grew by
        fun drag(rays: List<Ray>, brush: Brush): List<String> {
            for ((i, r) in rays.withIndex()) paintStroke(0, r, brush, start = i == 0)
            assertTrue(endStroke())
            assertEquals("one undo step", 1, undoSteps())
            val out = signature(paintDisplay())
            assertTrue(paintUndo())
            return out
        }
        val up = (0 until 16).map { fromLeft(20.0 + 62.0 * it / 15) }
        val brushes = listOf(
            Brush(PaintTool.HEIGHT_RANGE, 0.0, 2),
            Brush(PaintTool.HEIGHT_RANGE, 0.0, 2, height = 3.0),
            Brush(PaintTool.HEIGHT_RANGE, 0.0, 2, overhangAngle = 60.0),
        )
        for (brush in brushes) {
            val reference = once(up, brush)
            assertTrue(reference.isNotEmpty())
            assertEquals("$brush upwards", reference, drag(up, brush))
            assertEquals("$brush downwards", reference, drag(up.reversed(), brush))
            assertEquals("$brush back and forth", reference, drag(listOf(50.0, 30.0, 70.0, 20.0, 82.0, 60.0).map { fromLeft(it) }, brush))
        }
        // a drag that leaves the object and comes back: the band of each run, plate z 20 .. 30.2 and 60 .. 70.2
        val runs = listOf(fromLeft(20.0), fromLeft(30.0), fromLeft(30.0, c.y + 60), fromLeft(60.0, c.y + 60), fromLeft(60.0), fromLeft(70.0))
        val reference = once(runs, brushes[0])
        assertEquals(reference, drag(runs, brushes[0]))
        assertTrue(stroke(brushes[0], *runs.toTypedArray()))
        val zone = 2 * PI * 50.0 * 10.2
        assertEquals(2 * zone, area(paintDisplay(), 2), 0.01 * zone)
        endPainting(false)
    }

    @Test
    fun aBandThroughManyPiecesOfAPartPaintsEachOfThem(): Unit = engine {
        // 300 posts of 2 x 2 x 10 mm, 4 mm apart, in one part: more separate areas than the band walks one by one
        val posts = ArrayList<DoubleArray>()
        for (i in 0 until 20) for (j in 0 until 15) for (t in boxTriangles(2.0, 2.0, 10.0, 0.0)) {
            val moved = t.copyOf()
            for (k in 0 until 3) {
                moved[k * 3] += i * 4.0
                moved[k * 3 + 1] += j * 4.0
            }
            posts += moved
        }
        val file = File(work, "posts.stl")
        writeStl(file, posts)
        openFile(file)
        val obj = importPending().objects.last()
        assertEquals("one part", 1, obj.parts.size)
        val m = obj.instances[0].matrix
        beginPainting(0, PaintKind.COLOR)
        // post (i, j) has its centre at object x i * 4 - 38, y j * 4 - 28
        fun perPost(data: PaintData): Map<Pair<Int, Int>, Double> {
            val out = HashMap<Pair<Int, Int>, Double>()
            for (t in allTriangles(data)) {
                val g = centroid(t)
                val key = Math.round((g.x + 38) / 4).toInt() to Math.round((g.y + 28) / 4).toInt()
                out[key] = (out[key] ?: 0.0) + area(t)
            }
            return out
        }
        fun checkEveryPost() {
            val areas = perPost(paintDisplay())
            assertEquals("posts with paint", 300, areas.size)
            for ((post, a) in areas) assertEquals("four sides of 2 x 2 mm on post $post", 16.0, a, 0.8)
        }
        // plate z 4 .. 6
        assertTrue(paintHeightRange(0, 4.0, 2.0, 2))
        checkEveryPost()
        assertTrue(paintUndo())
        // a stroke on the front of the first post from plate z 4 to 5.8, 0.2 mm high
        val f1 = transform(m, Vec3(-38.0, -29.0, 4.0 - 5.0))
        val f2 = transform(m, Vec3(-38.0, -29.0, 5.8 - 5.0))
        assertTrue(stroke(Brush(PaintTool.HEIGHT_RANGE, 0.0, 2), towards(f1, Vec3(0.0, 1.0, 0.0)), towards(f2, Vec3(0.0, 1.0, 0.0))))
        checkEveryPost()
        endPainting(false)
    }

    @Test
    fun enforcersOfTheOpenSupportSessionCount(): Unit = engine {
        add("tshape.stl")
        fun state() = scene().objects[0].supportEnforcers
        fun paintLeftArm() = assertTrue(stroke(Brush(PaintTool.CIRCLE, 4.0, PaintState.ENFORCER), up(159.0, 160.0), up(162.0, 160.0), up(166.0, 160.0)))
        beginPainting(0, PaintKind.SUPPORT)
        assertEquals(SupportEnforcers.NONE, state())
        paintLeftArm()
        assertEquals("while the session is open", SupportEnforcers.SUPPORTS_OFF, state())
        // ended without its paint: none
        endPainting(false)
        assertEquals(SupportEnforcers.NONE, state())
        assertFalse("nothing to fix", enableSupportForEnforcers())
        // applied
        beginPainting(0, PaintKind.SUPPORT)
        paintLeftArm()
        assertTrue(endPainting(true))
        assertEquals(SupportEnforcers.SUPPORTS_OFF, state())
        // cleared in a session: none while it is open, the stored paint again when it ends without its changes
        beginPainting(0, PaintKind.SUPPORT)
        assertTrue(paintClear())
        assertEquals(SupportEnforcers.NONE, state())
        assertFalse(enableSupportForEnforcers())
        endPainting(false)
        assertEquals(SupportEnforcers.SUPPORTS_OFF, state())
        // a colour session does not count; the fix works while it is open
        beginPainting(0, PaintKind.COLOR)
        assertEquals(SupportEnforcers.SUPPORTS_OFF, state())
        endPainting(false)
        beginPainting(0, PaintKind.SUPPORT)
        assertTrue(enableSupportForEnforcers())
        assertEquals(SupportEnforcers.MANUAL, state())
        endPainting(false)
        assertEquals(SupportEnforcers.MANUAL, state())
    }

    @Test
    fun theSessionNamesTheToolsOfItsKind(): Unit = engine {
        add("cube20.stl")
        var info = beginPainting(0, PaintKind.COLOR)
        assertEquals(listOf(PaintTool.CIRCLE, PaintTool.SPHERE, PaintTool.TRIANGLE, PaintTool.HEIGHT_RANGE, PaintTool.BUCKET_FILL), info.tools)
        assertTrue(info.gapFill)
        assertEquals(0.0, info.overhangAngle, 0.0)
        assertEquals(Brush.ANGLE_MAX, info.angleMax, 0.0)
        assertEquals(Brush.HEIGHT_MIN, info.heightMin, 0.0)
        assertEquals(Brush.HEIGHT_MAX, info.heightMax, 0.0)
        assertEquals(Brush.GAP_AREA_MAX, info.gapAreaMax, 0.0)
        endPainting(false)
        info = beginPainting(0, PaintKind.SUPPORT)
        assertEquals(listOf(PaintTool.CIRCLE, PaintTool.SPHERE, PaintTool.SMART_FILL), info.tools)
        assertTrue(info.gapFill)
        assertEquals("supports are off", 0.0, info.overhangAngle, 0.0)
        endPainting(false)
        // automatic supports: the desktop starts "on overhangs only" with the support threshold angle
        setSetting(EngineSession.SCOPE_PROCESS, "enable_support", "1")
        val type = describeSettings(EngineSession.SCOPE_PROCESS, listOf("support_type", "support_threshold_angle")).associate { it.key to it.value }
        assertEquals("tree(auto)", type["support_type"])
        assertEquals(type["support_threshold_angle"]!!.toDouble(), beginPainting(0, PaintKind.SUPPORT).overhangAngle, 0.0)
        endPainting(false)
        setSetting(EngineSession.SCOPE_PROCESS, "support_type", "normal(manual)")
        assertEquals("manual supports", 0.0, beginPainting(0, PaintKind.SUPPORT).overhangAngle, 0.0)
        endPainting(false)
        info = beginPainting(0, PaintKind.SEAM)
        assertEquals(listOf(PaintTool.CIRCLE, PaintTool.SPHERE), info.tools)
        assertFalse(info.gapFill)
        // the engine takes every tool for every kind
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, PaintState.BLOCKER), down(175.0, 160.0)))
        assertEquals(400.0, area(paintDisplay(), PaintState.BLOCKER), 1e-3)
        endPainting(false)
    }

    @Test
    fun aColourSessionWorksWithOneFilament(): Unit = engine {
        setFilaments(listOf(GREEN))
        add("cube20.stl")
        assertEquals(1, beginPainting(0, PaintKind.COLOR).maxState)
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 1), down(175.0, 160.0)))
        assertEquals(400.0, area(paintDisplay(), 1), 1e-3)
        expectError { paintStroke(0, down(175.0, 160.0), Brush(PaintTool.CIRCLE, 1.0, 2), start = true) }
        endStroke()
        assertTrue(endPainting(true))
        assertEquals(400.0, area(objectPaint(0, PaintKind.COLOR), 1), 1e-3)
    }

    // --- filaments ------------------------------------------------------------------------------

    /** Colour paint on the cube: filament 3 on the top, 2 on the front, 1 on the right side. */
    private fun EngineSession.paintThreeSides() {
        beginPainting(0, PaintKind.COLOR)
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 3), down(175.0, 160.0)))
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 2), front(175.0, 10.0)))
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 1), towards(Vec3(185.0, 160.0, 10.0), Vec3(-1.0, 0.0, 0.0))))
        assertTrue(endPainting(true))
    }

    @Test
    fun removingAFilamentMovesItsPaintToTheReplacement(): Unit = engine {
        setFilaments(listOf(GREEN, RED, BLUE))
        add("cube20.stl")
        paintThreeSides()
        assertEquals(mapOf((3 to "+z") to 400.0, (2 to "-y") to 400.0, (1 to "+x") to 400.0), sideAreas(objectPaint(0, PaintKind.COLOR)))
        // not while colours are painted
        beginPainting(0, PaintKind.COLOR)
        expectError(EngineException.PAINT_SESSION) { removeFilament(2, 3) }
        endPainting(false)
        // filament 2 goes; its paint becomes filament 3, which moves down to 2
        removeFilament(2, 3)
        var filaments = catalog().projectFilaments
        assertEquals(listOf("#00AE42", "#0000FF"), filaments.map { it.color })
        assertEquals(listOf(1, 1), filaments.map { it.extruder })
        assertEquals(mapOf((2 to "+z") to 400.0, (2 to "-y") to 400.0, (1 to "+x") to 400.0), sideAreas(objectPaint(0, PaintKind.COLOR)))
        assertEquals(1, scene().objects[0].filament)
        // without a replacement its paint goes
        removeFilament(1, 0)
        filaments = catalog().projectFilaments
        assertEquals(listOf("#0000FF"), filaments.map { it.color })
        assertEquals(mapOf((1 to "+z") to 400.0, (1 to "-y") to 400.0), sideAreas(objectPaint(0, PaintKind.COLOR)))
        // the last filament stays; the numbers are checked
        expectError { removeFilament(1, 0) }
        setFilaments(listOf(GREEN, RED))
        for ((f, r) in listOf(0 to 0, 3 to 0, 1 to 1, 1 to 3, 1 to -1)) expectError { removeFilament(f, r) }
        // a support session does not stand in the way
        beginPainting(0, PaintKind.SUPPORT)
        removeFilament(2, 1)
        endPainting(false)
        assertEquals(1, catalog().projectFilaments.size)
    }

    @Test
    fun swappingTwoFilamentsSwapsTheirPaint(): Unit = engine {
        add("cube20.stl")
        setObjectFilament(0, -1, 2)
        beginPainting(0, PaintKind.COLOR)
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 1), down(175.0, 160.0)))
        assertTrue(stroke(Brush(PaintTool.SMART_FILL, 0.0, 2), front(175.0, 10.0)))
        assertTrue(endPainting(true))
        reorderFilaments(listOf(2, 1))
        val filaments = catalog().projectFilaments
        assertEquals(listOf("#FF0000", "#00AE42"), filaments.map { it.color })
        assertEquals("the nozzles go along", listOf(2, 1), filaments.map { it.extruder })
        assertEquals(mapOf((2 to "+z") to 400.0, (1 to "-y") to 400.0), sideAreas(objectPaint(0, PaintKind.COLOR)))
        assertEquals("the object's filament goes along", 1, scene().objects[0].filament)
        // every filament once
        for (order in listOf(listOf(1), listOf(1, 1), listOf(1, 2, 3), listOf(0, 1), listOf(2, 3))) expectError { reorderFilaments(order) }
        // not while colours are painted; a support session does not stand in the way
        beginPainting(0, PaintKind.COLOR)
        expectError(EngineException.PAINT_SESSION) { reorderFilaments(listOf(2, 1)) }
        endPainting(false)
        beginPainting(0, PaintKind.SUPPORT)
        reorderFilaments(listOf(2, 1))
        endPainting(false)
        assertEquals(mapOf((1 to "+z") to 400.0, (2 to "-y") to 400.0), sideAreas(objectPaint(0, PaintKind.COLOR)))
        assertEquals(listOf("#00AE42", "#FF0000"), catalog().projectFilaments.map { it.color })
        assertEquals(2, scene().objects[0].filament)
    }

    @Test
    fun filamentReferencesFollowARemovalAndAReorder() {
        // Only the command line tool can give objects, parts and height ranges their own filaments (a project file
        // brings them along) and add filament changes and colour changes of the plate.
        val setup = arrayOf(
            "printer", PRINTER, "filaments", filamentsJson(GREEN, RED, BLUE), "add", model("cube20.stl").path,
            "filament", "0", "-1", "3", "model-set", "0", "-1", "wall_filament", "2",
            "model-set", "0", "0", "extruder", "2", "model-set", "0", "0", "sparse_infill_filament", "3",
            "range-set", "0", "5", "10", "extruder", "2", "range-set", "0", "5", "10", "solid_infill_filament", "3",
            "range-set", "0", "10", "15", "extruder", "3",
            "filament-change", "5", "2", "filament-change", "10", "3", "filament-change", "12", "2", "color", "filament-change", "15", "3", "color",
            "set", "process", "support_filament", "2", "set", "process", "support_interface_filament", "3",
            "set", "process", "wall_filament", "1",
        )
        val report = arrayOf("model-config", "0", "filament-changes", "describe", "process", "support_filament,support_interface_filament,wall_filament")
        // CustomGCode::Type of the changes
        val colour = 0
        val tool = 2

        fun parse(output: List<String>): Triple<JsonObject, List<Triple<Double, Int, Int>>, Map<String, String>> {
            val config = parseObject(linesWith(output, "ranges").single())
            val changes = parseArray(output.single { it.startsWith("[{\"extruder\"") || it == "[]" }).map {
                val o = it as JsonObject
                Triple(o.double("z"), o.int("extruder"), o.int("type"))
            }
            val process = parseArray(output.single { it.startsWith("[{\"category\"") }).associate {
                val o = it as JsonObject
                o.str("key") to o.str("value")
            }
            return Triple(config, changes, process)
        }
        fun JsonObject.settings(): Map<String, String> = keys.associateWith { str(it) }

        // filament 2 goes without a replacement
        val (removed, removedChanges, removedProcess) = parse(runCli(*setup, "remove-filament", "2", "0", *report))
        assertEquals("the object's filament moves down, its wall filament falls back", mapOf("extruder" to "2"), removed.obj("object")!!.settings())
        assertEquals(
            "the part's filament becomes filament 1, its infill filament moves down",
            mapOf("extruder" to "1", "sparse_infill_filament" to "2"),
            removed.objects("parts").single().settings(),
        )
        val ranges = removed.objects("ranges")
        assertEquals(listOf(5.0, 10.0), ranges.map { it.double("min") })
        assertEquals("0: the range takes the object's filament", mapOf("extruder" to "0", "solid_infill_filament" to "2"), ranges[0].obj("config")!!.settings())
        assertEquals(mapOf("extruder" to "2"), ranges[1].obj("config")!!.settings())
        assertEquals("the changes to filament 2 go, those to 3 move down", listOf(Triple(10.0, 2, tool), Triple(15.0, 2, colour)), removedChanges)
        assertEquals(mapOf("support_filament" to "0", "support_interface_filament" to "2", "wall_filament" to "1"), removedProcess)

        // the new order 3 1 2: filament 3 becomes 1, 1 becomes 2, 2 becomes 3
        val (moved, movedChanges, movedProcess) = parse(runCli(*setup, "reorder-filaments", "3,1,2", *report))
        assertEquals(mapOf("extruder" to "1", "wall_filament" to "3"), moved.obj("object")!!.settings())
        assertEquals(mapOf("extruder" to "3", "sparse_infill_filament" to "1"), moved.objects("parts").single().settings())
        assertEquals(mapOf("extruder" to "3", "solid_infill_filament" to "1"), moved.objects("ranges")[0].obj("config")!!.settings())
        assertEquals(mapOf("extruder" to "1"), moved.objects("ranges")[1].obj("config")!!.settings())
        assertEquals(listOf(Triple(5.0, 3, tool), Triple(10.0, 1, tool), Triple(12.0, 3, colour), Triple(15.0, 1, colour)), movedChanges)
        assertEquals(mapOf("support_filament" to "3", "support_interface_filament" to "1", "wall_filament" to "2"), movedProcess)

        // filament 2 goes, filament 3 takes its place: the changes to 2 become changes to 3, which moves down to 2
        val (_, replacedChanges, _) = parse(runCli(*setup, "remove-filament", "2", "3", *report))
        assertEquals(
            listOf(Triple(5.0, 2, tool), Triple(10.0, 2, tool), Triple(12.0, 2, colour), Triple(15.0, 2, colour)),
            replacedChanges,
        )
    }

    // --- parts ----------------------------------------------------------------------------------

    @Test
    fun modifiersAndNegativePartsAreNotPainted() {
        val box = File(work, "box6.stl")
        writeStl(box, boxTriangles(6.0, 6.0, 6.0, 0.0))
        // Only the command line tool can add volumes to an object (a project file brings them along).
        val output = runCli(
            "printer", PRINTER, "filaments", filamentsJson(GREEN, RED), "add", model("cube20.stl").path,
            // a modifier around the middle of the top, a negative part at a lower corner
            "add-volume", "0", box.path, "modifier", "0", "0", "10", "add-volume", "0", box.path, "negative", "-10", "-10", "-10",
            "scene", "paint", "0", "color", "stroke", "0", "circle", "4", "2", ray(down(175.0, 160.0)), "paint-apply", "object-paint", "0",
            "add-volume", "0", box.path, "enforcer", "-10", "0", "0", "scene",
        )
        val scenes = linesWith(output, "all_inside").map { Scene.parse(it) }
        assertEquals(2, scenes.size)
        assertEquals("the scene lists the model part only", listOf("cube20.stl"), scenes[0].objects[0].parts.map { it.name })
        assertEquals(SupportEnforcers.NONE, scenes[0].objects[0].supportEnforcers)
        val session = parseObject(linesWith(output, "can_redo").first())
        assertEquals("the session paints the model part only", listOf("cube20.stl"), session.objects("parts").map { it.str("name") })
        val hit = parseObject(linesWith(output, "hit").first())
        assertEquals("the stroke reaches the top of the cube through the modifier", 20.0, (hit["point"] as JsonArray)[2].jsonPrimitive.double, 1e-6)
        val paint = parseObject(linesWith(output, "full").first())
        assertEquals("one painted part", 1, paint.int("chunks"))
        // a support enforcer part counts as Bambu Studio's check counts it: it needs supports
        assertEquals(SupportEnforcers.SUPPORTS_OFF, scenes[1].objects[0].supportEnforcers)
    }

    // --- supports -------------------------------------------------------------------------------

    /** Paints a support enforcer under the left arm of the T (plate x 155 .. 170 at z 30), seen from below. */
    private fun EngineSession.enforceLeftArm() {
        beginPainting(0, PaintKind.SUPPORT)
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 4.0, PaintState.ENFORCER), up(159.0, 160.0), up(162.0, 160.0), up(166.0, 160.0)))
        assertTrue(endPainting(true))
    }

    /** Support is printed, and only under the left arm (plate x 155 .. 170, with the support's own margin), below it. */
    private fun assertSupportUnderTheLeftArm(paths: ToolpathData) {
        val points = supportPoints(paths)
        assertTrue("support points: ${points.size}", points.size > 100)
        val outside = points.filter { it.x < 150.0 || it.x > 172.5 || it.z > 30.0 }
        assertTrue("support outside of the left arm, the first: ${outside.firstOrNull()}", outside.isEmpty())
    }

    @Test
    fun anEnforcerUnderOneArmGivesSupportThereOnly(): Unit = engine {
        add("tshape.stl")
        setSetting(EngineSession.SCOPE_PROCESS, "enable_support", "1")
        setSetting(EngineSession.SCOPE_PROCESS, "support_type", "normal(manual)")
        // manual supports without enforcers: none
        slice(File(work, "tshape-none.gcode.3mf"))
        assertEquals(0, supportPoints(toolpaths()).size)
        enforceLeftArm()
        assertEquals(SupportEnforcers.MANUAL, scene().objects[0].supportEnforcers)
        val result = slice(File(work, "tshape-left.gcode.3mf"))
        assertEquals("Support", result.roleName(ROLE_SUPPORT))
        assertSupportUnderTheLeftArm(toolpaths())
    }

    @Test
    fun enforcersWithoutSupportsWarnAndTheFixTurnsSupportsOn(): Unit = engine {
        add("tshape.stl")
        assertEquals(SupportEnforcers.NONE, scene().objects[0].supportEnforcers)
        assertFalse("nothing to fix", enableSupportForEnforcers())
        enforceLeftArm()
        // the process presets have supports off
        val before = describeSettings(EngineSession.SCOPE_PROCESS, listOf("enable_support", "support_type")).associate { it.key to it.value }
        assertEquals(mapOf("enable_support" to "0", "support_type" to "tree(auto)"), before)
        assertEquals(SupportEnforcers.SUPPORTS_OFF, scene().objects[0].supportEnforcers)
        var result = slice(File(work, "tshape-off.gcode.3mf"))
        assertFalse("supports are off", result.supportUsed)
        assertTrue(result.warnings.toString(), result.warnings.any { it.startsWith("Support enforcers are used but support is not enabled") })
        assertEquals(0, supportPoints(toolpaths()).size)
        // the fix: supports on, with the manual type of the style of the process (tree)
        assertTrue(enableSupportForEnforcers())
        val after = describeSettings(EngineSession.SCOPE_PROCESS, listOf("enable_support", "support_type")).associate { it.key to it.value }
        assertEquals(mapOf("enable_support" to "1", "support_type" to "tree(manual)"), after)
        assertEquals(SupportEnforcers.MANUAL, scene().objects[0].supportEnforcers)
        assertFalse("done", enableSupportForEnforcers())
        result = slice(File(work, "tshape-fixed.gcode.3mf"))
        assertTrue(result.warnings.toString(), result.warnings.none { it.startsWith("Support enforcers") })
        assertTrue("supports are on", result.supportUsed)
        assertSupportUnderTheLeftArm(toolpaths())
        // with an automatic type the enforcers add to the automatic supports
        setSetting(EngineSession.SCOPE_PROCESS, "support_type", "normal(auto)")
        assertEquals(SupportEnforcers.AUTO, scene().objects[0].supportEnforcers)
    }

    @Test
    fun theFixLeavesTheSupportsOfTheOtherObjectsAsTheyWere() {
        // Objects have support settings of their own only from project files: the command line tool sets them.
        val box = File(work, "enforcer-box.stl")
        writeStl(box, boxTriangles(4.0, 4.0, 4.0, 0.0))
        val cube = model("cube20.stl").path
        val output = runCli(
            "printer", PRINTER, "filaments", filamentsJson(GREEN, RED), "add", cube, "add", cube, "add", cube,
            // 0: supports on of its own, with the automatic type of the process; 1: supports off of its own and a
            // support enforcer part; 2: the settings of the process and no enforcers
            "model-set", "0", "-1", "enable_support", "1", "model-set", "1", "-1", "enable_support", "0",
            "add-volume", "1", box.path, "enforcer", "0", "0", "-8",
            "scene", "enable-enforcer-support", "scene", "model-config", "0", "model-config", "1", "model-config", "2",
            "describe", "process", "enable_support,support_type", "enable-enforcer-support",
        )
        val scenes = linesWith(output, "all_inside").map { Scene.parse(it) }
        assertEquals(2, scenes.size)
        assertEquals(listOf(SupportEnforcers.NONE, SupportEnforcers.SUPPORTS_OFF, SupportEnforcers.NONE), scenes[0].objects.map { it.supportEnforcers })
        assertEquals(listOf(SupportEnforcers.NONE, SupportEnforcers.MANUAL, SupportEnforcers.NONE), scenes[1].objects.map { it.supportEnforcers })
        assertEquals("the fix, then nothing more to fix", listOf(true, false), linesWith(output, "changed").map { parseObject(it).bool("changed") })
        // the support settings of each object's own
        val own = linesWith(output, "ranges").map { line ->
            parseObject(line).obj("object")!!.let { o -> o.keys.filter { "support" in it }.associateWith { o.str(it) } }
        }
        assertEquals(3, own.size)
        assertEquals("the object with supports keeps its automatic supports", mapOf("enable_support" to "1", "support_type" to "tree(auto)"), own[0])
        assertEquals("the object with the enforcer turns its own supports on", mapOf("enable_support" to "1"), own[1])
        assertEquals("the third takes the manual supports of the process: none without enforcers", emptyMap<String, String>(), own[2])
        val process = parseArray(output.single { it.startsWith("[{\"category\"") }).associate {
            val o = it as JsonObject
            o.str("key") to o.str("value")
        }
        assertEquals(mapOf("enable_support" to "1", "support_type" to "tree(manual)"), process)
    }

    @Test
    fun theFixKeepsThePrintedSupportsOfTheOtherObjects() {
        // Objects have support settings of their own only from project files: the command line tool sets them.
        val t = model("tshape.stl").path
        val before = File(work, "fix-before.gcode.3mf")
        val after = File(work, "fix-after.gcode.3mf")
        // three T's: 0 at plate x 100 .. 140 with supports on of its own (the automatic type of the process, tree(auto));
        // 1 at x 210 .. 250 with an enforcer under its left arm (x 210 .. 225); 2 at y 55 .. 65 with the settings of
        // the process (supports off) and no enforcers
        val output = runCli(
            "printer", PRINTER, "filaments", filamentsJson(GREEN, RED), "add", t, "add", t, "add", t,
            "move", "0", "0", "120", "160", "17.5", "move", "1", "0", "230", "160", "17.5", "move", "2", "0", "175", "60", "17.5",
            "model-set", "0", "-1", "enable_support", "1",
            "paint", "1", "support", "stroke", "0", "circle", "4", "1", ray(up(214.0, 160.0)), ray(up(217.0, 160.0)), ray(up(221.0, 160.0)),
            "paint-apply", "scene", "slice", before.path, "enable-enforcer-support", "scene", "slice", after.path,
        )
        val scenes = linesWith(output, "all_inside").map { Scene.parse(it) }
        assertEquals(listOf(SupportEnforcers.NONE, SupportEnforcers.SUPPORTS_OFF, SupportEnforcers.NONE), scenes[0].objects.map { it.supportEnforcers })
        assertEquals(listOf(SupportEnforcers.NONE, SupportEnforcers.MANUAL, SupportEnforcers.NONE), scenes[1].objects.map { it.supportEnforcers })
        val warnings = linesWith(output, "bed_type").map { line -> (parseObject(line)["warnings"] as JsonArray).map { it.jsonPrimitive.content } }
        assertEquals(2, warnings.size)
        assertTrue(warnings[0].toString(), warnings[0].any { it.startsWith("Support enforcers are used but support is not enabled") })
        assertTrue(warnings[1].toString(), warnings[1].none { it.startsWith("Support enforcers") })

        fun byObject(points: List<Vec3>): Map<String, List<Vec3>> = points.groupBy { p ->
            when {
                p.y in 145.0..175.0 && p.x in 95.0..145.0 -> if (p.x < 120.0) "0 left" else "0 right"
                p.y in 145.0..175.0 && p.x in 200.0..260.0 -> "1"
                p.y in 45.0..75.0 && p.x in 150.0..200.0 -> "2"
                else -> "elsewhere"
            }
        }
        val order = compareBy<Vec3>({ it.z }, { it.x }, { it.y })
        val was = byObject(supportExtrusions(before))
        val now = byObject(supportExtrusions(after))
        // before the fix: support under both arms of object 0 only
        assertEquals(setOf("0 left", "0 right"), was.keys)
        for (arm in listOf("0 left", "0 right")) assertTrue("$arm: ${was[arm]!!.size} points", was[arm]!!.size > 500)
        // after it: object 0 has the same support, point for point; object 1 support under its left arm only, object 2 none
        assertEquals(setOf("0 left", "0 right", "1"), now.keys)
        for (arm in listOf("0 left", "0 right")) assertEquals(arm, was[arm]!!.sortedWith(order), now[arm]!!.sortedWith(order))
        val enforced = now["1"]!!
        assertTrue("object 1: ${enforced.size} points", enforced.size > 500)
        val outside = enforced.filter { it.x < 205.0 || it.x > 227.5 || it.z > 30.0 }
        assertTrue("support of object 1 beside its left arm, the first: ${outside.firstOrNull()}", outside.isEmpty())
    }

    // --- proof by slicing -----------------------------------------------------------------------

    @Test
    fun aColourBandIsPrintedWithItsFilamentOnBothCopies(): Unit = engine {
        add("cube20.stl")
        assertEquals(2, setInstanceCount(0, 2))
        assertTrue(arrange())
        beginPainting(0, PaintKind.COLOR)
        assertTrue(paintHeightRange(0, 5.0, 8.0, 2))
        assertTrue(endPainting(true))
        slice(File(work, "colour-band.gcode.3mf"))
        val paths = toolpaths()
        val copies = scene().objects[0].instances
        assertEquals(2, copies.size)
        for (copy in copies) {
            var band = 0
            var bandWalls = 0
            var rest = 0
            for (v in 0 until paths.vertexCount) {
                val role = paths.roles[v].toInt()
                if (role == SliceResult.ROLE_CUSTOM || role == ROLE_WIPE_TOWER || role == ROLE_FLUSH || role == ROLE_SKIRT || role == ROLE_BRIM) continue
                val x = paths.positions[3 * v].toDouble()
                val y = paths.positions[3 * v + 1].toDouble()
                val z = paths.positions[3 * v + 2].toDouble()
                if (x < copy.min.x || x > copy.max.x || y < copy.min.y || y > copy.max.y) continue
                when (paths.filaments[v].toInt()) {
                    1 -> {
                        band++
                        assertTrue("filament 2 at z $z", z > 4.5 && z < 13.5)
                        if (role == ROLE_OUTER_WALL && z > 8 && z < 10) bandWalls++
                    }
                    0 -> if (z < 4.5 || z > 13.5) rest++
                    else -> fail("filament ${paths.filaments[v] + 1}")
                }
            }
            assertTrue("copy ${copy.index}: $band points of filament 2, $bandWalls of them outer walls in the middle", band > 100 && bandWalls > 10)
            assertTrue("copy ${copy.index}: filament 1 below and above the band", rest > 100)
        }
    }

    @Test
    fun seamEnforcersAndBlockersMoveTheSeam(): Unit = engine {
        add("cube20.stl")
        val plain = seams(File(slice(File(work, "seam-plain.gcode.3mf")).output))
        assertTrue("outer walls: ${plain.size}", plain.size >= 90)
        // aligned seams (the default) on a corner: the back right one
        val corner = Vec3(185.0, 170.0, 0.0)
        assertTrue("seams at the corner: ${plain.count { distance2d(it, corner) < 1.0 }} of ${plain.size}", plain.count { distance2d(it, corner) < 1.0 } > 0.9 * plain.size)

        // an enforcer stripe down the middle of the front, plate x 173 .. 177: every seam lies on it
        beginPainting(0, PaintKind.SEAM)
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 2.0, PaintState.ENFORCER), *(1..19 step 2).map { front(175.0, it.toDouble()) }.toTypedArray()))
        assertTrue(endPainting(true))
        val enforced = seams(File(slice(File(work, "seam-enforced.gcode.3mf")).output))
        assertEquals(plain.size, enforced.size)
        val off = enforced.filter { abs(it.x - 175.0) > 2.0 || abs(it.y - 150.0) > 0.5 }
        assertTrue("seams beside the enforcer: ${off.size}, the first ${off.firstOrNull()}", off.isEmpty())

        // a blocker on the corner instead: no seam near it
        beginPainting(0, PaintKind.SEAM)
        assertTrue(paintClear())
        val heights = (1..19 step 2).map { it.toDouble() }
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.BLOCKER), *heights.map { towards(Vec3(182.5, 170.0, it), Vec3(0.0, -1.0, 0.0)) }.toTypedArray()))
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.BLOCKER), *heights.map { towards(Vec3(185.0, 167.5, it), Vec3(-1.0, 0.0, 0.0)) }.toTypedArray()))
        assertTrue(endPainting(true))
        val blocked = seams(File(slice(File(work, "seam-blocked.gcode.3mf")).output))
        assertEquals(plain.size, blocked.size)
        val near = blocked.filter { distance2d(it, corner) < 3.0 }
        assertTrue("seams at the blocker: ${near.size}, the first ${near.firstOrNull()}", near.isEmpty())
    }

    /** Slices the cube with a seam position; returns its seams. */
    private fun EngineSession.seamsWith(position: String, name: String): List<Vec3> {
        setSetting(EngineSession.SCOPE_PROCESS, "seam_position", position)
        return seams(File(slice(File(work, "seam-$name-$position.gcode.3mf")).output))
    }

    /** The enforcer stripe of [seamEnforcersAndBlockersMoveTheSeam] down the middle of the front, plate x 173 .. 177. */
    private fun EngineSession.paintSeamStripe() {
        beginPainting(0, PaintKind.SEAM)
        paintClear()
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 2.0, PaintState.ENFORCER), *(1..19 step 2).map { front(175.0, it.toDouble()) }.toTypedArray()))
        assertTrue(endPainting(true))
    }

    /** The blocker of [seamEnforcersAndBlockersMoveTheSeam] on the back right corner. */
    private fun EngineSession.paintSeamBlocker() {
        beginPainting(0, PaintKind.SEAM)
        paintClear()
        val heights = (1..19 step 2).map { it.toDouble() }
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.BLOCKER), *heights.map { towards(Vec3(182.5, 170.0, it), Vec3(0.0, -1.0, 0.0)) }.toTypedArray()))
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.BLOCKER), *heights.map { towards(Vec3(185.0, 167.5, it), Vec3(-1.0, 0.0, 0.0)) }.toTypedArray()))
        assertTrue(endPainting(true))
    }

    @Test
    fun seamPaintRulesHoldForTheNearestAndTheBackPosition(): Unit = engine {
        add("cube20.stl")
        paintSeamStripe()
        for (position in listOf("nearest", "back")) {
            val seams = seamsWith(position, "enforced")
            assertTrue("$position: outer walls ${seams.size}", seams.size >= 90)
            // on the stripe: its 2 mm and the reach of the paint (wall points within a line width of it count)
            val off = seams.filter { abs(it.x - 175.0) > 2.5 || abs(it.y - 150.0) > 0.5 }
            assertTrue("$position: seams beside the enforcer: ${off.size}, the first ${off.firstOrNull()}", off.isEmpty())
        }
        paintSeamBlocker()
        val corner = Vec3(185.0, 170.0, 0.0)
        for (position in listOf("nearest", "back")) {
            val seams = seamsWith(position, "blocked")
            assertTrue("$position: outer walls ${seams.size}", seams.size >= 90)
            val near = seams.filter { distance2d(it, corner) < 3.0 }
            assertTrue("$position: seams at the blocker: ${near.size}, the first ${near.firstOrNull()}", near.isEmpty())
        }
    }

    @Test
    fun randomSeamsPreferTheEnforcedFace(): Unit = engine {
        // Bambu Studio's random seam lies a random length along the wall after a wall point of the best kind: the paint
        // picks that point, so the seam can lie beside an enforcer and in a blocker. What it does is printed, not claimed.
        add("cube20.stl")
        val plain = seamsWith("random", "plain")
        assertTrue("outer walls: ${plain.size}", plain.size >= 90)
        paintSeamStripe()
        val enforced = seamsWith("random", "enforced")
        assertEquals(plain.size, enforced.size)
        val onFront = enforced.count { abs(it.y - 150.0) < 0.5 }
        val onStripe = enforced.count { abs(it.y - 150.0) < 0.5 && abs(it.x - 175.0) <= 2.5 }
        println(
            "[seams] random: ${plain.count { abs(it.y - 150.0) < 0.5 }} of ${plain.size} on the front without paint; " +
                "with the enforcer stripe $onFront on the front, $onStripe of them on the stripe",
        )
        assertTrue("random seams on the enforced face: $onFront of ${enforced.size}", onFront >= 0.9 * enforced.size)
        paintSeamBlocker()
        val blocked = seamsWith("random", "blocked")
        assertEquals(plain.size, blocked.size)
        val corner = Vec3(185.0, 170.0, 0.0)
        println(
            "[seams] random: ${plain.count { distance2d(it, corner) < 3.0 }} of ${plain.size} near the back right corner without paint, " +
                "${blocked.count { distance2d(it, corner) < 3.0 }} with the blocker there",
        )
    }

    // --- cost on a large mesh ---------------------------------------------------------------------

    /**
     * What the fill and range tools and gap fill cost on a mesh of 1,310,720 triangles (a sphere of 50 mm radius), for
     * the report: the times of single calls (median, p90, maximum), the undo memory and the memory of the process. The
     * fills and gap fill walk the whole mesh; a height range drag costs what its band grows by, not the whole band at
     * every call.
     */
    @Test
    fun theFillAndRangeToolsOnAMillionTriangles(): Unit = engine {
        setFilaments(listOf(GREEN, RED, BLUE))
        val sphere = File(work, "sphere8.stl")
        writeSphere(sphere, 8, 50.0)
        openFile(sphere)
        val obj = importPending().objects[0]
        assertEquals(1310720L, obj.triangles)
        sphere.delete()
        val c = transform(obj.instances[0].matrix, Vec3.ZERO)
        fun fromLeft(z: Double) = Ray(Vec3(c.x - 125.0, c.y, z), Vec3(1.0, 0.0, 0.0))
        fun timed(block: () -> Unit): Double {
            val t = System.nanoTime()
            block()
            return ms(System.nanoTime() - t)
        }
        fun note(name: String, times: List<Double>, ends: List<Double> = emptyList()) {
            val (median, p90, max) = stats(times)
            val (rss, peak) = memoryMb()
            val end = if (ends.isEmpty()) "" else ", end of the stroke %.0f ms".format(stats(ends).first)
            println(
                "[paint tools timing] %s: %d calls, median %.0f ms, p90 %.0f ms, max %.0f ms%s; history %.1f MB; RSS %.0f MB, peak %.0f MB"
                    .format(name, times.size, median, p90, max, end, paintState()!!.historyBytes / 1048576.0, rss, peak),
            )
            resetPeakMemory()
        }
        // strokes of one call each, one per state; each must change the paint
        fun strokes(name: String, ray: Ray, states: List<Int>, brush: (Int) -> Brush) {
            val calls = ArrayList<Double>()
            val ends = ArrayList<Double>()
            for (state in states) {
                calls += timed { assertTrue(name, paintStroke(0, ray, brush(state), start = true).changed) }
                ends += timed { assertTrue(name, endStroke()) }
            }
            note(name, calls, ends)
        }
        fun zone(height: Double) = 2 * PI * 50.0 * height
        val sphereArea = 4 * PI * 50.0 * 50.0
        val alternating = listOf(2, 3, 2, 3, 2, 3)
        beginPainting(0, PaintKind.COLOR)
        resetPeakMemory()

        // the whole object
        strokes("smart fill of the whole object", fromLeft(c.z), listOf(2)) { Brush(PaintTool.SMART_FILL, 0.0, it) }
        println("[paint tools timing] undo step of a fill of the whole object: %.1f MB".format(paintState()!!.historyBytes / 1048576.0))
        strokes("smart fill of the whole object", fromLeft(c.z), alternating.drop(1)) { Brush(PaintTool.SMART_FILL, 0.0, it) }
        assertEquals(sphereArea, area(paintDisplay(), 3), 0.001 * sphereArea)
        strokes("bucket fill of the whole object", fromLeft(c.z), alternating) { Brush(PaintTool.BUCKET_FILL, 0.0, it) }
        strokes("bucket fill of the whole object, same colour", fromLeft(c.z), alternating) {
            Brush(PaintTool.BUCKET_FILL, 0.0, it, fillAngle = Brush.SAME_COLOR)
        }
        assertEquals(sphereArea, area(paintDisplay(), 3), 0.001 * sphereArea)

        // small regions: the bottom cap of overhangs below 10 degrees (239 mm²), a spot of 5 mm radius
        strokes("smart fill of the bottom cap", up(c.x, c.y), listOf(1, 2, 1, 2, 1, 2)) { Brush(PaintTool.SMART_FILL, 0.0, it, overhangAngle = 10.0) }
        val cap = 2 * PI * 50.0 * 50.0 * (1 - cos(Math.toRadians(10.0)))
        assertEquals(cap, area(paintDisplay(), 2), 0.01 * cap)
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 5.0, 1), fromLeft(c.z + 20)))
        val spot = area(paintDisplay(), 1)
        strokes("bucket fill of a spot", fromLeft(c.z + 20), listOf(2, 1, 2, 1, 2, 1)) { Brush(PaintTool.BUCKET_FILL, 0.0, it) }
        assertEquals(spot, area(paintDisplay(), 1), 1e-3)

        // height range drags of one sample a call: 30 calls 20 mm up, then the review's 16 calls from z 20 to 82
        assertTrue(paintClear())
        val upwards = (0 until 30).map { i -> timed { paintStroke(0, fromLeft(40.0 + 20.0 * i / 29), Brush(PaintTool.HEIGHT_RANGE, 0.0, 1), start = i == 0) } }
        note("height range drag of 30 calls over 20 mm", upwards, listOf(timed { assertTrue(endStroke()) }))
        assertEquals(zone(20.2), area(paintDisplay(), 1), 0.005 * zone(20.2))
        val growth = 62.0 / 15
        val runs = (0 until 2).map { run ->
            val times = (0 until 16).map { i -> timed { paintStroke(0, fromLeft(20.0 + growth * i), Brush(PaintTool.HEIGHT_RANGE, 0.0, 2), start = i == 0) } }
            assertTrue(endStroke())
            note("height range drag of 16 calls over 62 mm (run ${run + 1})", times)
            if (run == 0) assertTrue(paintUndo())
            times
        }
        val data = paintDisplay()
        assertEquals(zone(62.2), area(data, 2), 0.005 * zone(62.2))
        assertEquals("the first band is painted over", 0.0, area(data, 1), 1e-9)
        // the band that the last call adds, z 77.9 .. 82.2, painted alone
        val alone = listOf(1, 2, 1, 2).map { state ->
            timed {
                assertTrue(paintStroke(0, fromLeft(82.0 - growth), Brush(PaintTool.HEIGHT_RANGE, 0.0, state, height = growth + 0.2), start = true).changed)
            }.also { assertTrue(endStroke()) }
        }
        note("the band of the last call's growth alone (%.1f mm)".format(growth + 0.2), alone)
        // the calls of the drag (the better of the two runs) cost what their band grows by
        val calls = (1 until 16).map { i -> minOf(runs[0][i], runs[1][i]) }
        val last = calls.last()
        val (median, _, max) = stats(calls)
        assertTrue("the last call of the drag: %.0f ms, its growth alone %.0f ms".format(last, stats(alone).first), last <= 3 * stats(alone).first + 25)
        assertTrue("calls of the drag: median %.0f ms, max %.0f ms".format(median, max), max <= 3 * median + 25)

        // gap fill: three specks of filament 1 in the band of filament 2
        for (z in listOf(30.0, 50.0, 70.0)) assertTrue(stroke(Brush(PaintTool.CIRCLE, 0.4, 1), fromLeft(z)))
        val specks = area(paintDisplay(), 1)
        var gaps: PaintData? = null
        note("gap fill preview (5 mm²)", (0 until 3).map { timed { gaps = paintGaps(5.0) } })
        assertEquals(specks, totalArea(gaps!!), 1e-3)
        val fills = (0 until 3).map { i -> timed { assertTrue(fillGaps(5.0)) }.also { if (i < 2) assertTrue(paintUndo()) } }
        note("gap fill (5 mm²)", fills)
        assertEquals(0.0, area(paintDisplay(), 1), 1e-9)

        // undo and redo of a step of the whole object
        strokes("smart fill of the whole object", fromLeft(c.z), listOf(3)) { Brush(PaintTool.SMART_FILL, 0.0, it) }
        note("undo of the whole object", listOf(timed { assertTrue(paintUndo()) }))
        note("redo of the whole object", listOf(timed { assertTrue(paintRedo()) }))
        val info = paintState()!!
        println("[paint tools timing] at the end: %d undo steps, %.1f MB".format(info.undoSteps, info.historyBytes / 1048576.0))
        assertTrue("the history keeps to its 64 MB", info.historyBytes <= 64L shl 20)
        endPainting(false)
    }
}
