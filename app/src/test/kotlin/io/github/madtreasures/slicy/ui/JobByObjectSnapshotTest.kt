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
import io.github.madtreasures.slicy.core.history.layerRuns
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.gl.JobMesh
import io.github.madtreasures.slicy.gl.JobProgress
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A plate printed object after object, from the slicer to the 3D view of the job: each body follows its own object. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class JobByObjectSnapshotTest {
    @get:Rule val folder = TemporaryFolder()

    private fun EngineRepository.await(): EngineState {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val now = state.value
            if (now.busy == null) {
                assertEquals(now.startError, EngineStatus.READY, now.status)
                return now
            }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(300)) { "Still busy: ${now.busy}" }
            Thread.sleep(10)
        }
    }

    /** The height of the top of a body on the plate (mm). */
    private fun JobMesh.summit(): Float {
        var top = Float.NEGATIVE_INFINITY
        for (i in 0 until positions.size / 3) {
            val z = matrix[2] * positions[i * 3] + matrix[6] * positions[i * 3 + 1] + matrix[10] * positions[i * 3 + 2] + matrix[14]
            if (z > top) top = z
        }
        return top
    }

    @Test
    fun eachObjectOfAJobPrintedObjectAfterObjectIsFoundInTheRunOfLayersItIsPrintedIn() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        val models = File("../engine/src/test/resources/models").canonicalFile
        // a cube of 20 mm and a T of 35 mm, far enough apart for the nozzle to pass between them
        repo.open(listOf(Uri.fromFile(File(models, "cube20.stl")), Uri.fromFile(File(models, "tshape.stl"))))
        val opened = repo.await()
        assertEquals(2, opened.scene.objects.size)
        for ((index, x) in listOf(60.0, 220.0).withIndex()) {
            val copy = opened.scene.objects[index].instances.single()
            repo.moveInstance(index, copy.index, x - (copy.min.x + copy.max.x) / 2, 160.0 - (copy.min.y + copy.max.y) / 2)
            repo.await()
        }
        assertNull(runBlocking { repo.setSetting(EngineSession.SCOPE_PROCESS, "print_sequence", "by object") })
        repo.await()
        repo.slice()
        val state = repo.await()
        val slice = state.slice!!
        assertTrue(slice.result.errors.toString(), slice.result.printable)

        // one run of layers per object, counted on from one to the next as the printer counts them
        val heights = slice.layerHeights!!
        val runs = layerRuns(heights)
        assertEquals(2, runs.size)
        val tops = listOf(heights[runs[1] - 1], heights[heights.size - 1])
        assertEquals(setOf(20f, 35f), tops.map { Math.round(it * 10) / 10f }.toSet())
        assertEquals(8, slice.runAreas!!.size)

        // what a send keeps of the plate, read back as the dashboard reads it
        val details = JobDetails.of(state, slice)
        val file = folder.newFile()
        JobSnapshot.write(file, details.snapshot!!)
        assertEquals(8, JobSnapshot.read(file)!!.header.runAreas.size)
        val record = JobRecord("1", "Two", 1L, JobPrinter("a", "First", "", "abc"), 1, JobEstimate(), "Two.gcode.3mf", "1")
        val scene = readJobScene(JobEntry(record, null, null, file))!!
        assertEquals(2, scene.meshes.size)
        assertEquals(setOf(0, 1), scene.meshes.map { it.run }.toSet())
        // each body is in the run that ends at its top
        for (mesh in scene.meshes) assertEquals("the body of run ${mesh.run}", tops[mesh.run], mesh.summit(), 0.3f)
        // while the printer is at the first layer of the second object, the first object is finished
        assertEquals(1, JobProgress.layer(runs[1] + 1, heights.size).run(scene))
        assertEquals(0, JobProgress.layer(runs[1], heights.size).run(scene))
    }
}
