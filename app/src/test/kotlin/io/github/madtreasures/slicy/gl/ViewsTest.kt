package io.github.madtreasures.slicy.gl

import android.app.Activity
import android.opengl.GLSurfaceView
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowLog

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
        // the view itself shows the plate of the job until then, not the empty plate it began with
        assertSame(scene, view.shownGeometry.scene)
        assertTrue(view.shownGeometry.isEmpty)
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
    fun aNewViewShowsThePlateOfItsJobAtOnceUntilTheBodiesAreWorkedOut() {
        val view = JobView(activity)
        show(view)
        val made = watch(view)
        val small = TestModels.squareBed(180.0)
        val job = JobScene(bed = small, meshes = listOf(JobMesh(fox.positions, fox.indices, TestModels.placed(90f, 90f, turn = -70f))))
        val gate = holdBackground()
        view.setScene(job)
        idle()
        // the plate of this job, whole, not an empty plate of another size
        assertSame(job, view.shownGeometry.scene)
        assertEquals(small, view.shownGeometry.scene.bed)
        assertTrue(view.shownGeometry.isEmpty)
        assertEquals(JobView.framed(JobGeometry.bare(job), 600, 640), view.shownCamera)
        // a picture taken now shows the job as it will be
        assertFalse(twin(view).geometry.isEmpty)
        // a status of the printer in the meantime does not end the work, nor do a turn away from the screen and back
        val status = JobScene(bed = small, meshes = job.meshes, background = 0xFF101418.toInt())
        view.setScene(status)
        assertSame(status, view.shownGeometry.scene)
        assertTrue(view.shownGeometry.isEmpty)
        layout.removeView(view)
        gate.countDown()
        settle()
        assertTrue(made.isEmpty())
        show(view)
        settle()
        assertEquals(listOf(status), made.map { it.first })
        assertSame(status, view.shownGeometry.scene)
        assertEquals(1, view.shownGeometry.parts.size)
        assertEquals(framed(status), view.shownCamera)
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

    /**
     * Runs [block] with a handler for what no thread catches that notes it in the list handed to
     * [block] (on Android, such an exception ends the app).
     */
    private fun noticingUncaught(block: (uncaught: List<String>) -> Unit) {
        val uncaught = Collections.synchronizedList(ArrayList<String>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e -> uncaught.add("${thread.name}: $e") }
        try {
            block(uncaught)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun aMistakeAfterTooLittleMemoryIsToldOnceAndThePlateIsShown() = noticingUncaught { uncaught ->
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        val asked = Collections.synchronizedList(ArrayList<Boolean>())
        // the edges do not fit, and the bodies alone run into a mistake
        view.geometryOf = { _, wires ->
            asked.add(wires)
            if (wires) throw OutOfMemoryError("no room for the edges")
            throw IllegalStateException("a mistake in the bodies")
        }
        val scene = foxScene()
        view.setScene(scene)
        settle()
        assertEquals(listOf(true, false), asked)
        assertEquals(listOf("a mistake in the bodies"), failures)
        assertSame(scene, view.shownGeometry.scene)
        assertTrue(view.shownGeometry.isEmpty)
        val logged = ShadowLog.getLogsForTag("JobView").filter { it.type == Log.ERROR }
        assertEquals(listOf("a mistake in the bodies"), logged.map { it.throwable?.message })
        // the thread goes on working: the next job is shown, and nothing more is told
        view.geometryOf = { s, wires -> JobGeometry(s, wires) }
        val next = foxScene(x = 60f)
        view.setScene(next)
        settle()
        assertSame(next, view.shownGeometry.scene)
        assertFalse(view.shownGeometry.isEmpty)
        assertEquals(1, failures.size)
        assertEquals(emptyList<String>(), uncaught.toList())
    }

    @Test
    fun aJobForWhichNotEvenThePlateCanBeMadeIsToldOnceAndNoOtherJobIsShown() = noticingUncaught { uncaught ->
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        view.setScene(foxScene())
        settle()
        val before = view.shownGeometry
        assertFalse(before.isEmpty)
        // too little memory for everything, the plate too
        view.geometryOf = { _, _ -> throw OutOfMemoryError("no room for the bodies") }
        view.plateOf = { throw OutOfMemoryError("no room for the plate") }
        view.setScene(foxScene(x = 60f))
        view.setProgress(JobProgress.layer(40, 300))
        settle()
        // The fox at x = 128 is another job: it must not stand there, printed as high as this one is. The empty plate
        // takes its place; it is there already and needs no memory.
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        assertEquals(JobView.framed(JobRenderer.NOTHING, 600, 640), view.shownCamera)
        assertEquals(listOf("no room for the plate"), failures)
        // a mistake in the bodies and another one in the plate of the next job: the first is told
        view.geometryOf = { _, _ -> throw IllegalStateException("a mistake in the bodies") }
        view.plateOf = { throw IllegalStateException("a mistake in the plate") }
        view.setScene(foxScene(x = 30f))
        settle()
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        assertEquals(listOf("no room for the plate", "a mistake in the bodies"), failures)
        val logged = ShadowLog.getLogsForTag("JobView").filter { it.type == Log.ERROR }
        assertEquals(listOf("no room for the plate", "a mistake in the bodies", "a mistake in the plate"), logged.map { it.throwable?.message })
        assertEquals(emptyList<String>(), uncaught.toList())
    }

    @Test
    fun aJobOfWhichNothingCouldBeMadeIsTriedOnceMoreWhenItComesAgain() = noticingUncaught { uncaught ->
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        var memory = false
        val asked = Collections.synchronizedList(ArrayList<String>())
        view.geometryOf = { scene, wires ->
            asked.add(if (wires) "edges" else "bodies")
            if (!memory) throw OutOfMemoryError("no room for the bodies")
            JobGeometry(scene, wires)
        }
        view.plateOf = { scene ->
            asked.add("plate")
            if (!memory) throw OutOfMemoryError("no room for the plate")
            JobGeometry.bare(scene)
        }
        val job = foxScene(x = 60f)
        // every status of the printer hands over the same arrays in a new scene
        fun status(background: Int = job.background) = JobScene(bed = job.bed, meshes = job.meshes, background = background)
        view.setScene(job)
        settle()
        assertEquals(listOf("edges", "bodies", "plate"), asked.toList())
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        // the next status: the memory may be back, so the job is tried once more; in vain, which is not told again
        asked.clear()
        view.setScene(status())
        settle()
        assertEquals(listOf("edges", "bodies", "plate"), asked.toList())
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        // and not after that: every status would cost the work, and the memory that the rest of the app needs
        asked.clear()
        view.setScene(status())
        val last = status(background = 0xFF101418.toInt())
        view.setScene(last)
        settle()
        assertEquals(emptyList<String>(), asked.toList())
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        assertEquals(listOf("no room for the plate"), failures)
        // until the view leaves the screen and comes back: with memory again, the job is shown
        memory = true
        layout.removeView(view)
        show(view)
        settle()
        assertEquals(listOf("edges"), asked.toList())
        assertSame(last, view.shownGeometry.scene)
        assertFalse(view.shownGeometry.isEmpty)

        // another job that does not fit; its next status comes when there is memory again, and shows it
        memory = false
        val other = foxScene(x = 190f)
        view.setScene(other)
        settle()
        assertSame(JobRenderer.NOTHING, view.shownGeometry)
        assertEquals(listOf("no room for the plate", "no room for the plate"), failures)
        memory = true
        asked.clear()
        view.setScene(JobScene(bed = other.bed, meshes = other.meshes))
        settle()
        assertEquals(listOf("edges"), asked.toList())
        assertSame(other.meshes[0].positions, view.shownGeometry.parts.single().mesh.positions)
        assertEquals(JobView.framed(view.shownGeometry, 600, 640), view.shownCamera)
        assertEquals(2, failures.size)
        assertEquals(emptyList<String>(), uncaught.toList())
    }

    @Test
    fun aJobWhoseNewLayersCannotBeMadeKeepsItsPicture() = noticingUncaught { uncaught ->
        val view = JobView(activity)
        show(view)
        val failures = ArrayList<String>()
        view.onFailure = { failures.add(it) }
        val first = JobScene(bed = TestModels.squareBed(256.0), meshes = foxScene().meshes, layerHeights = FloatArray(300) { (it + 1) * 0.2f })
        view.setScene(first)
        settle()
        val shown = view.shownGeometry
        assertSame(first, shown.scene)
        // another file for the same job, with other layers, and too little memory for anything: the job is still the one shown
        view.geometryOf = { _, _ -> throw OutOfMemoryError("no room for the bodies") }
        view.plateOf = { throw OutOfMemoryError("no room for the plate") }
        view.setScene(JobScene(bed = first.bed, meshes = first.meshes, layerHeights = FloatArray(375) { (it + 1) * 0.16f }))
        settle()
        assertSame(shown, view.shownGeometry)
        assertEquals(listOf("no room for the plate"), failures)
        assertEquals(emptyList<String>(), uncaught.toList())
    }

    @Test
    fun aTaskThatFailsOnTheBackgroundThreadGoesToTheLogAndTheTasksAfterItRun() = noticingUncaught { uncaught ->
        val threads = Collections.synchronizedList(ArrayList<Thread>())
        Background.run { threads.add(Thread.currentThread()) }
        Background.run { throw IllegalStateException("a mistake in a task") }
        Background.run { threads.add(Thread.currentThread()) }
        Background.run { throw OutOfMemoryError("no room for a task") }
        Background.run { threads.add(Thread.currentThread()) }
        awaitBackground()
        // all of them have run, on the one thread, which goes on
        assertEquals(3, threads.size)
        assertTrue(threads.all { it === threads[0] })
        assertEquals("slicy-3d", threads[0].name)
        val logged = ShadowLog.getLogsForTag("Background").filter { it.type == Log.ERROR }
        assertEquals(listOf("a mistake in a task", "no room for a task"), logged.map { it.throwable?.message })
        assertEquals(emptyList<String>(), uncaught.toList())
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

    /** Has the view note every mesh whose outline it works out on the other thread. */
    private fun watch(view: PlateView): MutableList<Long> {
        val made = Collections.synchronizedList(ArrayList<Long>())
        view.outlineOf = { mesh ->
            made.add(mesh.id)
            MeshEdges.outline(mesh.data.positions, mesh.data.indices)
        }
        return made
    }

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
    fun aPlateViewThatLeavesTheScreenDropsItsWorkAndTakesItUpWhenItComesBack() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        val made = watch(view)
        val gate = holdBackground()
        view.setInput(plateInput(selected = 1))
        layout.removeView(view)
        gate.countDown()
        settle()
        // nothing is worked out for a view that nobody sees, nor for an object that is selected there
        assertTrue(made.isEmpty())
        val other = plateInput(selected = 0)
        view.setInput(other)
        settle()
        assertTrue(made.isEmpty())
        assertTrue(view.shownOutlines.isEmpty())
        // back on the screen, it works out the outline of the object selected last
        show(view)
        settle()
        val cube = other.meshes[0]
        assertEquals(listOf(cube.id), made.toList())
        assertEquals(setOf(cube.id), view.shownOutlines.keys)
        assertTrue(MeshEdges.outline(cube.data.positions, cube.data.indices).contentEquals(view.shownOutlines.getValue(cube.id)))
    }

    @Test
    fun aPlateViewThatComesBackWithTheSameObjectSelectedWorksOutTheOutlineItLeftUndone() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        val made = watch(view)
        val input = plateInput(selected = 1)
        val gate = holdBackground()
        view.setInput(input)
        layout.removeView(view)
        gate.countDown()
        settle()
        assertTrue(made.isEmpty())
        // back on the screen, with the same object still selected
        show(view)
        settle()
        val figure = input.meshes[1]
        assertEquals(listOf(figure.id), made.toList())
        assertEquals(setOf(figure.id), view.shownOutlines.keys)
    }

    @Test
    fun aPlateViewThatLeavesTheScreenWhileItsOutlineIsWorkedOutDropsWhatWasMadeThen() {
        val view = PlateView(activity, CameraMemory())
        show(view)
        val made = Collections.synchronizedList(ArrayList<Long>())
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        view.outlineOf = { mesh ->
            made.add(mesh.id)
            started.countDown()
            gate.await(60, TimeUnit.SECONDS)
            MeshEdges.outline(mesh.data.positions, mesh.data.indices)
        }
        val input = plateInput(selected = 1)
        view.setInput(input)
        assertTrue(started.await(60, TimeUnit.SECONDS))
        // the outline is being worked out when the view leaves the screen, and it is done while the view is away
        layout.removeView(view)
        gate.countDown()
        settle()
        assertTrue(view.shownOutlines.isEmpty())
        // Back on the screen, the view starts afresh, as the view of a job does: nothing made before it left is taken.
        // (The new work waits behind a task that holds the thread: until then there is no outline.)
        val held = holdBackground()
        show(view)
        assertTrue(view.shownOutlines.isEmpty())
        held.countDown()
        settle()
        val figure = input.meshes[1]
        assertEquals(listOf(figure.id, figure.id), made.toList())
        assertEquals(setOf(figure.id), view.shownOutlines.keys)
        assertTrue(MeshEdges.outline(figure.data.positions, figure.data.indices).contentEquals(view.shownOutlines.getValue(figure.id)))
        // away and back once more: the outline is kept, nothing is worked out again
        layout.removeView(view)
        show(view)
        settle()
        assertEquals(2, made.size)
        assertEquals(setOf(figure.id), view.shownOutlines.keys)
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
