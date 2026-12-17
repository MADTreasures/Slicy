package io.github.madtreasures.slicy.gl

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.ui.JobSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exercise the real event handoff between the scrolling Compose page and its Android view. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xhdpi", application = Application::class)
class JobSurfaceTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private val scroll = ScrollState(0)
    private val memory = CameraMemory()
    private val fullScreen = mutableStateOf(false)
    private val gesture get() = rule.onNodeWithContentDescription(activity.getString(R.string.job_picture))
    private val view get() = GlViews.find(activity.window.decorView).single() as JobView

    @Before
    fun showJob() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val scene = JobScene()
        activity.setContent {
            Column(Modifier.verticalScroll(scroll)) {
                key(fullScreen.value) {
                    JobSurface(scene, JobProgress.NONE, fullScreen.value, Modifier.size(320.dp, 260.dp), memory) {
                        error("Could not display the job")
                    }
                }
                Spacer(Modifier.height(1200.dp))
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun aVerticalDragScrollsTheDashboardWithoutTurningTheModel() {
        val start = view.shownCamera
        gesture.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(2f, -36f)) }
            up()
        }
        rule.waitForIdle()
        assertTrue(scroll.value > 80)
        assertEquals(start, view.shownCamera)
        assertNull(memory.camera)
    }

    @Test
    fun aHorizontalStartKeepsBothAxesAndFullScreenRetainsTheViewUntilDoubleTap() {
        val first = view
        val start = first.shownCamera
        gesture.performTouchInput {
            down(center)
            moveBy(Offset(42f, -2f))
            moveBy(Offset(55f, 0f))
            moveBy(Offset(0f, -90f))
            up()
        }
        rule.waitForIdle()
        val turned = first.shownCamera
        assertNotEquals(start.yaw, turned.yaw)
        assertNotEquals(start.pitch, turned.pitch)
        assertEquals(0, scroll.value)
        assertEquals(turned, memory.camera)
        fullScreen.value = true
        rule.waitForIdle()
        assertNotSame(first, view)
        assertEquals(turned, view.shownCamera)
        // Full screen also accepts a purely vertical orbit.
        gesture.performTouchInput {
            down(center)
            moveBy(Offset(0f, 45f))
            moveBy(Offset(0f, 70f))
            up()
        }
        rule.waitForIdle()
        assertTrue(view.shownCamera.pitch > turned.pitch)
        gesture.performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertEquals(start, view.shownCamera)
        assertNull(memory.camera)
    }

    @Test
    fun aSecondFingerClaimsZoomAndPanWithoutScrolling() {
        val start = view.shownCamera
        gesture.performTouchInput {
            down(0, center - Offset(50f, 0f))
            down(1, center + Offset(50f, 0f))
            updatePointerBy(0, Offset(-50f, -90f))
            updatePointerBy(1, Offset(50f, -90f))
            move()
            up(1)
            up(0)
        }
        rule.waitForIdle()
        assertEquals(0, scroll.value)
        assertTrue(view.shownCamera.distance < start.distance)
        assertNotEquals(start.targetZ, view.shownCamera.targetZ)
    }
}
