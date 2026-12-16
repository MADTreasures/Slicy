package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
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
 * The fourth part of the app while the engine is not there: it starts, or it could not be started.
 * The journeys do not get to see either – there the engine runs before they look.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileLookTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var state by mutableStateOf(EngineState())
    private val opened = mutableListOf<Screen>()

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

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
        Screens.capture("look-$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        checks.assertEveryInfoOpens()
    }

    @Test
    fun withoutTheEngineThePageSaysSoAndKeepsWhatDoesNotNeedIt() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            SlicyTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        ProfileScreen(state, onOpen = { opened += it })
                    }
                    BottomBar(Tab.PROFILE, onSelect = {})
                }
            }
        }

        // the engine starts: one line says so, and why it takes a moment waits behind its ⓘ
        assertShown(text(R.string.tab_profile), text(R.string.starting_title), text(R.string.about_title))
        assertNotShown(text(R.string.starting_info), text(R.string.machine_title), text(R.string.filaments_title), text(R.string.process_title))
        shot("engine-starting")
        press(text(R.string.info_description, text(R.string.starting_title)))
        assertShown(text(R.string.starting_info))
        shot("engine-starting-info")
        press(text(R.string.action_close))
        assertNotShown(text(R.string.starting_info))
        // what the app is does not wait for the engine
        press(text(R.string.about_title))
        assertEquals(listOf<Screen>(Screen.About), opened)

        // the engine could not be started: the line, what the system said, and the remedy behind the ⓘ
        val reason = "java.lang.UnsatisfiedLinkError: dlopen failed: library \"libslicy.so\" not found"
        state = EngineState(status = EngineStatus.FAILED, startError = reason, busy = null)
        assertShown(text(R.string.failed_title), reason, text(R.string.about_title))
        assertNotShown(text(R.string.failed_info), text(R.string.starting_title), text(R.string.machine_title))
        shot("engine-failed")
        press(text(R.string.info_description, text(R.string.failed_title)))
        assertShown(text(R.string.failed_info))
        shot("engine-failed-info")
        press(text(R.string.action_close))
        assertNotShown(text(R.string.failed_info))

        // a long text of the system: its first line, and all of it behind its own ⓘ
        val first = "java.lang.UnsatisfiedLinkError: dlopen failed: cannot locate symbol \"_ZN6Slic3r5Model4readERKNSt6__ndk1\""
        val rest = "referenced by \"/data/app/io.github.madtreasures.slicy/lib/arm64/libslicy.so\"; the library was built for another version of Android"
        state = EngineState(status = EngineStatus.FAILED, startError = "$first\n$rest", busy = null)
        // the first line may give way to "…": its ⓘ holds all of it
        checks.names += first
        assertShown(text(R.string.failed_title), first)
        assertNotShown(rest)
        shot("engine-failed-long")
        press(text(R.string.info_description, text(R.string.failed_detail)))
        assertShown(rest)
        press(text(R.string.action_close))
        assertNotShown(rest)
    }
}
