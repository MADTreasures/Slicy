package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.history.HistoryState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** What the list of the history does beyond its looks: the menu, and the days it is sorted by. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
class HistoryScreenTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var screen: ActivityController<ComponentActivity>
    private val activity get() = screen.get()

    private fun text(id: Int): String = activity.getString(id)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun show(history: HistoryState, clock: () -> Long = System::currentTimeMillis, onClear: () -> Unit = {}) {
        if (::screen.isInitialized) screen.pause().stop().destroy()
        screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.setContent { SlicyTheme { HistoryScreen(history, onOpen = {}, onClear = onClear, clock = clock) } }
        rule.waitForIdle()
    }

    private fun menu() = rule.onAllNodes(hasContentDescription(text(R.string.action_more)) and hasClickAction())

    @Test
    fun foldersThatCannotBeReadCanBeClearedFromAnEmptyList() {
        show(HistoryState(loaded = true))
        assertTrue(menu().fetchSemanticsNodes().isEmpty())
        var cleared = 0
        show(HistoryState(loaded = true, unreadable = 1), onClear = { cleared++ })
        assertTrue(exists(text(R.string.history_empty)))
        menu().onFirst().performClick()
        rule.onAllNodes(hasText(text(R.string.history_clear)) and hasClickAction()).onFirst().performClick()
        rule.onAllNodes(hasText(text(R.string.history_clear)) and hasClickAction() and hasAnyAncestor(isDialog())).onFirst().performClick()
        rule.waitForIdle()
        assertEquals(1, cleared)
    }

    @Test
    fun todayAndYesterdayAreThoseOfTheDayTheListIsLookedAt() {
        val evening = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, 10, 20, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val record = JobRecord(
            id = "1", name = "Halter", sentAt = evening, printer = JobPrinter("p", "Werkstatt", "O1D", "S1"),
            plate = 1, estimate = JobEstimate(), fileName = "Halter.gcode.3mf", jobId = "7",
        )
        var now = evening + 60 * 60_000L
        show(HistoryState(loaded = true, jobs = listOf(JobEntry(record, null, null, null))), clock = { now })
        assertTrue(exists(text(R.string.history_today)))
        assertFalse(exists(text(R.string.history_yesterday)))
        // the app waits in the background overnight, its screen alive, and nothing in the history changes
        screen.pause().stop()
        now = evening + 12 * 60 * 60_000L
        screen.start().resume()
        rule.waitForIdle()
        assertTrue(exists(text(R.string.history_yesterday)))
        assertFalse(exists(text(R.string.history_today)))
    }
}
