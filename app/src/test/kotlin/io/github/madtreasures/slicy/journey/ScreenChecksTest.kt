package io.github.madtreasures.slicy.journey

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.ui.ConfirmDialog
import io.github.madtreasures.slicy.ui.INFO_BOX_TAG
import io.github.madtreasures.slicy.ui.InfoButton
import io.github.madtreasures.slicy.ui.InfoDialog
import io.github.madtreasures.slicy.ui.SlicyTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The checks that every look and journey test runs on its screens find what they are there for:
 * a guard that matches nothing would let every screen pass.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class ScreenChecksTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})
    private val checks by lazy { ScreenChecks(rule, { activity }) }

    @Before
    fun start() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { SlicyTheme { page() } }
    }

    private fun show(content: @Composable () -> Unit) {
        page = content
        rule.waitForIdle()
    }

    /** The message of the check's failure, or null if it passed. */
    private fun failureOf(check: () -> Unit): String? = try {
        check()
        null
    } catch (e: AssertionError) {
        e.message.orEmpty()
    }

    @Test
    fun aTextThatFitsPasses() {
        show { Text("Druck läuft") }
        assertNull(failureOf { checks.assertNothingIsCut("fits") })
    }

    @Test
    fun aTextWithoutItsSecondLineIsCut() {
        show { Box(Modifier.width(80.dp)) { Text("Schicht 1340 / 15000", maxLines = 1) } }
        val failure = failureOf { checks.assertNothingIsCut("one line") }
        assertNotNull(failure)
        assertTrue(failure, failure!!.contains("does not get the lines it needs"))
    }

    @Test
    fun aTextInAShortBoxIsCut() {
        show { Box(Modifier.width(80.dp).height(12.dp).clipToBounds()) { Text("Schicht 1340 / 15000") } }
        assertNotNull(failureOf { checks.assertNothingIsCut("short box") })
    }

    @Test
    fun aTextThatMayNotWrapIsCut() {
        show { Box(Modifier.width(80.dp)) { Text("Schicht 1340 / 15000", softWrap = false) } }
        assertNotNull(failureOf { checks.assertNothingIsCut("no wrap") })
    }

    @Test
    fun onlyNamesMayEndInDots() {
        show { Box(Modifier.width(80.dp)) { Text("Polarwolf mit langem Namen", maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        val failure = failureOf { checks.assertNothingIsCut("dots") }
        assertNotNull(failure)
        assertTrue(failure, failure!!.contains("ends in"))
        checks.names += "Polarwolf"
        assertNull(failureOf { checks.assertNothingIsCut("a name") })
    }

    @Test
    fun aWordSplitBetweenTwoLettersIsFound() {
        show { Box(Modifier.width(90.dp)) { Text("Drucker-Einstellungen") } }
        val failure = failureOf { checks.assertNothingIsCut("split") }
        assertNotNull(failure)
        assertTrue(failure, failure!!.contains("in the middle"))
        // a number may break where it has to
        show { Box(Modifier.width(60.dp)) { Text("0948AB000000001") } }
        assertNull(failureOf { checks.assertNothingIsCut("number") })
    }

    @Test
    fun aButtonThatScrollsInAnAreaTooSmallForItIsCut() {
        // the card of an empty plate that has hardly any height left
        show {
            Box(Modifier.height(30.dp).verticalScroll(rememberScrollState())) {
                Box(Modifier.size(width = 160.dp, height = 48.dp).semantics { contentDescription = "Datei öffnen" }.clickable { })
            }
        }
        val failure = failureOf { checks.assertNothingIsCut("short area") }
        assertNotNull(failure)
        assertTrue(failure, failure!!.contains("Datei öffnen") && failure.contains("the area it scrolls in only"))
        // the same across: a row of chips narrower than one of them
        show {
            Box(Modifier.width(60.dp).horizontalScroll(rememberScrollState())) {
                Box(Modifier.size(width = 120.dp, height = 48.dp).clickable { })
            }
        }
        assertNotNull(failureOf { checks.assertNothingIsCut("narrow area") })
    }

    @Test
    fun buttonsThatScrollInAnAreaThatCanShowEachOfThemPass() {
        // three buttons in an area that shows one and a half: each can be scrolled into view whole
        show {
            Box(Modifier.height(72.dp).verticalScroll(rememberScrollState())) {
                Column { repeat(3) { Box(Modifier.size(width = 160.dp, height = 48.dp).clickable { }) } }
            }
        }
        assertNull(failureOf { checks.assertNothingIsCut("scrolling area") })
    }

    @Test
    fun anExplanationOnTheScreenIsFound() {
        val explanation = activity.getString(R.string.printer_none_info)
        show { Text(explanation) }
        assertNotNull(failureOf { checks.assertExplanationsAreHidden() })
        // in its box, it is where it belongs
        show { InfoDialog("Drucker", explanation, onDismiss = {}) }
        assertNull(failureOf { checks.assertExplanationsAreHidden() })
    }

    @Test
    fun everyInfoIsOpenedAndClosedAgain() {
        show {
            Column {
                InfoButton("Drucker", activity.getString(R.string.printer_none_info))
                InfoButton("Spulen", activity.getString(R.string.send_filaments_info))
            }
        }
        assertNull(failureOf { checks.assertEveryInfoOpens() })
        assertTrue("no box stays open", rule.onAllNodes(hasTestTag(INFO_BOX_TAG)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theInfoOfEachDialogIsOpenedAlthoughItsTitleWasSeenBefore() {
        val title = activity.getString(R.string.reset_title)
        show { ConfirmDialog(title = title, info = activity.getString(R.string.reset_filament_info), confirmLabel = "OK", onDismiss = {}, onConfirm = {}) }
        assertNull(failureOf { checks.assertEveryInfoOpens() })
        // a second question with the same title, whose ⓘ opens nothing: it is tapped, and found
        val description = activity.getString(R.string.info_description, title)
        show { Dialog(onDismissRequest = {}) { Box(Modifier.size(48.dp).semantics { contentDescription = description }.clickable { }) } }
        val failure = failureOf { checks.assertEveryInfoOpens() }
        assertNotNull("the ⓘ of the second dialog is tapped as well", failure)
        assertTrue(failure, failure!!.contains("one box opens"))
    }

    @Test
    fun anInfoThatOpensNothingIsFound() {
        val description = activity.getString(R.string.info_description, "Drucker")
        show { Box(Modifier.size(48.dp).semantics { contentDescription = description }.clickable { }) }
        val failure = failureOf { checks.assertEveryInfoOpens() }
        assertNotNull(failure)
        assertTrue(failure, failure!!.contains("one box opens"))
    }
}
