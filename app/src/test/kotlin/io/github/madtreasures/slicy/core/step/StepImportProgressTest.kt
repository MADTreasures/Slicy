package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.app.Notification
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.WorkService
import io.github.madtreasures.slicy.core.step.StepServiceFixture.await
import io.github.madtreasures.slicy.engine.StepConverter
import io.github.madtreasures.slicy.engine.StepOptions
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A STEP conversion that takes long, as the import sees it: with a worker that answers when told to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepImportProgressTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun aLongConversionThatShowsSignsOfLifeIsImportedAndRunsAsATaskOfItsOwn() {
        val input = File(StepServiceFixture.samples(), "box.step")
        // what a worker would write for the box (a file the CAD reader is known to read safely)
        val converted = folder.newFile("box.slicystep")
        StepConverter.convert(input.path, converted.path)
        val repo = EngineRepository(app, Prefs(app)) { StepClient(app, timeoutMs = 300, cancelGraceMs = 100) }
        repo.start()
        await("initialization", 180) { repo.state.value.busy == null }
        assertEquals(repo.state.value.startError, EngineStatus.READY, repo.state.value.status)
        repo.open(listOf(Uri.fromFile(input)))
        await("quality dialog") { repo.state.value.busy == null }
        val directory = checkNotNull(checkNotNull(repo.state.value.pendingStep).file.parentFile)
        val worker = PausedWorker(app)
        while (shadowOf(app).nextStartedService != null) Unit

        repo.confirmStep(StepOptions.NORMAL)
        await("request") { worker.received }
        // Like slicing, the conversion runs as a task with a notification: Android does not freeze or end the app first.
        val asked = checkNotNull(shadowOf(app).nextStartedService) { "no service asked for" }
        assertEquals(WorkService::class.java.name, asked.component?.className)
        val service = Robolectric.buildService(WorkService::class.java, asked).create().startCommand(0, 1)
        val shown = shadowOf(service.get()).lastForegroundNotification
        assertEquals(app.getString(R.string.work_step), shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())

        // one phase four times as long as the limit of silence, with the worker's sign of life every 100 ms
        worker.send(StepProtocol.PROGRESS, 40)
        await("progress") { repo.state.value.busy?.percent == 40 }
        repeat(12) {
            Thread.sleep(100)
            worker.send(StepProtocol.PROGRESS, 40)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(40, repo.state.value.busy?.percent)
        directory.listFiles()!!.single { it.extension == "slicystep" }.writeBytes(converted.readBytes())
        worker.send(StepProtocol.DONE)
        await("import") { repo.state.value.busy == null }
        assertEquals("Box", repo.state.value.scene.objects.last().name)
        assertEquals(0, worker.cancellations)

        shadowOf(Looper.getMainLooper()).idleFor(1_500, TimeUnit.MILLISECONDS)
        assertTrue("the notification goes with the task", shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
    }
}
