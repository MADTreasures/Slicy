package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.journey.Screens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Choices that a screen reader can name and that a finger can hit, with the look that they had. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class ChoicesForAllTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})

    private fun start() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            SlicyTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) { page() }
            }
        }
    }

    private fun dp(px: Int): Float = px / activity.resources.displayMetrics.density

    private val colour = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)

    private fun colours(): List<SemanticsNode> {
        rule.waitForIdle()
        return rule.onAllNodes(colour).fetchSemanticsNodes()
    }

    private fun SemanticsNode.name(): String = config[SemanticsProperties.ContentDescription].single()

    private fun chosen(): List<String> = colours().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }.map { it.name() }

    @Test
    fun theColoursOfAFilamentHaveNamesAndSayWhichIsChosen() {
        start()
        page = { FilamentDialog(1, FilamentChoice("Bambu PLA Basic @BBL H2D", "#ff6a13", 1), Catalog.EMPTY, onDismiss = {}, onConfirm = {}) }
        val nodes = colours()
        assertEquals("every colour of the palette", 22, nodes.size)
        val names = nodes.map { it.name() }
        assertEquals("each its own name: $names", 22, names.toSet().size)
        assertTrue(names.toString(), names.all { Regex("#[0-9A-F]{6}").matches(it) })
        assertEquals(listOf("#FF6A13"), chosen())
        // the dots stay as they were: 34 dp, 8 dp apart
        for (node in nodes) assertEquals(34f, dp(node.size.width), 0.5f)
        val (first, second) = nodes.take(2).map { it.boundsInRoot }
        assertEquals(8f, dp((second.left - first.right).toInt()), 0.5f)
        rule.waitForIdle()
        Screens.capture("choices-colours", activity.window.decorView.width, activity.window.decorView.height)

        // a colour is chosen by its name
        rule.onNode(colour and hasContentDescription("#0086D6")).performClick()
        assertEquals(listOf("#0086D6"), chosen())
    }

    @Test
    fun aCheckboxRowOfOneLineIsLargeEnoughForAFinger() {
        start()
        page = { CheckRow(checked = true, onChange = {}) { Text("Von Metern in Millimeter umrechnen") } }
        rule.waitForIdle()
        val row = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).fetchSemanticsNodes().single()
        assertTrue("${dp(row.size.height)} dp", dp(row.size.height) >= 48f)
    }
}
