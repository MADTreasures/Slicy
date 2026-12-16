package io.github.madtreasures.slicy.gl

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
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

/** A screen with two 3D views and things lying over them, as the tests of whole screens meet it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
class GlViewsTest {
    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    private val backdrop = 0xFF102030.toInt()
    private val badge = 0xFFFF00FF.toInt()

    private lateinit var activity: Activity
    private lateinit var layout: FrameLayout
    private lateinit var plate: PlateView
    private lateinit var job: JobView

    private fun add(view: View, left: Int, top: Int, width: Int, height: Int) {
        layout.addView(view, FrameLayout.LayoutParams(width, height).apply { setMargins(left, top, 0, 0) })
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Waits until the thread that prepares the views has nothing left to do, and lets the views take what it made. */
    private fun settle() {
        val done = CountDownLatch(1)
        Background.run { done.countDown() }
        assertTrue(done.await(60, TimeUnit.SECONDS))
        idle()
    }

    @Before
    fun screen() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        layout = FrameLayout(activity)
        layout.setBackgroundColor(backdrop)
        plate = PlateView(activity, CameraMemory())
        job = JobView(activity)
        add(plate, 100, 200, 600, 700)
        // over the plate: something solid and something to see through
        add(View(activity).apply { setBackgroundColor(badge) }, 150, 250, 80, 60)
        add(View(activity).apply { setBackgroundColor(0x80FFFFFF.toInt()) }, 300, 500, 100, 100)
        add(job, 100, 950, 600, 500)
        // not shown: must not be drawn
        add(JobView(activity).apply { visibility = View.GONE }, 0, 0, 50, 50)
        activity.setContentView(layout)

        val fox = TestModels.fox(3, faceted = true)
        val (scene, meshes) = TestModels.scene(
            TestModels.h2dBed,
            listOf(fox to listOf(TestModels.Copy(TestModels.placed(170f, 160f, turn = -35f, scale = 1.4f)))),
        )
        plate.setInput(RenderInput(scene = scene, meshes = meshes, filamentColors = intArrayOf(0xFFFF7A1A.toInt()), selectedObject = 0))
        val matrix = TestModels.placed(128f, 128f, turn = -70f)
        job.setScene(JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(fox.positions, fox.indices, matrix))))
        job.setProgress(JobProgress.height(60f))
        idle()
    }

    private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun near(a: Int, b: Int, tolerance: Int): Boolean =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) <= tolerance && abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) <= tolerance &&
            abs((a and 0xFF) - (b and 0xFF)) <= tolerance

    @Test
    fun the3dViewsOfATreeAreFoundAndDrawn() {
        assertEquals(listOf<View>(plate, job), GlViews.find(layout))
        assertEquals(listOf<View>(plate, job), GlViews.find(activity.window.decorView))
        assertEquals(listOf<View>(job), GlViews.find(job))

        val shots = GlViews.pictures(layout)
        assertEquals(2, shots.size)
        assertSame(plate, shots[0].view)
        assertEquals(100, shots[0].left)
        assertEquals(200, shots[0].top)
        assertEquals(600, shots[0].picture.width)
        assertEquals(700, shots[0].picture.height)
        assertSame(job, shots[1].view)
        assertEquals(100, shots[1].left)
        assertEquals(950, shots[1].top)
        assertEquals(600, shots[1].picture.width)
        assertEquals(500, shots[1].picture.height)
        GlRig.keep(shots[0].picture, "views-plate")
        GlRig.keep(shots[1].picture, "views-job")
        // the orange figure on the plate, and the cyan light of the job
        assertTrue(shots[0].picture.count { r, g, b -> r > 180 && g in 60..170 && b < 90 } > 2000)
        assertTrue(shots[1].picture.count { r, g, b -> b > 150 && g > 150 && r < 140 } > 2000)
    }

    @Test
    fun aPictureOfTheScreenShowsThe3dViewsAndWhatLiesOverThem() {
        val shots = GlViews.pictures(layout)
        val bitmap = GlViews.screenshot(layout)
        val shown = pixels(bitmap)
        GlRig.shots?.let { GlPicture(bitmap.width, bitmap.height, shown).save(java.io.File(it, "views-screen.png")) }
        assertEquals(layout.width, bitmap.width)
        assertEquals(layout.height, bitmap.height)
        val width = bitmap.width
        fun at(x: Int, y: Int) = shown[y * width + x]

        // beside the views: the screen as it is
        assertEquals(backdrop, at(10, 10))
        assertEquals(backdrop, at(750, 600))
        // what covers a view is still there
        assertEquals(badge, at(151, 251))
        assertEquals(badge, at(228, 308))
        // everywhere else the views show what the rig has drawn
        var wrong = 0
        for (shot in shots) {
            for (y in 0 until shot.picture.height) {
                for (x in 0 until shot.picture.width) {
                    val sx = x + shot.left
                    val sy = y + shot.top
                    if (shot.view === plate && ((sx in 150 until 230 && sy in 250 until 310) || (sx in 300 until 400 && sy in 500 until 600))) continue
                    if (!near(at(sx, sy), shot.picture[x, y], 1)) wrong++
                }
            }
        }
        assertEquals(0, wrong)
        // through the pane the view is seen half as strong
        var checked = 0
        for (y in 500 until 600 step 7) {
            for (x in 300 until 400 step 7) {
                val p = shots[0].picture[x - 100, y - 200]
                val alpha = 0x80 / 255f
                fun mixed(shift: Int) = (255 * alpha + ((p shr shift) and 0xFF) * (1 - alpha)).toInt()
                val expected = (0xFF shl 24) or (mixed(16) shl 16) or (mixed(8) shl 8) or mixed(0)
                assertTrue("pixel $x, $y", near(at(x, y), expected, 3))
                checked++
            }
        }
        assertTrue(checked > 100)
        // the views are left as they were
        assertNull(plate.background)
        assertNull(job.background)
    }

    @Test
    fun theWholeWindowCanBeDrawnToo() {
        val decor = activity.window.decorView
        val place = IntArray(2)
        plate.getLocationInWindow(place)
        val shots = GlViews.pictures(decor)
        assertEquals(place[0], shots[0].left)
        assertEquals(place[1], shots[0].top)
        val bitmap = GlViews.screenshot(decor)
        val shown = pixels(bitmap)
        // a place on the plate that nothing covers
        val x = 500
        val y = 100
        assertTrue(near(shown[(place[1] + y) * bitmap.width + place[0] + x], shots[0].picture[x, y], 1))
    }

    @Test
    fun withoutTheRigTheScreenIsDrawnAsEver() {
        val plain = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        layout.draw(Canvas(plain))
        val bitmap = GlViews.screenshot(layout, rig = false)
        assertTrue(pixels(plain).contentEquals(pixels(bitmap)))
        assertEquals(backdrop, pixels(bitmap)[400 * bitmap.width + 400])
    }

    @Test
    fun theViewOfAJobShowsTheSameBeforeAndAfterItsEdgesAreWorkedOut() {
        // at once: the other thread may not have finished the edges of the figure
        val early = GlViews.pictures(job).single().picture
        settle()
        // by now the view shows what the other thread worked out, and the picture is drawn from just that
        assertNotSame(JobRenderer.NOTHING, job.shownGeometry)
        assertSame(job.shownGeometry, (job.snapshotRenderer() as JobRenderer).geometry)
        val late = GlViews.pictures(job).single().picture
        assertEquals(0f, early.difference(late, tolerance = 0), 0f)
        // and the progress is in the picture: the lower part is solid, the upper one made of lines
        job.setProgress(JobProgress.NONE)
        val nothing = GlViews.pictures(job).single().picture
        assertTrue(late.difference(nothing) > 0.02f)
    }
}
