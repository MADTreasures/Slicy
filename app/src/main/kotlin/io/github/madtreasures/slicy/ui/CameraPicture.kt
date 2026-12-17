package io.github.madtreasures.slicy.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import io.github.madtreasures.slicy.core.camera.VideoDecoder
import io.github.madtreasures.slicy.core.camera.decodeCameraJpeg
import io.github.madtreasures.slicy.printerlink.camera.CameraFrame
import io.github.madtreasures.slicy.printerlink.camera.JpegFrame
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import java.io.Closeable

/**
 * One per CameraStream. No reference to a view or activity. The stream delivers sequentially
 * on its own thread, dropping all but the newest waiting JPEG. Only the latest image is passed
 * to the screen, even if the main thread falls behind.
 */
internal class CameraPictures : Closeable {
    internal data class Picture(val size: IntSize = IntSize.Zero, val video: CameraVideo? = null, val failed: Boolean = false)

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var closed = false
    private var generation = 0L
    private var latest = Picture()
    private var scheduled = false
    private var front: Bitmap? = null
    private var spare: Bitmap? = null
    private var reusable = true

    internal var shown by mutableStateOf(Picture())
        private set
    internal var revision by mutableIntStateOf(0)
        private set
    val ready: Boolean get() = shown.size != IntSize.Zero
    val failed: Boolean get() = shown.failed

    /** Under [lock]. The posted work never holds on to the frame that scheduled it. */
    private fun publish(picture: Picture) {
        latest = picture
        if (scheduled) return
        scheduled = true
        main.post {
            shown = synchronized(lock) {
                scheduled = false
                latest
            }
            revision++
        }
    }

    fun frame(frame: CameraFrame) {
        when (frame) {
            is JpegFrame -> jpeg(frame)
            is VideoFrame -> video(frame)
        }
    }

    private fun jpeg(frame: JpegFrame) {
        val old: CameraVideo?
        val mine: Long
        val back: Bitmap?
        synchronized(lock) {
            if (closed) return
            old = latest.video
            if (old != null) {
                generation++
                publish(Picture())
            }
            mine = generation
            back = spare
            spare = null
        }
        old?.decoder?.close()
        val image = decodeCameraJpeg(frame.data, back)
        synchronized(lock) {
            if (mine != generation) return
            spare = if (reusable) front else null
            front = image
            reusable = true
            publish(if (image == null) Picture(failed = true) else Picture(IntSize(image.width, image.height)))
        }
    }

    /** A software draw copies the pixels synchronously. Only after it returns can the buffer
     * become the decoder's spare. Never reuse one handed to a hardware display list. */
    internal fun draw(canvas: Canvas, destination: RectF, paint: Paint) {
        synchronized(lock) {
            val bitmap = front ?: return
            if (canvas.isHardwareAccelerated) reusable = false
            // A frame with a different resolution can arrive before the view is laid out again.
            val scale = minOf(destination.width() / bitmap.width, destination.height() / bitmap.height)
            destination.inset((destination.width() - bitmap.width * scale) / 2, (destination.height() - bitmap.height * scale) / 2)
            canvas.drawBitmap(bitmap, null, destination, paint)
        }
    }

    private fun video(frame: VideoFrame) {
        val target = synchronized(lock) {
            if (closed) return
            latest.video ?: run {
                front = null
                spare = null
                val mine = ++generation
                CameraVideo(
                    onSize = { width, height -> videoSize(mine, IntSize(width, height)) },
                    onFailure = { videoSize(mine, IntSize.Zero, failed = true) },
                ).also { publish(Picture(video = it)) }
            }
        }
        // Decoder callbacks take our lock. Never call into the decoder while holding it.
        target.decoder.frame(frame)
    }

    private fun videoSize(mine: Long, size: IntSize, failed: Boolean = false) {
        synchronized(lock) {
            if (generation == mine && !latest.failed) publish(latest.copy(size = size, failed = failed))
        }
    }

    fun reset() = clear(permanent = false)

    override fun close() = clear(permanent = true)

    private fun clear(permanent: Boolean) {
        val old = synchronized(lock) {
            if (closed) return
            closed = permanent
            generation++
            front = null
            spare = null
            latest.video.also { publish(Picture()) }
        }
        old?.decoder?.close()
    }
}

/** Surface changes are on the UI thread. A retiring view must never detach the new one. */
internal class CameraVideo(private val onSize: (Int, Int) -> Unit, onFailure: () -> Unit) {
    val decoder = VideoDecoder(onSize = onSize, onFailure = onFailure)
    private var current: Surface? = null

    fun attach(surface: Surface) {
        if (current != null) {
            decoder.surface(null)
            onSize(0, 0)
        }
        current = surface
        decoder.surface(surface)
    }

    fun detach(surface: Surface) {
        if (current === surface) {
            current = null
            decoder.surface(null)
            onSize(0, 0)
        }
        surface.release()
    }
}

private class CameraTexture(private val video: CameraVideo) : TextureView.SurfaceTextureListener {
    private var output: Surface? = null

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        release()
        output = Surface(texture).also(video::attach)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        release()
        return true
    }

    fun release() {
        output?.let(video::detach)
        output = null
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}

private class JpegView(context: Context) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private var pictures: CameraPictures? = null
    private var revision = -1

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun refresh(source: CameraPictures) {
        val number = source.revision
        if (source !== pictures || number != revision) {
            pictures = source
            revision = number
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        pictures?.draw(canvas, rect, paint)
    }
}

/** Include this while streaming even before [CameraPictures.ready]: video needs its surface first. */
@Composable
internal fun CameraPicture(pictures: CameraPictures, modifier: Modifier) {
    val picture = pictures.shown
    val size = picture.size
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val area = if (size == IntSize.Zero) Modifier.fillMaxSize() else Modifier.aspectRatio(size.width.toFloat() / size.height)
        val video = picture.video
        if (video != null && !picture.failed) {
            key(video) {
                val listener = remember { CameraTexture(video) }
                AndroidView(
                    factory = { TextureView(it).apply { surfaceTextureListener = listener } },
                    modifier = area,
                    onRelease = {
                        it.surfaceTextureListener = null
                        listener.release()
                    },
                )
            }
        } else if (pictures.ready) {
            key(pictures) {
                AndroidView(factory = ::JpegView, modifier = area, update = { it.refresh(pictures) })
            }
        }
    }
}
