package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import io.github.madtreasures.slicy.engine.Bed
import kotlin.math.abs
import kotlin.math.max

/**
 * What the 3D views have in common: the light behind the scene, the plate of dark glass, glowing
 * lines, and soft spots of shadow and light on the plate. Belongs to one OpenGL context; used on
 * the GL thread only.
 *
 * The functions leave OpenGL as they found it: depth test on, depth written, nothing blended.
 */
internal class Stage {
    private val lineProgram = Program(Shaders.LINE_VERTEX, Shaders.LINE_FRAGMENT)
    private val glowProgram = Program(Shaders.LIGHT_VERTEX, Shaders.GLOW_FRAGMENT)
    private val edgeProgram = Program(Shaders.LIGHT_VERTEX, Shaders.EDGE_FRAGMENT)
    private val plateProgram = Program(Shaders.PLATE_VERTEX, Shaders.PLATE_FRAGMENT)
    private val spotProgram = Program(Shaders.SPOT_VERTEX, Shaders.SPOT_FRAGMENT)
    private val flatProgram = Program(Shaders.FLAT_VERTEX, Shaders.FLAT_FRAGMENT)
    val quad = Quad()

    // --- what is seen, set by look() ------------------------------------------------------------

    var width = 1
        private set
    var height = 1
        private set

    /** pixels per dp: widths of lines are given in dp */
    var scale = 1f
        private set
    var view: FloatArray = Mat4.identity()
        private set
    var projection: FloatArray = Mat4.identity()
        private set
    var viewProjection: FloatArray = Mat4.identity()
        private set
    var eye: FloatArray = floatArrayOf(0f, 0f, 1f)
        private set

    /** "up from the plate" as the viewer sees it */
    val up = floatArrayOf(0f, 1f, 0f)

    private var bed: Bed? = null
    private var geometry: BedGeometry? = null
    private var solid: Corners? = null
    private var rim: LineSet? = null
    private var foot: LineSet? = null
    private var leftLimit: LineSet? = null
    private var rightLimit: LineSet? = null

    init {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    fun look(camera: Camera, width: Int, height: Int, scale: Float) {
        this.width = max(width, 1)
        this.height = max(height, 1)
        this.scale = if (scale > 0f) scale else 1f
        view = camera.view()
        projection = camera.projection(this.width.toFloat() / this.height.toFloat())
        viewProjection = Mat4.multiply(projection, view)
        eye = camera.eye()
        up[0] = view[8]
        up[1] = view[9]
        up[2] = view[10]
    }

    /** Where a point of the scene appears: x and y from -1 to 1, and its distance (not positive: behind the viewer). */
    fun project(x: Float, y: Float, z: Float): FloatArray {
        val p = Mat4.transform(viewProjection, x, y, z)
        val w = if (p[3] > 0.0001f) p[3] else 0.0001f
        return floatArrayOf(p[0] / w, p[1] / w, p[3])
    }

    /**
     * A soft light behind everything: an ellipse around a point of the picture (-1..1) that
     * takes up the given part of the space up to the nearest borders. At the borders nothing of
     * it is left, so that the view goes over into the screen around it.
     */
    fun backdrop(x: Float, y: Float, size: Float, inner: Int, innerStrength: Float, outer: Int, outerStrength: Float) {
        val radiusX = (1f - abs(x)) * size
        val radiusY = (1f - abs(y)) * size
        if (radiusX <= 0.01f || radiusY <= 0.01f) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        Gl.blendLight()
        glowProgram.use()
        glowProgram.set("u_rect", x, y, radiusX, radiusY)
        glowProgram.rgb("u_inner", inner, innerStrength)
        glowProgram.rgb("u_outer", outer, outerStrength)
        quad.draw()
        Gl.blendOff()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /** Lets the finished picture end softly in the colour of the screen around the view. */
    fun fade(background: Int, softX: Float, softY: Float) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        Gl.blendOver()
        edgeProgram.use()
        edgeProgram.set("u_rect", 0f, 0f, 1f, 1f)
        edgeProgram.rgb("u_color", background)
        edgeProgram.set("u_soft", softX, softY)
        quad.draw()
        Gl.blendOff()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun sync(bed: Bed): BedGeometry {
        val known = geometry
        if (known != null && this.bed == bed) return known
        solid?.delete()
        rim?.delete()
        foot?.delete()
        leftLimit?.delete()
        rightLimit?.delete()
        val made = BedGeometry(bed)
        solid = Corners(made.vertices)
        rim = LineSet(quad, made.rim)
        foot = LineSet(quad, made.foot)
        leftLimit = if (made.leftLimit.isNotEmpty()) LineSet(quad, made.leftLimit) else null
        rightLimit = if (made.rightLimit.isNotEmpty()) LineSet(quad, made.rightLimit) else null
        geometry = made
        this.bed = bed
        return made
    }

    /** The plate: a slab of dark glass with a grid, and an edge that glows from cyan over blue to purple. */
    fun plate(bed: Bed) {
        val geometry = sync(bed)
        val solid = this.solid ?: return
        plateProgram.use()
        plateProgram.matrix("u_mvp", viewProjection)
        plateProgram.set("u_bounds", geometry.minX, geometry.minY, geometry.maxX, geometry.maxY)
        plateProgram.set("u_eye", eye[0], eye[1], eye[2])
        plateProgram.set("u_viewport", width.toFloat(), height.toFloat())
        plateProgram.set("u_thickness", geometry.thickness)
        // The surface is pushed back a little so that what lies on it stays visible.
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1f, 2f)
        solid.draw(geometry.top.first, geometry.top.count)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        solid.draw(geometry.sides.first, geometry.sides.count)

        Gl.blendLight()
        GLES30.glDepthMask(false)
        lines(foot, Palette.CYAN, Palette.BLUE, Palette.PURPLE, core = 0.5f, strength = 0.5f)
        lines(rim, Palette.CYAN, Palette.BLUE, Palette.PURPLE, core = 1f, reach = 10f, glow = 0.55f)
        GLES30.glDepthMask(true)
        Gl.blendOff()
    }

    /** What the workspace marks on the plate: areas the printer keeps for itself, and how far each of two nozzles reaches. */
    fun marks() {
        val geometry = this.geometry ?: return
        val solid = this.solid ?: return
        GLES30.glDepthMask(false)
        if (geometry.exclude.count > 0) {
            Gl.blendOver()
            flatProgram.use()
            flatProgram.matrix("u_mvp", viewProjection)
            flatProgram.rgba("u_color", Palette.OUTSIDE, 0.34f)
            flatProgram.set("u_stripes", 7f)
            solid.draw(geometry.exclude.first, geometry.exclude.count)
        }
        Gl.blendLight()
        lines(leftLimit, Palette.LEFT_NOZZLE, core = 0.8f, reach = 5f, glow = 0.35f)
        lines(rightLimit, Palette.RIGHT_NOZZLE, core = 0.8f, reach = 5f, glow = 0.35f)
        Gl.blendOff()
        GLES30.glDepthMask(true)
    }

    /**
     * Draws lines; how they are mixed into the picture is up to the caller.
     *
     * @param left colour at the left border of the picture; [middle] and [right] likewise
     * @param core half the width of the line (dp)
     * @param reach where the halo around it ends (dp); only with [glow], the strength of the halo
     * @param model where the lines stand on the plate, if they are not given in its coordinates
     * @param mode 0: all lines; 1: those on the far side of their body with [hidden] brightness; 2: the outline of the body only
     * @param bias how far the lines are moved towards the viewer (mm on the plate, also for a body that [model] scales)
     * @param cutSide 1: only what is above [cutHeight] (mm above the plate); -1: only what is below; 0: all
     */
    fun lines(
        set: LineSet?,
        left: Int,
        middle: Int = left,
        right: Int = left,
        core: Float,
        reach: Float = 0f,
        glow: Float = 0f,
        strength: Float = 1f,
        model: FloatArray? = null,
        mode: Int = 0,
        hidden: Float = 1f,
        bias: Float = 0.25f,
        cutHeight: Float = 0f,
        cutSide: Float = 0f,
    ) {
        if (set == null || set.count == 0) return
        val program = lineProgram
        program.use()
        if (model == null) {
            program.matrix("u_model", IDENTITY)
            program.set("u_eye", eye[0], eye[1], eye[2])
        } else {
            // a body squeezed flat has no lines to show
            val back = Mat4.invert(model) ?: return
            val from = Mat4.transform(back, eye[0], eye[1], eye[2])
            program.matrix("u_model", model)
            program.set("u_eye", from[0], from[1], from[2])
        }
        program.matrix("u_vp", viewProjection)
        program.set("u_viewer", eye[0], eye[1], eye[2])
        val corePixels = max(core * scale, 0.5f)
        val reachPixels = if (glow > 0f) max(reach * scale, corePixels + 2f) else corePixels + 1.5f
        program.set("u_viewport", width.toFloat(), height.toFloat())
        program.set("u_reach", reachPixels)
        program.set("u_core", corePixels)
        program.set("u_glow", glow)
        program.set("u_strength", strength)
        program.set("u_bias", bias)
        program.set("u_mode", mode)
        program.set("u_hidden", hidden)
        program.rgb("u_left", left)
        program.rgb("u_middle", middle)
        program.rgb("u_right", right)
        program.set("u_cut", cutHeight, cutSide)
        set.draw()
    }

    /**
     * A soft spot on the plate around a rectangle (mm): a shadow, or with [ring] a band of light
     * around it. How it is mixed into the picture is up to the caller.
     */
    fun spot(minX: Float, minY: Float, maxX: Float, maxY: Float, margin: Float, color: Int, alpha: Float, ring: Boolean) {
        spotProgram.use()
        spotProgram.matrix("u_mvp", viewProjection)
        spotProgram.set("u_rect", minX, minY, maxX, maxY)
        spotProgram.set("u_margin", margin)
        spotProgram.rgba("u_color", color, alpha)
        spotProgram.set("u_ring", if (ring) 1f else 0f)
        quad.draw()
    }

    private companion object {
        val IDENTITY = Mat4.identity()
    }
}
