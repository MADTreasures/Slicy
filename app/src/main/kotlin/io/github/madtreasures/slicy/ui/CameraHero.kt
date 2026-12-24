package io.github.madtreasures.slicy.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.camera.CameraState

internal enum class CameraNotice(val label: Int, val info: Int, val retry: Boolean = false) {
    CONNECTING(R.string.camera_connecting, R.string.camera_connecting_info),
    ABSENT(R.string.camera_absent, R.string.camera_absent_info),
    DISABLED(R.string.camera_disabled, R.string.camera_disabled_info),
    ACCESS_CODE(R.string.camera_access_code, R.string.camera_access_code_info, retry = true),
    REFUSED(R.string.camera_refused, R.string.camera_refused_info, retry = true),
    CERT_UNKNOWN(R.string.camera_cert_unknown, R.string.camera_cert_unknown_info),
    CERT_CHANGED(R.string.camera_cert_changed, R.string.camera_cert_changed_info),
    SERIAL_MISMATCH(R.string.camera_serial_mismatch, R.string.camera_serial_mismatch_info),
    UNREACHABLE(R.string.camera_unreachable, R.string.camera_unreachable_info, retry = true),
    UNSUPPORTED(R.string.camera_unsupported, R.string.camera_unsupported_info, retry = true),
    DECODER(R.string.camera_decoder, R.string.camera_decoder_info, retry = true),
    NOT_LOCAL(R.string.camera_not_local, R.string.camera_not_local_info),
    STOPPED(R.string.camera_stopped, R.string.camera_stopped_info),
}

/** Null means a live image. The stream may be delivering frames before the first one is decoded. */
internal fun cameraNotice(state: CameraState, ready: Boolean, failed: Boolean): CameraNotice? = when (state) {
    is CameraState.Connecting -> CameraNotice.CONNECTING
    is CameraState.Streaming -> when {
        failed -> CameraNotice.DECODER
        !ready -> CameraNotice.CONNECTING
        else -> null
    }
    CameraState.NoCamera -> CameraNotice.ABSENT
    CameraState.DisabledOnPrinter -> CameraNotice.DISABLED
    CameraState.WrongAccessCode -> CameraNotice.ACCESS_CODE
    CameraState.Refused -> CameraNotice.REFUSED
    is CameraState.CertificateProblem -> when (state.problem) {
        LinkProblem.SERIAL_MISMATCH -> CameraNotice.SERIAL_MISMATCH
        LinkProblem.CERTIFICATE_CHANGED -> CameraNotice.CERT_CHANGED
        else -> CameraNotice.CERT_UNKNOWN
    }
    is CameraState.Unreachable -> CameraNotice.UNREACHABLE
    is CameraState.Unsupported -> CameraNotice.UNSUPPORTED
    CameraState.NotLocal -> CameraNotice.NOT_LOCAL
    CameraState.Closed -> CameraNotice.STOPPED
}

/**
 * While the picture of the camera is on the screen, the screen turns with the phone, also where
 * Android's own turning is switched off: a picture that is wider than high is looked at with the
 * phone on its side. What was asked for before is asked for again afterwards.
 */
@Composable
private fun TurnWithThePhone() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        Turning.enter(activity)
        onDispose { Turning.leave(activity) }
    }
}

/** The picture can be on the screen twice for a moment, while the page gives way to the full screen. */
private object Turning {
    private var pictures = 0
    private var before = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    fun enter(activity: Activity) {
        if (pictures++ == 0) {
            before = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }
    }

    fun leave(activity: Activity) {
        if (--pictures == 0) activity.requestedOrientation = before
    }
}

/**
 * @param fullScreen the picture has the whole screen, also where the camera of the phone and
 *        the bars of the system are; what is written over it keeps clear of those
 */
@Composable
internal fun CameraHero(camera: CameraController, fullScreen: Boolean, modifier: Modifier) {
    val pictures = camera.pictures
    TurnWithThePhone()
    Box(
        modifier.onGloballyPositioned {
            if (it.isAttached) camera.setInViewport(!it.boundsInWindow().isEmpty)
        },
    ) {
        CameraContent(
            camera.state, pictures.ready, pictures.failed, fullScreen, camera.ip,
            onRetry = camera::retry, onAccept = camera::accept,
        ) { CameraPicture(pictures, Modifier.fillMaxSize()) }
    }
}

@Composable
internal fun CameraContent(
    state: CameraState,
    ready: Boolean,
    failed: Boolean,
    fullScreen: Boolean,
    ip: String,
    onRetry: () -> Unit,
    onAccept: (CameraState.CertificateProblem) -> Unit,
    picture: @Composable () -> Unit,
) {
    val stale = ready && !failed && (state is CameraState.Connecting || state is CameraState.Unreachable)
    // Video needs its surface before the decoder can report the first picture.
    if (state is CameraState.Streaming || stale) picture()
    val notice = cameraNotice(state, ready, failed)
    // on the full screen the picture reaches under the bars of the system and the camera of the phone
    val clear = if (fullScreen) Modifier.displayCutoutPadding().statusBarsPadding().navigationBarsPadding() else Modifier
    if (notice == null) {
        Row(
            clear
                .padding(start = 12.dp, top = if (fullScreen) 60.dp else 8.dp)
                .background(SlicyColors.Surface.copy(alpha = 0.9f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(SlicyColors.Green, size = 8.dp)
            Text(stringResource(R.string.camera_live), style = MaterialTheme.typography.labelMedium, color = SlicyColors.Text)
        }
        return
    }

    val challenge = (state as? CameraState.CertificateProblem)?.takeIf {
        it.certificate != null && (it.problem == LinkProblem.CERTIFICATE_UNKNOWN || it.problem == LinkProblem.CERTIFICATE_CHANGED)
    }
    var reviewing by remember(ip) { mutableStateOf<CameraState.CertificateProblem?>(null, referentialEqualityPolicy()) }

    // Cover a failed video surface. Only brief interruptions keep a visibly dimmed last picture.
    val shade = if (stale) SlicyColors.Background.copy(alpha = 0.78f) else SlicyColors.Background
    BoxWithConstraints(Modifier.fillMaxSize().background(shade).then(clear), contentAlignment = Alignment.Center) {
        // Leave the full-screen controls and status clear, or the expand button in a short hero.
        val space = when {
            fullScreen -> Modifier.padding(start = 12.dp, end = 12.dp, top = 60.dp, bottom = if (maxHeight > 480.dp) 124.dp else 84.dp)
            maxHeight >= 240.dp -> Modifier.padding(horizontal = 12.dp)
            maxWidth >= 360.dp -> Modifier.padding(horizontal = 60.dp)
            else -> Modifier.padding(start = 12.dp, end = 60.dp)
        }
        key(notice) {
            Column(
                space.widthIn(max = 440.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(SlicyIcons.Camera, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(22.dp))
                    Text(
                        stringResource(if (stale) R.string.camera_stale else R.string.hero_no_camera),
                        style = MaterialTheme.typography.titleMedium,
                        color = SlicyColors.Text,
                    )
                }
                val title = stringResource(notice.label)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title, Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = SlicyColors.TextSecondary,
                    )
                    InfoButton(title, stringResource(notice.info))
                }
                if (challenge != null) {
                    TextButton(onClick = { reviewing = challenge }) { Text(stringResource(R.string.certificate_show)) }
                } else if (notice.retry) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.link_retry)) }
                }
            }
        }
    }

    // Never apply an acceptance to a different challenge that arrived while the dialog was open.
    val presented = reviewing
    if (presented != null && presented === challenge) {
        CertificateDialog(
            certificate = checkNotNull(presented.certificate),
            ip = ip,
            changed = presented.problem == LinkProblem.CERTIFICATE_CHANGED,
            onDismiss = { reviewing = null },
            onAccept = {
                reviewing = null
                onAccept(presented)
            },
        )
    }
}
