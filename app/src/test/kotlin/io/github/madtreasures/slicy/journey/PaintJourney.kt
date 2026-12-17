package io.github.madtreasures.slicy.journey

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.gl.GlPicture
import io.github.madtreasures.slicy.gl.GlViews
import io.github.madtreasures.slicy.gl.Mat4
import io.github.madtreasures.slicy.gl.PAINT_OFFSET_DP
import io.github.madtreasures.slicy.gl.PlateView
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** The same renderer and coordinates as on the phone, with Android touch events sent to its view. */
abstract class PaintJourney : ModelJourney() {
    protected val paint: Painting get() = checkNotNull(engine.paint)
    protected val plate: PlateView get() = checkNotNull(find(activity.window.decorView))

    protected fun selectCube() {
        if (engine.selectedObject < 0) tapPlate(0.5f, 0.5f)
        waitFor("the selected object") { engine.selectedObject == 0 && engine.busy == null }
    }

    protected fun addColour() {
        selectCube()
        assertEquals(1, engine.catalog.projectFilaments.size)
        press(R.string.paint_entry)
        assertShown(text(R.string.filament_add))
        pressInDialog(R.string.paint_color)
        press(R.string.filament_add)
        waitFor("the new filament") { engine.catalog.projectFilaments.size == 2 && engine.busy == null }
        press("2 · " + engine.catalog.projectFilaments.last().label)
        rule.onNode(hasSetTextAction()).performTextReplacement("FF4812")
        pressInDialog(R.string.action_ok)
        waitFor("a second, orange colour") { engine.catalog.projectFilaments.last().color == "#FF4812" && engine.busy == null }
        press(R.string.action_back)
    }

    protected fun enter(kind: PaintKind) {
        selectCube()
        press(R.string.paint_entry)
        val title = when (kind) {
            PaintKind.COLOR -> R.string.paint_color
            PaintKind.SUPPORT -> R.string.paint_support
            PaintKind.SEAM -> R.string.paint_seam
        }
        pressInDialog(title)
        waitFor("the $kind session") { engine.busy == null && engine.paint?.session?.kind == kind }
        assertShown(text(title))
        assertFalse(exists(tab(R.string.tab_files)))
        assertFalse(exists(clickable(text(R.string.action_slice))))
        assertEquals(0, paint.session.undoSteps)
        assertEquals(0, paint.session.redoSteps)
    }

    protected fun done() {
        press(R.string.paint_done)
        waitFor("the applied painting") { engine.paint == null && engine.busy == null }
        assertTab(R.string.tab_files)
    }

    protected fun radius(mm: Double) {
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(mm.toFloat()) }
        idle()
        assertEquals(mm, paint.brush.radius, 0.01)
    }

    protected fun history(undo: Int, redo: Int = 0) {
        waitFor("$undo undo, $redo redo") {
            !paint.pending && !paint.session.stroke && paint.session.undoSteps == undo && paint.session.redoSteps == redo
        }
        assertEquals(undo > 0, paint.session.canUndo)
        assertEquals(redo > 0, paint.session.canRedo)
        assertEquals(null, paint.cursor)
    }

    protected fun front(dx: Double, z: Double): Vec3 {
        val copy = engine.scene.objects.single().instances.single()
        return Vec3((copy.min.x + copy.max.x) / 2 + dx, copy.min.y, z)
    }

    protected fun stripe(name: String? = null) = stroke((-5..5).map { front(it.toDouble(), 10.0) }, name)

    /** Project a point on the model. The finger touches below the point at which the brush aims. */
    private fun PlateView.project(point: Vec3): Offset {
        val camera = shownCamera
        val matrix = Mat4.multiply(camera.projection(width.toFloat() / height), camera.view())
        val p = Mat4.transform(matrix, point.x.toFloat(), point.y.toFloat(), point.z.toFloat())
        return Offset(width * (1f + p[0] / p[3]) / 2, height * (1f - p[1] / p[3]) / 2)
    }

    /**
     * A single down-to-up sequence, including all samples. With [name] the finger stays down until
     * the real renderer has drawn the stroke and the ring at its end, inside the screen of Compose.
     */
    protected fun stroke(points: List<Vec3>, name: String? = null) {
        val view = plate
        val projected = points.map { view.project(it) }
        val middle = projected[projected.size / 2]
        val before = if (name == null) null else patch(view, middle)
        val offset = PAINT_OFFSET_DP * view.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        var time = down
        fun event(action: Int, point: Offset) {
            val y = point.y + offset
            assertTrue("touch in the plate view", point.x in 0f..view.width.toFloat() && y in 0f..view.height.toFloat())
            val motion = MotionEvent.obtain(down, time, action, point.x, y, 0)
            try {
                assertTrue(view.dispatchTouchEvent(motion))
            } finally {
                motion.recycle()
            }
            time += 12L
        }

        event(MotionEvent.ACTION_DOWN, projected.first())
        try {
            for (p in projected.drop(1)) event(MotionEvent.ACTION_MOVE, p)
            if (name != null) {
                val end = points.last()
                waitFor("the brush at $end and a painted surface") {
                    val hit = paint.cursor
                    hit != null && hit.hit && abs(hit.point.x - end.x) < 0.1 && abs(hit.point.y - end.y) < 0.1 &&
                        abs(hit.point.z - end.z) < 0.1 && paint.surface.triangleCount > 0
                }
                idle()
                // The centre of the stroke is away from the cursor. Its pixels must show the paint.
                val difference = patch(view, middle).difference(checkNotNull(before), tolerance = 20)
                assertTrue("the brush changed ${100 * difference}% of the sampled area", difference > 0.6f)
                val bitmap = GlViews.screenshot(activity.window.decorView)
                try {
                    Screens.directory?.let { dir ->
                        dir.mkdirs()
                        File(dir, "paint-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                } finally {
                    bitmap.recycle()
                }
                checks.assertExplanationsAreHidden()
                checks.assertNothingIsCut(name)
            }
        } finally {
            event(MotionEvent.ACTION_UP, projected.last())
        }
        idle()
    }

    private fun patch(view: PlateView, at: Offset): GlPicture =
        GlViews.pictures(view).single().picture.around(at.x, at.y, 6)
}
