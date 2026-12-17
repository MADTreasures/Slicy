package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.net.Uri
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Notice
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.step.StepServiceFixture.await
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.StepOptions
import io.github.madtreasures.slicy.journey.TestModels
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepImportFailureTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Fault { DEAD_ON_BIND, DIED, TIMEOUT, FAILED, DAMAGED_HANDOFF, CANCEL }

    @Test
    fun aLostWorkerOrDamagedResultLeavesTheAppUsableAndTheSlicedPlateIntact() {
        val input = File(StepServiceFixture.samples(), "box.step")
        val app = ApplicationProvider.getApplicationContext<Application>()
        var timeout = 120_000L
        val repo = EngineRepository(app, Prefs(app)) { StepClient(app, timeoutMs = timeout, cancelGraceMs = 100) }
        repo.start()
        await("initialization", 180) { repo.state.value.busy == null }
        assertEquals(repo.state.value.startError, EngineStatus.READY, repo.state.value.status)
        val cube = folder.newFile("Cube.stl")
        TestModels.cube(cube, 12f)
        repo.open(listOf(Uri.fromFile(cube)))
        await("existing project") { repo.state.value.busy == null }
        repo.slice()
        await("existing slice", 180) { repo.state.value.busy == null }
        val before = repo.state.value
        val savedSlice = checkNotNull(before.slice).file
        val bytes = savedSlice.readBytes()
        val original = before.scene.objects.single()

        for (fault in Fault.entries) {
            repo.open(listOf(Uri.fromFile(input)))
            await("quality dialog for $fault") { repo.state.value.busy == null }
            val copy = checkNotNull(repo.state.value.pendingStep).file
            val directory = checkNotNull(copy.parentFile)
            val worker = if (fault == Fault.DEAD_ON_BIND) null else PausedWorker(app)
            var deadOnBind = false
            if (worker == null) {
                StepServiceFixture.route(app, object : IBinder by Binder() {
                    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
                        deadOnBind = true
                        throw DeadObjectException()
                    }
                })
            }

            timeout = if (fault == Fault.TIMEOUT) 1_000 else 120_000
            val notice = CoroutineScope(Dispatchers.Main.immediate).async { repo.notices.first() }
            repo.confirmStep(StepOptions.NORMAL)
            if (worker != null) {
                await("request for $fault") { worker.received }
                val output = directory.listFiles()!!.single { it.extension == "slicystep" }
                // Simulate a worker writing a truncated intermediate, never an unsafe CAD input.
                output.writeText("SLICYSTP")
                worker.send(StepProtocol.PROGRESS, 40)
                await("progress for $fault") { repo.state.value.busy?.percent == 40 }
                when (fault) {
                    Fault.DIED -> worker.die()
                    Fault.TIMEOUT -> Unit
                    Fault.FAILED -> worker.send(StepProtocol.FAILED)
                    Fault.DAMAGED_HANDOFF -> worker.send(StepProtocol.DONE)
                    Fault.CANCEL -> repo.cancel()
                    Fault.DEAD_ON_BIND -> error("No live worker")
                }
            }
            await("$fault cleanup") { repo.state.value.busy == null && notice.isCompleted }
            val result = runBlocking { notice.await() }
            if (fault == Fault.CANCEL) {
                assertEquals(R.string.notice_cancelled, (result as Notice.Message).textRes)
            } else {
                val failure = result as Notice.Failure
                assertEquals(R.string.error_file, failure.titleRes)
                assertEquals(app.getString(R.string.step_failed), failure.detail)
                assertFalse(failure.detail.contains('\n'))
                assertEquals(R.string.step_failed_info, failure.infoRes)
            }
            if (fault == Fault.TIMEOUT || fault == Fault.CANCEL) assertEquals(1, worker!!.cancellations)
            if (worker != null) worker.checkReleased() else assertTrue(deadOnBind)
            assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
            assertFalse(directory.exists())
            assertTrue(input.isFile)
            assertEquals(fault.name, before, repo.state.value)
            assertTrue(fault.name, bytes.contentEquals(savedSlice.readBytes()))
            val remaining = runBlocking { SlicerEngine.run { scene().objects.single() } }
            assertEquals(original.name, remaining.name)
            assertEquals(original.triangles, remaining.triangles)
            assertEquals(original.size, remaining.size)
        }

        // Native scene and application queue are both still usable.
        repo.open(listOf(Uri.fromFile(cube)))
        await("subsequent import") { repo.state.value.busy == null }
        assertEquals(2, repo.state.value.scene.objects.size)
    }
}
