package io.github.madtreasures.slicy.engine

import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * Painting (colour, support, seam) through the Kotlin API on the real engine built for this PC.
 *
 * The test cube (cube20.stl) lies in the middle of the H2D plate: plate x 165..185, y 150..170, z 0..20; in object
 * coordinates -10..10 on every axis.
 */
class PaintTest {
    companion object {
        private val hostLib: String? = System.getProperty("slicy.hostLib")
        private val resources: String? = System.getProperty("slicy.resources")
        private val cliPath: String? = System.getProperty("slicy.cli")
        private lateinit var work: File
        private const val PRINTER = "Bambu Lab H2D 0.4 nozzle"
        private const val PLA = "Bambu PLA Basic @BBL H2D"
        private const val EPS = 1e-4
        private val FILAMENTS = """[{"preset":"$PLA","color":"#00AE42","extruder":1},{"preset":"$PLA","color":"#FF0000","extruder":2}]"""

        fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

        fun model(name: String): File {
            val target = File(work, name)
            if (!target.exists()) {
                PaintTest::class.java.getResourceAsStream("/models/$name")!!.use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            return target
        }

        @BeforeClass
        @JvmStatic
        fun startEngine() {
            assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
            work = Files.createTempDirectory("slicy-paint-test").toFile()
            engine { initialize(File(resources!!), File(work, "data"), "en", logLevel = 1) }
        }

        /**
         * Removes the work directory. The data directories of the engine and of slicy_cli hold a link to the shared
         * printer profiles: the links are deleted as links, and the walk never follows a link.
         */
        @AfterClass
        @JvmStatic
        fun removeFiles() {
            if (!::work.isInitialized) return
            try {
                for (name in listOf("data/system", "cli-data/system")) {
                    val link = work.toPath().resolve(name)
                    if (Files.isSymbolicLink(link)) Files.delete(link)
                }
                Files.walkFileTree(
                    work.toPath(),
                    object : SimpleFileVisitor<Path>() {
                        // also links (not followed): the link itself is deleted
                        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                            Files.delete(file)
                            return FileVisitResult.CONTINUE
                        }

                        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                            if (exc != null) throw exc
                            Files.delete(dir)
                            return FileVisitResult.CONTINUE
                        }
                    },
                )
            } catch (e: IOException) {
                println("[paint test] could not remove ${work.path}: $e")
            }
        }

        /**
         * slicy_cli of the same build: its test hooks do what the API cannot (write a project, mirror a part within
         * its object, take an object away during a session). It must be there: a missing tool fails the test.
         */
        fun cli(): File {
            val cli = cliPath?.let { File(it) } ?: File(hostLib!!, "slicy_cli")
            assertTrue("slicy_cli is needed next to libslicy.so, or given with -PslicyCli: ${cli.path}", cli.canExecute())
            return cli
        }

        /** Runs slicy_cli with its own data directory; returns its output lines. */
        fun runCli(vararg args: String): List<String> {
            val errors = File(work, "cli-errors.txt")
            val command = listOf(cli().path, "--resources", resources!!, "--data", File(work, "cli-data").path, "--quiet") + args
            val process = ProcessBuilder(command).redirectError(errors).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("slicy_cli failed: ${errors.readText()}", 0, process.waitFor())
            return output.lines()
        }

        fun ray(r: Ray) = listOf(r.origin.x, r.origin.y, r.origin.z, r.direction.x, r.direction.y, r.direction.z).joinToString(",")

        // --- geometry helpers ---

        fun down(x: Double, y: Double) = Ray(Vec3(x, y, 100.0), Vec3(0.0, 0.0, -1.0))

        /** A ray that ends at [target] and comes from the direction [dir] (towards the target). */
        fun towards(target: Vec3, dir: Vec3, distance: Double = 100.0): Ray {
            val n = sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z)
            val d = Vec3(dir.x / n, dir.y / n, dir.z / n)
            return Ray(Vec3(target.x - d.x * distance, target.y - d.y * distance, target.z - d.z * distance), d)
        }

        fun transform(m: FloatArray, p: Vec3) = Vec3(
            m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12],
            m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13],
            m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14],
        )

        /** The triangles of one range of display data as 9 floats each. */
        fun triangles(data: PaintData, range: Int): List<FloatArray> {
            val out = ArrayList<FloatArray>()
            val first = data.rangeFirstIndex(range)
            for (i in first until first + data.rangeIndexCount(range) step 3) {
                val t = FloatArray(9)
                for (c in 0 until 3) for (k in 0 until 3) t[c * 3 + k] = data.positions[data.indices[i + c] * 3 + k]
                out += t
            }
            return out
        }

        fun area(t: FloatArray): Double {
            val ux = (t[3] - t[0]).toDouble()
            val uy = (t[4] - t[1]).toDouble()
            val uz = (t[5] - t[2]).toDouble()
            val vx = (t[6] - t[0]).toDouble()
            val vy = (t[7] - t[1]).toDouble()
            val vz = (t[8] - t[2]).toDouble()
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            return 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
        }

        /** Painted area (mm², object coordinates) per (kind, state). */
        fun areas(data: PaintData): Map<Pair<Int, Int>, Double> {
            val out = HashMap<Pair<Int, Int>, Double>()
            for (r in 0 until data.rangeCount) {
                val key = data.rangeKind(r) to data.rangeState(r)
                out[key] = (out[key] ?: 0.0) + triangles(data, r).sumOf { area(it) }
            }
            return out
        }

        fun area(data: PaintData, state: Int, kind: PaintKind? = null): Double =
            areas(data).filterKeys { it.second == state && (kind == null || it.first == kind.id) }.values.sum()

        fun totalArea(data: PaintData): Double = areas(data).values.sum()

        /** Order independent description of display data: one entry per triangle, coordinates rounded. */
        fun signature(data: PaintData): List<String> {
            val out = ArrayList<String>()
            for (r in 0 until data.rangeCount) for (t in triangles(data, r)) out += key(data.rangeKind(r), data.rangeState(r), t)
            return out.sorted()
        }

        fun key(kind: Int, state: Int, t: FloatArray): String {
            val corners = (0 until 3).map { c -> (0 until 3).joinToString(",") { k -> "%.3f".format(t[c * 3 + k] + 0.0f) } }.sorted()
            return "$kind/$state/" + corners.joinToString(";")
        }

        /** Area of the parts of a display mesh per filament. */
        fun meshAreas(mesh: MeshData): Map<Int, Double> {
            val out = HashMap<Int, Double>()
            for (p in 0 until mesh.partCount) {
                var sum = 0.0
                val first = mesh.partFirstIndex(p)
                for (i in first until first + mesh.partIndexCount(p) step 3) {
                    val t = FloatArray(9)
                    for (c in 0 until 3) for (k in 0 until 3) t[c * 3 + k] = mesh.positions[mesh.indices[i + c] * 3 + k]
                    sum += area(t)
                }
                out[mesh.partFilament(p)] = (out[mesh.partFilament(p)] ?: 0.0) + sum
            }
            return out
        }

        /** Writes a sphere (subdivided icosahedron, 20 * 4^level triangles) as binary STL. */
        fun writeSphere(file: File, level: Int, radius: Double) {
            val t = (1.0 + sqrt(5.0)) / 2.0
            val base = listOf(
                doubleArrayOf(-1.0, t, 0.0), doubleArrayOf(1.0, t, 0.0), doubleArrayOf(-1.0, -t, 0.0), doubleArrayOf(1.0, -t, 0.0),
                doubleArrayOf(0.0, -1.0, t), doubleArrayOf(0.0, 1.0, t), doubleArrayOf(0.0, -1.0, -t), doubleArrayOf(0.0, 1.0, -t),
                doubleArrayOf(t, 0.0, -1.0), doubleArrayOf(t, 0.0, 1.0), doubleArrayOf(-t, 0.0, -1.0), doubleArrayOf(-t, 0.0, 1.0),
            ).map { unit(it) }
            val faces = listOf(
                intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7), intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
                intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2), intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
                intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6), intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
                intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10), intArrayOf(8, 6, 7), intArrayOf(9, 8, 1),
            )
            val count = faces.size * (1 shl (2 * level))
            DataOutputStream(file.outputStream().buffered(1 shl 20)).use { out ->
                out.write(ByteArray(80))
                val buffer = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
                buffer.clear()
                buffer.putInt(count)
                out.write(buffer.array(), 0, 4)
                fun emit(a: DoubleArray, b: DoubleArray, c: DoubleArray) {
                    buffer.clear()
                    repeat(3) { buffer.putFloat(0f) }
                    for (v in listOf(a, b, c)) for (k in 0 until 3) buffer.putFloat((v[k] * radius).toFloat())
                    buffer.putShort(0)
                    out.write(buffer.array(), 0, 50)
                }
                fun split(a: DoubleArray, b: DoubleArray, c: DoubleArray, depth: Int) {
                    if (depth == 0) return emit(a, b, c)
                    val ab = unit(mid(a, b))
                    val bc = unit(mid(b, c))
                    val ca = unit(mid(c, a))
                    split(a, ab, ca, depth - 1)
                    split(b, bc, ab, depth - 1)
                    split(c, ca, bc, depth - 1)
                    split(ab, bc, ca, depth - 1)
                }
                for (f in faces) split(base[f[0]], base[f[1]], base[f[2]], level)
            }
        }

        /** Writes triangles (9 values each) as binary STL. */
        fun writeStl(file: File, triangles: List<DoubleArray>) {
            DataOutputStream(file.outputStream().buffered()).use { out ->
                out.write(ByteArray(80))
                val buffer = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
                buffer.putInt(triangles.size)
                out.write(buffer.array(), 0, 4)
                for (t in triangles) {
                    buffer.clear()
                    repeat(3) { buffer.putFloat(0f) }
                    for (v in t) buffer.putFloat(v.toFloat())
                    buffer.putShort(0)
                    out.write(buffer.array(), 0, 50)
                }
            }
        }

        /** A box of the given size around the origin, turned by [angle] around the x axis. */
        fun boxTriangles(sx: Double, sy: Double, sz: Double, angle: Double): List<DoubleArray> {
            // corners by bits (x, y, z); faces counter-clockwise seen from outside
            val faces = listOf(
                intArrayOf(0, 2, 6), intArrayOf(0, 6, 4), intArrayOf(1, 5, 7), intArrayOf(1, 7, 3),
                intArrayOf(0, 4, 5), intArrayOf(0, 5, 1), intArrayOf(2, 3, 7), intArrayOf(2, 7, 6),
                intArrayOf(0, 1, 3), intArrayOf(0, 3, 2), intArrayOf(4, 6, 7), intArrayOf(4, 7, 5),
            )
            fun corner(i: Int): DoubleArray {
                val x = if (i and 4 != 0) sx / 2 else -sx / 2
                val y = if (i and 2 != 0) sy / 2 else -sy / 2
                val z = if (i and 1 != 0) sz / 2 else -sz / 2
                return doubleArrayOf(x, y * cos(angle) - z * sin(angle), y * sin(angle) + z * cos(angle))
            }
            return faces.map { f -> f.flatMap { corner(it).toList() }.toDoubleArray() }
        }

        /**
         * A wedge, a prism along y: the bottom is 20 x 20 mm at z = 0, the back face at x = -10 is 20 mm high, and the
         * slanted face falls to x = 10 with the normal (1, 0, 1) / sqrt 2. Imported, it is centred: the slanted face
         * passes through the object's origin. Faces counter-clockwise seen from outside.
         */
        fun wedgeTriangles(): List<DoubleArray> {
            val a0 = doubleArrayOf(-10.0, -10.0, 0.0)
            val b0 = doubleArrayOf(10.0, -10.0, 0.0)
            val c0 = doubleArrayOf(-10.0, -10.0, 20.0)
            val a1 = doubleArrayOf(-10.0, 10.0, 0.0)
            val b1 = doubleArrayOf(10.0, 10.0, 0.0)
            val c1 = doubleArrayOf(-10.0, 10.0, 20.0)
            return listOf(
                listOf(a0, b0, c0), listOf(a1, c1, b1), listOf(a0, a1, b1), listOf(a0, b1, b0),
                listOf(a0, c0, c1), listOf(a0, c1, a1), listOf(b0, b1, c1), listOf(b0, c1, c0),
            ).map { t -> t.flatMap { it.toList() }.toDoubleArray() }
        }

        private fun mid(a: DoubleArray, b: DoubleArray) = doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, (a[2] + b[2]) / 2)

        private fun unit(v: DoubleArray): DoubleArray {
            val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            return doubleArrayOf(v[0] / n, v[1] / n, v[2] / n)
        }

        fun ms(nanos: Long) = nanos / 1e6
    }

    @Before
    fun cleanState(): Unit = engine {
        endPainting(false)
        clearScene()
        discardPending()
        selectPrinter(PRINTER)
        resetSettings(EngineSession.SCOPE_PROCESS)
        setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 1), FilamentChoice(PLA, "#FF0000", 2)))
    }

    private fun EngineSession.addCube(): SceneObject {
        openFile(model("cube20.stl"))
        return importPending().objects.last()
    }

    /** One gesture, as an app sends it: finger down with the first ray, one call per ray, finger up. */
    private fun EngineSession.stroke(brush: Brush, vararg rays: Ray, instance: Int = 0): PaintHit {
        var hit: PaintHit? = null
        for ((i, ray) in rays.withIndex()) hit = paintStroke(instance, ray, brush, start = i == 0)
        endStroke()
        return hit!!
    }

    private fun assertNear(expected: Vec3, actual: Vec3, tolerance: Double = 1e-3) {
        assertEquals("x of $actual", expected.x, actual.x, tolerance)
        assertEquals("y of $actual", expected.y, actual.y, tolerance)
        assertEquals("z of $actual", expected.z, actual.z, tolerance)
    }

    /** Applies display updates the way an app keeps them: per chunk. */
    private class DisplayMirror {
        val chunks = HashMap<Int, List<String>>()
        var revision = 0
        var updates = 0
        var chunksReceived = 0

        fun apply(data: PaintData) {
            if (data.full) chunks.clear()
            val listed = (0 until data.chunkCount).map { data.chunkId(it) }
            for (id in listed) chunks.remove(id)
            val content = HashMap<Int, MutableList<String>>()
            for (r in 0 until data.rangeCount) {
                assertTrue("range of a chunk that is not listed", data.rangeChunk(r) in listed)
                val list = content.getOrPut(data.rangeChunk(r)) { ArrayList() }
                for (t in triangles(data, r)) list += key(data.rangeKind(r), data.rangeState(r), t)
            }
            for ((id, list) in content) chunks[id] = list
            revision = data.revision
            updates++
            chunksReceived += listed.size
        }

        fun signature(): List<String> = chunks.values.flatten().sorted()
    }

    // --- picking ---

    @Test
    fun raysHitTheFacesOfTheCube(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        // top
        var hit = paintHover(0, down(170.0, 155.0))
        assertTrue(hit.hit)
        assertNear(Vec3(170.0, 155.0, 20.0), hit.point)
        assertNear(Vec3(0.0, 0.0, 1.0), hit.normal)
        assertNear(Vec3(-5.0, -5.0, 10.0), hit.objectPoint)
        assertEquals(0, hit.part)
        assertEquals(PaintState.NONE, hit.state)
        assertFalse(hit.changed)
        // side faces and the bottom, from outside
        hit = paintHover(0, Ray(Vec3(300.0, 162.0, 7.0), Vec3(-1.0, 0.0, 0.0)))
        assertNear(Vec3(185.0, 162.0, 7.0), hit.point)
        assertNear(Vec3(1.0, 0.0, 0.0), hit.normal)
        hit = paintHover(0, Ray(Vec3(171.0, 0.0, 3.0), Vec3(0.0, 1.0, 0.0)))
        assertNear(Vec3(171.0, 150.0, 3.0), hit.point)
        assertNear(Vec3(0.0, -1.0, 0.0), hit.normal)
        hit = paintHover(0, Ray(Vec3(176.0, 161.0, -50.0), Vec3(0.0, 0.0, 1.0)))
        assertNear(Vec3(176.0, 161.0, 0.0), hit.point)
        assertNear(Vec3(0.0, 0.0, -1.0), hit.normal)
        // an oblique ray meets the nearest face
        hit = paintHover(0, towards(Vec3(184.0, 160.0, 20.0), Vec3(-1.0, 0.0, -1.0)))
        assertNear(Vec3(184.0, 160.0, 20.0), hit.point)
        // misses: beside the cube, away from it, and from inside (back faces only)
        assertFalse(paintHover(0, down(190.0, 160.0)).hit)
        assertFalse(paintHover(0, Ray(Vec3(175.0, 160.0, 100.0), Vec3(0.0, 0.0, 1.0))).hit)
        hit = paintHover(0, Ray(Vec3(175.0, 160.0, 10.0), Vec3(0.0, 0.0, 1.0)))
        assertFalse("the inside of the top face is a back face", hit.hit)
        assertEquals(-1, hit.part)
        // from below the plate through the bottom face: the bottom counts, not the top seen from inside
        hit = paintHover(0, Ray(Vec3(175.0, 160.0, -10.0), Vec3(0.0, 0.0, 1.0)))
        assertNear(Vec3(175.0, 160.0, 0.0), hit.point)
        // a direction that is not of unit length works the same
        hit = paintHover(0, Ray(Vec3(170.0, 155.0, 100.0), Vec3(0.0, 0.0, -7.0)))
        assertNear(Vec3(170.0, 155.0, 20.0), hit.point)
        endPainting(false)
    }

    @Test
    fun raysAlongEdgesAndOntoCornersHitTheCube(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        val lo = doubleArrayOf(165.0, 150.0, 0.0)
        val hi = doubleArrayOf(185.0, 170.0, 20.0)
        var rays = 0
        // every face seen straight from outside, at its corners and at the middles of its edges: rays that run along
        // the neighbouring faces, on the low and on the high side of every axis
        for (axis in 0 until 3) for (side in listOf(-1.0, 1.0)) {
            val (u, v) = (0 until 3).filter { it != axis }
            for (a in listOf(0.0, 0.5, 1.0)) for (b in listOf(0.0, 0.5, 1.0)) {
                if (a == 0.5 && b == 0.5) continue
                val p = DoubleArray(3)
                p[axis] = if (side > 0) hi[axis] else lo[axis]
                p[u] = lo[u] + a * (hi[u] - lo[u])
                p[v] = lo[v] + b * (hi[v] - lo[v])
                val n = DoubleArray(3).also { it[axis] = side }
                val target = Vec3(p[0], p[1], p[2])
                val normal = Vec3(n[0], n[1], n[2])
                val hit = paintHover(0, towards(target, Vec3(-n[0], -n[1], -n[2])))
                assertTrue("ray onto $target against $normal", hit.hit)
                assertNear(target, hit.point)
                assertNear(normal, hit.normal)
                rays++
            }
        }
        assertEquals(48, rays)
        // a brush centred on an edge paints the half of its circle that lies on the top face
        val r = 2.0
        val hit = stroke(Brush(PaintTool.CIRCLE, r, 1), down(185.0, 160.0))
        assertTrue(hit.hit)
        assertTrue(hit.changed)
        val display = paintDisplay()
        val half = PI * r * r / 2
        val painted = area(display, 1)
        assertTrue("half circle $painted of $half", painted > 0.85 * half && painted <= half + EPS)
        for (range in 0 until display.rangeCount) for (t in triangles(display, range)) for (c in 0 until 3) {
            assertEquals(10.0, t[c * 3 + 2].toDouble(), EPS)
            assertTrue(t[c * 3] <= 10f + EPS)
        }
        endPainting(false)
    }

    @Test
    fun raysFollowScaledRotatedAndMirroredCopies(): Unit = engine {
        addCube()
        assertEquals(3, setInstanceCount(0, 3))
        setInstanceTransform(0, 1, Vec3(100.0, 100.0, 15.0), Vec3(0.0, 0.0, PI / 4), Vec3(1.5, 1.5, 1.5))
        setInstanceTransform(0, 2, Vec3(60.0, 60.0, 10.0), Vec3.ZERO, Vec3(-1.0, 1.0, 1.0))
        beginPainting(0, PaintKind.SUPPORT)
        // scaled and rotated: object point (5, 0, 10) lies at (100 + 7.5 cos 45°, 100 + 7.5 sin 45°, 30)
        val c = 7.5 * cos(PI / 4)
        val s = 7.5 * sin(PI / 4)
        var hit = paintHover(1, down(100.0 + c, 100.0 + s))
        assertTrue(hit.hit)
        assertNear(Vec3(100.0 + c, 100.0 + s, 30.0), hit.point)
        assertNear(Vec3(0.0, 0.0, 1.0), hit.normal)
        assertNear(Vec3(5.0, 0.0, 10.0), hit.objectPoint)
        assertFalse("copy 0 is elsewhere", paintHover(0, down(100.0 + c, 100.0 + s)).hit)
        // a side of the rotated copy: its +x face has the normal (cos 45°, sin 45°, 0)
        hit = paintHover(1, towards(Vec3(100.0 + 15 * cos(PI / 4), 100.0 + 15 * sin(PI / 4), 20.0), Vec3(-1.0, -1.0, 0.0)))
        assertTrue(hit.hit)
        assertNear(Vec3(cos(PI / 4), sin(PI / 4), 0.0), hit.normal)
        assertEquals(10.0, hit.objectPoint.x, 1e-3)
        // mirrored in x: object x = -10 lies at plate x = 70, its normal points to +x
        hit = paintHover(2, Ray(Vec3(100.0, 63.0, 12.0), Vec3(-1.0, 0.0, 0.0)))
        assertTrue(hit.hit)
        assertNear(Vec3(70.0, 63.0, 12.0), hit.point)
        assertNear(Vec3(1.0, 0.0, 0.0), hit.normal)
        assertNear(Vec3(-10.0, 3.0, 2.0), hit.objectPoint)
        hit = paintHover(2, down(55.0, 60.0))
        assertNear(Vec3(5.0, 0.0, 10.0), hit.objectPoint)
        assertNear(Vec3(0.0, 0.0, 1.0), hit.normal)
        // paint through the mirrored copy shows up on all copies
        stroke(Brush(PaintTool.CIRCLE, 2.0, PaintState.BLOCKER), down(55.0, 60.0), instance = 2)
        assertEquals(PaintState.BLOCKER, paintHover(1, down(100.0 + c, 100.0 + s)).state)
        assertTrue(endPainting(true))
        val stored = objectPaint(0, PaintKind.SUPPORT)
        assertTrue(area(stored, PaintState.BLOCKER) > 10.0)
    }

    /** Painted triangles of one state seen through a copy's matrix: plate area, and how far they reach from [axis]. */
    private class OnPlate(val area: Double, val reach: Double, val extentX: Double, val extentY: Double)

    private fun onPlate(data: PaintData, state: Int, m: FloatArray, axis: Vec3): OnPlate {
        var total = 0.0
        var reach = 0.0
        var extentX = 0.0
        var extentY = 0.0
        for (range in 0 until data.rangeCount) {
            if (data.rangeState(range) != state) continue
            for (t in triangles(data, range)) {
                val q = FloatArray(9)
                for (c in 0 until 3) {
                    val p = transform(m, Vec3(t[c * 3].toDouble(), t[c * 3 + 1].toDouble(), t[c * 3 + 2].toDouble()))
                    q[c * 3] = p.x.toFloat()
                    q[c * 3 + 1] = p.y.toFloat()
                    q[c * 3 + 2] = p.z.toFloat()
                    val dx = p.x - axis.x
                    val dy = p.y - axis.y
                    reach = maxOf(reach, sqrt(dx * dx + dy * dy))
                    extentX = maxOf(extentX, abs(dx))
                    extentY = maxOf(extentY, abs(dy))
                }
                total += area(q)
            }
        }
        return OnPlate(total, reach, extentX, extentY)
    }

    @Test
    fun theBrushRadiusIsInPlateMillimetresOnScaledCopies(): Unit = engine {
        addCube()
        assertEquals(3, setInstanceCount(0, 3))
        // scaled by 1.5 and turned; stretched along x only (the engine then tests in plate coordinates)
        setInstanceTransform(0, 1, Vec3(100.0, 100.0, 15.0), Vec3(0.0, 0.0, PI / 6), Vec3(1.5, 1.5, 1.5))
        setInstanceTransform(0, 2, Vec3(60.0, 220.0, 10.0), Vec3.ZERO, Vec3(2.0, 1.0, 1.0))
        val copies = scene().objects[0].instances
        beginPainting(0, PaintKind.COLOR)
        val r = 2.0
        // copy 1 paints filament 1 around object point (-5, -5, 10), copy 2 filament 2 around (5, 5, 10)
        val targets = mapOf(1 to Vec3(-5.0, -5.0, 10.0), 2 to Vec3(5.0, 5.0, 10.0))
        for ((copy, objectPoint) in targets) {
            val center = transform(copies[copy].matrix, objectPoint)
            val hit = stroke(Brush(PaintTool.CIRCLE, r, copy), down(center.x, center.y), instance = copy)
            assertTrue(hit.changed)
            assertNear(center, hit.point)
            assertNear(Vec3(0.0, 0.0, 1.0), hit.normal)
            assertNear(objectPoint, hit.objectPoint)
        }
        val display = paintDisplay()
        val disc = PI * r * r
        for ((copy, objectPoint) in targets) {
            val m = copies[copy].matrix
            val center = transform(m, objectPoint)
            val seen = onPlate(display, copy, m, center)
            assertTrue("copy $copy: plate area ${seen.area} of $disc", seen.area > 0.85 * disc && seen.area <= disc + 1e-3)
            assertTrue("copy $copy: reach ${seen.reach} of $r", seen.reach <= r + 1e-3)
            assertTrue("copy $copy: extent ${seen.extentX} x ${seen.extentY}", seen.extentX > 0.8 * r && seen.extentY > 0.8 * r)
        }
        // in object coordinates the brush of the 1.5 times larger copy is 1.5 times smaller
        val small = PI * (r / 1.5) * (r / 1.5)
        val objectArea = area(display, 1)
        assertTrue("object area $objectArea of $small", objectArea > 0.85 * small && objectArea <= small + EPS)
        // and the stretched copy paints an ellipse: half as wide along x as along y
        val stretched = area(display, 2)
        assertTrue("stretched $stretched of ${disc / 2}", stretched > 0.85 * disc / 2 && stretched <= disc / 2 + EPS)
        endPainting(false)
    }

    @Test
    fun normalsOfStretchedCopiesPointOutOfTheirFaces(): Unit = engine {
        val wedge = File(work, "wedge.stl")
        writeStl(wedge, wedgeTriangles())
        openFile(wedge)
        importPending()
        setInstanceCount(0, 2)
        // stretched along x, then turned by 90 degrees about z
        setInstanceTransform(0, 1, Vec3(80.0, 80.0, 10.0), Vec3(0.0, 0.0, PI / 2), Vec3(2.0, 1.0, 1.0))
        val m = scene().objects[0].instances[1].matrix
        beginPainting(0, PaintKind.SEAM)
        // the slanted face (object normal (1, 0, 1)) has the plate normal R S^-1 (1, 0, 1), normalized: (0, 1, 2) / sqrt 5
        val normal = Vec3(0.0, 1 / sqrt(5.0), 2 / sqrt(5.0))
        val target = transform(m, Vec3(0.0, 0.0, 0.0))
        var hit = paintHover(1, down(target.x, target.y))
        assertTrue(hit.hit)
        assertNear(target, hit.point)
        assertNear(Vec3(0.0, 0.0, 0.0), hit.objectPoint)
        assertNear(normal, hit.normal)
        hit = paintHover(1, towards(target, Vec3(-normal.x, -normal.y, -normal.z)))
        assertNear(target, hit.point)
        assertNear(normal, hit.normal)
        assertFalse("copy 0 is elsewhere", paintHover(0, down(target.x, target.y)).hit)
        // the back face (object x = -10) now looks towards -y
        val back = transform(m, Vec3(-10.0, 3.0, -2.0))
        hit = paintHover(1, towards(back, Vec3(0.0, 1.0, 0.0)))
        assertNear(back, hit.point)
        assertNear(Vec3(0.0, -1.0, 0.0), hit.normal)
        // a circle seen from above covers an ellipse of the slanted face: r^2 pi / cos of the face's tilt
        val r = 2.0
        assertTrue(stroke(Brush(PaintTool.CIRCLE, r, PaintState.ENFORCER), down(target.x, target.y), instance = 1).changed)
        val seen = onPlate(paintDisplay(), PaintState.ENFORCER, m, target)
        val ellipse = PI * r * r / normal.z
        assertTrue("ellipse ${seen.area} of $ellipse", seen.area > 0.85 * ellipse && seen.area <= ellipse + 1e-3)
        assertTrue("reach ${seen.reach} of $r", seen.reach <= r + 1e-3)
        endPainting(false)
    }

    @Test
    fun aPartWithAMirroredMatrixIsPaintedFromOutside() {
        val wedge = File(work, "wedge.stl")
        writeStl(wedge, wedgeTriangles())
        val project = File(work, "mirrored-part.3mf")
        // Only the command line tool can mirror a part within its object; the project keeps the part's matrix.
        val output = runCli(
            "printer", PRINTER, "filaments", FILAMENTS, "add", wedge.path, "mirror-part", "0", "0", "x", "save-project", project.path,
            "clear", "add", project.path, "part-matrix", "0", "0",
        )
        val matrix = output.single { it.startsWith("{\"matrix\"") }
        assertTrue("the part's matrix mirrors after reading the project back: $matrix", parseObject(matrix).double("det") < -0.99)
        engine {
            openFile(project)
            importPending()
            val obj = scene().objects[0]
            val m = obj.instances[0].matrix
            val mesh = objectMesh(0)
            // a point inside the wedge (it is convex): the mean of its mesh's vertices
            var inside = Vec3.ZERO
            for (i in 0 until mesh.positions.size / 3) {
                inside = Vec3(inside.x + mesh.positions[i * 3], inside.y + mesh.positions[i * 3 + 1], inside.z + mesh.positions[i * 3 + 2])
            }
            val count = mesh.positions.size / 3.0
            inside = Vec3(inside.x / count, inside.y / count, inside.z / count)
            fun assertOutward(what: String, t: FloatArray) {
                val ux = (t[3] - t[0]).toDouble()
                val uy = (t[4] - t[1]).toDouble()
                val uz = (t[5] - t[2]).toDouble()
                val vx = (t[6] - t[0]).toDouble()
                val vy = (t[7] - t[1]).toDouble()
                val vz = (t[8] - t[2]).toDouble()
                val n = Vec3(uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
                val gx = (t[0] + t[3] + t[6]) / 3.0 - inside.x
                val gy = (t[1] + t[4] + t[7]) / 3.0 - inside.y
                val gz = (t[2] + t[5] + t[8]) / 3.0 - inside.z
                assertTrue("$what: triangle ${t.toList()} is not counter-clockwise from outside", n.x * gx + n.y * gy + n.z * gz > 0)
            }
            beginPainting(0, PaintKind.COLOR)
            // the slanted face now looks towards -x, the back face (now at object x = +10) towards +x
            val target = transform(m, Vec3(0.0, 0.0, 0.0))
            var hit = paintHover(0, down(target.x, target.y))
            assertTrue(hit.hit)
            assertNear(target, hit.point)
            assertNear(Vec3(-sqrt(0.5), 0.0, sqrt(0.5)), hit.normal)
            val back = transform(m, Vec3(10.0, 2.0, 0.0))
            hit = paintHover(0, towards(back, Vec3(-1.0, 0.0, 0.0)))
            assertNear(back, hit.point)
            assertNear(Vec3(1.0, 0.0, 0.0), hit.normal)
            // paint on the slanted face, and over the top edge onto the back face
            assertTrue(stroke(Brush(PaintTool.SPHERE, 4.0, 2), down(target.x, target.y)).changed)
            val nearEdge = transform(m, Vec3(9.0, -4.0, 9.0))
            assertTrue(stroke(Brush(PaintTool.SPHERE, 3.0, 2), down(nearEdge.x, nearEdge.y)).changed)
            val display = paintDisplay(0)
            var onBack = 0
            for (range in 0 until display.rangeCount) for (t in triangles(display, range)) {
                assertOutward("display data", t)
                if ((0 until 3).all { abs(t[it * 3] - 10f) < EPS }) onBack++
            }
            assertTrue("the back face is painted as well", onBack > 0)
            assertTrue(endPainting(true))
            val stored = objectPaint(0, PaintKind.COLOR)
            assertEquals(signature(display), signature(stored))
            for (range in 0 until stored.rangeCount) for (t in triangles(stored, range)) assertOutward("stored paint", t)
            val colored = objectMesh(0)
            for (p in 0 until colored.partCount) {
                val first = colored.partFirstIndex(p)
                for (i in first until first + colored.partIndexCount(p) step 3) {
                    val t = FloatArray(9)
                    for (c in 0 until 3) for (k in 0 until 3) t[c * 3 + k] = colored.positions[colored.indices[i + c] * 3 + k]
                    assertOutward("display mesh", t)
                }
            }
        }
    }

    @Test
    fun aCopyOtherThanTheFirstIsPaintedWhereTheRayMeetsIt(): Unit = engine {
        addCube()
        setInstanceCount(0, 2)
        val copy = scene().objects[0].instances[1]
        val target = transform(copy.matrix, Vec3(-5.0, 5.0, 10.0))
        beginPainting(0, PaintKind.COLOR)
        assertFalse(paintHover(0, down(target.x, target.y)).hit)
        val hit = stroke(Brush(PaintTool.SPHERE, 2.0, 2), down(target.x, target.y), instance = 1)
        assertTrue(hit.hit)
        assertTrue(hit.changed)
        assertNear(Vec3(-5.0, 5.0, 10.0), hit.objectPoint)
        // the same place of copy 0 carries the paint
        val first = transform(scene().objects[0].instances[0].matrix, Vec3(-5.0, 5.0, 10.0))
        assertEquals(2, paintHover(0, down(first.x, first.y)).state)
        endPainting(true)
    }

    // --- strokes ---

    @Test
    fun brushesPaintTheirAreaAndNothingElse(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        val r = 3.0
        val circle = stroke(Brush(PaintTool.CIRCLE, r, 2), down(175.0, 160.0))
        assertTrue(circle.changed)
        var display = paintDisplay()
        val disc = PI * r * r
        var painted = area(display, 2)
        assertTrue("circle area $painted of $disc", painted > 0.85 * disc && painted <= disc + EPS)
        // only the top face (object z = 10) and only inside the circle
        for (r0 in 0 until display.rangeCount) for (t in triangles(display, r0)) {
            for (c in 0 until 3) {
                assertEquals(10.0, t[c * 3 + 2].toDouble(), EPS)
                assertTrue(sqrt((t[c * 3] * t[c * 3] + t[c * 3 + 1] * t[c * 3 + 1]).toDouble()) <= r + EPS)
            }
        }
        // the sphere near an edge paints over it onto the side face; the circle seen from above does not
        paintClear()
        stroke(Brush(PaintTool.CIRCLE, 2.0, 1), down(184.0, 160.0))
        display = paintDisplay()
        assertTrue(totalArea(display) > 0.5 * PI * 4)
        assertTrue("circle seen from above stays on the top face",
            (0 until display.rangeCount).flatMap { triangles(display, it) }.all { t -> (0 until 3).all { abs(t[it * 3 + 2] - 10f) < EPS } })
        paintClear()
        stroke(Brush(PaintTool.SPHERE, 2.0, 1), down(184.0, 160.0))
        display = paintDisplay()
        val side = (0 until display.rangeCount).flatMap { triangles(display, it) }
            .filter { t -> (0 until 3).all { abs(t[it * 3] - 10f) < EPS } }.sumOf { area(it) }
        assertTrue("sphere reaches the side face: $side", side > 0.5)
        painted = totalArea(display)
        // the ball (r = 2, 1 mm from the edge) cuts the top face in a disc without a segment of 2.457 mm² (10.110 mm²)
        // and the side face in half a disc of r = sqrt(3) (4.712 mm²)
        val ball = PI * 4 - (4 * acos(0.5) - sqrt(3.0)) + PI * 3 / 2
        assertTrue("sphere area $painted of $ball", painted > side && painted > 0.8 * ball && painted <= ball + EPS)
        endPainting(false)
    }

    @Test
    fun fastStrokesLeaveNoGaps(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        val r = 1.0
        // two samples 14 mm apart: the stroke is a capsule, not two dots
        val hit = stroke(Brush(PaintTool.CIRCLE, r, 1), down(168.0, 160.0), down(182.0, 160.0))
        assertTrue(hit.changed)
        val display = paintDisplay()
        val capsule = 2 * r * 14.0 + PI * r * r
        val painted = area(display, 1)
        assertTrue("capsule area $painted of $capsule", painted > 0.85 * capsule && painted <= capsule + EPS)
        var x = 168.0
        while (x <= 182.0) {
            assertEquals("painted at x = $x", 1, paintHover(0, down(x, 160.0)).state)
            x += 0.25
        }
        // across an edge with the sphere, seen from the side and above: the path over the edge is painted as well
        paintClear()
        val dir = Vec3(-1.0, 0.0, -1.0)
        val from = towards(Vec3(181.0, 165.0, 20.0), dir)
        val to = towards(Vec3(185.0, 165.0, 15.0), dir)
        assertTrue(paintHover(0, from).hit && paintHover(0, to).hit)
        stroke(Brush(PaintTool.SPHERE, 0.5, 2), from, to)
        var t = 0.0
        while (t <= 1.0) {
            // points on the top face from x = 181 to the edge, then down the side face to z = 15
            val p = if (t < 0.5) Vec3(181.0 + 8 * t, 165.0, 20.0) else Vec3(185.0, 165.0, 20.0 - 10 * (t - 0.5))
            assertEquals("painted at $p", 2, paintHover(0, towards(p, dir)).state)
            t += 0.02
        }
        endPainting(false)
    }

    @Test
    fun aNewGestureIsNotJoinedToAStrokeLeftOpen(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        val brush = Brush(PaintTool.CIRCLE, 1.0, 2)
        assertTrue(paintStroke(0, down(168.0, 160.0), brush, start = true).changed)
        assertTrue(paintStroke(0, down(170.0, 160.0), brush).changed)
        // the finger went up without endStroke (a lost ACTION_UP or ACTION_CANCEL); the next one comes down elsewhere
        assertTrue(paintStroke(0, down(180.0, 160.0), brush, start = true).changed)
        assertTrue(paintStroke(0, down(182.0, 160.0), brush).changed)
        assertTrue(endStroke())
        for (x in listOf(168.0, 170.0, 180.0, 182.0)) assertEquals("painted at $x", 2, paintHover(0, down(x, 160.0)).state)
        for (x in listOf(172.0, 175.0, 178.0)) assertEquals("no line at $x", PaintState.NONE, paintHover(0, down(x, 160.0)).state)
        assertEquals("one undo step per gesture", 2, paintState()!!.undoSteps)
        assertTrue(paintUndo())
        assertEquals(PaintState.NONE, paintHover(0, down(181.0, 160.0)).state)
        assertEquals(2, paintHover(0, down(169.0, 160.0)).state)
        endPainting(false)
    }

    @Test
    fun theTriangleToolPaintsSingleTriangles(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.SEAM)
        val hit = stroke(Brush(PaintTool.TRIANGLE, 0.0, PaintState.ENFORCER), down(170.0, 165.0))
        assertTrue(hit.changed)
        var display = paintDisplay()
        // a face of the cube is two triangles of 200 mm²
        assertEquals(200.0, area(display, PaintState.ENFORCER), 1e-3)
        assertEquals(1, display.triangleCount)
        assertEquals(PaintState.NONE, paintHover(0, down(180.0, 155.0)).state)
        // the same triangle again changes nothing
        assertFalse(paintStroke(0, down(171.0, 166.0), Brush(PaintTool.TRIANGLE, 0.0, PaintState.ENFORCER)).changed)
        endStroke()
        // after a brush split the other triangle, the tool paints one of the pieces only
        stroke(Brush(PaintTool.CIRCLE, 1.0, PaintState.BLOCKER), down(181.0, 154.0))
        val blocked = area(paintDisplay(), PaintState.BLOCKER)
        assertTrue(blocked > 0.5 * PI && blocked <= PI + EPS)
        stroke(Brush(PaintTool.TRIANGLE, 0.0, PaintState.ENFORCER), down(181.0, 154.0))
        display = paintDisplay()
        val piece = area(display, PaintState.ENFORCER) - 200.0
        assertTrue("piece $piece", piece > 0.0 && piece < blocked)
        assertEquals("the piece was blocker paint", blocked - piece, area(display, PaintState.BLOCKER), 1e-3)
        endPainting(false)
    }

    @Test
    fun erasingRemovesPaint(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.SUPPORT)
        stroke(Brush(PaintTool.CIRCLE, 3.0, PaintState.ENFORCER), down(175.0, 160.0))
        val hit = stroke(Brush(PaintTool.CIRCLE, 1.5, PaintState.NONE), down(175.0, 160.0))
        assertTrue(hit.changed)
        assertEquals(PaintState.NONE, hit.state)
        val ring = PI * (9.0 - 2.25)
        val painted = area(paintDisplay(), PaintState.ENFORCER)
        assertTrue("ring $painted of $ring", painted > 0.85 * ring && painted < 1.1 * ring)
        assertEquals(PaintState.ENFORCER, paintHover(0, down(177.25, 160.0)).state)
        stroke(Brush(PaintTool.SPHERE, 8.0, PaintState.NONE), down(175.0, 160.0))
        assertEquals(0, paintDisplay().triangleCount)
        assertFalse("erasing nothing changes nothing", stroke(Brush(PaintTool.SPHERE, 8.0, PaintState.NONE), down(175.0, 160.0)).changed)
        endPainting(false)
    }

    // --- history ---

    @Test
    fun undoAndRedoWorkPerStroke(): Unit = engine {
        addCube()
        val info = beginPainting(0, PaintKind.COLOR)
        assertFalse(info.canUndo)
        assertEquals(2, info.maxState)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 1), down(170.0, 160.0), down(172.0, 161.0))
        val a = signature(paintDisplay())
        stroke(Brush(PaintTool.SPHERE, 2.0, 2), down(172.0, 160.0))
        val ab = signature(paintDisplay())
        assertNotEquals(a, ab)
        var state = paintState()!!
        assertEquals(2, state.undoSteps)
        assertTrue(state.modified)
        assertTrue(paintUndo())
        assertEquals(a, signature(paintDisplay()))
        assertTrue(paintUndo())
        assertEquals(0, paintDisplay().triangleCount)
        assertFalse(paintUndo())
        state = paintState()!!
        assertFalse(state.modified)
        assertEquals(2, state.redoSteps)
        assertTrue(paintRedo())
        assertEquals(a, signature(paintDisplay()))
        assertTrue(paintRedo())
        assertEquals(ab, signature(paintDisplay()))
        assertFalse(paintRedo())
        // a new stroke after an undo drops the redo steps
        assertTrue(paintUndo())
        stroke(Brush(PaintTool.CIRCLE, 1.0, 2), down(180.0, 165.0))
        assertFalse(paintState()!!.canRedo)
        assertFalse(paintRedo())
        // a stroke that changes nothing is no step
        val steps = paintState()!!.undoSteps
        stroke(Brush(PaintTool.CIRCLE, 1.0, 2), down(180.0, 165.0))
        assertEquals(steps, paintState()!!.undoSteps)
        // an open stroke is closed by undo
        paintStroke(0, down(166.0, 152.0), Brush(PaintTool.CIRCLE, 1.0, 1))
        assertTrue(paintState()!!.stroke)
        assertTrue(paintUndo())
        assertEquals(PaintState.NONE, paintHover(0, down(166.0, 152.0)).state)
        endPainting(false)
    }

    @Test
    fun theHistoryIsBounded(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.SEAM)
        for (i in 0 until 110) stroke(Brush(PaintTool.CIRCLE, 0.5, 1 + i % 2), down(166.0 + (i % 18), 152.0 + (i / 18) * 2.5))
        val state = paintState()!!
        assertEquals(100, state.undoSteps)
        assertTrue("history ${state.historyBytes} bytes", state.historyBytes > 0 && state.historyBytes <= 64L shl 20)
        while (paintUndo()) Unit
        assertTrue("older changes than the history remain", paintDisplay().triangleCount > 0)
        assertTrue(paintState()!!.modified)
        endPainting(false)
    }

    @Test
    fun theHistoryKeepsToItsMemoryLimit() {
        // A small limit (a test hook of slicy_cli) that a few strokes reach. The sphere (radius 30, in the middle of
        // the plate) has small facets, so that strokes in different places make steps of about the same size.
        val sphere = File(work, "sphere5-history.stl")
        writeSphere(sphere, 5, 30.0)
        val limit = 2000L
        val strokes = (0 until 12).flatMap { i ->
            val target = down(165.0 + (i % 6) * 4.0, 155.0 + (i / 6) * 8.0)
            listOf("stroke", "0", "circle", "1.2", "${1 + i % 2}", ray(target), "paint-state")
        }
        val output = runCli(
            "printer", PRINTER, "filaments", FILAMENTS, "add", sphere.path,
            "paint-history-limit", "$limit", "paint", "0", "color", *strokes.toTypedArray(),
            // one step larger than the limit on its own: it is kept, all older ones go
            "stroke", "0", "sphere", "8", "2", ray(down(175.0, 160.0)), "paint-state",
            *Array(20) { "paint-undo" }, "paint-state", "hover", "0", ray(down(165.0, 155.0)),
        )
        val states = output.filter { it.startsWith("{\"can_redo\"") }.map { PaintSessionInfo.parse(it)!! }
        assertEquals(15, states.size)
        val small = states.subList(1, 13)
        for (state in small) assertTrue("${state.historyBytes} bytes in ${state.undoSteps} steps", state.historyBytes <= limit || state.undoSteps == 1)
        assertTrue("steps were dropped: ${small.map { it.undoSteps }}", small.last().undoSteps in 2..11)
        assertTrue(small.last().historyBytes > limit / 2)
        val large = states[13]
        assertEquals(1, large.undoSteps)
        assertTrue(large.historyBytes > limit)
        val undone = states[14]
        assertEquals(0, undone.undoSteps)
        assertEquals(1, undone.redoSteps)
        assertTrue("the dropped steps stay applied", undone.modified)
        val hover = parseObject(output.last { it.startsWith("{\"hit\"") })
        assertEquals("the first stroke cannot be undone anymore", 1, hover.int("state"))
    }

    @Test
    fun undoAndModifiedFollowWhatTheOpenStrokeChanged(): Unit = engine {
        addCube()
        val brush = Brush(PaintTool.CIRCLE, 2.0, 2)
        beginPainting(0, PaintKind.COLOR)
        stroke(brush, down(175.0, 160.0))
        assertTrue(endPainting(true))
        var info = beginPainting(0, PaintKind.COLOR)
        assertFalse(info.canUndo)
        assertFalse(info.modified)
        // brushing over paint of the same filament changes nothing: no undo, not modified, while the stroke is open too
        assertFalse(paintStroke(0, down(175.0, 160.0), brush, start = true).changed)
        info = paintState()!!
        assertTrue(info.stroke)
        assertFalse(info.canUndo)
        assertFalse(info.modified)
        // the first sample that changes something counts at once
        assertTrue(paintStroke(0, down(168.0, 155.0), brush).changed)
        info = paintState()!!
        assertTrue(info.canUndo)
        assertTrue(info.modified)
        assertEquals(0, info.undoSteps)
        assertTrue(endStroke())
        info = paintState()!!
        assertTrue(info.canUndo)
        assertFalse(info.stroke)
        assertEquals(1, info.undoSteps)
        // after an undo, redo stays possible until the open stroke changes something
        assertTrue(paintUndo())
        assertTrue(paintState()!!.canRedo)
        assertFalse(paintStroke(0, down(175.0, 160.0), brush, start = true).changed)
        info = paintState()!!
        assertTrue(info.canRedo)
        assertFalse(info.canUndo)
        assertFalse(info.modified)
        assertTrue(paintStroke(0, down(181.0, 165.0), brush).changed)
        assertFalse(paintState()!!.canRedo)
        assertTrue(endStroke())
        assertEquals(0, paintState()!!.redoSteps)
        endPainting(false)
    }

    @Test
    fun clearRemovesEverythingOfTheKindAndCanBeUndone(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.SUPPORT)
        stroke(Brush(PaintTool.CIRCLE, 2.0, PaintState.ENFORCER), down(170.0, 160.0))
        stroke(Brush(PaintTool.CIRCLE, 2.0, PaintState.BLOCKER), down(180.0, 160.0))
        assertTrue(endPainting(true))
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(175.0, 165.0))
        assertTrue(endPainting(true))
        beginPainting(0, PaintKind.SUPPORT)
        val before = signature(paintDisplay())
        assertTrue(paintClear())
        assertEquals(0, paintDisplay().triangleCount)
        assertFalse(paintClear())
        assertTrue(paintUndo())
        assertEquals(before, signature(paintDisplay()))
        assertTrue(paintRedo())
        assertTrue(endPainting(true))
        val stored = objectPaint(0)
        assertEquals(0.0, area(stored, PaintState.ENFORCER, PaintKind.SUPPORT) + area(stored, PaintState.BLOCKER, PaintKind.SUPPORT), 0.0)
        assertTrue("the colours stay", area(stored, 2, PaintKind.COLOR) > 10.0)
        val obj = scene().objects[0]
        assertFalse(obj.paint.support)
        assertTrue(obj.paint.color)
    }

    // --- session ---

    @Test
    fun cancelLeavesTheObjectAsItWas(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(175.0, 160.0))
        assertTrue(endPainting(true))
        val stored = signature(objectPaint(0))
        val meshBefore = meshAreas(objectMesh(0))
        beginPainting(0, PaintKind.COLOR)
        paintClear()
        stroke(Brush(PaintTool.SPHERE, 5.0, 1), down(172.0, 158.0))
        assertFalse("cancel reports no change", endPainting(false))
        assertEquals(stored, signature(objectPaint(0)))
        assertEquals(meshBefore, meshAreas(objectMesh(0)))
        assertNull(paintState())
        assertNull(scene().paintSession)
        // an apply without changes is no change either
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(175.0, 160.0))
        assertFalse(endPainting(true))
        assertFalse(endPainting(true))
    }

    @Test
    fun appliedPaintIsInTheObjectAndTheNextSession(): Unit = engine {
        addCube()
        assertEquals(PaintKinds.NONE, scene().objects[0].paint)
        beginPainting(0, PaintKind.COLOR)
        assertEquals(PaintSessionRef(0, PaintKind.COLOR), scene().paintSession)
        stroke(Brush(PaintTool.CIRCLE, 2.5, 2), down(170.0, 160.0), down(180.0, 160.0))
        val shown = signature(paintDisplay())
        assertTrue(endPainting(true))
        val obj = scene().objects[0]
        assertTrue(obj.painted)
        assertEquals(PaintKinds(color = true), obj.paint)
        assertEquals(PaintKinds(color = true), obj.parts[0].paint)
        assertEquals(listOf(1, 2), obj.filaments.sorted())
        assertEquals(shown, signature(objectPaint(0, PaintKind.COLOR)))
        val info = beginPainting(0, PaintKind.COLOR)
        assertFalse(info.canUndo)
        assertEquals(shown, signature(paintDisplay(0)))
        endPainting(false)
        // support and seam paint next to the colours
        beginPainting(0, PaintKind.SEAM)
        assertEquals(0, paintDisplay().triangleCount)
        stroke(Brush(PaintTool.SPHERE, 1.0, PaintState.BLOCKER), down(166.0, 151.0))
        assertTrue(endPainting(true))
        assertEquals(PaintKinds(color = true, seam = true), scene().objects[0].paint)
    }

    @Test
    fun theDisplayMeshMatchesTheColours(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 3.0, 2), down(175.0, 160.0))
        stroke(Brush(PaintTool.SPHERE, 2.0, 2), down(184.5, 151.0))
        val painted = area(paintDisplay(), 2)
        // during a colour session the display mesh of the object comes without colours
        val plain = objectMesh(0)
        assertEquals(1, plain.partCount)
        assertEquals(2400.0, meshAreas(plain)[1]!!, 1e-2)
        assertTrue(endPainting(true))
        val areas = meshAreas(objectMesh(0))
        assertEquals(painted, areas[2]!!, 1e-3)
        assertEquals(2400.0 - painted, areas[1]!!, 1e-2)
        assertEquals(painted, area(objectPaint(0), 2), 1e-3)
    }

    @Test
    fun aSessionRefusesWhatWouldTakeItsObjectAway(): Unit = engine {
        addCube()
        fun expectRefusal(block: () -> Unit) {
            try {
                block()
                fail("not refused")
            } catch (e: EngineException) {
                assertEquals(EngineException.PAINT_SESSION, e.code)
            }
        }
        expectRefusal { paintUndo() }
        expectRefusal { paintHover(0, down(175.0, 160.0)) }
        assertFalse("ending without a session does nothing", endPainting(true))
        beginPainting(0, PaintKind.COLOR)
        expectRefusal { beginPainting(0, PaintKind.SUPPORT) }
        expectRefusal { clearScene() }
        expectRefusal { removeObject(0) }
        expectRefusal { slice(File(work, "refused.gcode.3mf")) }
        expectRefusal { setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 1))) }
        // an empty list is a mistake of its own, whatever the session
        try {
            setFilaments(emptyList())
            fail("no filaments")
        } catch (e: EngineException) {
            assertEquals(EngineException.ERROR, e.code)
        }
        // allowed: the same number of filaments or more, settings, copies, other objects, moving
        setFilaments(listOf(FilamentChoice(PLA, "#00AE42", 1), FilamentChoice(PLA, "#0000FF", 2), FilamentChoice(PLA, "#FFFFFF", 1)))
        assertEquals(3, paintState()!!.maxState)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 3), down(175.0, 160.0))
        setSetting(EngineSession.SCOPE_PROCESS, "sparse_infill_density", "25%")
        setInstanceCount(0, 2)
        openFile(model("cube20.stl"))
        importPending()
        assertEquals(2, scene().objects.size)
        rotateObject(1, 2, PI / 6)
        arrange()
        try {
            paintStroke(0, down(175.0, 160.0), Brush(PaintTool.CIRCLE, 2.0, 4))
            fail("state 4 with 3 filaments")
        } catch (e: EngineException) {
            assertEquals(EngineException.ERROR, e.code)
        }
        endStroke()
        try {
            paintStroke(0, down(175.0, 160.0), Brush(PaintTool.CIRCLE, 0.01, 1))
            fail("radius too small")
        } catch (e: EngineException) {
            assertEquals(EngineException.ERROR, e.code)
        }
        // the largest brush of the desktop is the largest the engine takes
        assertEquals(Brush.RADIUS_MAX, paintState()!!.radiusMax, 0.0)
        paintStroke(0, down(175.0, 160.0), Brush(PaintTool.SPHERE, Brush.RADIUS_MAX, 1), start = true)
        endStroke()
        try {
            paintStroke(0, down(175.0, 160.0), Brush(PaintTool.CIRCLE, 8.5, 1))
            fail("radius too large")
        } catch (e: EngineException) {
            assertEquals(EngineException.ERROR, e.code)
        }
        assertNotNull(paintState())
        assertTrue(endPainting(true))
        assertTrue(scene().objects[0].paint.color)
        // after the session everything works again
        removeObject(1)
        clearScene()
    }

    @Test
    fun aSessionWhoseObjectIsGoneEndsAtTheNextPaintingCall() {
        // No call of the API takes the object away during a session; a test hook of slicy_cli does, as a call that
        // forgot to refuse would. Another object takes its place in the list (and maybe in memory).
        val project = File(work, "gone.3mf")
        val cube = model("cube20.stl").path
        val output = runCli(
            "--keep-going", "printer", PRINTER, "filaments", FILAMENTS,
            "add", cube, "paint", "0", "color", "stroke", "0", "circle", "3", "2", ray(down(175.0, 160.0)), "paint-apply",
            "save-project", project.path,
            "add", cube, "paint", "0", "color", "drop-object", "0", "add", project.path,
            "scene", "mesh", "1", "paint-state", "paint-state", "paint", "1", "support", "paint-cancel",
        )
        val scene = Scene.parse(output.single { it.contains("\"objects\"") })
        assertNull("the scene names no session", scene.paintSession)
        assertEquals(2, scene.objects.size)
        assertTrue(scene.objects[1].paint.color)
        // the new object's colours are not hidden as those of a colour session would be
        val mesh = output.single { it.startsWith("{\"vertices\"") }
        assertTrue(mesh, "\"filament\":2" in mesh)
        // the next painting call reports the closed session, the one after finds none
        val error = output.indexOf("{\"error\":\"paint_session\"}")
        assertTrue(output.joinToString("\n"), error >= 0)
        assertEquals("null", output[error + 1])
        assertEquals(1, output.count { it.startsWith("{\"error\"") })
        // and a new session can begin
        val next = PaintSessionInfo.parse(output.last { it.startsWith("{\"can_redo\"") })!!
        assertEquals(PaintKind.SUPPORT, next.kind)
        assertEquals(1, next.objectIndex)
    }

    @Test
    fun coloursAboveTheFilamentCountShowAsTheLastFilament(): Unit = engine {
        val three = listOf(FilamentChoice(PLA, "#00AE42", 1), FilamentChoice(PLA, "#FF0000", 2), FilamentChoice(PLA, "#0000FF", 1))
        setFilaments(three)
        addCube()
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 3.0, 3), down(175.0, 160.0))
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(168.0, 155.0))
        val painted = paintDisplay()
        val third = area(painted, 3)
        val second = area(painted, 2)
        assertTrue(third > 20.0 && second > 10.0)
        assertTrue(endPainting(true))
        // filament 3 goes away outside a session: its paint keeps state 3 and is shown as filament 2, everywhere
        setFilaments(three.take(2))
        val stored = objectPaint(0, PaintKind.COLOR)
        assertTrue((0 until stored.rangeCount).all { stored.rangeState(it) in 1..2 })
        assertEquals(second + third, area(stored, 2), 1e-3)
        val mesh = meshAreas(objectMesh(0))
        assertEquals(second + third, mesh[2]!!, 1e-3)
        assertNull(mesh[3])
        val info = beginPainting(0, PaintKind.COLOR)
        assertEquals(2, info.maxState)
        val shown = paintDisplay(0)
        assertTrue((0 until shown.rangeCount).all { shown.rangeState(it) in 1..2 })
        assertEquals(signature(stored), signature(shown))
        assertEquals(2, paintHover(0, down(175.0, 160.0)).state)
        // with a third filament again, the paint is filament 3 again; the revision says that the display changed
        setFilaments(three)
        val state = paintState()!!
        assertEquals(3, state.maxState)
        assertTrue(state.revision > shown.revision)
        val again = paintDisplay(shown.revision)
        assertTrue(again.full)
        assertEquals(third, area(again, 3), 1e-3)
        assertEquals(second, area(again, 2), 1e-3)
        assertEquals(3, paintHover(0, down(175.0, 160.0)).state)
        endPainting(false)
    }

    @Test
    fun aSessionSurvivesPrinterChangesAndMovesOfItsObject(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(175.0, 160.0))
        val first = paintDisplay()
        selectPrinter("Bambu Lab A1 mini 0.4 nozzle")
        val copy = scene().objects[0].instances[0]
        val p = transform(copy.matrix, Vec3(0.0, 0.0, 10.0))
        assertEquals(2, paintHover(0, down(p.x, p.y)).state)
        // the copy moved, the object coordinates did not: nothing to resend
        var again = paintDisplay(first.revision)
        assertFalse(again.full)
        assertEquals(0, again.chunkCount)
        // turning the copies does not change the object coordinates either
        rotateObject(0, 0, PI / 2)
        again = paintDisplay(first.revision)
        assertFalse(again.full)
        assertEquals(0, again.chunkCount)
        assertEquals(first.revision, again.revision)
        assertTrue(endPainting(true))
        selectPrinter(PRINTER)
        assertEquals(totalArea(first), area(objectPaint(0), 2), 1e-3)
    }

    @Test
    fun autoOrientationResendsTheTurnedPaint(): Unit = engine {
        // a flat box tilted by 35 degrees: auto orientation lays it onto its large face by turning its part
        val box = File(work, "tilted-box.stl")
        writeStl(box, boxTriangles(30.0, 20.0, 6.0, 35.0 * PI / 180))
        openFile(box)
        importPending()
        val obj = scene().objects[0]
        beginPainting(0, PaintKind.COLOR)
        val center = transform(obj.instances[0].matrix, Vec3(0.0, 0.0, 0.0))
        assertTrue(stroke(Brush(PaintTool.CIRCLE, 3.0, 2), down(center.x, center.y)).changed)
        val first = paintDisplay(0)
        // the circle seen from above meets the tilted face in an ellipse
        val ellipse = PI * 9 / cos(35.0 * PI / 180)
        assertTrue("ellipse ${totalArea(first)} of $ellipse", totalArea(first) > 0.85 * ellipse && totalArea(first) <= ellipse + EPS)
        autoOrient(0)
        // turning the part is new display data, and the revision says so
        val state = paintState()!!
        assertTrue("revision ${state.revision} after ${first.revision}", state.revision > first.revision)
        val turned = paintDisplay(first.revision)
        assertTrue("the part was turned: everything is sent anew", turned.full)
        assertEquals(state.revision, turned.revision)
        // the answer depends on `since` only: the same question gets the same answer, the new revision gets nothing
        val asked = paintDisplay(first.revision)
        assertTrue(asked.full)
        assertEquals(signature(turned), signature(asked))
        val none = paintDisplay(turned.revision)
        assertFalse(none.full)
        assertEquals(0, none.chunkCount)
        assertEquals(totalArea(first), totalArea(turned), 1e-3)
        assertNotEquals(signature(first), signature(turned))
        // the display data stays in the coordinates of the object mesh
        val mesh = objectMesh(0)
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (i in 2 until mesh.positions.size step 3) {
            low = minOf(low, mesh.positions[i])
            high = maxOf(high, mesh.positions[i])
        }
        assertEquals("lies flat", 6.0, (high - low).toDouble(), 1e-3)
        for (i in 2 until turned.positions.size step 3) assertTrue(turned.positions[i] >= low - 1e-3 && turned.positions[i] <= high + 1e-3)
        assertTrue(endPainting(true))
        assertEquals(signature(turned), signature(objectPaint(0, PaintKind.COLOR)))
    }

    @Test
    fun displayUpdatesOnlyCarryChangedChunks(): Unit = engine {
        val sphere = File(work, "sphere5.stl")
        writeSphere(sphere, 5, 30.0)
        openFile(sphere)
        importPending()
        val obj = scene().objects[0]
        assertEquals(20480L, obj.triangles)
        val info = beginPainting(0, PaintKind.COLOR)
        assertEquals(10, info.chunks)
        val mirror = DisplayMirror()
        mirror.apply(paintDisplay(0))
        assertEquals(0, mirror.signature().size)
        val top = transform(obj.instances[0].matrix, Vec3(0.0, 0.0, 30.0))
        val brushes = listOf(Brush(PaintTool.CIRCLE, 3.0, 2), Brush(PaintTool.SPHERE, 2.0, 1), Brush(PaintTool.TRIANGLE, 0.0, 2))
        for ((i, brush) in brushes.withIndex()) {
            val hit = stroke(brush, down(top.x - 10 + 5 * i, top.y), down(top.x - 6 + 5 * i, top.y + 3))
            assertTrue(hit.changed)
            val update = paintDisplay(mirror.revision)
            assertFalse(update.full)
            assertTrue("a stroke resends few chunks: ${update.chunkCount}", update.chunkCount in 1..4)
            mirror.apply(update)
            assertEquals(signature(paintDisplay(0)), mirror.signature())
        }
        assertTrue(paintUndo())
        mirror.apply(paintDisplay(mirror.revision))
        assertEquals(signature(paintDisplay(0)), mirror.signature())
        assertTrue(paintClear())
        mirror.apply(paintDisplay(mirror.revision))
        assertEquals(0, mirror.signature().size)
        assertTrue(paintUndo())
        val update = paintDisplay(mirror.revision)
        assertFalse(update.full)
        mirror.apply(update)
        assertEquals(signature(paintDisplay(0)), mirror.signature())
        // nothing changed: an empty update
        val none = paintDisplay(mirror.revision)
        assertFalse(none.full)
        assertEquals(0, none.chunkCount)
        // a revision of an earlier session means everything
        val revision = mirror.revision
        endPainting(true)
        beginPainting(0, PaintKind.COLOR)
        val next = paintDisplay(revision)
        assertTrue(next.full)
        assertEquals(mirror.signature(), signature(next))
        endPainting(false)
    }

    // --- persistence ---

    @Test
    fun paintSurvivesAProjectFile() {
        val project = File(work, "painted.3mf")
        val color = listOf(down(170.0, 160.0), down(180.0, 162.0))
        val support = towards(Vec3(185.0, 160.0, 5.0), Vec3(-1.0, 0.0, 0.0))
        val seam = down(178.0, 152.0)
        // the same strokes with the command line tool, which saves the project the way Bambu Studio does
        val output = runCli(
            "printer", PRINTER,
            "filaments", FILAMENTS,
            "add", model("cube20.stl").path,
            "paint", "0", "color", "stroke", "0", "circle", "2.5", "2", ray(color[0]), ray(color[1]), "paint-apply",
            "paint", "0", "support", "stroke", "0", "sphere", "3", "1", ray(support), "paint-apply",
            "paint", "0", "seam", "stroke", "0", "triangle", "0", "2", ray(seam), "paint-apply",
            "object-paint", "0", "save-project", project.path,
        )
        val stats = output.last { it.startsWith("{\"revision\"") }
        assertTrue(project.length() > 0)

        // the file carries the paint the way Bambu Studio writes it
        ZipFile(project).use { zip ->
            val models = zip.entries().toList().filter { it.name.endsWith(".model") }
                .joinToString("\n") { zip.getInputStream(it).bufferedReader().readText() }
            for (attribute in listOf("paint_color=", "paint_supports=", "paint_seam=")) assertTrue("$attribute in the project", attribute in models)
        }

        engine {
            // read back
            openFile(project)
            val scene = importPending()
            assertEquals(1, scene.objects.size)
            assertEquals(PaintKinds(color = true, support = true, seam = true), scene.objects[0].paint)
            val imported = objectPaint(0)
            for (kind in PaintKind.entries) assertTrue("$kind painted", areas(imported).keys.any { it.first == kind.id })
            // the same strokes here, on a cube in the same place
            clearScene()
            addCube()
            beginPainting(0, PaintKind.COLOR)
            stroke(Brush(PaintTool.CIRCLE, 2.5, 2), *color.toTypedArray())
            assertTrue(endPainting(true))
            beginPainting(0, PaintKind.SUPPORT)
            stroke(Brush(PaintTool.SPHERE, 3.0, PaintState.ENFORCER), support)
            assertTrue(endPainting(true))
            beginPainting(0, PaintKind.SEAM)
            stroke(Brush(PaintTool.TRIANGLE, 0.0, PaintState.BLOCKER), seam)
            assertTrue(endPainting(true))
            val here = objectPaint(0)
            assertEquals(signature(here), signature(imported))
            // and what the tool reported before saving
            val counts = HashMap<Pair<Int, Int>, Int>()
            for (r in 0 until here.rangeCount) {
                val key = here.rangeKind(r) to here.rangeState(r)
                counts[key] = (counts[key] ?: 0) + here.rangeIndexCount(r) / 3
            }
            assertEquals(3, counts.size)
            for ((key, count) in counts) {
                val entry = "{\"kind\":${key.first},\"state\":${key.second},\"triangles\":$count,"
                assertTrue("$entry in $stats", entry in stats)
            }
        }
    }

    @Test
    fun paintSurvivesPrinterChangesCopiesAndTransformations(): Unit = engine {
        addCube()
        beginPainting(0, PaintKind.COLOR)
        stroke(Brush(PaintTool.CIRCLE, 2.0, 2), down(171.0, 158.0), down(179.0, 163.0))
        endPainting(true)
        beginPainting(0, PaintKind.SUPPORT)
        stroke(Brush(PaintTool.SPHERE, 2.0, PaintState.BLOCKER), down(184.0, 151.0))
        endPainting(true)
        val stored = signature(objectPaint(0))
        for (printer in listOf("Bambu Lab A1 mini 0.4 nozzle", "Bambu Lab X1 Carbon 0.4 nozzle", PRINTER)) {
            selectPrinter(printer)
            assertEquals("after $printer", stored, signature(objectPaint(0)))
            assertEquals(PaintKinds(color = true, support = true), scene().objects[0].paint)
        }
        setInstanceCount(0, 3)
        setInstanceTransform(0, 2, Vec3(80.0, 80.0, 20.0), Vec3(0.3, 0.2, 1.0), Vec3(2.0, 2.0, 2.0))
        rotateObject(0, 1, PI / 3)
        dropToBed(0)
        assertEquals(stored, signature(objectPaint(0)))
        // the copies show it where it belongs
        val copy = scene().objects[0].instances[1]
        beginPainting(0, PaintKind.COLOR)
        val center = transform(copy.matrix, Vec3(0.0, 0.0, 0.0))
        val target = transform(copy.matrix, Vec3(-4.0, -2.0, 10.0))
        val hit = paintHover(1, towards(target, Vec3(center.x - target.x, center.y - target.y, center.z - target.z)))
        assertTrue(hit.hit)
        assertEquals(2, hit.state)
        endPainting(false)
    }

    // --- large meshes ---

    @Test
    fun aMillionTrianglesStayResponsive() {
        val sphere = File(work, "sphere8.stl")
        writeSphere(sphere, 8, 50.0)
        fun note(line: String) = println("[paint timing] $line")
        engine {
            var t0 = System.nanoTime()
            openFile(sphere)
            val obj = importPending().objects[0]
            note("import of ${obj.triangles} triangles: %.0f ms".format(ms(System.nanoTime() - t0)))
            assertEquals(1310720L, obj.triangles)
            t0 = System.nanoTime()
            val info = beginPainting(0, PaintKind.COLOR)
            note("begin: %.0f ms, %d chunks".format(ms(System.nanoTime() - t0), info.chunks))
            val top = transform(obj.instances[0].matrix, Vec3(0.0, 0.0, 50.0))

            // hover
            val rays = (0 until 400).map { i -> down(top.x - 40 + (i % 20) * 4.0, top.y - 40 + (i / 20) * 4.0) }
            t0 = System.nanoTime()
            var hits = 0
            for (ray in rays) if (paintHover(0, ray).hit) hits++
            val hover = ms(System.nanoTime() - t0) / rays.size
            note("hover: %.3f ms per call (%d of %d rays hit)".format(hover, hits, rays.size))
            assertTrue(hits > 300)

            // strokes: samples 1 mm apart, and fast ones 10 mm apart
            for ((name, step) in listOf("slow" to 1.0, "fast" to 10.0)) {
                for (brush in listOf(Brush(PaintTool.CIRCLE, 2.0, 2), Brush(PaintTool.SPHERE, 2.0, 1), Brush(PaintTool.TRIANGLE, 0.0, 2))) {
                    val samples = 30
                    val times = ArrayList<Double>()
                    val y = top.y - 30 + 10 * brush.tool.id + (if (name == "fast") 5 else 0)
                    for (i in 0 until samples) {
                        val x = top.x - 30 + (i * step) % 60
                        val t = System.nanoTime()
                        paintStroke(0, down(x, y), brush)
                        times += ms(System.nanoTime() - t)
                    }
                    val t = System.nanoTime()
                    endStroke()
                    val end = ms(System.nanoTime() - t)
                    val before = paintDisplay(0).revision
                    val t2 = System.nanoTime()
                    paintStroke(0, down(top.x + 35, y), brush)
                    endStroke()
                    val update = paintDisplay(before)
                    val incremental = ms(System.nanoTime() - t2)
                    note(
                        "stroke %s %s r=%.1f: %.2f ms per sample (max %.2f), end %.2f ms; one more sample + incremental display: %.2f ms, %d chunks, %d triangles"
                            .format(name, brush.tool, brush.radius, times.average(), times.max(), end, incremental, update.chunkCount, update.triangleCount),
                    )
                    assertTrue("sample time ${times.average()} ms", times.average() < 250.0)
                }
            }
            // the largest brush as an app sends it: the samples of a frame (4, 1 mm apart) in one call, then the update
            for (brush in listOf(Brush(PaintTool.CIRCLE, Brush.RADIUS_MAX, 1), Brush(PaintTool.SPHERE, Brush.RADIUS_MAX, 2))) {
                val calls = ArrayList<Double>()
                var shown = paintDisplay(0).revision
                val y = top.y + 20 + 10 * brush.tool.id
                for (call in 0 until 15) {
                    val samples = (0 until 4).map { k -> down(top.x - 30 + call * 4.0 + k, y) }
                    val t = System.nanoTime()
                    val hit = paintStroke(0, samples, brush, start = call == 0)
                    shown = paintDisplay(shown).revision
                    calls += ms(System.nanoTime() - t)
                    assertTrue(hit.hit)
                }
                val t = System.nanoTime()
                assertTrue(endStroke())
                val end = ms(System.nanoTime() - t)
                val sorted = calls.sorted()
                note(
                    "stroke %s r=%.0f, 4 samples per call with the display update: median %.1f ms, p90 %.1f ms, max %.1f ms, end %.1f ms"
                        .format(brush.tool, brush.radius, sorted[sorted.size / 2], sorted[sorted.size * 9 / 10], sorted.last(), end),
                )
                assertTrue("call time ${sorted[sorted.size / 2]} ms", sorted[sorted.size / 2] < 250.0)
            }
            val history = paintState()!!
            note("history: %d undo steps, %.2f MB".format(history.undoSteps, history.historyBytes / 1048576.0))
            t0 = System.nanoTime()
            val full = paintDisplay(0)
            note("full display: %.1f ms, %d triangles, %d chunks".format(ms(System.nanoTime() - t0), full.triangleCount, full.chunkCount))
            t0 = System.nanoTime()
            assertTrue(paintUndo())
            note("undo of a stroke: %.1f ms".format(ms(System.nanoTime() - t0)))
            t0 = System.nanoTime()
            assertTrue(endPainting(true))
            note("apply: %.0f ms".format(ms(System.nanoTime() - t0)))
            t0 = System.nanoTime()
            val stored = objectPaint(0, PaintKind.COLOR)
            note("object paint: %.0f ms, %d triangles".format(ms(System.nanoTime() - t0), stored.triangleCount))
            t0 = System.nanoTime()
            val mesh = objectMesh(0)
            note("object mesh with colours: %.0f ms, %d parts".format(ms(System.nanoTime() - t0), mesh.partCount))
            assertTrue(hover < 20.0)
        }
        sphere.delete()
    }
}
