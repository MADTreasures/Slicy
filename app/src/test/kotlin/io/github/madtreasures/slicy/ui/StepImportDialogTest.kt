package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.ImportedFile
import io.github.madtreasures.slicy.engine.StepOptions
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w320dp-h600dp-xhdpi", fontScale = 1.3f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StepImportDialogTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun eachFileGetsFreshDefaultsEvenIfTheNamesMatch() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val confirmed = mutableListOf<StepOptions>()
        var cancelled = false
        fun file() = ImportedFile(File("${confirmed.size}/part.step"), "part.step")
        var pending by mutableStateOf(file())
        activity.setContent {
            SlicyTheme {
                StepImportDialog(
                    pending,
                    onConfirm = {
                        confirmed.add(it)
                        pending = file()
                    },
                    onCancel = { cancelled = true },
                )
            }
        }

        fun button(id: Int) = rule.onNode(hasText(activity.getString(id)) and hasClickAction())
        fun add() {
            button(R.string.action_add).performClick()
            rule.waitForIdle()
        }
        button(R.string.step_normal).assertIsSelected()
        button(R.string.step_split).assertIsOff()
        button(R.string.step_fine).performScrollTo().performClick()
        button(R.string.step_split).performScrollTo().performClick()
        add()
        button(R.string.step_normal).assertIsSelected()
        button(R.string.step_split).assertIsOff()
        add()
        button(R.string.step_coarse).performScrollTo().performClick()
        add()
        button(R.string.action_cancel).performClick()
        rule.waitForIdle()
        assertTrue(cancelled)
        assertEquals(listOf(StepOptions.FINE.copy(splitCompound = true), StepOptions.NORMAL, StepOptions.COARSE), confirmed)
    }
}
