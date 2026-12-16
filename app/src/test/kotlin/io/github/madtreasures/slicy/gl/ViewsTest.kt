package io.github.madtreasures.slicy.gl

import android.app.Activity
import android.opengl.GLSurfaceView
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the two 3D views do with fingers, sizes and new content. No OpenGL is needed for that: the
 * views are asked for the renderer that would draw them (see [SnapshotSource]) and it is looked at.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi")
class ViewsTest {
    private lateinit var activity: Activity
    private lateinit var layout: FrameLayout
    private var time = 1000L

    @Before
    fun screen() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        layout = FrameLayout(activity)
        activity.setContentView(layout)
    }

    private fun show(view: View, width: Int = 600, height: Int = 640) {
        layout.addView(view, FrameLayout.LayoutParams(width, height))
        idle()
        assertEquals(width, view.width)
        assertEquals(height, view.height)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets the thread that prepares the views finish, and the views take what it made. */
    private fun settle() {
        awaitBackground()
        idle()
    }

    /** Lets the thread that prepares the views finish what it has, but does not let the views take it yet. */
    private fun awaitBackground() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(60, TimeUnit.SECONDS))
    }

    /** Keeps the thread that prepares the views busy until the returned latch is opened. */
    private fun holdBackground(): CountDownLatch {
        val gate = CountDownLatch(1)
        val holding = CountDownLatch(1)
        Background.run {
            holding.countDown()
            gate.await(60, TimeUnit.SECONDS)
        }
        assertTrue(holding.await(60, TimeUnit.SECONDS))
        return gate
    }

    // --- fingers --------------------------------------------------------------------------------

    private var downTime = 0L

    private fun touch(view: View, action: Int, vararg points: Pair<Float, Float>, pointer: Int = 0) {
        if (action == MotionEvent.ACTION_DOWN) downTime = time
        val properties = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(
            downTime, time, action or (pointer shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0,
        )
        assertTrue(view.dispatchTouchEvent(event))
        event.recycle()
    }

    private fun pass(millis: Long) {
        time += millis
        SystemClock.setCurrentTimeMillis(time)
    }

    private fun tap(view: View, x: Float, y: Float) {
        touch(view, MotionEvent.ACTION_DOWN, x to y)
        pass(40)
        touch(view, MotionEvent.ACTION_UP, x to y)
    }

    /** One finger down, along a line in steps, up. */
    private fun drag(view: View, fromX: Float, fromY: Float, toX: Float, toY: Float, steps: Int = 8, lift: Boolean = true) {
        touch(view, MotionEvent.ACTION_DOWN, fromX to fromY)
        for (i in 1..steps) {
            pass(16)
            touch(view, MotionEvent.ACTION_MOVE, (fromX + (toX - fromX) * i / steps) to (fromY + (toY - fromY) * i / steps))
        }
        if (lift) {
            pass(16)
            touch(view, MotionEvent.ACTION_UP, toX to toY)
        }
    }

    /** Two fingers that start and end at the given places. */
    private fun twoFingers(view: View, a0: Pair<Float, Float>, b0: Pair<Float, Float>, a1: Pair<Float, Float>, b1: Pair<Float, Float>, steps: Int = 8) {
        touch(view, MotionEvent.ACTION_DOWN, a0)
        pass(16)
        touch(view, MotionEvent.ACTION_POINTER_DOWN, a0, b0, pointer = 1)
        for (i in 1..steps) {
            pass(16)
            fun between(from: Pair<Float, Float>, to: Pair<Float, Float>) =
                (from.first + (to.first - from.first) * i / steps) to (from.second + (to.second - from.second) * i / steps)
            touch(view, MotionEvent.ACTION_MOVE, between(a0, a1), between(b0, b1))
        }
        pass(16)
        touch(view, MotionEvent.ACTION_POINTER_UP, a1, b1, pointer = 1)
        pass(16)
        // the finger that is left moves on: that must not make the picture jump
        touch(view, MotionEvent.ACTION_MOVE, (a1.first + 90f) to (a1.second + 70f))
        pass(16)
        touch(view, MotionEvent.ACTION_UP, (a1.first + 90f) to (a1.second + 70f))
    }

    // --- the view of a job ------------------------------------------------------------------------

    private val fox = TestModels.fox(3, faceted = true)

    private fun foxScene(x: Float = 128f) =
        JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(fox.positions, fox.indices, TestModels.placed(x, 128f, turn = -70f))))

    private fun twin(view: JobView) = view.snapshotRenderer() as JobRenderer

    /** Has the view note every scene that it works out (and whether with the edges of its bodies). */
    private fun watch(view: JobView): MutableList<Pair<JobScene, Boolean>> {
        val made = Collections.synchronizedList(ArrayList<Pair<JobScene, Boolean>>())
        view.geometryOf = { scene, wires ->
            made.add(scene to wires)
            JobGeometry(scene, wires)
        }
        return made
    }

    private fun framed(scene: JobScene, width: Int = 600, height: Int = 640): Camera {
        val geometry = JobGeometry(scene)
        val camera = JobView.framed(geometry, width, height)
        // all of the job, from the side that the view starts with
        val eye = Camera.frame(geometry.low, geometry.high, width.toFloat() / height, JobView.FILL).eye()
        for (axis in 0 until 3) assertEquals(eye[axis], camera.eye()[axis], 0.01f)
        return camera
    }

    @Test
    fun theViewOfAJobDrawsOnlyWhenAsked() {
        val view = JobView(activity)
        assertEquals(GLSurfaceView.RENDERMODE_WHEN_DIRTY, view.renderMode)
        assertEquals(GLSurfaceView.RENDERMODE_WHEN_DIRTY, PlateView(activity, CameraMemory()).renderMode)
    }

    @Test
    fun aJobIsShownWhole() {
        val view = JobView(activity)
        show(view)
        // nothing known yet: the plate
        assertTrue(view.shownGeometry.isEmpty)
        assertTrue(twin(view).geometry.isEmpty)
        val scene = foxScene()
        view.setScene(scene)
        // a picture asked for at once shows the job, also while the edges of the figure are still worked on
        assertSame(scene, twin(view).geometry.scene)
        assertEquals(framed(scene), twin(view).camera)
        // the view itself shows what it showed before until then
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        settle()
        // now it shows what the other thread has made, from the side that shows all of it
        assertSame(scene, view.shownGeometry.scene)
        assertEquals(framed(scene), view.shownCamera)
        assertSame(view.shownGeometry, twin(view).geometry)
        assertEquals(framed(scene), twin(view).camera)
        assertEquals(resources().displayMetrics.density, twin(view).density, 0f)
        assertEquals(2f, twin(view).density, 0f)
    }

    private fun resources() = activity.resources

    @Test
    fun theProgressOfAJobReachesTheRenderer() {
        val view = JobView(activity)
        show(view)
        assertEquals(JobProgress.NONE, twin(view).progress)
        view.setProgress(JobProgress.layer(40, 100))
        assertEquals(JobProgress.layer(40, 100), twin(view).progress)
        view.setProgress(JobProgress.DONE, animate = false)
        assertEquals(JobProgress.DONE, twin(view).progress)
    }

    @Test
    fun oneFingerTurnsTheJob() {
        val view = JobView(activity)
        show(view)
        val scene = foxScene()
        view.setScene(scene)
        settle()
        val start = twin(view).camera
        drag(view, 300f, 300f, 400f, 250f)
        val turned = twin(view).camera
        // it turns around its middle, which stays in the middle of the view
        val geometry = JobGeometry(scene)
        val middle = turned.pixel(
            (geometry.low[0] + geometry.high[0]) / 2f, (geometry.low[1] + geometry.high[1]) / 2f, (geometry.low[2] + geometry.high[2]) / 2f, 600, 640,
        )
        assertEquals(300f, middle[0], 600f * 0.04f)
        assertEquals(320f, middle[1], 640f * 0.04f)
        // half a turn per width of the view; the first steps of the finger (until it is clear that it moves) do not count
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        assertTrue(abs(turned.yaw - start.yaw) in (100f - 2f * slop - 13f) * 180f / 600f..100f * 180f / 600f)
        assertTrue(turned.yaw > start.yaw)
        assertTrue(turned.pitch < start.pitch || turned.pitch == Camera.MIN_PITCH)
        assertEquals(start.distance, turned.distance, 0f)
        assertEquals(start.targetX, turned.targetX, 0f)
        assertEquals(start.targetZ, turned.targetZ, 0f)
        // from above
        drag(view, 300f, 200f, 300f, 500f)
        assertTrue(twin(view).camera.pitch > turned.pitch + 40f)
        assertEquals(turned.yaw, twin(view).camera.yaw, 0.01f)
    }

    @Test
    fun twoFingersZoomAndShiftTheJob() {
        val view = JobView(activity)
        show(view)
        view.setScene(foxScene())
        settle()
        val start = twin(view).camera
        // apart to twice the distance: twice as close
        twoFingers(view, 250f to 300f, 350f to 300f, 200f to 300f, 400f to 300f)
        val closer = twin(view).camera
        assertEquals(start.distance / 2f, closer.distance, start.distance * 0.02f)
        assertEquals(start.yaw, closer.yaw, 0f)
        assertEquals(start.pitch, closer.pitch, 0f)
        assertEquals(start.targetX, closer.targetX, 0.5f)
        // both to the right: the job follows the fingers, the viewer's point goes the other way
        twoFingers(view, 200f to 300f, 400f to 300f, 300f to 300f, 500f to 300f)
        val shifted = twin(view).camera
        assertEquals(closer.distance, shifted.distance, closer.distance * 0.02f)
        val right = closer.right()
        val moved = (shifted.targetX - closer.targetX) * right[0] + (shifted.targetY - closer.targetY) * right[1]
        assertTrue("moved by $moved mm", moved < -5f)
        assertEquals(closer.targetZ, shifted.targetZ, 0.01f)
    }

    @Test
    fun aDoubleTapShowsTheWholeJobAgain() {
        val view = JobView(activity)
        show(view)
        val scene = foxScene()
        view.setScene(scene)
        settle()
        val start = twin(view).camera
        drag(view, 300f, 300f, 450f, 380f)
        val turned = twin(view).camera
        assertNotEquals(start, turned)
        // one tap changes nothing
        pass(1000)
        tap(view, 300f, 300f)
        assertEquals(turned, twin(view).camera)
        // nor do two taps with a long time between them, or far from each other
        pass(1000)
        tap(view, 300f, 300f)
        assertEquals(turned, twin(view).camera)
        pass(1000)
        tap(view, 100f, 100f)
        pass(60)
        tap(view, 500f, 500f)
        assertEquals(turned, twin(view).camera)
        pass(1000)
        tap(view, 300f, 300f)
        pass(60)
        tap(view, 304f, 298f)
        assertEquals(start, twin(view).camera)
    }

    @Test
    fun theViewOfAJobFollowsItsSizeUntilAFingerHasChosenAView() {
        val view = JobView(activity)
        show(view)
        val scene = foxScene()
        view.setScene(scene)
        settle()
        view.layoutParams = FrameLayout.LayoutParams(800, 400)
        idle()
        assertEquals(800, view.width)
        assertEquals(framed(scene, 800, 400), twin(view).camera)
        drag(view, 300f, 200f, 380f, 240f)
        val chosen = twin(view).camera
        view.layoutParams = FrameLayout.LayoutParams(500, 700)
        idle()
        assertEquals(chosen, twin(view).camera)
        view.resetView()
        assertEquals(framed(scene, 500, 700), twin(view).camera)
    }

    @Test
    fun theSameJobAgainKeepsTheChosenViewAndAnotherJobIsShownWhole() {
        val view = JobView(activity)
        show(view)
        val scene = foxScene()
        view.setScene(scene)
        settle()
        drag(view, 300f, 300f, 380f, 340f)
        val chosen = twin(view).camera
        // the screen hands over what it has every time something else on it changes
        view.setScene(JobScene(bed = scene.bed, meshes = listOf(JobMesh(fox.positions, fox.indices, scene.meshes[0].matrix.copyOf()))))
        settle()
        assertEquals(chosen, twin(view).camera)
        assertEquals(chosen, view.shownCamera)
        val other = foxScene(x = 60f)
        view.setScene(other)
        assertEquals(framed(other), twin(view).camera)
        settle()
        assertSame(other, twin(view).geometry.scene)
        assertEquals(framed(other), twin(view).camera)
        assertSame(other, view.shownGeometry.scene)
        assertEquals(framed(other), view.shownCamera)
    }

    @Test
    fun aStatusOfThePrinterForTheSameJobKeepsTheChosenViewAndWhatWasWorkedOut() {
        val view = JobView(activity)
        show(view)
        val made = watch(view)
        // a screen that builds its state anew with every status of the printer hands over new arrays of the same layers
        fun layers() = FloatArray(600) { (it + 1) * 0.2f }
        val first = JobScene(bed = TestModels.squareBed(256.0), meshes = foxScene().meshes, layerHeights = layers())
        view.setScene(first)
        settle()
        drag(view, 300f, 300f, 380f, 340f)
        val chosen = view.shownCamera
        assertNotEquals(framed(first), chosen)
        val shown = view.shownGeometry
        assertSame(first, shown.scene)

        view.setScene(JobScene(bed = first.bed, meshes = foxScene().meshes, layerHeights = layers()))
        settle()
        assertEquals(chosen, view.shownCamera)
        assertSame(shown, view.shownGeometry)
        assertEquals(1, made.size)

        // other kinds of line hidden, another colour around: shown at once, nothing is worked out
        val look = JobScene(bed = first.bed, meshes = foxScene().meshes, layerHeights = layers(), hiddenRoles = setOf(3), background = 0xFF101418.toInt())
        view.setScene(look)
        assertSame(look, view.shownGeometry.scene)
        assertSame(shown.parts, view.shownGeometry.parts)
        settle()
        assertEquals(1, made.size)
        assertEquals(chosen, view.shownCamera)

        // other layers (another file for the same job): worked out again, the chosen view stays, and the edges are not looked for again
        val other = JobScene(bed = first.bed, meshes = foxScene().meshes, layerHeights = FloatArray(750) { (it + 1) * 0.16f })
        view.setScene(other)
        settle()
        assertEquals(2, made.size)
        assertSame(other, view.shownGeometry.scene)
        assertEquals(chosen, view.shownCamera)
        assertSame(shown.parts[0].wire, view.shownGeometry.parts[0].wire)
    }

    @Test
    fun statusesThatComeWhileTheJobIsWorkedOutDoNotStartTheWorkAnew() {
        val view = JobView(activity)
        show(view)
        val made = watch(view)
        fun layers() = FloatArray(600) { (it + 1) * 0.2f }
        val first = JobScene(bed = TestModels.squareBed(256.0), meshes = foxScene().meshes, layerHeights = layers())
        // A large job takes a while. Meanwhile the printer sends its status again and again, each time with new
        // arrays of the same layers, and the user hides a kind of line.
        val gate = holdBackground()
        view.setScene(first)
        view.setScene(JobScene(bed = first.bed, meshes = first.meshes, layerHeights = layers()))
        val hidden = JobScene(bed = first.bed, meshes = first.meshes, layerHeights = layers(), hiddenRoles = setOf(3))
        view.setScene(hidden)
        val last = JobScene(bed = first.bed, meshes = first.meshes, layerHeights = layers(), hiddenRoles = setOf(3))
        view.setScene(last)
        gate.countDown()
        settle()
        // worked out once, and shown in the look of the last status
        assertEquals(listOf(first), made.map { it.first })
        assertSame(hidden, view.shownGeometry.scene)
        assertEquals(framed(first), view.shownCamera)
        // the kind of line shown again: at once, without any work
        view.setScene(first)
        assertSame(first, view.shownGeometry.scene)
        settle()
        assertEquals(1, made.size)
    }

    @Test
    fun aJobThatWasReplacedInTheMeantimeIsNotShown() {
        val view = JobView(activity)
        show(view)
        val made = watch(view)
        val first = foxScene(x = 60f)
        val second = foxScene(x = 190f)
        // both wait for the other thread: the first is replaced before its turn comes, and is not even worked out
        val gate = holdBackground()
        view.setScene(first)
        view.setScene(second)
        gate.countDown()
        settle()
        assertEquals(listOf(second), made.map { it.first })
        assertSame(second, twin(view).geometry.scene)
        assertSame(second, view.shownGeometry.scene)
        assertEquals(framed(second), view.shownCamera)

        // a job that is worked out while the next one comes: what was made for it does not reach the screen
        val third = foxScene(x = 128f)
        view.setScene(first)
        awaitBackground()
        val held = holdBackground()
        view.setScene(third)
        idle()
        assertEquals(listOf(second, first), made.map { it.first })
        assertSame(second, view.shownGeometry.scene)
        assertEquals(framed(second), view.shownCamera)
        held.countDown()
        settle()
        assertSame(third, view.shownGeometry.scene)
        assertEquals(framed(third), view.shownCamera)
    }

    @Test
    fun aViewThatLeavesTheScreenDropsItsWorkAndTakesItUpWhenItComesBack() {
        val view = JobView(activity)
        show(view)
        val made = watch(view)
        val gate = holdBackground()
        view.setScene(foxScene())
        layout.removeView(view)
        gate.countDown()
        settle()
        // nothing is worked out for a view that nobody sees, nor for a scene that it is given there
        assertTrue(made.isEmpty())
        val other = foxScene(x = 60f)
        view.setScene(other)
        settle()
        assertTrue(made.isEmpty())
        assertTrue(view.shownGeometry.isEmpty)
        // back on the screen, it shows the last of them
        show(view)
        settle()
        assertEquals(listOf(other), made.map { it.first })
        assertSame(other, view.shownGeometry.scene)
        assertEquals(framed(other), view.shownCamera)
    }

    @Test
    fun aNewViewOfTheSameJobUsesTheEdgesThatWereFoundBefore() {
        val first = JobView(activity)
        show(first)
        first.setScene(foxScene())
        settle()
        val wire = first.shownGeometry.parts[0].wire
        assertTrue(wire.size > 100 * MeshEdges.STRIDE)
        // the screen is left and comes back: a new view, a new scene of the same arrays
        layout.removeView(first)
        val again = JobView(activity)
        show(again)
        again.setScene(foxScene())
        settle()
        assertSame(wire, again.shownGeometry.parts[0].wire)
    }

    @Test
    fun aJobTooLargeForTheMemoryIsShownWithoutItsEdgesOrWithItsPlateAlone() {
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        val asked = Collections.synchronizedList(ArrayList<Boolean>())
        view.geometryOf = { scene, wires ->
            asked.add(wires)
            if (wires) throw OutOfMemoryError("no room for the edges")
            JobGeometry(scene, wires)
        }
        val scene = JobScene(bed = TestModels.squareBed(256.0), meshes = foxScene().meshes, layerHeights = FloatArray(300) { (it + 1) * 0.2f })
        view.setScene(scene)
        settle()
        assertEquals(listOf(true, false), asked)
        assertSame(scene, view.shownGeometry.scene)
        assertEquals(1, view.shownGeometry.parts.size)
        assertEquals(0, view.shownGeometry.parts[0].wire.size)
        // not even the bodies fit: the plate, and what is known of the layers
        view.geometryOf = { _, _ -> throw OutOfMemoryError("no room at all") }
        val other = JobScene(bed = scene.bed, meshes = foxScene(x = 60f).meshes, layerHeights = FloatArray(300) { (it + 1) * 0.2f })
        view.setScene(other)
        settle()
        assertSame(other, view.shownGeometry.scene)
        assertTrue(view.shownGeometry.isEmpty)
        assertEquals(60f, view.shownGeometry.top, 0.0001f)
        // too little memory is not the fault of the view: nothing is told
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aMistakeInWorkingOutAJobIsToldAndThePlateIsShown() {
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        view.geometryOf = { _, _ -> throw IllegalStateException("a corner that is not there") }
        val scene = foxScene()
        view.setScene(scene)
        settle()
        assertEquals(listOf("a corner that is not there"), failures)
        assertSame(scene, view.shownGeometry.scene)
        assertTrue(view.shownGeometry.isEmpty)
    }

    // --- the view of the plate --------------------------------------------------------------------

    private fun plateInput(selected: Int = -1): RenderInput {
        val (scene, meshes) = TestModels.scene(
            TestModels.h2dBed,
            listOf(
                TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(100f, 100f)), TestModels.Copy(TestModels.placed(220f, 180f))),
                fox to listOf(TestModels.Copy(TestModels.placed(250f, 80f))),
            ),
        )
        return RenderInput(scene = scene, meshes = meshes, filamentColors = intArrayOf(0xFF3D7BFF.toInt(), 0xFFFF7A1A.toInt()), selectedObject = selected)
    }

    private fun twin(view: PlateView) = view.snapshotRenderer() as PlateRenderer

    private fun pixelOf(view: PlateView, x: Float, y: Float, z: Float) = twin(view).camera.pixel(x, y, z, view.width, view.height)

    @Test
    fun aTapSelectsTheCopyUnderTheFinger() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        view.setInput(plateInput())
        val picked = ArrayList<Pair<Int, Int>>()
        view.onSelect = { objectIndex, instance -> picked.add(objectIndex to instance) }
        val first = pixelOf(view, 120f, 120f, 20f)
        tap(view, first[0], first[1])
        val second = pixelOf(view, 240f, 200f, 20f)
        pass(500)
        tap(view, second[0], second[1])
        val figure = pixelOf(view, 250f, 82f, 50f)
        pass(500)
        tap(view, figure[0], figure[1])
        val beside = pixelOf(view, 40f, 280f, 0f)
        pass(500)
        tap(view, beside[0], beside[1])
        assertEquals(listOf(0 to 0, 0 to 1, 1 to 0, -1 to 0), picked)
        // the tool paths cannot be picked
        view.setInput(RenderInput(scene = plateInput().scene, meshes = plateInput().meshes, preview = true))
        pass(500)
        tap(view, first[0], first[1])
        assertEquals(-1 to 0, picked.last())
    }

    @Test
    fun theSelectedCopyFollowsTheFingerAndTheMoveIsReported() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        view.setInput(plateInput(selected = 0))
        val moves = ArrayList<List<Number>>()
        view.onMove = { objectIndex, instance, dx, dy -> moves.add(listOf(objectIndex, instance, dx, dy)) }
        val before = twin(view).camera
        // from the top of the second copy to where the top of a copy 60 mm to the right and 30 mm to the front would be
        val from = pixelOf(view, 240f, 200f, 40f)
        val to = pixelOf(view, 300f, 170f, 40f)
        drag(view, from[0], from[1], to[0], to[1], lift = false)
        val offset = twin(view).drag!!
        assertEquals(0, offset.objectIndex)
        assertEquals(1, offset.instanceIndex)
        assertEquals(60f, offset.dx, 1.5f)
        assertEquals(-30f, offset.dy, 1.5f)
        assertTrue(moves.isEmpty())
        pass(16)
        touch(view, MotionEvent.ACTION_UP, to[0] to to[1])
        assertEquals(1, moves.size)
        assertEquals(0, moves[0][0])
        assertEquals(1, moves[0][1])
        assertEquals(60.0, moves[0][2].toDouble(), 1.5)
        assertEquals(-30.0, moves[0][3].toDouble(), 1.5)
        // the view itself has not turned
        assertEquals(before, twin(view).camera)
        // until the engine answers, the copy stays where the finger left it; the answer is a new scene
        assertEquals(60f, twin(view).drag!!.dx, 1.5f)
        view.setInput(plateInput(selected = 0))
        assertNull(twin(view).drag)
    }

    @Test
    fun aFingerBesideTheSelectedObjectTurnsThePlate() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        view.setInput(plateInput(selected = 0))
        var moved = false
        view.onMove = { _, _, _, _ -> moved = true }
        val before = twin(view).camera
        // starts on the figure, which is not the selected object
        val figure = pixelOf(view, 250f, 82f, 50f)
        drag(view, figure[0], figure[1], figure[0] + 120f, figure[1] + 40f)
        val after = twin(view).camera
        assertTrue(after.yaw != before.yaw && after.pitch != before.pitch)
        assertEquals(before.distance, after.distance, 0f)
        assertNull(twin(view).drag)
        assertTrue(!moved)
        twoFingers(view, 250f to 300f, 350f to 300f, 200f to 300f, 400f to 300f)
        assertEquals(after.distance / 2f, twin(view).camera.distance, after.distance * 0.02f)
    }

    @Test
    fun theViewOfThePlateIsRememberedAndStartsAgainForAnotherPlate() {
        val memory = CameraMemory()
        val view = PlateView(activity, memory)
        show(view)
        view.setInput(plateInput())
        val whole = Camera.fit(0f, 0f, 350f, 320f, 600f / 640f)
        assertEquals(whole, twin(view).camera)
        drag(view, 500f, 550f, 420f, 500f)
        val chosen = twin(view).camera
        assertNotEquals(whole, chosen)
        assertEquals(chosen, memory.camera)
        // the screen is left and comes back: a new view, the same memory
        layout.removeView(view)
        val again = PlateView(activity, memory)
        show(again)
        again.setInput(plateInput())
        assertEquals(chosen, twin(again).camera)
        again.resetView()
        assertEquals(whole, twin(again).camera)
        // another printer: its plate is shown whole
        drag(again, 500f, 550f, 420f, 500f)
        val (small, meshes) = TestModels.scene(TestModels.squareBed(180.0), emptyList())
        again.setInput(RenderInput(scene = small, meshes = meshes))
        assertEquals(Camera.fit(0f, 0f, 180f, 180f, 600f / 640f), twin(again).camera)
    }

    @Test
    fun theOutlineOfTheSelectedObjectIsWorkedOutBesideTheDrawing() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        val input = plateInput(selected = 1)
        view.setInput(input)
        // whoever asks for a picture at once gets the outline all the same
        val early = twin(view).outlines
        assertEquals(setOf(input.meshes[1].id), early.keys)
        val expected = MeshEdges.outline(fox.positions, fox.indices)
        assertTrue(expected.size > 1500 * MeshEdges.STRIDE)
        assertTrue(expected.contentEquals(early.getValue(input.meshes[1].id)))
        settle()
        val late = twin(view).outlines
        assertEquals(setOf(input.meshes[1].id), late.keys)
        assertTrue(expected.contentEquals(late.getValue(input.meshes[1].id)))
        // now it is the one the other thread has made, kept for every frame to come
        assertSame(late.getValue(input.meshes[1].id), twin(view).outlines.getValue(input.meshes[1].id))
        // the other object is selected: its outline joins; an object that is gone takes its outline with it
        view.setInput(plateInput(selected = 0))
        settle()
        assertEquals(setOf(input.meshes[0].id, input.meshes[1].id), twin(view).outlines.keys)
        val (scene, meshes) = TestModels.scene(TestModels.h2dBed, listOf(TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(100f, 100f)))))
        view.setInput(RenderInput(scene = scene, meshes = meshes, selectedObject = -1))
        settle()
        assertEquals(setOf(meshes[0].id), twin(view).outlines.keys)
        // nothing is selected in the preview of the tool paths
        view.setInput(RenderInput(scene = scene, meshes = meshes, selectedObject = 0, preview = true))
        settle()
        assertEquals(setOf(meshes[0].id), twin(view).outlines.keys)
    }

    @Test
    fun theOutlinesOfTheLastTwoSelectedObjectsAreKeptAndNoMore() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        val (scene, meshes) = TestModels.scene(
            TestModels.h2dBed,
            listOf(
                TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(100f, 100f))),
                fox to listOf(TestModels.Copy(TestModels.placed(250f, 80f))),
                TestModels.sphere(3) to listOf(TestModels.Copy(TestModels.placed(200f, 220f, scale = 20f))),
            ),
        )
        fun select(index: Int) {
            view.setInput(RenderInput(scene = scene, meshes = meshes, selectedObject = index))
            settle()
        }
        select(0)
        select(1)
        select(2)
        // the outline of a large mesh takes megabytes: the one selected before stays for a quick way back, older ones go
        assertEquals(listOf(meshes[1].id, meshes[2].id), twin(view).outlines.keys.toList())
        select(1)
        assertEquals(listOf(meshes[2].id, meshes[1].id), twin(view).outlines.keys.toList())
        select(0)
        assertEquals(listOf(meshes[1].id, meshes[0].id), twin(view).outlines.keys.toList())
        assertTrue(MeshEdges.outline(fox.positions, fox.indices).contentEquals(twin(view).outlines.getValue(meshes[1].id)))
    }
}
