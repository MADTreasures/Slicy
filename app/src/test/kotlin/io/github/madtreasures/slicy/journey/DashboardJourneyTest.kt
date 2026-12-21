package io.github.madtreasures.slicy.journey

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.test.hasText
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.gl.GlPicture
import io.github.madtreasures.slicy.gl.GlRig
import io.github.madtreasures.slicy.gl.GlViews
import io.github.madtreasures.slicy.gl.JobPictures
import io.github.madtreasures.slicy.gl.JobRenderer
import io.github.madtreasures.slicy.gl.JobView
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import io.github.madtreasures.slicy.gl.pixel
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** From a real slice and LAN upload, through MQTT updates, to the pixels of the running print. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardJourneyTest : ConnectedModelJourney() {
    private val jobs get() = app.history.state.value.jobs
    private val root get() = activity.window.decorView

    @Test
    fun watchThePrintedBodyGrowAndOpenItAgainFromHistory() {
        GlRig.assumeAvailable()
        fake.echoesJobId = true
        openCube()
        waitFor("the printer list") { printers.loaded }
        app.printers.save(
            SavedPrinter(app.printers.newPrinterId(), "Bambu Lab H2D", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate),
        )
        waitFor("the H2D", 60) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        sliceCube("Bambu Lab H2D", 0.4)
        val heights = engine.slice!!.layerHeights!!
        val total = heights.size
        val half = total / 2
        assertEquals(20f, heights.last(), 0.001f)
        assertEquals(10f, heights[half - 1], 0.001f)
        sendCube()
        pressInDialog(R.string.send_show_printer)
        waitFor("the running job and its 3D snapshot") {
            val job = jobs.singleOrNull()
            job?.record?.outcome == JobOutcome.PRINTING && job.snapshot?.isFile == true
        }
        assertTab(R.string.tab_printer)
        assertShown(text(R.string.state_preparing))
        val scene = model(0f).shownGeometry.scene
        assertArrayEquals(heights, scene.layerHeights, 0f)

        fake.publishLayer("RUNNING", 0, total, minutes = 84, fan = 0)
        assertShown(text(R.string.state_printing))
        status(0, total, 84)
        assertEquals(0, printers.status.partFanPercent)
        assertTrue(exists(hasText("0 %")))
        val dashboard = model(0f)
        assertSame(scene, dashboard.shownGeometry.scene)
        val before = cube("000", dashboard)

        fake.publishLayer("RUNNING", half, total, minutes = 42, fan = 80)
        status(half, total, 42)
        assertEquals(80, printers.status.partFanPercent)
        assertTrue(exists(hasText("80 %")))
        assertShown("65 °C")
        assertShown("220 °C")
        assertSame("the same view animates the next layer", dashboard, model(heights[half - 1], glowing = true))
        val halfway = cube("050", dashboard)

        // The full-screen overlay and the model stay at the same layer when the activity is rebuilt.
        press(R.string.hero_fullscreen)
        assertWhole(text(R.string.hero_fullscreen_close))
        rebuild()
        assertFalse(exists(tab(R.string.tab_printer)))
        assertWhole(text(R.string.hero_fullscreen_close))
        status(half, total, 42)
        assertSame("rotation reuses the decoded geometry", scene, model(10f, glowing = true).shownGeometry.scene)
        picture("fullscreen")
        press(R.string.hero_fullscreen_close)
        assertTab(R.string.tab_printer)
        press(R.string.hero_fullscreen)
        systemBack()
        assertTab(R.string.tab_printer)
        press(R.string.print_pause)
        assertShown(text(R.string.state_paused))
        model(10f, glowing = true)
        press(R.string.print_resume)
        assertShown(text(R.string.state_printing))

        // Even the right printer and job id cannot identify the contents of another plate.
        fake.publishLayer("RUNNING", half, total, minutes = 42, fan = 80, plate = 2)
        waitFor("plate 2 in the G-code path") { printers.status.plateIndex == 2 }
        noModel()
        fake.publishLayer("RUNNING", total, total, minutes = 0, fan = 0)
        assertShown(text(R.string.print_layer, total, total))
        fake.finishJob()
        waitFor("the completed job") { jobs.single().record.outcome == JobOutcome.FINISHED }
        assertShown(text(R.string.state_finished))
        assertShown("100\u2009%")
        val finished = cube("100", model(20f))
        compare(before, halfway, finished)

        // Idle keeps the last completed model. A print started elsewhere must never show it.
        fake.gcodeState = "IDLE"
        fake.publishStatus()
        assertShown(text(R.string.state_idle))
        model(20f)
        fake.jobName = "Pyramide"
        fake.echoesJobId = false
        fake.publishLayer("RUNNING", 12, 80, minutes = 19, fan = 40)
        assertShown("Pyramide")
        noModel()
        shot("foreign")
        readInfo(text(R.string.job_3d_missing), text(R.string.job_3d_missing_info))

        openTab(R.string.tab_history)
        press("Block")
        val history = model(20f)
        assertArrayEquals(heights, history.shownGeometry.scene.layerHeights, 0f)
        picture("history")
        turn(history)
    }

    private fun status(layer: Int, total: Int, minutes: Int) {
        assertShown(text(R.string.print_layer, layer, total))
        assertShown(text(R.string.print_remaining, Format.minutes(minutes)))
        assertShown("${layer * 100 / total}\u2009%")
    }

    private fun noModel() {
        assertShown(text(R.string.job_3d_missing))
        assertFalse(exists(hasText(text(R.string.job_3d_missing_info))))
        assertTrue(GlViews.find(root).none { it is JobView })
    }

    /** Wait for both the asynchronous mesh load and the progress target passed to the renderer. */
    private fun model(height: Float, glowing: Boolean = false): JobView {
        fun view() = GlViews.find(root).filterIsInstance<JobView>().singleOrNull()
        waitFor("the cube printed up to $height mm") {
            val job = view() ?: return@waitFor false
            val scene = job.shownGeometry.scene
            // (until the bodies are worked out, a new view shows the plate of the job alone)
            if (scene.meshes.size != 1 || job.shownGeometry.isEmpty) return@waitFor false
            val (mm, glow) = (job.snapshotRenderer() as JobRenderer).progress.resolve(scene)
            abs(mm - height) < 0.001f && glow == glowing
        }
        assertFalse(exists(hasText(text(R.string.job_3d_missing))))
        return checkNotNull(view())
    }

    private fun picture(name: String) {
        idle()
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        val bitmap = GlViews.screenshot(root)
        try {
            Screens.directory?.let { directory ->
                directory.mkdirs()
                File(directory, "dashboard-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** [glare]: pixels in the light of the layer in work, in all of the picture; [onTheWall]: those on the front wall at half its height. */
    private data class Cube(val low: GlPicture, val high: GlPicture, val glare: Int, val onTheWall: Int)

    private fun cube(name: String, view: JobView): Cube {
        picture(name)
        val frame = GlViews.pictures(view).single().picture
        val box = view.shownGeometry
        // Sample the front wall well above and below the middle of the print.
        fun wall(z: Float): GlPicture {
            val x = (box.low[0] + box.high[0]) / 2
            val p = view.shownCamera.pixel(x, box.low[1], z, frame.width, frame.height)
            return frame.around(p[0], p[1], 10, 8)
        }
        return Cube(wall(4f), wall(16f), frame.count(condition = JobPictures.layerLight), wall(10f).count(condition = JobPictures.layerLight))
    }

    private fun compare(before: Cube, halfway: Cube, finished: Cube) {
        // First the lower patch changes from wireframe to solid. Only then does the upper one.
        val bottom = before.low.difference(halfway.low) to halfway.low.difference(finished.low, tolerance = 20)
        val top = before.high.difference(halfway.high, tolerance = 20) to halfway.high.difference(finished.high)
        val light = listOf(before.glare, halfway.glare, finished.glare)
        val onTheWall = listOf(before.onTheWall, halfway.onTheWall, finished.onTheWall)
        println("Dashboard, fraction of changed pixels 0–50 and 50–100%: bottom $bottom, top $top, bright pixels $light, of them on the wall at the layer in work $onTheWall")
        assertTrue("the base is printed first: $bottom", bottom.first > 0.8f && bottom.second < 0.1f)
        assertTrue("the top is printed last: $top", top.first < 0.1f && top.second > 0.8f)
        assertTrue("the active layer glows: $light", halfway.glare > maxOf(before.glare, finished.glare) + 100)
        // the light lies on the cube itself, at the height of the layer in work, and only while that layer is printed
        assertTrue("the light of the active layer is on the wall: $onTheWall", halfway.onTheWall > 20 && before.onTheWall == 0 && finished.onTheWall == 0)
    }

    private fun turn(view: JobView) {
        val yaw = view.shownCamera.yaw
        val down = SystemClock.uptimeMillis()
        fun finger(ms: Long, action: Int, x: Float) {
            val event = MotionEvent.obtain(down, down + ms, action, view.width * x, view.height / 2f, 0)
            try {
                assertTrue(view.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        finger(0, MotionEvent.ACTION_DOWN, 0.3f)
        finger(24, MotionEvent.ACTION_MOVE, 0.4f)
        finger(48, MotionEvent.ACTION_MOVE, 0.6f)
        finger(72, MotionEvent.ACTION_UP, 0.6f)
        assertTrue("the history model turned", abs(view.shownCamera.yaw - yaw) > 15f)
    }
}
