package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.printerlink.camera.JpegFrame
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The picture of the camera on a phone on its side, with fingers on it: two fingers zoom, a
 * finger moves the zoomed picture, a double tap fills the screen and shows all of it again.
 *
 * The picture is blue with a red field in its middle, a quarter as wide and as high as the
 * picture. The screen is wider than the picture: a black bar stands at each side of it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w800dp-h360dp-land-mdpi")
class CameraZoomGestureTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val worker = Executors.newSingleThreadExecutor()
    private val pictures = CameraPictures()
    private val zoom = CameraZoom()
    private lateinit var activity: ComponentActivity

    @After
    fun finish() {
        worker.shutdownNow()
        pictures.close()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun show(around: @Composable (picture: @Composable () -> Unit) -> Unit = { it() }) {
        val picture = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            drawColor(Color.BLUE)
            drawRect(72f, 40.5f, 120f, 67.5f, Paint().apply { color = Color.RED })
        }
        val jpeg = ByteArrayOutputStream().also { assertTrue(picture.compress(Bitmap.CompressFormat.JPEG, 95, it)) }.toByteArray()
        worker.submit { pictures.frame(JpegFrame(jpeg, System.nanoTime())) }.get(15, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(pictures.ready)
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { around { CameraPicture(pictures, Modifier.fillMaxSize().testTag("picture"), zoom) } }
        rule.waitForIdle()
    }

    /** What is on the screen at this place: "red", "blue", "black" or the colour itself. */
    private fun at(x: Int, y: Int): String {
        rule.waitForIdle()
        val root = activity.window.decorView
        val screen = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(screen))
        val color = screen.getPixel(x, y)
        screen.recycle()
        val (r, g, b) = Triple(Color.red(color), Color.green(color), Color.blue(color))
        return when {
            r > 180 && g < 90 && b < 90 -> "red"
            b > 180 && r < 90 && g < 90 -> "blue"
            r < 40 && g < 40 && b < 40 -> "black"
            else -> "#%06X".format(color and 0xFFFFFF)
        }
    }

    private fun fingers(block: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
        rule.onNodeWithTag("picture").performTouchInput(block)
        rule.waitForIdle()
    }

    @Test
    fun onTheFullScreenTheFingersReachThePictureBetweenTheControls() {
        var closed = 0
        val model = DashboardModel(DashboardPhase.PRINTING, percent = 50, layer = 1000, totalLayers = 2000, remainingMinutes = 21)
        show { picture -> SlicyTheme { HeroFullScreen(HeroMode.LIVE, {}, { closed++ }, {}, picture, model) } }
        assertEquals("red", at(400, 180))
        assertEquals("the picture has the whole height of the screen", "blue", at(400, 2))
        assertEquals("blue", at(400, 357))

        // what stands over the picture takes no finger that is not meant for it
        fingers { pinch(Offset(380f, 180f), Offset(340f, 180f), Offset(420f, 180f), Offset(460f, 180f), durationMillis = 300) }
        assertEquals(3f, zoom.scale, 0.15f)
        assertEquals("red", at(200, 180))
        fingers { swipe(Offset(300f, 180f), Offset(600f, 180f), durationMillis = 200) }
        assertEquals("blue", at(400, 180))

        // and the controls still work over a zoomed picture
        rule.onNodeWithContentDescription(activity.getString(R.string.hero_fullscreen_close)).performClick()
        rule.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun twoFingersZoomAFingerMovesAndADoubleTapFillsTheScreen() {
        show()
        val root = activity.window.decorView
        assertEquals("the screen of the test", 800 to 360, root.width to root.height)

        // the whole picture: 640 wide in the middle of the screen, the red field 160 wide in its middle
        assertEquals("black", at(40, 180))
        assertEquals("blue", at(120, 180))
        assertEquals("blue", at(300, 180))
        assertEquals("red", at(400, 180))
        assertEquals("blue", at(400, 100))
        assertFalse(zoom.zoomed)

        // a finger on the whole picture moves nothing
        fingers { swipe(Offset(400f, 180f), Offset(300f, 180f), durationMillis = 200) }
        assertFalse(zoom.zoomed)
        assertEquals("red", at(400, 180))
        assertEquals("black", at(40, 180))

        // two fingers pull the picture apart to three times its size, around its middle
        fingers { pinch(Offset(380f, 180f), Offset(340f, 180f), Offset(420f, 180f), Offset(460f, 180f), durationMillis = 300) }
        assertEquals(3f, zoom.scale, 0.15f)
        assertEquals("red", at(400, 180))
        assertEquals("the red field is three times as wide", "red", at(200, 180))
        assertEquals("and three times as high", "red", at(400, 100))
        assertEquals("the picture reaches the edge of the screen", "blue", at(40, 180))

        // a finger moves the zoomed picture: what was in the middle goes to the right
        fingers { swipe(Offset(300f, 180f), Offset(600f, 180f), durationMillis = 200) }
        assertEquals(3f, zoom.scale, 0.15f)
        assertEquals("blue", at(400, 180))
        assertEquals("red", at(700, 180))

        // a double tap shows the whole picture again
        fingers { doubleClick(Offset(400f, 180f)) }
        assertFalse(zoom.zoomed)
        assertEquals("black", at(40, 180))
        assertEquals("red", at(400, 180))

        // and the next one fills the screen: as wide as the screen, a strip less above and below
        fingers { doubleClick(Offset(400f, 180f)) }
        assertEquals(1.25f, zoom.scale, 0.01f)
        assertEquals("blue", at(4, 180))
        assertEquals("blue", at(796, 180))
        assertEquals("red", at(400, 180))
    }
}
