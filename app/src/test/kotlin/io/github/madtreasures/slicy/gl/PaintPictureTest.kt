package io.github.madtreasures.slicy.gl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.PaintEdit
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.core.ResourceInstaller
import io.github.madtreasures.slicy.core.editPainting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray as PaintRay
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.Vec3
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Feed the native engine's display deltas to one live GL renderer, then show the committed model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [RigGles20::class, RigGles30::class])
class PaintPictureTest {
    private val colors = intArrayOf(0xFFB0B0B0.toInt(), 0xFF2045FF.toInt(), 0xFFD420CC.toInt())
    private val size = 640
    private val radius = 2.4
    private lateinit var camera: Camera
    private lateinit var top: Vec3

    private fun <T> engine(block: EngineSession.() -> T): T = runBlocking { SlicerEngine.run(block) }

    @Test
    fun nativeStrokesUpdateOnlyTouchedChunksAndAllKindsRemainVisibleAfterApply() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        GlRig.assumeAvailable()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val resources = ResourceInstaller.install(app)
        val cube = File(app.cacheDir, "dense.stl").also { writeCube(it) }
        val instance = engine {
            initialize(resources, File(app.filesDir, "engine/data"), "en")
            val first = catalog().projectFilaments.first()
            setFilaments(colors.map { FilamentChoice(first.preset, "#%06X".format(it and 0xFFFFFF), first.extruder) })
            openFile(cube)
            importPending().objects.single().instances.single()
        }
        top = Vec3((instance.min.x + instance.max.x) / 2, (instance.min.y + instance.max.y) / 2, instance.max.z)
        camera = Camera(top.x.toFloat(), top.y.toFloat(), top.z.toFloat() - 12f, distance = 82f, yaw = 0f, pitch = 73f)
        GlRig.session(size, size) {
            val renderer = PlateRenderer().also {
                it.camera = this@PaintPictureTest.camera
                it.density = 2f
                it.onFailure = { message -> error(message) }
            }
            start(renderer)
            for (kind in listOf(PaintKind.COLOR, PaintKind.SUPPORT, PaintKind.SEAM)) {
                paintAndCheck(renderer, kind)
            }
        }
    }

    private fun GlSession.paintAndCheck(renderer: PlateRenderer, kind: PaintKind) {
        val session = engine { beginPainting(0, kind) }
        assertTrue(session.chunks > 1)
        val current = engine { scene() }
        val mesh = ObjectMesh(kind.id * 2L + 1, engine { objectMesh(0) })
        val first = Brush(PaintTool.CIRCLE, radius, if (kind == PaintKind.COLOR) 2 else PaintState.ENFORCER)
        val second = Brush(PaintTool.SPHERE, radius, if (kind == PaintKind.COLOR) 3 else PaintState.BLOCKER)
        var painting = Painting(session, 0, first, engine { PaintSurface().updated(paintDisplay()) })
        fun draw(edit: PaintEdit? = null): GlPicture {
            if (edit != null) painting = engine { editPainting(painting, edit) }
            renderer.input = RenderInput(current, listOf(mesh), colors, selectedObject = 0, paint = painting)
            return frame()
        }

        // Left and right halves occupy disjoint chunks. A stroke goes between its two
        // samples: even the middle, outside the radius of either sample, must be painted.
        fun stroke(side: Int, brush: Brush, end: Boolean): GlPicture {
            val rays = listOf(5.0, 11.0).map { x ->
                PaintRay(Vec3(top.x + side * x, top.y + row(kind), top.z + 40), Vec3(0.0, 0.0, -1.0))
            }
            painting = painting.copy(brush = brush)
            return draw(PaintEdit.Samples(rays, brush, start = true, end = end))
        }
        val bodyUploads = renderer.meshUploads + 1
        val plain = draw()
        assertEquals("one base mesh", bodyUploads, renderer.meshUploads)
        val before = renderer.paintUploads
        val ring = GlRig.keep(stroke(-1, first, end = false), "paint-gl-${kind.key}-cursor")
        val hit = checkNotNull(painting.cursor)
        assertTrue(hit.hit && hit.changed)
        assertTrue(renderer.paintCursorVisible)
        val left = painting.surface.chunks.keys.toSet()
        assertTrue(left.isNotEmpty())
        assertEquals(before + left.size, renderer.paintUploads)
        val one = draw(PaintEdit.Samples(emptyList(), first, start = false, end = true))
        assertFalse(renderer.paintCursorVisible)
        assertEquals("lifting the brush does not resend paint", before + left.size, renderer.paintUploads)
        assertRing(ring, one, hit.point)
        assertStripe(one, kind, -1)

        val both = GlRig.keep(stroke(1, second, end = true), "paint-gl-${kind.key}-both")
        assertTrue("the second stroke reached a new chunk", (painting.surface.chunks.keys - left).isNotEmpty())
        assertEquals("left chunks stayed on the GPU", before + painting.surface.chunks.size, renderer.paintUploads)
        assertStripe(both, kind, -1)
        assertStripe(both, kind, 1)
        assertEquals(2, painting.session.undoSteps)
        assertSamePicture("undo", one, draw(PaintEdit.Undo))
        assertSamePicture("redo", both, draw(PaintEdit.Redo))
        assertSamePicture("clear", plain, draw(PaintEdit.Clear))
        assertEquals(0, renderer.paintChunksHeld)
        assertSamePicture("undo clear", both, draw(PaintEdit.Undo))
        assertEquals("the object mesh stayed on the GPU", bodyUploads, renderer.meshUploads)

        // A new GL context must reconstruct every painted chunk even without a new stroke.
        loseContext()
        start(renderer)
        assertSamePicture("context loss", both, frame())
        assertEquals("rebuild the base mesh once", bodyUploads + 1, renderer.meshUploads)
        assertEquals(painting.surface.chunks.size, renderer.paintChunksHeld)

        // Filament colours are in the new mesh. Support and seam marks share an overlay.
        val applied = engine {
            assertTrue(endPainting(true))
            val marks = PaintSurface().updated(objectPaint(0), includeColors = false)
            val committed = ObjectMesh(mesh.id + 1, objectMesh(0), marks = marks)
            RenderInput(scene(), listOf(committed), colors)
        }
        renderer.input = applied
        val normal = GlRig.keep(frame(), "paint-gl-${kind.key}-applied")
        for (painted in PaintKind.entries.filter { it.id <= kind.id }) {
            assertStripe(normal, painted, -1)
            assertStripe(normal, painted, 1)
        }
    }

    private fun row(kind: PaintKind) = 9.0 - kind.id * 9.0

    /** Sample along the stroke, allowing for lighting but not holes in the overlay. */
    private fun assertStripe(picture: GlPicture, kind: PaintKind, side: Int) {
        val left = side < 0
        val expected = when (kind) {
            PaintKind.COLOR -> colors[if (left) 1 else 2]
            PaintKind.SUPPORT -> if (left) PaintColors.SUPPORT_ENFORCER else PaintColors.SUPPORT_BLOCKER
            PaintKind.SEAM -> if (left) PaintColors.SEAM_ENFORCER else PaintColors.SEAM_BLOCKER
        }
        val red = (expected shr 16) and 255
        val green = (expected shr 8) and 255
        val blue = expected and 255
        for (x in 5..11) {
            val point = camera.pixel((top.x + side * x).toFloat(), (top.y + row(kind)).toFloat(), top.z.toFloat(), size, size)
            val patch = picture.around(point[0], point[1], 6)
            val visible = patch.share { r, g, b -> abs(r - red) < 55 && abs(g - green) < 55 && abs(b - blue) < 55 }
            assertTrue("$kind at ${side * x}: ${patch.mean().toList()}, share $visible", visible > 0.95f)
        }
    }

    /** A ring at the projected brush radius, surrounding the hit without hiding its centre. */
    private fun assertRing(down: GlPicture, up: GlPicture, point: Vec3) {
        val centre = camera.pixel(point.x.toFloat(), point.y.toFloat(), point.z.toFloat(), size, size)
        val edge = camera.pixel((point.x + radius).toFloat(), point.y.toFloat(), point.z.toFloat(), size, size)
        val pixels = edge[0] - centre[0]
        assertSamePicture("centre", up.around(centre[0], centre[1], 6), down.around(centre[0], centre[1], 6))
        for (i in 0..7) {
            val angle = i * Math.PI / 4
            val x = centre[0] + pixels * cos(angle).toFloat()
            val y = centre[1] + pixels * sin(angle).toFloat()
            assertTrue("cursor at angle $i", down.around(x, y, 5).difference(up.around(x, y, 5)) > 0.15f)
        }
    }

    private fun assertSamePicture(step: String, expected: GlPicture, actual: GlPicture) {
        val changed = expected.difference(actual)
        assertTrue("$step changed $changed of the picture", changed < 0.0001f)
    }

    /** 32 mm cube in binary STL, each side divided into 32 x 32 squares (12,288 triangles). */
    private fun writeCube(file: File) {
        val side = 32
        val triangles = 12 * side * side
        val out = ByteBuffer.allocate(84 + triangles * 50).order(ByteOrder.LITTLE_ENDIAN)
        out.put(ByteArray(80)).putInt(triangles)
        for (axis in 0..2) for (face in listOf(0, side)) {
            // Swap the in-plane axes on the negative face to keep the winding outward.
            fun vertex(u: Int, v: Int) {
                val point = IntArray(3)
                point[axis] = face
                point[(axis + 1) % 3] = if (face == 0) v else u
                point[(axis + 2) % 3] = if (face == 0) u else v
                point.forEach { out.putFloat(it.toFloat()) }
            }
            for (u in 0 until side) for (v in 0 until side) {
                for (half in 0..1) {
                    repeat(3) { out.putFloat(0f) }
                    vertex(u, v)
                    vertex(u + 1, v + half)
                    vertex(u + 1 - half, v + 1)
                    out.putShort(0)
                }
            }
        }
        file.writeBytes(out.array())
    }
}
