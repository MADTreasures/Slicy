package io.github.madtreasures.slicy.gl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.roundToInt

/** A 3D view of a view tree as the rig has drawn it. [left] and [top] say where it lies in the root view (pixels). */
class GlViewPicture(val view: View, val left: Int, val top: Int, val picture: GlPicture)

/**
 * The app's 3D views in pictures of whole screens. Under Robolectric such a view has no OpenGL
 * and leaves its place empty. Here a second renderer of the view (one that shows what the view
 * shows at that moment) draws with the rig instead, and the picture is put where the view is.
 *
 * The test class has to name the shadows, or the renderers reach no OpenGL:
 * `@Config(shadows = [RigGles20::class, RigGles30::class])`. On a PC without the OpenGL libraries
 * ([GlRig.unavailable]) nothing fails: the views stay empty, as they always were.
 */
object GlViews {
    /** The 3D views of the app in the tree below [root] (or [root] itself) that are visible and have a size, in the order they are drawn in. */
    fun find(root: View): List<View> {
        val found = ArrayList<View>()
        fun visit(view: View) {
            if (view.visibility != View.VISIBLE) return
            if (view is SnapshotSource && view.width > 0 && view.height > 0) found.add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        return found
    }

    /**
     * Draws every 3D view below [root] with the rig, in the size the view has, with what it shows
     * at this moment (input, progress, viewer's position). Empty without the rig.
     */
    fun pictures(root: View): List<GlViewPicture> = if (GlRig.unavailable == null) pictures(root, find(root)) else emptyList()

    private fun pictures(root: View, views: List<View>): List<GlViewPicture> = views.map { view ->
        // the view is asked here, on the thread of the test; the rig draws on its own
        val renderer = (view as SnapshotSource).snapshotRenderer()
        val place = place(view, root)
        GlViewPicture(view, place[0], place[1], GlRig.draw(view.width, view.height) { renderer })
    }

    /** Where a view lies in the picture that [root] draws of itself. */
    private fun place(view: View, root: View): IntArray {
        var x = 0f
        var y = 0f
        var current = view
        while (current !== root) {
            x += current.left + current.translationX
            y += current.top + current.translationY
            val parent = current.parent as? View ?: throw IllegalArgumentException("the view is not below the root")
            x -= parent.scrollX
            y -= parent.scrollY
            current = parent
        }
        return intArrayOf(x.roundToInt(), y.roundToInt())
    }

    /**
     * Draws [root] into the canvas as [View.draw] does, with the pictures of its 3D views where
     * the views are. What lies over a 3D view (buttons, a sheet that covers part of it) stays
     * over it. Without [rig], or if there is no 3D view, this is [View.draw] and nothing else.
     */
    fun draw(root: View, canvas: Canvas, rig: Boolean = GlRig.unavailable == null) {
        val views = if (rig && root.width > 0 && root.height > 0) find(root) else emptyList()
        if (views.isEmpty()) {
            root.draw(canvas)
            return
        }
        val shots = pictures(root, views)
        // What covers a 3D view, and how much, shows when the view is drawn once black and once white
        // (a SurfaceView draws its background like any view, above its surface).
        val before = views.map { it.background }
        val dark: IntArray
        val light: IntArray
        try {
            dark = render(root, views, Color.BLACK)
            light = render(root, views, Color.WHITE)
        } finally {
            for ((i, view) in views.withIndex()) view.background = before[i]
        }
        val width = root.width
        val height = root.height
        val out = dark.copyOf()
        val owned = BooleanArray(width * height)
        for (shot in shots) {
            val picture = shot.picture
            for (y in maxOf(shot.top, 0) until minOf(shot.top + picture.height, height)) {
                for (x in maxOf(shot.left, 0) until minOf(shot.left + picture.width, width)) {
                    val i = y * width + x
                    owned[i] = true
                    val d = dark[i]
                    val l = light[i]
                    if (d == l) continue
                    val p = picture[x - shot.left, y - shot.top]
                    var mixed = d and 0xFF000000.toInt()
                    for (shift in intArrayOf(16, 8, 0)) {
                        val low = (d shr shift) and 0xFF
                        val high = (l shr shift) and 0xFF
                        val part = (p shr shift) and 0xFF
                        mixed = mixed or ((low + ((high - low) * part + 127) / 255).coerceIn(0, 255) shl shift)
                    }
                    out[i] = mixed
                }
            }
        }
        // the two pictures may differ only where a 3D view was expected: otherwise the pictures would be put in the wrong place
        var astray = 0
        for (i in dark.indices) if (!owned[i] && differs(dark[i], light[i])) astray++
        check(astray == 0) { "$astray pixels of a 3D view are drawn outside the place the view has in its tree" }
        val bitmap = Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        bitmap.recycle()
    }

    private fun differs(a: Int, b: Int): Boolean =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) > 2 || abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) > 2 || abs((a and 0xFF) - (b and 0xFF)) > 2

    private fun render(root: View, views: List<View>, color: Int): IntArray {
        for (view in views) view.background = ColorDrawable(color) as Drawable
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val pixels = IntArray(root.width * root.height)
        bitmap.getPixels(pixels, 0, root.width, 0, 0, root.width, root.height)
        bitmap.recycle()
        return pixels
    }

    /** A picture of [root] with the content of its 3D views, see [draw]. */
    fun screenshot(root: View, rig: Boolean = GlRig.unavailable == null): Bitmap {
        val bitmap = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        draw(root, Canvas(bitmap), rig)
        return bitmap
    }
}
