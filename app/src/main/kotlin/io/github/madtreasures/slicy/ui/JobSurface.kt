package io.github.madtreasures.slicy.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.gl.JobScene
import io.github.madtreasures.slicy.gl.JobView

private class JobHandle {
    var view: JobView? = null
}

/** A single loaded job. Layer reports update the same GL view, so the progress glides. */
@Composable
internal fun JobSurface(
    scene: JobScene,
    progress: JobProgress,
    fullScreen: Boolean,
    modifier: Modifier,
    camera: CameraMemory? = null,
    onFailure: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val handle = remember { JobHandle() }
    val picture = stringResource(R.string.job_picture)
    AndroidView(
        modifier = modifier.semantics { contentDescription = picture },
        factory = { context -> JobView(context).also { handle.view = it } },
        update = { view ->
            view.allowVerticalScroll = !fullScreen
            view.onFailure = { onFailure() }
            view.onPlateOnly = onFailure
            view.setScene(scene, camera)
            view.setProgress(progress)
        },
        onRelease = { view ->
            view.onFailure = null
            view.onPlateOnly = null
            if (handle.view === view) handle.view = null
        },
    )
    DisposableEffect(lifecycle, handle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> handle.view?.onResume()
                Lifecycle.Event.ON_PAUSE -> handle.view?.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}
