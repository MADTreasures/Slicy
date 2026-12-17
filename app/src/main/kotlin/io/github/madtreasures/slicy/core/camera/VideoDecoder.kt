package io.github.madtreasures.slicy.core.camera

import android.media.MediaFormat
import android.view.Surface
import io.github.madtreasures.slicy.printerlink.camera.CameraStream
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import java.io.Closeable

/**
 * One live camera's video worker. Camera delivery, Surface callbacks and lifecycle events may
 * race. Only this worker touches MediaCodec. Reset and detach invalidate callbacks synchronously
 * without waiting for Android to release a decoder. The view owns and releases the Surface.
 *
 * The callbacks run on the worker under [lock]: only publish state there, never wait for the UI.
 */
internal class VideoDecoder(
    private val onSize: (Int, Int) -> Unit,
    private val onFailure: () -> Unit,
    private val open: (MediaFormat, Surface, () -> Boolean, (Int, Int) -> Unit) -> VideoCodec = ::VideoSurfaceCodec,
) : Closeable {
    private val lock = Object()
    private val frames = ArrayDeque<VideoFrame>()
    private var bytes = 0L
    private var generation = 0L
    private var target: Surface? = null
    private var waitingForKey = true
    private var retrying = false
    private var failed = false
    private var closed = false
    private var started = false

    fun surface(surface: Surface?) {
        synchronized(lock) {
            if (closed || target === surface) return
            // Preserve an initial key frame received before there was a TextureView. Replacing
            // a surface that was in use needs a fresh start: its decoder may own earlier frames.
            if (target != null) invalidate()
            target = surface
            lock.notifyAll()
        }
    }

    fun frame(frame: VideoFrame) {
        synchronized(lock) {
            if (closed || failed) return
            val size = frame.data.size
            // Match the network client's limits. Never retain a tail of dependent frames after
            // dropping the pictures they need. A new decoder starts at the next key frame.
            if ((target == null && frame.keyFrame) || frames.size >= CameraStream.MAX_QUEUED_FRAMES ||
                bytes + size > CameraStream.MAX_QUEUED_BYTES
            ) {
                invalidate()
            }
            if (size > CameraStream.MAX_QUEUED_BYTES || (waitingForKey && !frame.keyFrame)) return
            waitingForKey = false
            bytes += size
            frames.addLast(frame)
            if (!started) {
                started = true
                Thread(::run, "slicy-video").apply { isDaemon = true }.start()
            }
            lock.notifyAll()
        }
    }

    /** Drop every reference to the earlier stream, keeping only the view's Surface. */
    fun reset() {
        synchronized(lock) {
            if (closed) return
            failed = false
            retrying = false
            invalidate()
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            target = null
            invalidate()
        }
    }

    private fun invalidate() {
        generation++
        frames.clear()
        bytes = 0L
        waitingForKey = true
        lock.notifyAll()
    }

    private fun run() {
        while (true) {
            val session: Long
            val surface: Surface
            synchronized(lock) {
                while (!closed && (target == null || frames.isEmpty())) lock.wait()
                if (closed) return
                session = generation
                surface = checkNotNull(target)
            }

            fun current() = synchronized(lock) { session == generation }
            try {
                VideoInput { format ->
                    check(current())
                    open(format, surface, ::current) { width, height ->
                        synchronized(lock) {
                            if (generation == session) {
                                retrying = false
                                onSize(width, height)
                            }
                        }
                    }
                }.use { input -> decode(input, session) }
            } catch (failure: Exception) {
                recover(session, retry = failure !is UnsupportedOperationException)
            } catch (_: OutOfMemoryError) {
                recover(session, retry = false)
            }
        }
    }

    private fun decode(input: VideoInput, session: Long) {
        while (true) {
            val next = synchronized(lock) {
                if (session != generation) return
                // A decoder can return an image after queueInputBuffer has returned, even
                // when the printer sends frames infrequently. Drain it between arrivals.
                if (frames.isEmpty()) lock.wait(if (input.active) 16L else 0L)
                if (session != generation) return
                frames.removeFirstOrNull()?.also { bytes -= it.data.size }
            }
            if (next != null) input.frame(next)
            input.drain()
        }
    }

    private fun recover(session: Long, retry: Boolean) {
        synchronized(lock) {
            if (session != generation) return
            if (retry && !retrying) {
                // The next VideoInput skips dependent frames. Give a transient codec failure
                // one retry; only a rendered picture starts a new retry budget.
                retrying = true
            } else {
                invalidate()
                failed = true
                onFailure()
            }
        }
    }
}
