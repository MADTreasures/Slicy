package io.github.madtreasures.slicy.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.camera.CameraState
import io.github.madtreasures.slicy.printerlink.camera.UnreachableCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 2f)
class CameraLookTest : CameraLook()

@Config(sdk = [36], qualifiers = "en-rUS-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
class EnglishCameraLookTest : CameraLook()

/** Run the information-box audit against every stream state without opening a connection. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class CameraLook {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun compactAndFullScreen() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val checks = ScreenChecks(rule, { activity })
        val landscape = activity.resources.configuration.screenWidthDp > 400
        val size = if (landscape) Modifier.size(256.dp, 170.dp) else Modifier.size(360.dp, 130.dp)
        var state by mutableStateOf<CameraState>(CameraState.Closed, referentialEqualityPolicy())
        var full by mutableStateOf(false)
        var ready by mutableStateOf(false)
        var failed by mutableStateOf(false)
        var accepted: CameraState.CertificateProblem? = null
        var retries = 0
        val ip = "192.168.1.55"
        val model = DashboardModel(DashboardPhase.PRINTING, percent = 50, layer = 1000, totalLayers = 2000, remainingMinutes = 21)
        activity.setContent {
            SlicyTheme {
                val camera: @Composable () -> Unit = {
                    CameraContent(state, ready, failed, full, ip, onRetry = { retries++ }, onAccept = { accepted = it }) {
                        Box(Modifier.fillMaxSize().testTag("image"))
                    }
                }
                Box(Modifier.fillMaxSize().background(SlicyColors.Background), contentAlignment = Alignment.Center) {
                    if (full) {
                        HeroFullScreen(HeroMode.LIVE, {}, { full = false }, {}, camera, model)
                    } else {
                        Hero(HeroMode.LIVE, {}, camera, size, onFullScreen = { full = true })
                    }
                }
            }
        }
        fun label(id: Int) = hasText(activity.getString(id))
        fun button(id: Int) = rule.onNode((label(id) or hasContentDescription(activity.getString(id))) and hasClickAction())
        fun press(id: Int) {
            val node = button(id)
            runCatching { node.performScrollTo() }
            node.assertIsDisplayed().performClick()
            rule.waitForIdle()
        }
        fun audit(name: String) {
            rule.waitForIdle()
            checks.assertExplanationsAreHidden()
            checks.assertNothingIsCut(name)
            checks.assertEveryInfoOpens()
        }
        for ((source, notice) in cameraNotices + (cameraVideo to CameraNotice.DECODER)) {
            state = source
            failed = notice == CameraNotice.DECODER
            audit(notice.name)
            rule.onNode(label(notice.label)).assertExists()
            rule.onNode(label(R.string.hero_no_camera)).assertExists()
            rule.onNode(label(R.string.camera_live)).assertDoesNotExist()
            assertEquals(activity.getString(notice.info), checks.boxes.last().second)
            if (notice.retry) {
                val before = retries
                press(R.string.link_retry)
                assertEquals(before + 1, retries)
            } else {
                button(R.string.link_retry).assertDoesNotExist()
            }
            if (notice == CameraNotice.CERT_UNKNOWN || notice == CameraNotice.CERT_CHANGED) {
                press(R.string.certificate_show)
                rule.onNode(hasText(activity.getString(R.string.certificate_device, ip))).assertExists()
                rule.onNode(hasText("ABAB ABAB", substring = true)).assertExists()
                audit("camera certificate")
                press(R.string.certificate_accept)
                assertSame(source, accepted)
            } else {
                button(R.string.certificate_show).assertDoesNotExist()
            }
        }
        // A new connection can present the same fingerprint. The earlier dialog must still close.
        val old = CameraState.CertificateProblem(LinkProblem.CERTIFICATE_CHANGED, cameraCertificate)
        state = old
        press(R.string.certificate_show)
        state = old.copy()
        button(R.string.certificate_accept).assertDoesNotExist()
        state = old.copy(certificate = null)
        button(R.string.certificate_show).assertDoesNotExist()

        failed = false
        state = cameraVideo
        rule.onNodeWithTag("image").assertExists()
        rule.onNode(label(R.string.camera_connecting)).assertExists()
        ready = true
        rule.onNode(label(R.string.camera_live)).assertIsDisplayed()
        press(R.string.hero_fullscreen)
        rule.onNode(label(R.string.camera_live)).assertIsDisplayed()
        state = CameraState.Unreachable(UnreachableCause.LOST)
        rule.onNodeWithTag("image").assertIsDisplayed()
        rule.onNode(label(R.string.camera_live)).assertDoesNotExist()
        rule.onNode(label(R.string.camera_stale)).assertIsDisplayed()
        audit("interruption")
        val window = activity.window.decorView
        Screens.capture("camera-interrupted-" + if (landscape) "en" else "de", window.width, window.height)
        state = CameraState.DisabledOnPrinter
        rule.onNodeWithTag("image").assertDoesNotExist()
        rule.onNode(label(R.string.camera_stale)).assertDoesNotExist()
        press(R.string.hero_fullscreen_close)
        controller.pause().stop().destroy()
    }
}
