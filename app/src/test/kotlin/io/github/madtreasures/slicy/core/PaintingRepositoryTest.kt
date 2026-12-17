package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.journey.TestModels
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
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
class PaintingRepositoryTest {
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

    private fun EngineState.top(dx: Double = 0.0): Ray {
        val copy = scene.objects.single().instances.single()
        val x = (copy.min.x + copy.max.x) * 0.5 + dx
        val y = (copy.min.y + copy.max.y) * 0.5 + 1.0
        return Ray(Vec3(x, y, copy.max.z + 5.0), Vec3(0.0, 0.0, -1.0))
    }

    @Test
    fun queuedStrokesCancelUndoCommitAndFilamentRemovalRespectTheSessionAndArchive() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        val cube = folder.newFile("Box.stl")
        TestModels.cube(cube, 12f)
        repo.open(listOf(Uri.fromFile(cube)))
        repo.await()
        repo.select(0)
        repo.beginPainting(PaintKind.COLOR)
        assertNull("one filament", repo.await().paint)
        repo.slice()
        val before = repo.await()
        val result = checkNotNull(before.slice)
        val archive = result.file.readBytes()
        repo.beginPainting(PaintKind.SUPPORT)
        val entered = repo.await()
        assertEquals(PaintKind.SUPPORT, entered.paint!!.session.kind)
        repo.addPlate()
        repo.clearPlate()
        repo.select(-1)
        assertEquals(0, repo.await().selectedObject)
        assertEquals(1, repo.state.value.scene.plates.size)
        repo.paintSamples(listOf(before.top(-3.0)), start = true, end = false)
        val down = checkNotNull(repo.await().paint)
        assertTrue(down.session.stroke)
        assertTrue(down.cursor?.hit == true)
        assertTrue(down.surface.triangleCount > 0)
        repo.paintSamples(List(100) { before.top(-3.0 + 0.06 * it) }, start = false, end = false)
        repo.paintSamples(emptyList(), start = false, end = true)
        val up = repo.await()
        assertSame(entered.meshes.single(), up.meshes.single())
        val stroke = checkNotNull(up.paint)
        assertNull(stroke.cursor)
        assertEquals(1, stroke.session.undoSteps)
        assertTrue(stroke.session.canUndo)
        repo.paintUndo()
        val undone = checkNotNull(repo.await().paint)
        assertFalse(undone.session.modified)
        assertTrue(undone.session.canRedo)
        assertEquals(0, undone.surface.triangleCount)
        repo.endPainting(true)
        assertSame(result, repo.await().slice)

        repo.beginPainting(PaintKind.SEAM)
        repo.await()
        repo.paintSamples(listOf(before.top()), start = true, end = true)
        repo.endPainting(false)
        val canceled = repo.await()
        assertSame(result, canceled.slice)
        assertArrayEquals(archive, result.file.readBytes())
        assertNull(canceled.meshes.single().marks)

        // Commit without waiting between the last motion events and the Done action.
        repo.beginPainting(PaintKind.SEAM)
        repo.await()
        repo.paintSamples(listOf(before.top()), start = true, end = false)
        repo.paintSamples(emptyList(), start = false, end = true)
        repo.endPainting(true)
        val applied = repo.await()
        assertNull(applied.paint)
        assertTrue(applied.scene.objects.single().paint.seam)
        assertTrue(applied.slices.isEmpty())
        assertFalse(result.file.exists())
        val marks = checkNotNull(applied.meshes.single().marks)
        assertTrue(marks.triangleCount > 0)
        repo.moveInstance(0, 0, 1.0, 0.0)
        assertSame(marks, repo.await().meshes.single().marks)

        val filament = applied.catalog.projectFilaments.single().let { FilamentChoice(it.preset, it.color, it.extruder) }
        repo.setFilaments(listOf(filament, filament.copy(color = "#0000FF"), filament.copy(color = "#00FF00")))
        repo.await()
        repo.beginPainting(PaintKind.COLOR)
        val painting = repo.await()
        repo.paintBrush(Brush(PaintTool.TRIANGLE, 1.0, 3))
        repo.paintSamples(listOf(painting.top()), start = true, end = true)
        repo.endPainting(true)
        val colored = repo.await()
        assertEquals(listOf(1, 3), colored.scene.filamentsUsed)
        assertTrue(colored.scene.objects.single().paint.color)
        repo.removeFilament(2)
        val remapped = repo.await()
        assertEquals(listOf(1, 2), remapped.scene.filamentsUsed)
        val mesh = remapped.meshes.single().data
        assertTrue((0 until mesh.partCount).any { mesh.partFilament(it) == 2 })
        repo.applyPrinterSetup(null, emptyMap(), listOf(filament))
        val reduced = repo.await()
        assertEquals(listOf(1), reduced.scene.filamentsUsed)
        assertFalse(reduced.scene.objects.single().paint.color)
        assertTrue(reduced.scene.objects.single().paint.seam)
        assertEquals(marks.triangleCount, reduced.meshes.single().marks!!.triangleCount)

        // Opening a second file during painting waits for the editor to close.
        repo.beginPainting(PaintKind.SEAM)
        repo.await()
        repo.open(listOf(Uri.fromFile(cube)))
        assertEquals(1, repo.await().scene.objects.size)
        repo.endPainting(false)
        assertEquals(2, repo.await().scene.objects.size)
    }
}
