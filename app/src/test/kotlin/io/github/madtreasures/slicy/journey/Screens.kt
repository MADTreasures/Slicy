package io.github.madtreasures.slicy.journey

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import java.io.File

/** Pictures of what is on the screen, for a person to look at after the test. */
object Screens {
    val directory: File? = System.getProperty("slicy.shots")?.takeIf { it.isNotBlank() }?.let { File(it) }

    /**
     * Draws all windows (the activity and the dialogs above it) into one picture. Android lists its
     * windows from version 10 on: on Android 9 the tests check the screens without pictures.
     */
    fun capture(name: String, width: Int, height: Int) {
        val target = directory ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        target.mkdirs()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        for (root in WindowInspector.getGlobalWindowViews()) {
            if (root.visibility != View.VISIBLE || root.width == 0 || root.height == 0) continue
            val params = root.layoutParams as? WindowManager.LayoutParams
            if (params != null && params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                canvas.drawColor(Color.argb((params.dimAmount * 255).toInt().coerceIn(0, 255), 0, 0, 0))
            }
            val location = IntArray(2)
            root.getLocationOnScreen(location)
            // windows smaller than the screen that claim to sit in its corner are dialogs: they are centred
            val left = if (location[0] == 0 && root.width < width) (width - root.width) / 2 else location[0]
            val top = if (location[1] == 0 && root.height < height) (height - root.height) / 2 else location[1]
            canvas.save()
            canvas.translate(left.toFloat(), top.toFloat())
            root.draw(canvas)
            canvas.restore()
        }
        File(target, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
