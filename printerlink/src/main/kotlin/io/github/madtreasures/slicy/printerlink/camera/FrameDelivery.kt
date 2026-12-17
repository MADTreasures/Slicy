package io.github.madtreasures.slicy.printerlink.camera

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Hands the states and frames of a [CameraStream] to its listener on a thread of its own, so
 * that a slow listener does not hold up the connection. What waits is bounded: states (at most
 * [maxStates], the oldest go first), JPEG pictures (only the newest one), video (at most
 * [maxFrames] frames or [maxBytes]; when full, the waiting frames are dropped and video resumes
 * with the next key frame, without its leading pictures, which may refer to dropped ones; an
 * H.265 CRA picture where it resumes is handed on as BLA_N_LP, see [VideoDepacketizer]).
 *
 * [finish] ends it: what still waits is dropped, and [CameraState.Closed] is the next call
 * (after one that is running) and the last.
 */
internal class FrameDelivery(
    private val listener: CameraListener,
    private val maxFrames: Int,
    private val maxBytes: Long,
    private val maxStates: Int,
    private val threadName: String = "slicy-camera-delivery",
) {
    private val lock = Object()
    private val queue = ArrayDeque<Any>()
    private var videoFrames = 0
    private var videoBytes = 0L
    private var states = 0
    private var waitForKey = false
    private var skipLeading = false
    private var finished = false
    private var thread: Thread? = null
    private val ended = CountDownLatch(1)

    /** Frames dropped because the listener was too slow, or because the delivery ended. */
    @Volatile
    var dropped = 0L
        private set

    fun start() {
        synchronized(lock) {
            if (thread != null) return
            thread = Thread({ loop() }, threadName).apply {
                isDaemon = true
                start()
            }
        }
    }

    fun isDeliveryThread(): Boolean = Thread.currentThread() === thread

    /** Frames that wait for the listener now. */
    fun waiting(): Int = synchronized(lock) { queue.count { it is CameraFrame } }

    fun state(state: CameraState) {
        synchronized(lock) {
            if (finished) return
            if (states >= maxStates) {
                val oldest = queue.indexOfFirst { it is CameraState }
                if (oldest >= 0) {
                    queue.removeAt(oldest)
                    states--
                }
            }
            queue.addLast(state)
            states++
            lock.notifyAll()
        }
    }

    fun jpeg(frame: JpegFrame) {
        synchronized(lock) {
            if (finished) return
            val before = queue.size
            queue.removeAll { it is JpegFrame }
            dropped += before - queue.size
            queue.addLast(frame)
            lock.notifyAll()
        }
    }

    fun video(frame: VideoFrame) {
        synchronized(lock) {
            if (finished) return
            if (skipLeading) {
                if (frame.leading) {
                    dropped++
                    return
                }
                skipLeading = false
            }
            if (waitForKey && !frame.keyFrame) {
                dropped++
                return
            }
            var resumed = waitForKey
            if (videoFrames >= maxFrames || videoBytes + frame.data.size > maxBytes) {
                val before = queue.size
                queue.removeAll { it is VideoFrame }
                dropped += before - queue.size
                videoFrames = 0
                videoBytes = 0
                if (!frame.keyFrame) {
                    waitForKey = true
                    dropped++
                    return
                }
                resumed = true
            }
            waitForKey = false
            var handed = frame
            if (resumed) {
                skipLeading = true
                if (frame.format.codec == CameraCodec.H265) {
                    val data = H265Nal.craAsBla(frame.data)
                    if (data !== frame.data) handed = VideoFrame(frame.format, data, frame.keyFrame, frame.presentationTimeUs, frame.receivedNanos)
                }
            }
            queue.addLast(handed)
            videoFrames++
            videoBytes += handed.data.size
            lock.notifyAll()
        }
    }

    /**
     * Ends the delivery: what waits is dropped, [CameraState.Closed] comes next and last, and
     * nothing given to this delivery afterwards is delivered. Starts the thread if it never ran.
     */
    fun finish() {
        synchronized(lock) {
            if (finished) return
            finished = true
            dropped += queue.count { it is CameraFrame }
            queue.clear()
            videoFrames = 0
            videoBytes = 0
            states = 0
            queue.addLast(CameraState.Closed)
            lock.notifyAll()
        }
        start()
    }

    /** Waits until [CameraState.Closed] was delivered (or the thread ended otherwise), at most [ms]. */
    fun awaitEnd(ms: Long): Boolean = ended.await(ms, TimeUnit.MILLISECONDS)

    private fun droppedByFinish(): Boolean = synchronized(lock) {
        if (finished) dropped++
        finished
    }

    private fun loop() {
        try {
            while (true) {
                val item: Any
                synchronized(lock) {
                    while (queue.isEmpty()) {
                        try {
                            lock.wait()
                        } catch (e: InterruptedException) {
                            // only Closed ends this thread
                        }
                    }
                    item = queue.removeFirst()
                    when (item) {
                        is VideoFrame -> {
                            videoFrames--
                            videoBytes -= item.data.size
                        }
                        is CameraState -> states--
                    }
                }
                // taken just before finish(): Closed comes next
                if (item is CameraFrame && droppedByFinish()) continue
                try {
                    when (item) {
                        is CameraState -> listener.onState(item)
                        is CameraFrame -> listener.onFrame(item)
                    }
                } catch (e: Throwable) {
                    // A failing listener must not end the delivery; out of memory (a picture too
                    // large to decode) and a too deep stack are its own failures as well.
                    if (e is VirtualMachineError && e !is OutOfMemoryError && e !is StackOverflowError) throw e
                }
                if (item === CameraState.Closed) return
            }
        } finally {
            ended.countDown()
        }
    }
}
