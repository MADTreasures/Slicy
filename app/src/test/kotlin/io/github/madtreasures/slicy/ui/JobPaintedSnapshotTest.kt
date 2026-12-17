package io.github.madtreasures.slicy.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.history.JobDetails
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.gl.JobGeometry
import io.github.madtreasures.slicy.gl.JobMesh
import io.github.madtreasures.slicy.gl.JobScene
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class JobPaintedSnapshotTest {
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

    @Test
    fun twoPaintedSpotsInsideAConcaveCornerStillFaceOutward() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        repo.open(listOf(Uri.fromFile(File("../engine/src/test/resources/models/tshape.stl").canonicalFile)))
        val first = repo.await().catalog.projectFilaments.single().let { FilamentChoice(it.preset, it.color, it.extruder) }
        repo.setFilaments(listOf(first, first.copy(color = "#0000FF")))
        val copy = repo.await().scene.objects.single().instances.single()
        val x = copy.min.x + 7
        val y = (copy.min.y + copy.max.y) / 2
        repo.select(0)
        repo.beginPainting(PaintKind.COLOR)
        repo.await()
        repo.paintBrush(Brush(PaintTool.SPHERE, 1.5, 2))
        // At the inside of the T, hit the stem from the left and the arm from below.
        for (direction in listOf(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0))) {
            repo.paintSamples(listOf(Ray(Vec3(x, y, 15.0), direction)), start = true, end = true)
            repo.await()
        }
        repo.endPainting(true)
        val state = repo.await()
        assertTrue(state.scene.objects.single().paint.color)
        val colors = intArrayOf(0xFF00AE42.toInt(), 0xFF0000FF.toInt())
        val source = JobDetails.snapshotOf(state.scene, state.meshes, colors, null, 35f, 1)!!
        val file = folder.newFile()
        JobSnapshot.write(file, source)
        val record = JobRecord("1", "T", 1L, JobPrinter("a", "First", "", "abc"), 1, JobEstimate(), "T.gcode.3mf", "1")
        val scene = readJobScene(JobEntry(record, null, null, file))!!
        val painted = JobGeometry(scene).parts.single { it.mesh.color == colors[1] }
        // Treating these patches as a closed body would reverse both of them.
        val guessed = JobMesh(painted.mesh.positions, painted.mesh.indices, painted.mesh.matrix)
        assertTrue(JobGeometry(JobScene(meshes = listOf(guessed))).parts.single().inverted)
        assertFalse(painted.inverted)
    }
}
