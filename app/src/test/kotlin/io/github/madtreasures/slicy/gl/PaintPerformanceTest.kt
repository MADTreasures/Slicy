package io.github.madtreasures.slicy.gl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.PaintEdit
import io.github.madtreasures.slicy.core.PaintQueue
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.core.ResourceInstaller
import io.github.madtreasures.slicy.core.editPainting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.Vec3
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.lwjgl.opengles.GLES20
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A real stroke on a dense mesh. Timings are observations, never pass/fail limits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [RigGles20::class, RigGles30::class])
class PaintPerformanceTest {
    private fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

    @Test
    fun measureSingleAndCoalescedSamplesOnAMillionTriangles() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        GlRig.assumeAvailable()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val resources = ResourceInstaller.install(app)
        val file = File(app.cacheDir, "paint-sphere.stl").also { writeSphere(it) }
        val brush = Brush(PaintTool.CIRCLE, Brush.RADIUS_DEFAULT, PaintState.ENFORCER)
        var painting = engine {
            initialize(resources, File(app.filesDir, "engine/data"), "en")
            openFile(file)
            importPending()
            Painting(beginPainting(0, PaintKind.SUPPORT), 0, brush, PaintSurface().updated(paintDisplay()))
        }
        val scene = engine { scene() }
        val copy = scene.objects.single().instances.single()
        val mesh = ObjectMesh(1, engine { objectMesh(0) })
        val triangles = mesh.data.indices.size / 3
        assertEquals(1_310_720, triangles)
        val outline = MeshEdges.outline(mesh.data.positions, mesh.data.indices)
        val colors = intArrayOf(0xFFA0A8B0.toInt())
        fun input() = RenderInput(scene, listOf(mesh), colors, selectedObject = 0, paint = painting)

        GlRig.session(1080, 1080) {
            fun Vec3.xyz() = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())
            val middle = FloatArray(3) { (copy.min.xyz()[it] + copy.max.xyz()[it]) / 2 }
            val renderer = PlateRenderer().also {
                it.input = input()
                it.camera = Camera.frame(copy.min.xyz(), copy.max.xyz(), 1f, 0.68f, yaw = 20f, slope = 38f)
                    .pivotAt(middle[0], middle[1], middle[2])
                it.density = 3f
                it.outlines = mapOf(mesh.id to outline)
                it.onFailure = { message -> error(message) }
            }
            start(renderer)
            // frame() also checks GL errors and reads back every pixel. Do that outside
            // the measurements, and use glFinish in the timed frames to await completion.
            val plain = frame()
            assertEquals(1, renderer.meshUploads)
            val chunks = painting.session.chunks
            println("PAINT $description | ${width}x$height | $triangles triangles | $chunks chunks | radius ${brush.radius} mm")
            fun draw() {
                renderer.onDrawFrame(null)
                GLES20.glFinish()
            }
            fun unchanged(label: String) {
                val before = renderer.paintUploads
                val times = List(6) {
                    val start = System.nanoTime()
                    draw()
                    System.nanoTime() - start
                }
                assertEquals(before, renderer.paintUploads)
                report(label, times)
            }
            unchanged("unpainted frame")

            val queue = PaintQueue()
            fun stroke(samples: Int, batch: Int, y: Float) {
                val engineTimes = ArrayList<Long>()
                val frameTimes = ArrayList<Long>()
                val totalTimes = ArrayList<Long>()
                val before = renderer.paintUploads
                for (first in 0 until samples step batch) {
                    val previous = painting.surface
                    val uploads = renderer.paintUploads
                    val start = System.nanoTime()
                    for (i in first until first + batch) {
                        val x = width / 2f - 120f + 240f * i / (samples - 1)
                        val finger = height / 2f + y + PAINT_OFFSET_DP * renderer.density
                        val ray = renderer.camera.paintRay(x, finger, width, height, renderer.density)
                        queue.add(PaintEdit.Samples(listOf(ray), brush, start = i == 0, end = false))
                    }
                    painting = engine { editPainting(painting, queue.take()) }
                    val edited = System.nanoTime()
                    renderer.input = input()
                    draw()
                    val done = System.nanoTime()
                    engineTimes.add(edited - start)
                    frameTimes.add(done - edited)
                    totalTimes.add(done - start)

                    assertFalse(queue.hasEdits())
                    assertTrue(painting.cursor?.hit == true && renderer.paintCursorVisible)
                    val changed = painting.surface.chunks.count { (id, chunk) -> previous.chunks[id] !== chunk }
                    assertTrue("local brush changed $changed of $chunks chunks", changed in 1 until chunks)
                    assertEquals(changed, renderer.paintUploads - uploads)
                    assertEquals(painting.surface.chunks.size, renderer.paintChunksHeld)
                    assertEquals("the base mesh stays on the GPU", 1, renderer.meshUploads)
                }
                val label = "$samples samples, $batch per frame"
                report("$label, input + engine", engineTimes)
                report("$label, upload + frame", frameTimes)
                report("$label, round trip", totalTimes)
                println(
                    "PAINT $label | ${ms(totalTimes.sum().toDouble() / samples)} ms per sample (amortised) | " +
                        "${renderer.paintUploads - before} chunk uploads | ${renderer.paintChunksHeld} resident | ${renderer.meshUploads} mesh upload",
                )
            }

            // Warm up the native brush, paint buffers and cursor shader on a separate row.
            val warm = renderer.camera.paintRay(width / 2f, height / 2f - 64f + PAINT_OFFSET_DP * renderer.density, width, height, renderer.density)
            painting = engine { editPainting(painting, PaintEdit.Samples(listOf(warm), brush, start = true, end = false)) }
            renderer.input = input()
            draw()
            stroke(samples = 16, batch = 1, y = 0f)
            unchanged("painted frame with cursor")
            stroke(samples = 32, batch = 8, y = 64f)
            painting = engine { editPainting(painting, PaintEdit.Samples(emptyList(), brush, start = false, end = true)) }
            renderer.input = input()
            val painted = GlRig.keep(frame(), "paint-million")
            assertFalse(renderer.paintCursorVisible)
            assertEquals(1, renderer.meshUploads)
            assertTrue("the strokes are visible", painted.difference(plain) > 0.001f)
            unchanged("painted frame without cursor")
        }
        engine { endPainting(false) }
    }

    private fun ms(nanos: Double) = "%.3f".format(Locale.ROOT, nanos / 1e6)

    private fun report(label: String, times: List<Long>) {
        val sorted = times.sorted()
        val median = (sorted[(times.size - 1) / 2] + sorted[times.size / 2]) / 2.0
        val samples = times.joinToString(", ") { ms(it.toDouble()) }
        println("PAINT $label | median ${ms(median)} ms | mean ${ms(times.average())} ms | [$samples]")
    }

    /** Closed geodesic sphere, 80 mm across. Stream the binary STL in blocks. */
    private fun writeSphere(file: File) {
        val sphere = TestModels.sphere(8)
        val buffer = ByteBuffer.allocate(84 + 4096 * 50).order(ByteOrder.LITTLE_ENDIAN)
        file.outputStream().use { out ->
            fun flush() {
                out.write(buffer.array(), 0, buffer.position())
                buffer.clear()
            }
            buffer.put(ByteArray(80)).putInt(sphere.triangleCount)
            for (triangle in 0 until sphere.triangleCount) {
                if (buffer.remaining() < 50) flush()
                repeat(3) { buffer.putFloat(0f) }
                for (corner in 0..2) {
                    val start = sphere.indices[triangle * 3 + corner] * 3
                    for (axis in 0..2) buffer.putFloat(sphere.positions[start + axis] * 40f)
                }
                buffer.putShort(0)
            }
            flush()
        }
    }
}
