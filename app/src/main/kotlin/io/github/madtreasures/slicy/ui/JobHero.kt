package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.gl.JobScene
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Geometry for [DashboardJobHero], independent of the progress reported by the printer.
 * For a foreign print (A7), replace [Missing] with [Loading] while fetching, then with
 * [toolpaths] once per job and plate. Keep passing [JobDisplay.progress] on each status update.
 */
internal sealed interface JobSceneState {
    data object Empty : JobSceneState
    data object Loading : JobSceneState
    data object Missing : JobSceneState
    data object Failed : JobSceneState
    class Ready(val scene: JobScene) : JobSceneState {
        val camera = CameraMemory()
    }

    companion object {
        fun toolpaths(paths: ToolpathData, layerHeights: FloatArray = paths.layerZ, bed: Bed = Bed.DEFAULT) =
            Ready(JobScene(bed = bed, toolpaths = paths, layerHeights = layerHeights))
    }
}

// A cancelled read may still be finishing on its thread. Do not decode two large files at once.
private val snapshotDispatcher = Dispatchers.IO.limitedParallelism(1)

private suspend fun loadScene(
    entry: JobEntry,
    plate: Int = entry.record.plate,
    read: (JobEntry, Int) -> JobScene? = ::readJobScene,
): JobSceneState {
    val scene = withContext(snapshotDispatcher) { read(entry, plate) } ?: return JobSceneState.Failed
    return JobSceneState.Ready(scene)
}

// Snapshots are immutable. A new layer, a change of outcome or an evicted print file leaves
// this key alone; removing the snapshot or switching job, plate or printer changes it.
private data class SnapshotKey(val id: String, val serial: String, val plate: Int, val file: File)

private fun JobEntry.sceneKey(plate: Int = record.plate): SnapshotKey? =
    snapshotForPlate(plate)?.let { SnapshotKey(record.id, record.printer.serial, plate, it) }

/** One decoded dashboard snapshot across rotation, full screen and visits to the camera. */
internal class JobSceneCache(private val read: (JobEntry, Int) -> JobScene? = ::readJobScene) : ViewModel() {
    private var cached by mutableStateOf<Pair<SnapshotKey, JobSceneState>?>(null)

    // Check identity when reading as well: the first frame of a new job precedes its effect.
    operator fun get(entry: JobEntry, plate: Int = entry.record.plate): JobSceneState? =
        cached?.takeIf { it.first == entry.sceneKey(plate) }?.second

    /**
     * Called by a keyed effect on the main thread. Cancellation discards late results of [loadScene].
     * [plate]: the plate of [entry] to show, the one that was sent unless the printer prints another.
     */
    suspend fun update(entry: JobEntry?, visible: Boolean, plate: Int = entry?.record?.plate ?: 0) {
        val key = entry?.sceneKey(plate)
        if (key == null || !visible && (!entry.record.outcome.open || cached?.second !is JobSceneState.Ready)) {
            cached = null
            return
        }
        if (cached?.first == key) return
        cached = null
        if (visible) cached = key to loadScene(entry, plate, read)
    }
}

/** Called at the root even when the dashboard is hidden, to release replaced or deleted models. */
@Composable
internal fun dashboardJobScene(display: JobDisplay, visible: Boolean): JobSceneState {
    val cache: JobSceneCache = viewModel()
    val entry = display.entry?.takeUnless { display.loading || display.missing }
    val plate = display.plate
    LaunchedEffect(cache, entry?.sceneKey(plate), visible, !visible && entry?.record?.outcome?.open == true) {
        onMain { cache.update(entry, visible, plate) }
    }
    return when {
        display.loading -> JobSceneState.Loading
        display.missing -> JobSceneState.Missing
        entry?.snapshotForPlate(plate) == null -> JobSceneState.Empty
        else -> cache[entry, plate] ?: JobSceneState.Loading
    }
}

/** A new scene gets a new view. G1 can keep showing old geometry while it prepares a new job. */
@Composable
internal fun DashboardJobHero(scene: JobSceneState, progress: JobProgress, fullScreen: Boolean, modifier: Modifier) {
    key(scene) {
        var failed by remember { mutableStateOf(false) }
        if (scene is JobSceneState.Ready && !failed) {
            JobSurface(scene.scene, progress, fullScreen, modifier, camera = scene.camera) { failed = true }
        } else {
            Box(modifier) {
                EmptyPlateHero(Modifier.fillMaxSize())
                when (if (failed) JobSceneState.Failed else scene) {
                    JobSceneState.Loading -> SceneNotice(fullScreen, R.string.job_3d_loading)
                    JobSceneState.Missing -> SceneNotice(fullScreen, R.string.job_3d_missing, R.string.job_3d_missing_info)
                    JobSceneState.Failed -> SceneNotice(fullScreen, R.string.job_3d_error, R.string.job_3d_error_info)
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun SceneNotice(fullScreen: Boolean, label: Int, info: Int = 0) {
    // Leave the top and bottom free for the full-screen controls and status. In the tab, the
    // expand button occupies the lower end corner even when the picture is very short.
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = BiasAlignment(0f, -0.6f)) {
        val space = when {
            fullScreen -> Modifier.padding(horizontal = 12.dp, vertical = 60.dp)
            maxHeight >= 196.dp && maxWidth >= 300.dp -> Modifier.padding(horizontal = 12.dp)
            else -> Modifier.padding(start = 12.dp, end = 60.dp)
        }
        Row(
            space
                .background(SlicyColors.Surface.copy(alpha = 0.94f), RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = if (info == 0) 14.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val title = stringResource(label)
            Text(
                title,
                Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = SlicyColors.Text,
            )
            if (info != 0) InfoButton(title, stringResource(info))
        }
    }
}

/** The detail always shows the whole job. Only the dashboard keeps a scene after leaving it. */
@Composable
internal fun HistoryJobHero(entry: JobEntry, modifier: Modifier) {
    key(entry.sceneKey(), entry.record.id) {
        if (entry.snapshot == null) {
            JobPicture(entry, modifier)
        } else {
            val cache: JobSceneCache = viewModel()
            val state by produceState(cache[entry] ?: JobSceneState.Loading) {
                if (value == JobSceneState.Loading) onMain { value = loadScene(entry) }
            }
            var failed by remember { mutableStateOf(false) }
            val ready = state as? JobSceneState.Ready
            if (ready == null || failed) {
                JobPicture(entry, modifier)
            } else {
                JobSurface(ready.scene, JobProgress.DONE, fullScreen = false, modifier = modifier) { failed = true }
            }
        }
    }
}
