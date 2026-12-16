package io.github.madtreasures.slicy.journey

import android.content.Intent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.ui.Screen
import io.github.madtreasures.slicy.ui.UiState
import java.io.File
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The engine reports from its own thread, the connection to the printer from its threads, file work
 * runs on threads of its own; none of them has a Looper. A dialog that a change of theirs calls up must
 * still be built on the main thread: Android builds a dialog only on a thread with a Looper.
 *
 * Which thread runs the frame after such a change is a race in the test environment: the main thread
 * moves the test clock, the other thread asks for the frame, and now and then the other thread ran it.
 * These tests decide the race the same way every time: right after its change, the other thread moves
 * the clock itself, so that a frame which that change asked for runs there.
 */
abstract class ThreadJourney : Journey() {
    /** Moves the test clock by one frame on the calling thread: a frame that is due runs here. */
    @OptIn(ExperimentalCoroutinesApi::class)
    protected fun frameOnThisThread() {
        testScheduler.advanceTimeBy(FRAME_MS)
        testScheduler.runCurrent()
    }

    /** Runs [block] on a thread of its own, without a Looper, and waits for it. */
    protected fun onThreadWithoutLooper(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>()
        val thread = Thread({ runCatching(block).onFailure { failure.set(it) } }, "no-looper")
        thread.start()
        thread.join(120_000)
        failure.get()?.let { throw AssertionError("on the thread without a Looper", it) }
    }

    private companion object {
        /** the frame time of the test clock */
        const val FRAME_MS = 16L
    }
}

/** The engine's thread says "slicing": the dialog of slicing is due at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EngineThreadJourneyTest : ThreadJourney() {
    @Test
    fun theDialogOfSlicingThatTheEngineThreadCallsUpIsBuiltOnTheMainThread() {
        val model = File(folder.root, "Würfel.stl").also { TestModels.cube(it, 20f) }
        launchWith(model)
        waitFor("the model on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        // the main thread waits for the engine's thread, as for a latch
        runBlocking(SlicerEngine.dispatcher) {
            app.engine.slice()
            frameOnThisThread()
        }
        // the engine's thread stays occupied until the dialog has been seen: the slicing itself waits behind this
        val release = CountDownLatch(1)
        CoroutineScope(SlicerEngine.dispatcher).launch { release.await(120, TimeUnit.SECONDS) }
        try {
            waitFor("the dialog of slicing", 30) { exists(hasText(text(R.string.busy_slicing)) and hasAnyAncestor(isDialog())) }
        } finally {
            release.countDown()
        }
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        assertShown(text(R.string.preview_title))
    }
}

/** A thread of the connection to the printer says "sending": the dialog of sending is due at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrinterThreadJourneyTest : ThreadJourney() {
    @Test
    fun theDialogOfSendingThatAThreadOfTheConnectionCallsUpIsBuiltOnTheMainThread() {
        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        assumeTrue("needs -PslicyLan=<it.properties> (the stand-in printer)", lan != null)
        val fake = FakePrinter(Properties().apply { lan!!.inputStream().use { load(it) } }).also { printer = it }
        launch(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java))
        waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
        app.printers.save(
            SavedPrinter(app.printers.newPrinterId(), "", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate),
        )
        waitFor("the printer's status", 40) { printers.isOnline && printers.status.gcodeState.isNotEmpty() }
        // the page from which a job is sent; it shows how sending goes
        ViewModelProvider(activity)[UiState::class.java].navigator.open(Screen.Send)
        assertShown(text(R.string.send_title))

        val file = File(folder.root, "Probe.gcode.3mf").also { it.writeBytes(ByteArray(64 * 1024) { 1 }) }
        fake.storage.listFiles()?.forEach { it.delete() }
        onThreadWithoutLooper {
            app.printers.send(file, "Probe", 1, emptyMap(), PrintOptions())
            frameOnThisThread()
        }
        waitFor("the dialog of sending", 30) {
            listOf(R.string.send_uploading, R.string.send_starting, R.string.send_done, R.string.send_failed).any { exists(hasText(text(it)) and hasAnyAncestor(isDialog())) }
        }
        waitFor("the end of sending", 120) { printers.send?.inProgress == false }
        assertEquals("${printers.send?.problem} ${printers.send?.detail}", SendPhase.DONE, printers.send?.phase)
        assertShown(text(R.string.send_done))
        pressInDialog(R.string.action_close)
    }
}
