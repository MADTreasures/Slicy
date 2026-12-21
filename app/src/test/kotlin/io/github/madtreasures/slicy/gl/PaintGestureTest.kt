package io.github.madtreasures.slicy.gl

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray as PaintRay
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class PaintGestureTest {
    @Test
    fun aRayThroughTheOffsetCursorMeetsTheProjectedPointInPlateCoordinates() {
        for ((width, height) in listOf(500 to 760, 1500 to 640, 820 to 820)) {
            for (density in listOf(1f, 2.625f, 4f)) {
                for ((yaw, pitch) in listOf(20f to 38f, 210f to -38f, 85f to 89f, 355f to 0f)) {
                    val view = Camera(100f, 130f, 25f, 240f, yaw, pitch)
                    for ((x, y, z) in listOf(Triple(90f, 130f, 12f), Triple(117f, 120f, 29f), Triple(100f, 130f, 25f))) {
                        // pixel() projects with the renderer's actual projection * view matrix.
                        val pixel = view.pixel(x, y, z, width, height)
                        val ray = view.paintRay(pixel[0], pixel[1] + 32f * density, width, height, density)
                        val dx = x - ray.origin.x
                        val dy = y - ray.origin.y
                        val dz = z - ray.origin.z
                        val distance = sqrt(dx * dx + dy * dy + dz * dz)
                        assertEquals(x.toDouble(), ray.origin.x + ray.direction.x * distance, 0.001)
                        assertEquals(y.toDouble(), ray.origin.y + ray.direction.y * distance, 0.001)
                        assertEquals(z.toDouble(), ray.origin.z + ray.direction.z * distance, 0.001)
                    }
                }
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class PaintGestureViewTest {
    private data class Batch(val rays: List<PaintRay>, val start: Boolean, val end: Boolean)

    private val received = ArrayList<Batch>()
    private val memory = CameraMemory()
    private lateinit var layout: FrameLayout
    private lateinit var view: PlateView
    private lateinit var input: RenderInput
    private var clock = 1000L
    private var down = clock

    @Before
    fun start() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        layout = FrameLayout(activity)
        activity.setContentView(layout)
        val copies = listOf(TestModels.Copy(TestModels.placed(10f, 20f)), TestModels.Copy(TestModels.placed(205f, 170f)))
        val (scene, meshes) = TestModels.scene(TestModels.h2dBed, listOf(TestModels.cube(40f) to copies))
        val session = checkNotNull(PaintSessionInfo.parse("""{"object":0,"kind":"color","max_state":2}"""))
        val paint = Painting(session, 1, Brush(PaintTool.CIRCLE, 1.0, 2), PaintSurface())
        input = RenderInput(scene, meshes, selectedObject = 0, selectedInstance = 1, paint = paint)
        show()
    }

    private fun show() {
        view = PlateView(layout.context, memory)
        view.onSelect = { _, _ -> error("Painting must not select another instance") }
        view.onMove = { _, _, _, _ -> error("Painting must not drag the object") }
        view.onPaint = { rays, start, end -> received.add(Batch(rays, start, end)) }
        view.setInput(input)
        layout.addView(view, FrameLayout.LayoutParams(600, 640))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun single(action: Int, x: Float = 300f, y: Float = 380f, history: List<Pair<Float, Float>> = emptyList()) {
        if (action == MotionEvent.ACTION_DOWN) down = clock
        val points = history + (x to y)
        val event = MotionEvent.obtain(down, clock, action, points.first().first, points.first().second, 0)
        for ((px, py) in points.drop(1)) {
            clock += 5
            event.addBatch(clock, px, py, 1f, 1f, 0)
        }
        assertTrue(view.dispatchTouchEvent(event))
        event.recycle()
        clock += 16
    }

    private fun two(action: Int, x1: Float, y1: Float, x2: Float, y2: Float) {
        val properties = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val points = arrayOf(x1 to y1, x2 to y2).map { (px, py) ->
            MotionEvent.PointerCoords().apply { x = px; y = py; pressure = 1f; size = 1f }
        }.toTypedArray()
        val flags = if (action == MotionEvent.ACTION_MOVE) action else action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val event = MotionEvent.obtain(down, clock, flags, 2, properties, points, 0, 0, 1f, 1f, 0, 0, 0x1002, 0)
        assertTrue(view.dispatchTouchEvent(event))
        event.recycle()
        clock += 16
    }

    @Test
    fun tapsDrawOneDotAndAStrokeCarriesAllBatchedSamplesInOrder() {
        val camera = view.shownCamera
        fun ray(x: Float) = camera.paintRay(x, 380f, 600, 640, 2f)
        single(MotionEvent.ACTION_DOWN)
        assertTrue(received.isEmpty())
        single(MotionEvent.ACTION_UP)
        assertEquals(Batch(listOf(ray(300f)), start = true, end = true), received.single())
        received.clear()
        single(MotionEvent.ACTION_DOWN, 240f)
        single(MotionEvent.ACTION_MOVE, 280f, history = listOf(250f to 380f, 270f to 380f))
        view.setInput(input)
        single(MotionEvent.ACTION_MOVE, 295f)
        single(MotionEvent.ACTION_UP, 308f)
        assertEquals(
            listOf(
                Batch(listOf(ray(240f), ray(250f), ray(270f), ray(280f)), start = true, end = false),
                Batch(listOf(ray(295f)), start = false, end = false),
                Batch(listOf(ray(308f)), start = false, end = true),
            ),
            received,
        )
        assertEquals(camera, view.shownCamera)
    }

    @Test
    fun twoFingersZoomTwistTiltAndPanWithoutStartingAStroke() {
        val original = view.shownCamera
        single(MotionEvent.ACTION_DOWN, 200f, 320f)
        two(MotionEvent.ACTION_POINTER_DOWN, 200f, 320f, 400f, 320f)
        two(MotionEvent.ACTION_MOVE, 100f, 320f, 500f, 320f)
        val zoomed = view.shownCamera
        assertEquals(original.distance / 2, zoomed.distance, 0.001f)
        two(MotionEvent.ACTION_MOVE, 100f, 110f, 500f, 110f)
        val below = view.shownCamera
        assertTrue(below.pitch < 0f)
        two(MotionEvent.ACTION_MOVE, 300f, 100f, 300f, 500f)
        val turned = view.shownCamera
        assertNotEquals(below.yaw, turned.yaw)
        two(MotionEvent.ACTION_MOVE, 330f, 140f, 330f, 540f)
        assertEquals(turned.pan(30f, 40f, 640), view.shownCamera)
        two(MotionEvent.ACTION_POINTER_UP, 330f, 140f, 330f, 540f)
        single(MotionEvent.ACTION_MOVE)
        single(MotionEvent.ACTION_UP)
        assertTrue(received.isEmpty())
        single(MotionEvent.ACTION_DOWN)
        single(MotionEvent.ACTION_UP)
        assertTrue(received.single().start && received.single().end)
    }

    @Test
    fun aSecondFingerCancelAndDetachmentCloseTheStrokeExactlyOnce() {
        single(MotionEvent.ACTION_DOWN)
        single(MotionEvent.ACTION_CANCEL)
        assertTrue(received.isEmpty())
        for (stop in listOf("pinch", "cancel", "detach")) {
            received.clear()
            single(MotionEvent.ACTION_DOWN)
            // (farther than the touch slop: the stroke has begun)
            single(MotionEvent.ACTION_MOVE, 340f)
            when (stop) {
                "pinch" -> {
                    two(MotionEvent.ACTION_POINTER_DOWN, 340f, 380f, 450f, 380f)
                    two(MotionEvent.ACTION_POINTER_UP, 340f, 380f, 450f, 380f)
                    single(MotionEvent.ACTION_UP)
                }
                "cancel" -> single(MotionEvent.ACTION_CANCEL)
                "detach" -> layout.removeView(view)
            }
            assertEquals(2, received.size)
            assertTrue(received.first().start)
            assertFalse(received.first().end)
            assertEquals(Batch(emptyList(), start = false, end = true), received.last())
        }
    }

    @Test
    fun aFingerThatHardlyMovedBeforeASecondOneLeavesNoPaint() {
        val original = view.shownCamera
        // the first finger of a pinch changes a little before the second one lands
        single(MotionEvent.ACTION_DOWN, 200f, 320f)
        single(MotionEvent.ACTION_MOVE, 202f, 320f)
        two(MotionEvent.ACTION_POINTER_DOWN, 202f, 320f, 402f, 320f)
        two(MotionEvent.ACTION_MOVE, 102f, 320f, 502f, 320f)
        two(MotionEvent.ACTION_POINTER_UP, 102f, 320f, 502f, 320f)
        single(MotionEvent.ACTION_UP, 102f, 320f)
        assertTrue(received.isEmpty())
        assertEquals(original.distance / 2, view.shownCamera.distance, 0.001f)
    }

    @Test
    fun aStrokeBeginsWithAllItsSamplesOnceItMovesFarEnoughHasWaitedOrLifts() {
        val camera = view.shownCamera
        fun ray(x: Float) = camera.paintRay(x, 380f, 600, 640, 2f)
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
        assertTrue("touch slop $slop", slop in 8f..40f)
        // farther than the touch slop: the samples that waited come first, in order
        single(MotionEvent.ACTION_DOWN, 300f)
        single(MotionEvent.ACTION_MOVE, 300f + slop / 2, history = listOf(300f + slop / 4 to 380f))
        assertTrue(received.isEmpty())
        single(MotionEvent.ACTION_MOVE, 310f + slop, history = listOf(300f + slop * 3 / 4 to 380f))
        single(MotionEvent.ACTION_UP, 320f + slop)
        assertEquals(
            listOf(
                Batch(
                    listOf(ray(300f), ray(300f + slop / 4), ray(300f + slop / 2), ray(300f + slop * 3 / 4), ray(310f + slop)),
                    start = true,
                    end = false,
                ),
                Batch(listOf(ray(320f + slop)), start = false, end = true),
            ),
            received,
        )
        // a slow finger: the stroke begins with its first move after the waiting time
        received.clear()
        single(MotionEvent.ACTION_DOWN, 300f)
        single(MotionEvent.ACTION_MOVE, 301f)
        clock += PAINT_START_MS
        single(MotionEvent.ACTION_MOVE, 302f)
        assertEquals(listOf(Batch(listOf(ray(300f), ray(301f), ray(302f)), start = true, end = false)), received)
        single(MotionEvent.ACTION_UP, 302f)
        // lifted before either: one stroke with all of its samples
        received.clear()
        single(MotionEvent.ACTION_DOWN, 300f)
        single(MotionEvent.ACTION_MOVE, 303f)
        single(MotionEvent.ACTION_UP, 305f)
        assertEquals(listOf(Batch(listOf(ray(300f), ray(303f), ray(305f)), start = true, end = true)), received)
        // a gesture taken away before it became a stroke leaves nothing
        received.clear()
        single(MotionEvent.ACTION_DOWN, 300f)
        single(MotionEvent.ACTION_MOVE, 303f)
        single(MotionEvent.ACTION_CANCEL, 303f)
        assertTrue(received.isEmpty())
        assertEquals(camera, view.shownCamera)
    }

    @Test
    fun theSelectedCopyIsFramedAndThePaintCameraSurvivesViewRecreation() {
        val framed = view.shownCamera
        val center = framed.pixel(225f, 190f, 20f, 600, 640)
        assertEquals(300f, center[0], 50f)
        assertEquals(320f, center[1], 50f)
        assertTrue(framed.distance < 250f)
        single(MotionEvent.ACTION_DOWN, 200f, 320f)
        two(MotionEvent.ACTION_POINTER_DOWN, 200f, 320f, 400f, 320f)
        two(MotionEvent.ACTION_MOVE, 120f, 320f, 480f, 320f)
        val chosen = view.shownCamera
        assertNotEquals(framed, chosen)
        layout.removeView(view)
        show()
        assertEquals(chosen, view.shownCamera)
        view.resetView()
        assertEquals(framed, view.shownCamera)
    }
}
