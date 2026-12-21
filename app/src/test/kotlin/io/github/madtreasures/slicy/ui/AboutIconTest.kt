package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.journey.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** The page «Über die App» shows the app's own icon at its top, as the launcher does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutIconTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun theTopOfThePageShowsTheAppIcon() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { SlicyTheme { AboutScreen(engineVersion = "02.09.02.65", onBack = {}) } }
        rule.waitForIdle()

        val bounds = rule.onNodeWithTag(APP_ICON_TAG).fetchSemanticsNode().boundsInWindow
        val density = activity.resources.displayMetrics.density
        assertEquals(64f, bounds.width / density, 0.5f)
        assertEquals(64f, bounds.height / density, 0.5f)

        val root = activity.window.decorView
        val screen = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(screen))
        Screens.capture("about-app-icon", root.width, root.height)
        val picture = BitmapFactory.decodeResource(activity.resources, R.drawable.app_icon_picture)

        // Inside the rounded corners and the thin border, the screen shows the picture of the icon:
        // its dark ground at the rim and its blue motif in the middle.
        var motif = 0
        for (row in 1..9) {
            for (column in 1..9) {
                val fx = 0.15f + 0.0875f * (column - 1)
                val fy = 0.15f + 0.0875f * (row - 1)
                val shown = screen.getPixel((bounds.left + fx * bounds.width).roundToInt(), (bounds.top + fy * bounds.height).roundToInt())
                val wanted = picture.getPixel((fx * picture.width).roundToInt(), (fy * picture.height).roundToInt())
                val off = maxOf(
                    abs(Color.red(shown) - Color.red(wanted)),
                    abs(Color.green(shown) - Color.green(wanted)),
                    abs(Color.blue(shown) - Color.blue(wanted)),
                )
                assertTrue("at ${(fx * 100).roundToInt()} %, ${(fy * 100).roundToInt()} % the page is off by $off from the icon", off <= 24)
                if (Color.blue(wanted) > 160) motif++
            }
        }
        assertTrue("the middle of the icon shows its motif ($motif points)", motif >= 10)
    }
}
