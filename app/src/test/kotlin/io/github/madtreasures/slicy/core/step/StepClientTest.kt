package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.content.ComponentName
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.step.StepServiceFixture.await
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.StepOptions
import java.io.File
import java.io.FileDescriptor
import java.util.concurrent.CopyOnWriteArrayList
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

/** An in-process Messenger that accepts a request and only answers when told to. */
internal class PausedWorker(app: Application) {
    private lateinit var client: Messenger
    private var descriptors = emptyList<FileDescriptor>()
    var cancellations = 0
        private set
    val received get() = ::client.isInitialized

    @Suppress("DEPRECATION")
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            StepProtocol.CONVERT -> {
                check(!received)
                client = checkNotNull(message.replyTo)
                descriptors = listOf(StepProtocol.INPUT, StepProtocol.OUTPUT).map { key ->
                    val pfd = checkNotNull(message.data.getParcelable<ParcelFileDescriptor>(key))
                    check(pfd.fileDescriptor.valid())
                    pfd.fileDescriptor
                }
            }
            StepProtocol.CANCEL -> {
                assertEquals(client, message.replyTo)
                cancellations++
            }
            else -> error("Unexpected command ${message.what}")
        }
        true
    })

    private val binder get() = shadowOf(endpoint.binder as Binder)

    init {
        StepServiceFixture.route(app, endpoint.binder)
    }

    fun die() {
        binder.deathRecipients.single().binderDied()
    }

    fun send(code: Int, arg1: Int = 0, arg2: Int = 0) {
        client.send(Message.obtain(null, code, arg1, arg2))
    }

    fun checkReleased() {
        assertTrue(binder.deathRecipients.isEmpty())
        assertEquals(2, descriptors.size)
        assertTrue(descriptors.none { it.valid() })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val input by lazy { folder.newFile("source.step").apply { writeText("test data for a fake worker") } }
    private val output get() = File(folder.root, "out.slicystep")

    @Test
    fun cancelDoesNotWaitForeverForANonRespondingWorkerAndLateRepliesAreIgnored() {
        val worker = PausedWorker(app)
        val client = StepClient(app, cancelGraceMs = 100)
        val progress = CopyOnWriteArrayList<Int>()
        val conversion = client.startConversion(input, output) {
            progress += it
            client.cancel()
            client.cancel()
        }
        await("request") { worker.received }
        output.writeText("partial")
        worker.send(StepProtocol.PROGRESS, 34)
        await("cancel") { worker.cancellations == 1 }
        val error = conversion.finish(5).exceptionOrNull()
        assertEquals(EngineException.CANCELED, (error as? EngineException)?.code)
        assertEquals(1, worker.cancellations)
        assertFalse(output.exists())
        worker.checkReleased()
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
        worker.send(StepProtocol.PROGRESS, 78)
        worker.send(StepProtocol.DONE)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(34), progress)
        assertFalse(output.exists())
    }

    @Test
    fun aRepeatedPercentageKeepsALongPhaseAlive() {
        val worker = PausedWorker(app)
        val progress = CopyOnWriteArrayList<Int>()
        val conversion = StepClient(app, timeoutMs = 300, cancelGraceMs = 100).startConversion(input, output) { progress += it }
        await("request") { worker.received }
        // one phase three times as long as the limit of silence, with the worker's sign of life every 100 ms
        worker.send(StepProtocol.PROGRESS, 40)
        repeat(10) {
            Thread.sleep(100)
            worker.send(StepProtocol.PROGRESS, 40)
            shadowOf(Looper.getMainLooper()).idle()
        }
        output.writeText("converted")
        worker.send(StepProtocol.DONE)
        val result = conversion.finish()
        assertTrue(result.exceptionOrNull().toString(), result.isSuccess)
        assertEquals(listOf(40), progress)
        assertEquals(0, worker.cancellations)
        worker.checkReleased()
    }

    @Test
    fun aWorkerThatFallsSilentStillFails() {
        val worker = PausedWorker(app)
        val conversion = StepClient(app, timeoutMs = 300, cancelGraceMs = 100).startConversion(input, output)
        await("request") { worker.received }
        output.writeText("partial")
        worker.send(StepProtocol.PROGRESS, 40)
        assertTrue(conversion.finish().exceptionOrNull() is StepFailure)
        assertEquals(1, worker.cancellations)
        assertFalse(output.exists())
        worker.checkReleased()
    }

    @Test
    fun earlyCancellationDoesNotBindOrCreateAnOutput() {
        val client = StepClient(app)
        client.cancel()
        val error = client.startConversion(input, output).finish().exceptionOrNull()
        assertEquals(EngineException.CANCELED, (error as? EngineException)?.code)
        assertFalse(output.exists())
        assertTrue(shadowOf(app).unboundServiceConnections.isEmpty())
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
    }

    @Test
    fun anExistingFileIsNeverOverwrittenOrDeleted() {
        val original = input
        val bytes = original.readText()
        val error = StepClient(app).startConversion(original, original).finish().exceptionOrNull()
        assertTrue(error is StepFailure)
        assertEquals(bytes, original.readText())
    }

    @Test
    fun failureToBindCleansTheNewFile() {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, StepService::class.java))
        val error = StepClient(app).startConversion(input, output).finish().exceptionOrNull()
        assertTrue(error is StepFailure)
        assertFalse(output.exists())
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
        assertEquals(1, shadowOf(app).unboundServiceConnections.size)
    }

    @Test
    fun disconnectedServiceLeavesNoOutputOrOpenDescriptors() {
        val worker = PausedWorker(app)
        val conversion = StepClient(app).startConversion(input, output, StepOptions.FINE)
        await("request") { worker.received }
        output.writeText("partial")
        shadowOf(app).boundServiceConnections.single().onServiceDisconnected(ComponentName(app, StepService::class.java))
        assertTrue(conversion.finish().exceptionOrNull() is StepFailure)
        assertFalse(output.exists())
        worker.checkReleased()
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
    }
}
