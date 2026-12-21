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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Notice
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
 * The dialog that says what the engine could not do. The engine's own words come with it, and they
 * can be long (a reason over several lines): the journeys only meet short ones, so this test hands
 * the dialog every kind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FailureDialogLookTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var notice by mutableStateOf<Notice.Failure?>(null)
    private var dismissed = 0

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun hasInfo(title: String): Boolean =
        rule.onAllNodes(hasContentDescription(text(R.string.info_description, title))).fetchSemanticsNodes().isNotEmpty()

    private fun assertShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertTrue("\"$text\" is on the page", exists(text))
    }

    private fun assertNotShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertFalse("\"$text\" is not on the page", exists(text))
    }

    private fun press(label: String) {
        rule.onNode((hasText(label) or hasContentDescription(label)) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    private val checks by lazy { ScreenChecks(rule, { activity }) }

    /** Keeps a picture, and checks the page: no explanation unasked, nothing cut off, every ⓘ opens its box. */
    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("failure-$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        checks.assertEveryInfoOpens()
    }

    private fun show(failure: Notice.Failure) {
        notice = failure
        rule.waitForIdle()
    }

    @Test
    fun theEngineSWordsStandWholeWhenShortAndBehindTheirInfoWhenLong() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            SlicyTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) {
                    notice?.let { FailureDialog(it, onDismiss = { dismissed++ }) }
                }
            }
        }
        val title = text(R.string.error_slicing)

        // a short reason: whole, without a ⓘ
        val short = "Leere Ebenen zwischen 1,2 und 3,4 mm"
        show(Notice.Failure(R.string.error_slicing, short))
        assertShown(title, short)
        assertFalse("a short reason has no ⓘ", hasInfo(title))
        shot("short")

        // a reason over several lines: its first line, and all of it behind the ⓘ named after the dialog
        val first = "Die Stützstrukturen dieses Objekts brauchen eine Schichthöhe, die die Düse nicht kann:"
        val rest = "Schichthöhe der Stützen 0,42 mm, höchstens 0,32 mm mit einer 0,4-mm-Düse. Ändere die Schichthöhe der Stützen oder die Düse."
        show(Notice.Failure(R.string.error_slicing, "$first\n$rest"))
        // the first line may give way to "…": its ⓘ holds all of it
        checks.names += first
        // what follows the first line counts as an explanation: on the page only inside its box
        checks.engineTexts["the rest of a long reason"] = rest
        assertShown(title, first)
        assertNotShown(rest)
        assertTrue("a long reason has a ⓘ", hasInfo(title))
        shot("long")
        press(text(R.string.info_description, title))
        assertShown(rest)
        shot("long-info")
        press(text(R.string.action_close))
        assertNotShown(rest)

        // one line that is too long for the dialog: it may give way to "…", and the ⓘ holds it whole
        val line = "Das Objekt „Halterung“ ragt über den Bereich hinaus, den beide Düsen erreichen, und kann so nicht gedruckt werden"
        show(Notice.Failure(R.string.error_slicing, line))
        checks.names += line
        assertShown(title, line)
        assertTrue("a long line has a ⓘ", hasInfo(title))
        shot("long-line")

        // a message of the app with its own explanation: the line, and the explanation behind its ⓘ
        val sliced = text(R.string.error_file_sliced)
        show(Notice.Failure(R.string.error_file, sliced, R.string.error_file_sliced_info))
        assertShown(text(R.string.error_file), sliced)
        assertNotShown(text(R.string.error_file_sliced_info))
        shot("explained")
        press(text(R.string.info_description, sliced))
        assertShown(text(R.string.error_file_sliced_info))
        press(text(R.string.action_close))
        assertNotShown(text(R.string.error_file_sliced_info))

        // the same for a file that was not taken: what the matter is, and behind the ⓘ what to do about it
        val refusals = listOf(
            R.string.error_file_too_large to R.string.error_file_too_large_info,
            R.string.error_file_storage to R.string.error_file_storage_info,
            R.string.error_file_access to R.string.error_file_access_info,
        )
        for ((line, info) in refusals) {
            show(Notice.Failure(R.string.error_file, text(line), info))
            assertShown(text(R.string.error_file), text(line))
            assertNotShown(text(info))
            shot("refused-${refusals.indexOfFirst { it.first == line }}")
            press(text(R.string.info_description, text(line)))
            assertShown(text(info))
            shot("refused-${refusals.indexOfFirst { it.first == line }}-info")
            press(text(R.string.action_close))
            assertNotShown(text(info))
        }

        // nothing more to say: the title alone
        show(Notice.Failure(R.string.error_memory, ""))
        assertShown(text(R.string.error_memory))
        assertFalse(hasInfo(text(R.string.error_memory)))
        shot("title-only")

        press(text(R.string.action_ok))
        assertEquals(1, dismissed)
        // the info boxes that were opened on the way, with German texts in them
        assertTrue("boxes opened: ${checks.boxes}", checks.boxes.size >= 3)
        assertTrue(checks.boxes.all { it.second.isNotBlank() })
    }
}
