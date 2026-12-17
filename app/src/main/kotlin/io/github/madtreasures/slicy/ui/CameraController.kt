package io.github.madtreasures.slicy.ui

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.camera.CameraPins
import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.camera.CameraFrame
import io.github.madtreasures.slicy.printerlink.camera.CameraListener
import io.github.madtreasures.slicy.printerlink.camera.CameraState
import io.github.madtreasures.slicy.printerlink.camera.CameraStream
import io.github.madtreasures.slicy.printerlink.camera.UnreachableCause
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Keep one viewer when moving between the dashboard and its full-screen hero. */
@Composable
internal fun rememberLiveCamera(state: PrintersState, visible: Boolean): CameraController {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val camera = remember(app, lifecycle, state.activeId, state.connectionId) { CameraController(app) }
    DisposableEffect(camera) { onDispose { camera.close() } }
    DisposableEffect(camera, visible) {
        val observer = if (visible) camera.observe(lifecycle) else null
        onDispose { observer?.close() }
    }
    SideEffect { camera.update(state, visible) }
    return camera
}

/** The camera serves one viewer. Even across an Activity replacement, close before opening. */
private val cameraWorker = Executors.newSingleThreadExecutor { Thread(it, "slicy-camera-control").apply { isDaemon = true } }

internal interface LiveStream : Closeable {
    fun start(info: CameraInfo)
    fun update(info: CameraInfo)
}

private fun liveStream(endpoint: PrinterEndpoint, listener: CameraListener): LiveStream = object : LiveStream {
    private val camera = CameraStream(endpoint, listener)
    override fun start(info: CameraInfo) = camera.start(info)
    override fun update(info: CameraInfo) = camera.update(info)
    override fun close() = camera.close()
}

/**
 * Visibility, ownership and actions belong to the main thread. Certificate storage and all stream
 * calls (including the potentially blocking close) run on a serial worker. Frames stay on the
 * delivery thread and have a separate destination for each stream.
 */
internal class CameraController(
    context: Context,
    private val worker: Executor = cameraWorker,
    private val create: (PrinterEndpoint, CameraListener) -> LiveStream = ::liveStream,
    private val denied: (Context) -> Boolean = ::localNetworkDenied,
) : Closeable {
    private val app = context.applicationContext
    private val pins by lazy { CameraPins(app) }
    private val main = Handler(Looper.getMainLooper())
    private val empty = CameraPictures()
    private data class Target(val id: String, val connection: Long, val endpoint: PrinterEndpoint)
    private var target: Target? = null
    private var info = CameraInfo()
    private var foreground = false
    private var inViewport = false
    private var closed = false
    @Volatile private var current: Viewer? = null

    var state by mutableStateOf<CameraState>(CameraState.Closed, referentialEqualityPolicy())
        private set
    var pictures by mutableStateOf(empty)
        private set
    val ip: String get() = current?.target?.endpoint?.ip.orEmpty()

    fun update(printers: PrintersState, visible: Boolean) {
        if (closed) return
        if (!visible) inViewport = false
        info = printers.status.camera
        val printer = printers.active
        target = if (visible && printers.loaded && printers.isOnline && printer != null && printer.accessCode.isNotEmpty()) {
            val endpoint = printer.toEndpoint()
            val model = printers.status.model.takeIf { it.known }?.code ?: endpoint.model
            Target(printer.id, printers.connectionId, endpoint.copy(model = model))
        } else null
        refresh()
    }

    /** A dashboard scrolled past the camera no longer needs a viewer. */
    fun setInViewport(visible: Boolean) {
        if (inViewport == visible) return
        inViewport = visible
        refresh()
    }

    private fun refresh() {
        val wanted = target?.takeIf { !closed && foreground && inViewport && !denied(app) }
        val viewer = current
        if (viewer != null && viewer.target == wanted) {
            viewer.update(info)
            return
        }
        stop()
        if (wanted == null) return
        val next = Viewer(wanted, info)
        current = next
        pictures = next.output
        state = next.latest
        worker.execute { next.open() }
    }

    private fun stop() {
        val old = current ?: return
        current = null
        state = CameraState.Closed
        pictures = empty
        worker.execute { old.shutdown() }
    }

    /** Restart the decoder too, including when the transport itself is healthy. */
    fun retry() {
        stop()
        refresh()
    }

    /** Only the prompt of this very session can grant trust, never a serial mismatch. */
    fun accept(problem: CameraState.CertificateProblem) {
        val viewer = current ?: return
        if (state !== problem || viewer.latest !== problem) return
        if (problem.problem != LinkProblem.CERTIFICATE_UNKNOWN && problem.problem != LinkProblem.CERTIFICATE_CHANGED) return
        val sha256 = problem.certificate?.sha256 ?: return
        val offered = viewer.camera
        fun valid() = current === viewer && viewer.latest === problem && viewer.camera == offered
        worker.execute {
            if (valid() && pins.accept(viewer.target.endpoint.serial, sha256, ::valid)) {
                main.post { if (valid()) retry() }
            }
        }
    }

    fun observe(lifecycle: Lifecycle): Closeable {
        val power = app.getSystemService(PowerManager::class.java)
        val lock = app.getSystemService(KeyguardManager::class.java)
        var screenOff = false
        fun checkVisibility() {
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !screenOff && power?.isInteractive == true && lock?.isKeyguardLocked == false
            refresh()
        }
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                screenOff = intent.action == Intent.ACTION_SCREEN_OFF
                checkVisibility()
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(app, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, _ -> checkVisibility() }
        lifecycle.addObserver(observer)
        return Closeable {
            lifecycle.removeObserver(observer)
            app.unregisterReceiver(screen)
            foreground = false
            stop()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        target = null
        stop()
        empty.close()
    }

    private inner class Viewer(val target: Target, info: CameraInfo) : CameraListener {
        val output = CameraPictures()
        @Volatile var camera = info
            private set
        @Volatile var latest: CameraState = CameraState.Connecting(info.kind)
            private set
        private var stream: LiveStream? = null // worker only

        fun open() {
            if (current !== this) return
            try {
                val endpoint = target.endpoint
                val pin = pins.get(endpoint.serial)
                if (current !== this || denied(app)) return
                val connection = create(endpoint.copy(cameraPinnedCertificate = pin), this)
                stream = connection
                if (current === this) connection.start(camera)
            } catch (_: Exception) {
                onState(CameraState.Unreachable(UnreachableCause.OTHER))
            }
        }

        fun update(info: CameraInfo) {
            if (camera == info) return
            camera = info
            worker.execute {
                if (current === this && camera == info) stream?.update(info)
            }
        }

        fun shutdown() {
            main.removeCallbacks(expire)
            try {
                stream?.close()
            } finally {
                output.close()
            }
        }

        // Keep the last image labelled as stale across a brief interruption. A fresh
        // connection always starts decoding with clean buffers, even during that window.
        private var stale = false
        private val expire = Runnable {
            synchronized(this) {
                if (stale && current === this) reset()
            }
        }

        private fun reset() {
            main.removeCallbacks(expire)
            stale = false
            output.reset()
        }

        @Synchronized
        override fun onState(state: CameraState) {
            if (current !== this) return
            val previous = latest
            latest = state
            when (state) {
                is CameraState.Connecting, is CameraState.Unreachable -> if (previous is CameraState.Streaming) {
                    stale = true
                    main.postDelayed(expire, 3_000)
                }
                is CameraState.Streaming -> if (stale) reset()
                else -> reset()
            }
            main.post { if (current === this && latest === state) this@CameraController.state = state }
        }

        override fun onFrame(frame: CameraFrame) {
            if (current === this && latest is CameraState.Streaming) output.frame(frame)
        }
    }
}
