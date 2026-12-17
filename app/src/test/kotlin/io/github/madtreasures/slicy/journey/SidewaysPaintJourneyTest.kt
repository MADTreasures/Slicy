package io.github.madtreasures.slicy.journey

import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.PaintKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Opening another model must not silently finish or discard an edit in progress. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidewaysPaintJourneyTest : PaintJourney() {
    @Test
    fun aRebuiltScreenKeepsTheStrokeAndAnIncomingModelWaitsForDone() {
        openCube()
        selectCube()
        val workspace = plate.shownCamera
        enter(PaintKind.SEAM)
        val closeUp = plate.shownCamera
        assertTrue(closeUp.distance < workspace.distance)
        assertThePlateHasRoom()
        assertWhole(text(R.string.paint_done))
        assertWhole(text(R.string.paint_triangle))
        assertWhole(text(R.string.paint_block))
        assertWhole(text(R.string.paint_erase))
        shot("seam")
        stroke(listOf(front(0.0, 10.0)))
        history(1)
        val count = paint.surface.triangleCount
        assertTrue(count > 0)

        rebuild()
        waitFor("the paint tools after recreation") { exists(clickable(text(R.string.paint_done))) }
        assertEquals(closeUp, plate.shownCamera)
        assertEquals(count, paint.surface.triangleCount)
        deliver(view(File(folder.root, "Second.stl").also { TestModels.cube(it, 12f) }))
        assertEquals(null, engine.busy)
        assertEquals(1, engine.scene.objects.size)
        assertEquals(PaintKind.SEAM, paint.session.kind)
        press(R.string.paint_undo)
        history(0, 1)
        assertEquals(0, paint.surface.triangleCount)
        press(R.string.paint_redo)
        history(1)
        assertEquals(count, paint.surface.triangleCount)
        done()
        waitFor("both objects on the plate", 60) { engine.busy == null && engine.scene.objects.size == 2 }
        assertEquals(workspace, plate.shownCamera)
        assertTrue(engine.scene.objects.first().paint.seam)
        assertTrue(!engine.scene.objects.last().paint.seam)
    }
}
