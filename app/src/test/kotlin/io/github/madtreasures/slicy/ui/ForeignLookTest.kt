package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 2f)
class ForeignLookTest : ForeignLook()

@Config(sdk = [36], qualifiers = "en-rUS-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
class EnglishForeignLookTest : ForeignLook()

/** The card in the shortest part of a scrolling dashboard, and above the full-screen status. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ForeignLook {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun everyStageHasItsOwnExplanationAndOnlyTheAvailableActions() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val checks = ScreenChecks(rule, { activity })
        val wide = activity.resources.configuration.screenWidthDp > 400
        val language = if (wide) "en" else "de"
        val small = if (wide) Modifier.size(256.dp, 170.dp) else Modifier.size(360.dp, 130.dp)
        val picture = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF70C55E.toInt()) }
        val model = DashboardModel(DashboardPhase.PRINTING, percent = 50, layer = 1000, totalLayers = 2000, remainingMinutes = 21)
        var state by mutableStateOf(ForeignState())
        var full by mutableStateOf(false)
        var cancellations = 0
        var retries = 0
        activity.setContent {
            SlicyTheme {
                val preview: @Composable () -> Unit = {
                    ForeignHero(state, JobProgress.NONE, full, Modifier.fillMaxSize(), onCancel = { cancellations++ }, onRetry = { retries++ })
                }
                Box(Modifier.fillMaxSize().background(SlicyColors.Background), contentAlignment = Alignment.Center) {
                    if (full) {
                        HeroFullScreen(HeroMode.MODEL, {}, { full = false }, preview, {}, model)
                    } else {
                        Hero(HeroMode.MODEL, preview, {}, small, onFullScreen = { full = true })
                    }
                }
            }
        }
        fun text(id: Int, vararg args: Any) = activity.getString(id, *args)
        fun button(id: Int) = rule.onNode((hasText(text(id)) or hasContentDescription(text(id))) and hasClickAction())
        fun press(id: Int) {
            val node = button(id)
            runCatching { node.performScrollTo() }
            node.assertIsDisplayed().performClick()
            rule.waitForIdle()
        }
        val cases = mapOf(
            ForeignStage.FETCH to (R.string.foreign_fetch to R.string.foreign_fetch_info),
            ForeignStage.EXTRACT to (R.string.foreign_extract to R.string.foreign_extract_info),
            ForeignStage.READ to (R.string.foreign_read to R.string.foreign_read_info),
            ForeignStage.MISSING to (R.string.job_3d_missing to R.string.job_3d_missing_info),
            ForeignStage.CONFIRM to (R.string.foreign_confirm to R.string.foreign_confirm_info),
            ForeignStage.STORAGE to (R.string.foreign_storage to R.string.foreign_storage_info),
            ForeignStage.TOO_LARGE to (R.string.foreign_too_large to R.string.foreign_too_large_info),
            ForeignStage.BROKEN to (R.string.foreign_broken to R.string.foreign_broken_info),
            ForeignStage.TRANSFER to (R.string.foreign_transfer to R.string.foreign_transfer_info),
            ForeignStage.CANCELLED to (R.string.foreign_cancelled to R.string.foreign_cancelled_info),
            // The real 3D surface has a journey of its own. Check its unavailable fallback here.
            ForeignStage.READY to (R.string.job_3d_error to R.string.job_3d_error_info),
        )
        assertEquals(ForeignStage.entries.toSet(), cases.keys)
        for ((stage, labels) in cases) {
            val loading = stage == ForeignStage.FETCH || stage == ForeignStage.EXTRACT || stage == ForeignStage.READ
            val confirm = stage == ForeignStage.CONFIRM
            state = ForeignState(
                stage, percent = if (loading) 33 else -1,
                bytes = if (confirm) 240L * 1024 * 1024 else 0L,
                thumbnail = if (stage == ForeignStage.READ || stage == ForeignStage.EXTRACT) picture else null,
            )
            rule.waitForIdle()
            checks.assertExplanationsAreHidden()
            checks.assertNothingIsCut(stage.name)
            checks.assertEveryInfoOpens()
            assertEquals(text(labels.second), checks.boxes.last().second)
            rule.onNode(hasText(text(labels.first))).assertExists()
            if (loading) rule.onNode(hasText(text(R.string.foreign_progress, 33))).assertExists()
            if (confirm) rule.onNode(hasText(text(R.string.foreign_size, 240.0))).assertExists()
            val image = rule.onNode(hasContentDescription(text(R.string.job_picture)))
            if (state.thumbnail == null) image.assertDoesNotExist() else image.assertIsDisplayed()
            val before = cancellations to retries
            if (loading || confirm) press(R.string.action_cancel) else button(R.string.action_cancel).assertDoesNotExist()
            if (confirm) press(R.string.foreign_load) else button(R.string.foreign_load).assertDoesNotExist()
            if (!loading && !confirm && stage != ForeignStage.READY) press(R.string.link_retry)
            else button(R.string.link_retry).assertDoesNotExist()
            assertEquals(before.first + if (loading || confirm) 1 else 0, cancellations)
            assertEquals(before.second + if (loading || stage == ForeignStage.READY) 0 else 1, retries)

            press(R.string.hero_fullscreen)
            checks.assertExplanationsAreHidden()
            checks.assertNothingIsCut("full screen " + stage.name)
            rule.onNode(hasText(text(labels.first))).assertIsDisplayed()
            rule.onNode(hasText(text(R.string.print_layer, 1000, 2000))).assertIsDisplayed()
            if (state.thumbnail != null) image.assertIsDisplayed()
            val window = activity.window.decorView
            Screens.capture("foreign-$language-" + stage.name.lowercase(), window.width, window.height)
            press(R.string.hero_fullscreen_close)
        }
        // A server without a size announcement must not be mistaken for a zero-byte file.
        state = ForeignState(ForeignStage.CONFIRM)
        rule.onNode(hasText(text(R.string.foreign_size, 0.0))).assertDoesNotExist()
        press(R.string.foreign_load)
        state = ForeignState(ForeignStage.FETCH)
        rule.onNode(hasText(text(R.string.foreign_progress, 0))).assertDoesNotExist()
        press(R.string.action_cancel)
        controller.pause().stop().destroy()
    }
}
