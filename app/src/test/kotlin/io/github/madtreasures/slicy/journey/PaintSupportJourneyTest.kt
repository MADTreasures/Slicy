package io.github.madtreasures.slicy.journey

import android.os.SystemClock
import android.view.MotionEvent
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.SupportEnforcers
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.gl.Mat4
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercise the phone's gestures, including the view of faces initially hidden behind the part. */
abstract class PaintSupportAndSeamJourney : PaintJourney() {
    protected fun lookAt(yaw: Float, pitch: Float) {
        val view = plate
        val camera = view.shownCamera
        val down = SystemClock.uptimeMillis()
        var time = down
        val centerX = view.width / 2f
        val centerY = view.height / 2f
        val radius = minOf(view.width, view.height) * 0.15f
        fun touch(action: Int, centerHeight: Float, angle: Double = 0.0) {
            val count = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) 1 else 2
            val properties = Array(count) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(count) { i ->
                val distance = if (i == 0) -radius else radius
                MotionEvent.PointerCoords().apply {
                    x = centerX + distance * cos(angle).toFloat()
                    y = centerHeight + distance * sin(angle).toFloat()
                    pressure = 1f
                    size = 1f
                }
            }
            val pointer = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) 1 else 0
            val flags = action or (pointer shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            val event = MotionEvent.obtain(down, time, flags, count, properties, points, 0, 0, 1f, 1f, 0, 0, 0x1002, 0)
            try {
                assertTrue(view.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
            time += 16
        }

        // Drag side by side to tilt. At the end of the drag, twist around the midpoint.
        val travel = (pitch - camera.pitch) * view.height / 180f
        val start = centerY - travel / 2f
        val end = centerY + travel / 2f
        touch(MotionEvent.ACTION_DOWN, start)
        touch(MotionEvent.ACTION_POINTER_DOWN, start)
        touch(MotionEvent.ACTION_MOVE, end)
        val turn = Math.toRadians(((camera.yaw - yaw + 540f) % 360f - 180f).toDouble())
        for (step in 1..12) touch(MotionEvent.ACTION_MOVE, end, turn * step / 12)
        touch(MotionEvent.ACTION_POINTER_UP, end, turn)
        touch(MotionEvent.ACTION_UP, end, turn)
        idle()
        val delta = (view.shownCamera.yaw - yaw + 540f) % 360f - 180f
        assertEquals(0f, delta, 0.01f)
        assertEquals(pitch, view.shownCamera.pitch, 0.01f)
    }

    protected fun sliceAndReturn(): SliceOutcome {
        if (engine.selectedObject >= 0) press(R.string.action_deselect)
        press(R.string.action_slice)
        waitFor("the freshly sliced plate", 900) { engine.busy == null && engine.slice != null }
        val outcome = checkNotNull(engine.slice)
        assertTrue(outcome.result.errors.toString(), outcome.result.printable)
        assertShown(text(R.string.preview_title))
        press(R.string.action_back)
        assertTab(R.string.tab_files)
        return outcome
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintSupportJourneyTest : PaintSupportAndSeamJourney() {
    @Test
    fun onlyThePaintedArmGetsSupportsAfterEnablingThem() {
        // The same T as in the engine's PaintToolsTest, with a bar at z 30..35 mm.
        val model = File("../engine/src/test/resources/models/tshape.stl").canonicalFile
        assertTrue(model.path, model.isFile)
        launchWith(model)
        waitFor("the T on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        val copy = engine.scene.objects.single().instances.single()
        assertEquals(40.0, copy.max.x - copy.min.x, 0.001)
        assertEquals(35.0, copy.max.z, 0.001)
        assertEquals(SupportEnforcers.NONE, engine.scene.objects.single().supportEnforcers)

        enter(PaintKind.SUPPORT)
        radius(4.0)
        press(R.string.paint_more)
        pressInDialog(R.string.paint_overhangs)
        pressInDialog(R.string.action_ok)
        assertEquals(45.0, paint.brush.overhangAngle, 0.001)
        assertEquals(PaintState.ENFORCER, paint.brush.state)
        // A stroke on the vertical stem must not even add an undo step.
        stroke((12..17).map { front(0.0, it.toDouble()) })
        history(0)
        assertEquals(0, paint.surface.triangleCount)

        lookAt(0f, -65f)
        assertTrue(plate.shownCamera.eye()[2] < 0f)
        val middleY = (copy.min.y + copy.max.y) / 2
        stroke(listOf(4, 7, 11).map { Vec3(copy.min.x + it, middleY, 30.0) })
        history(1)
        val triangles = paint.surface.triangleCount
        assertTrue("painted triangles under the arm: $triangles", triangles > 0)
        for (chunk in paint.surface.chunks.values) {
            for (range in chunk.ranges) {
                assertEquals(PaintKind.SUPPORT, range.kind)
                assertEquals(PaintState.ENFORCER, range.state)
            }
            for (index in chunk.indices) {
                val p = index * 3
                val point = Mat4.transform(copy.matrix, chunk.positions[p], chunk.positions[p + 1], chunk.positions[p + 2])
                assertTrue(point[0].toDouble() in copy.min.x - 0.01..copy.min.x + 15.01)
                assertEquals(30f, point[2], 0.01f)
            }
        }
        press(R.string.paint_undo)
        history(0, 1)
        assertEquals(0, paint.surface.triangleCount)
        press(R.string.paint_redo)
        history(1)
        assertEquals(triangles, paint.surface.triangleCount)
        done()
        assertEquals(SupportEnforcers.SUPPORTS_OFF, engine.scene.objects.single().supportEnforcers)
        assertShown(text(R.string.paint_enable_support))
        readInfo(text(R.string.paint_enable_support), text(R.string.paint_enable_support_info))
        val off = sliceAndReturn()
        assertFalse(off.result.supportUsed)
        assertTrue(checkNotNull(off.toolpaths).roles.none { it.toInt() in 14..17 })

        selectCube()
        press(R.string.paint_enable_support)
        waitFor("manual supports") {
            engine.busy == null && engine.scene.objects.single().supportEnforcers == SupportEnforcers.MANUAL
        }
        assertNull(engine.slice)
        assertFalse(exists(clickable(text(R.string.paint_enable_support))))
        val on = sliceAndReturn()
        assertTrue(on.result.supportUsed)

        // libslic3r roles 14..17 are support, interface, transition and support ironing.
        val paths = checkNotNull(on.toolpaths)
        val support = (0 until paths.vertexCount).filter { paths.roles[it].toInt() in 14..17 }
        assertTrue("support vertices: ${support.size}", support.size > 100)
        for (index in support) {
            val x = paths.positions[index * 3] - copy.min.x
            val z = paths.positions[index * 3 + 2]
            assertTrue("support outside the left arm at x=$x, z=$z", x in -5.0..17.5 && z <= 30f)
        }
    }
}
