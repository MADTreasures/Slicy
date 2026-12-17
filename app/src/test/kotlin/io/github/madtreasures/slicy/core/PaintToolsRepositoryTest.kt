package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.SupportEnforcers
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.journey.TestModels
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PaintToolsRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun EngineRepository.await(): EngineState {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val now = state.value
            if (now.busy == null && now.paint?.pending != true) {
                assertEquals(now.startError, EngineStatus.READY, now.status)
                return now
            }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(180)) { "Still busy: ${now.busy}" }
            Thread.sleep(10)
        }
    }

    private fun EngineRepository.tapTop() {
        val scene = state.value.scene
        val copy = scene.objects.single().instances.single { it.plate == scene.currentPlate }
        val x = (copy.min.x + copy.max.x) / 2
        val y = (copy.min.y + copy.max.y) / 2 + 1.0
        val ray = Ray(Vec3(x, y, copy.max.z + 5.0), Vec3(0.0, 0.0, -1.0))
        paintSamples(listOf(ray), start = true, end = true)
    }

    @Test
    fun supportFixUsesOnlyCommittedMarksAndHeightRangeUsesTheSelectedCopy() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val prefs = Prefs(app)
        val repo = EngineRepository(app, prefs)
        repo.start()
        repo.await()
        val cube = folder.newFile("Cube.stl")
        TestModels.cube(cube, 12f)
        repo.open(listOf(Uri.fromFile(cube)))
        repo.await()
        repo.select(0)
        repo.beginPainting(PaintKind.SUPPORT)
        val smart = repo.await().paint!!.brush.copy(tool = PaintTool.SMART_FILL, fillAngle = 25.0)
        repo.paintBrush(smart.copy(overhangAngle = 30.0))
        repo.tapTop()
        assertEquals(0, repo.await().paint!!.surface.triangleCount)
        repo.paintBrush(smart)
        repo.tapTop()
        assertEquals(2, repo.await().paint!!.surface.triangleCount)
        repo.endPainting(true)
        assertEquals(SupportEnforcers.SUPPORTS_OFF, repo.await().scene.objects.single().supportEnforcers)
        repo.slice()
        val sliced = checkNotNull(repo.await().slice)
        assertFalse(sliced.result.supportUsed)

        // Even an object with an existing enforcer cannot change settings during a session.
        repo.beginPainting(PaintKind.SUPPORT)
        repo.await()
        repo.enablePaintSupports()
        repo.endPainting(false)
        val canceled = repo.await()
        assertSame(sliced, canceled.slice)
        assertEquals(SupportEnforcers.SUPPORTS_OFF, canceled.scene.objects.single().supportEnforcers)
        repo.enablePaintSupports()
        val supported = repo.await()
        assertEquals(SupportEnforcers.MANUAL, supported.scene.objects.single().supportEnforcers)
        assertNull(supported.slice)
        assertTrue(supported.slices.isEmpty())
        assertFalse(sliced.file.exists())
        assertEquals("1", prefs.selections.processOverrides["enable_support"])
        assertTrue(prefs.selections.processOverrides.getValue("support_type").endsWith("(manual)"))

        val first = supported.catalog.projectFilaments.single().let { FilamentChoice(it.preset, it.color, it.extruder) }
        repo.setFilaments(listOf(first, first.copy(color = "#0090FF")))
        repo.await()
        repo.setCopies(0, 2)
        repo.await()
        repo.moveToPlate(0, 1, -1)
        repo.await()
        repo.selectPlate(1)
        repo.await()
        repo.setScale(0, 2.0)
        repo.await()
        repo.select(0)
        repo.beginPainting(PaintKind.COLOR)
        val editor = checkNotNull(repo.await().paint)
        assertEquals(1, editor.instanceIndex)
        val band = editor.brush.copy(tool = PaintTool.HEIGHT_RANGE, height = 1.5)
        repo.paintBrush(band)
        repo.paintHeightRange(Double.NaN)
        repo.paintFillGaps(Double.POSITIVE_INFINITY)
        assertSame(editor.surface, repo.await().paint!!.surface)
        // Only the second copy reaches 17 mm. The queued action must keep its original state.
        repo.paintHeightRange(17.0)
        repo.paintBrush(band.copy(state = PaintState.NONE, height = 3.0))
        val painted = checkNotNull(repo.await().paint)
        assertTrue(painted.surface.triangleCount > 0)
        assertEquals(1, painted.session.undoSteps)
        assertEquals(PaintState.NONE, painted.brush.state)
        repo.paintUndo()
        assertEquals(0, repo.await().paint!!.surface.triangleCount)
        repo.paintRedo()
        assertEquals(painted.surface.triangleCount, repo.await().paint!!.surface.triangleCount)

        repo.paintClear()
        repo.paintBrush(editor.brush.copy(radius = 0.6))
        repo.tapTop()
        val spot = checkNotNull(repo.await().paint)
        assertTrue(spot.surface.triangleCount > 0)
        repo.paintFillGaps(5.0)
        val filled = checkNotNull(repo.await().paint)
        assertEquals(spot.session.undoSteps + 1, filled.session.undoSteps)
        assertEquals(0, filled.surface.triangleCount)
        repo.paintUndo()
        assertEquals(spot.surface.triangleCount, repo.await().paint!!.surface.triangleCount)
        repo.endPainting(false)
        assertNull(repo.await().paint)
    }
}
