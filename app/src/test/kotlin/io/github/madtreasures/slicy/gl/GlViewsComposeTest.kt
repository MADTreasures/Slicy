package io.github.madtreasures.slicy.gl

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The 3D views inside a screen made with Compose, as the app has them, with a button of Compose over them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
class GlViewsComposeTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    private fun near(a: Int, b: Int, tolerance: Int): Boolean =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) <= tolerance && abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) <= tolerance &&
            abs((a and 0xFF) - (b and 0xFF)) <= tolerance

    @Test
    fun aViewInAScreenOfComposeIsDrawnWithTheButtonOverIt() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val fox = TestModels.fox(3, faceted = true)
        val matrix = TestModels.placed(128f, 128f, turn = -70f)
        var job: JobView? = null
        activity.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF102030))) {
                AndroidView(
                    modifier = Modifier.padding(start = 40.dp, top = 100.dp).size(300.dp, 320.dp),
                    factory = { context ->
                        JobView(context).also {
                            it.setScene(JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(fox.positions, fox.indices, matrix)), background = 0xFF102030.toInt()))
                            it.setProgress(JobProgress.height(70f))
                            job = it
                        }
                    },
                )
                // the button that lies over the view in the app
                Box(Modifier.padding(start = 290.dp, top = 370.dp).size(40.dp, 40.dp).background(Color.Magenta))
            }
        }
        rule.waitForIdle()
        val view = job!!
        val decor = activity.window.decorView
        assertEquals(listOf(view), GlViews.find(decor))
        assertEquals(600, view.width)
        assertEquals(640, view.height)

        val shot = GlViews.pictures(decor).single()
        val place = IntArray(2)
        view.getLocationInWindow(place)
        assertEquals(place[0], shot.left)
        assertEquals(place[1], shot.top)

        val bitmap: Bitmap = GlViews.screenshot(decor)
        val shown = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        GlRig.shots?.let { GlPicture(bitmap.width, bitmap.height, shown).save(java.io.File(it, "views-compose.png")) }
        fun at(x: Int, y: Int) = shown[y * bitmap.width + x]
        // the button covers the lower right corner of the view: 500..580, 540..620 in the view
        var wrong = 0
        var covered = 0
        for (y in 0 until 640) {
            for (x in 0 until 600) {
                val pixel = at(shot.left + x, shot.top + y)
                if (x in 500 until 580 && y in 540 until 620) {
                    if (pixel == 0xFFFF00FF.toInt()) covered++
                } else if (!near(pixel, shot.picture[x, y], 1)) {
                    wrong++
                }
            }
        }
        assertEquals(0, wrong)
        assertEquals(80 * 80, covered)
        // the picture is one of the job, not an empty one
        assertTrue(shot.picture.count { r, g, b -> b > 150 && g > 150 && r < 140 } > 2000)
        // beside the view the screen of Compose
        assertEquals(0xFF102030.toInt(), at(shot.left - 20, shot.top + 100))
        assertNull(view.background)
    }
}
