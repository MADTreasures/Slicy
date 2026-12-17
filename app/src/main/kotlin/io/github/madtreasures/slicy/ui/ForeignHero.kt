package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.gl.JobProgress

/** Progress inside the card belongs to loading the preview. The dashboard keeps showing the print. */
@Composable
internal fun ForeignHero(
    state: ForeignState,
    progress: JobProgress,
    fullScreen: Boolean,
    modifier: Modifier,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val (label, info) = when (state.stage) {
        ForeignStage.READY -> {
            DashboardJobHero(state.scene ?: JobSceneState.Failed, progress, fullScreen, modifier)
            return
        }
        ForeignStage.FETCH -> R.string.foreign_fetch to R.string.foreign_fetch_info
        ForeignStage.EXTRACT -> R.string.foreign_extract to R.string.foreign_extract_info
        ForeignStage.READ -> R.string.foreign_read to R.string.foreign_read_info
        ForeignStage.MISSING -> R.string.job_3d_missing to R.string.job_3d_missing_info
        ForeignStage.CONFIRM -> R.string.foreign_confirm to R.string.foreign_confirm_info
        ForeignStage.STORAGE -> R.string.foreign_storage to R.string.foreign_storage_info
        ForeignStage.TOO_LARGE -> R.string.foreign_too_large to R.string.foreign_too_large_info
        ForeignStage.BROKEN -> R.string.foreign_broken to R.string.foreign_broken_info
        ForeignStage.TRANSFER -> R.string.foreign_transfer to R.string.foreign_transfer_info
        ForeignStage.CANCELLED -> R.string.foreign_cancelled to R.string.foreign_cancelled_info
    }
    val loading = state.stage == ForeignStage.FETCH || state.stage == ForeignStage.EXTRACT || state.stage == ForeignStage.READ
    val confirm = state.stage == ForeignStage.CONFIRM
    val thumbnail = state.thumbnail
    BoxWithConstraints(modifier, contentAlignment = BiasAlignment(0f, -0.65f)) {
        // On a short screen keep the thumbnail beside the controls so the image is never hidden
        // behind the card. Leave the expand button and the full-screen status clear.
        val compact = maxHeight < (if (fullScreen) 460.dp else 264.dp)
        val space = when {
            fullScreen -> Modifier.padding(start = 12.dp, end = 12.dp, top = 60.dp, bottom = if (compact) 88.dp else 136.dp)
            compact -> Modifier.padding(start = 8.dp, end = 60.dp)
            else -> Modifier.padding(start = 12.dp, end = 12.dp, bottom = 52.dp)
        }
        if (thumbnail == null || compact) EmptyPlateHero(Modifier.fillMaxSize())
        Column(space, horizontalAlignment = Alignment.CenterHorizontally) {
            key(state.stage) {
                Column(
                    Modifier
                        .widthIn(max = 328.dp)
                        .fillMaxWidth()
                        .background(SlicyColors.Surface.copy(alpha = 0.96f), RoundedCornerShape(16.dp))
                        .verticalScroll(rememberScrollState()),
                ) {
                    val title = stringResource(label)
                    Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title, Modifier.weight(1f).padding(vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text,
                        )
                        InfoButton(title, stringResource(info))
                    }
                    if (loading) {
                        SegmentedProgress(
                            state.percent.takeIf { it in 0..100 }?.div(100f),
                            Modifier.padding(horizontal = 14.dp).height(9.dp),
                        )
                    }
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (thumbnail != null && compact) PlatePicture(thumbnail, Modifier.size(48.dp))
                        if (loading && state.percent in 0..100) {
                            Text(stringResource(R.string.foreign_progress, state.percent), color = SlicyColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (confirm && state.bytes > 0) {
                            Text(stringResource(R.string.foreign_size, state.bytes / (1024.0 * 1024)), color = SlicyColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (loading || confirm) TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                        if (!loading) TextButton(onClick = onRetry) {
                            Text(stringResource(if (confirm) R.string.foreign_load else R.string.link_retry))
                        }
                    }
                }
            }
            if (thumbnail != null && !compact) {
                PlatePicture(thumbnail, Modifier.weight(1f).fillMaxWidth().padding(12.dp))
            }
        }
    }
}

@Composable
private fun PlatePicture(bitmap: Bitmap, modifier: Modifier) {
    Image(
        bitmap = remember(bitmap) { bitmap.asImageBitmap() },
        contentDescription = stringResource(R.string.job_picture),
        modifier = modifier,
        contentScale = ContentScale.Fit,
    )
}
