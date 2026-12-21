package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Notice
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.step.StepServiceFixture.await
import io.github.madtreasures.slicy.engine.StepConverter
import io.github.madtreasures.slicy.engine.StepOptions
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Surface bodies of a STEP file that are not printed as drawn, as the import tells of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepImportSurfacesTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun openAndLeftOutSurfacesAreToldInOneNoticeAfterTheImport() {
        val input = File(StepServiceFixture.samples(), "box.step")
        // what a worker would write for the box (a file the CAD reader is known to read safely)
        val converted = folder.newFile("box.slicystep")
        StepConverter.convert(input.path, converted.path)
        val repo = EngineRepository(app, Prefs(app)) { StepClient(app) }
        repo.start()
        await("initialization", 180) { repo.state.value.busy == null }
        assertEquals(repo.state.value.startError, EngineStatus.READY, repo.state.value.status)

        val open = { count: Int -> app.getString(R.string.step_open_surfaces, count) }
        val flat = { count: Int -> app.getString(R.string.step_flat_surfaces, count) }
        // what the worker counted (open surfaces, flat ones left out) and the lines of the notice
        val cases = listOf(
            Pair(0, 0) to emptyList(),
            Pair(1, 0) to listOf(open(1)),
            Pair(0, 2) to listOf(flat(2)),
            Pair(3, 1) to listOf(open(3), flat(1)),
        )
        for ((counts, lines) in cases) {
            repo.open(listOf(Uri.fromFile(input)))
            await("quality dialog for $counts") { repo.state.value.busy == null }
            val directory = checkNotNull(checkNotNull(repo.state.value.pendingStep).file.parentFile)
            val worker = PausedWorker(app)
            val objects = repo.state.value.scene.objects.size
            repo.confirmStep(StepOptions.NORMAL)
            await("request for $counts") { worker.received }
            directory.listFiles()!!.single { it.extension == "slicystep" }.writeBytes(converted.readBytes())
            worker.send(StepProtocol.DONE, counts.first, counts.second)
            await("import for $counts") { repo.state.value.busy == null }
            assertEquals("the model is imported in every case", objects + 1, repo.state.value.scene.objects.size)
            // (a notice is sent before the task ends)
            val notice = runBlocking { withTimeoutOrNull(500) { repo.notices.first() } }
            if (lines.isEmpty()) {
                assertNull("$counts", notice)
            } else {
                val told = notice as Notice.Failure
                assertEquals(R.string.step_surfaces, told.titleRes)
                assertEquals(lines.joinToString("\n"), told.detail)
                assertEquals(R.string.step_surfaces_info, told.infoRes)
            }
        }
    }
}
