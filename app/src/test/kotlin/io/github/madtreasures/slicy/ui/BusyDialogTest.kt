package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Busy
import io.github.madtreasures.slicy.core.BusyKind
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The dialog over a running task, and which tasks it lets the user give up. A file that is being
 * opened is one of them: it can be huge, or come from a source that takes its time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BusyDialogTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var busy by mutableStateOf<Busy?>(null)
    private var cancelled = 0

    private val checks by lazy { ScreenChecks(rule, { activity }) }

    private fun text(id: Int): String = activity.getString(id)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private val cancel get() = rule.onNode(hasText(text(R.string.action_cancel)) and hasClickAction())

    private fun hasCancel(): Boolean = rule.onAllNodes(hasText(text(R.string.action_cancel))).fetchSemanticsNodes().isNotEmpty()

    private fun start() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        // The dialog of a short task waits before it shows itself: the test moves the time.
        rule.mainClock.autoAdvance = false
        activity.setContent {
            SlicyTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) {
                    busy?.let { BusyDialog(it, onCancel = { cancelled++ }) }
                }
            }
        }
    }

    /** Hands the dialog what the engine says, and lets [time] milliseconds pass. */
    private fun say(state: Busy?, time: Long) {
        busy = state
        // the change reaches the page, then the time moves, frame by frame
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(time)
        rule.waitForIdle()
    }

    /** Shows the dialog of a new [task] as it is [after] milliseconds. */
    private fun show(task: Busy, after: Long) {
        // a new task, not the next state of the last one
        say(null, FRAME)
        say(task, maxOf(after, FRAME))
    }

    private fun shot(name: String) {
        val root = activity.window.decorView
        Screens.capture("busy-$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
    }

    @Test
    fun aFileThatIsBeingOpenedCanBeGivenUp() {
        start()
        // a file that is read at once never shows the dialog
        show(Busy(BusyKind.OPENING), after = 200)
        assertFalse(exists(text(R.string.busy_opening)))
        assertFalse(hasCancel())

        // one that takes longer does, and with it the way out
        show(Busy(BusyKind.OPENING), after = 600)
        assertTrue(exists(text(R.string.busy_opening)))
        cancel.assertIsEnabled()
        shot("opening")

        // while the engine reads, its progress is shown, and Cancel stays
        val reading = Busy(BusyKind.OPENING, percent = 40, message = "Datei wird geladen")
        say(reading, FRAME)
        assertTrue(exists(reading.message))
        cancel.assertIsEnabled()
        cancel.performClick()
        rule.waitForIdle()
        assertEquals(1, cancelled)

        // the copy ends at its next block and the engine reads a file to its end: until then the dialog says so
        say(reading.copy(cancelling = true), FRAME)
        assertTrue(exists(text(R.string.busy_opening)))
        assertTrue(exists(text(R.string.busy_cancelling)))
        assertFalse(exists(reading.message))
        cancel.assertIsNotEnabled()
        shot("opening-cancelling")
    }

    @Test
    fun theOtherTasksAreAsBefore() {
        start()
        // slicing and a STEP conversion: at once, with Cancel
        for (kind in listOf(BusyKind.SLICING, BusyKind.STEP)) {
            show(Busy(kind), after = 0)
            cancel.assertIsEnabled()
        }
        assertTrue(exists(text(R.string.busy_step)))
        // what cannot be given up has no Cancel, however long it takes
        for ((kind, title) in listOf(
            BusyKind.IMPORTING to R.string.busy_importing,
            BusyKind.ARRANGING to R.string.busy_arranging,
            BusyKind.WRITING to R.string.busy_writing,
        )) {
            show(Busy(kind), after = 200)
            assertFalse(kind.name, exists(text(title)))
            show(Busy(kind), after = 600)
            assertTrue(kind.name, exists(text(title)))
            assertFalse(kind.name, hasCancel())
        }
        // a short change of the plate never shows a dialog
        show(Busy(BusyKind.WORKING), after = 5_000)
        assertFalse(exists(text(R.string.busy_working)))
        assertEquals(0, cancelled)
    }

    private companion object {
        /** Long enough for the page to follow a change, short against the wait of the dialog. */
        const val FRAME = 50L
    }
}
