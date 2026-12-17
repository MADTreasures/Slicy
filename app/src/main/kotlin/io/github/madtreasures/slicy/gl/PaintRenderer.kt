package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import io.github.madtreasures.slicy.core.PaintChunk
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import kotlin.math.max

/** Colours shared by the tool bar and the marks on the model. */
internal object PaintColors {
    const val SUPPORT_ENFORCER = 0xFF22E57A.toInt()
    const val SUPPORT_BLOCKER = 0xFFFF5A5F.toInt()
    const val SEAM_ENFORCER = Palette.CYAN
    const val SEAM_BLOCKER = 0xFFFFB547.toInt()

    fun of(kind: PaintKind, state: Int, filaments: IntArray): Int = when (kind) {
        // Like PlateRenderer's solid parts, keep a little shading on pure white or black.
        PaintKind.COLOR -> Palette.mix(filaments.getOrElse(state - 1) { 0xFF9AA5A0.toInt() }, 0xFF808080.toInt(), 0.12f)
        PaintKind.SUPPORT -> if (state == PaintState.ENFORCER) SUPPORT_ENFORCER else SUPPORT_BLOCKER
        PaintKind.SEAM -> if (state == PaintState.ENFORCER) SEAM_ENFORCER else SEAM_BLOCKER
    }
}

/** A context's paint geometry. The base mesh, its shadows and its selection outline stay in PlateRenderer. */
internal class PaintRenderer {
    private var surfaces: Map<Long, PaintSurface> = emptyMap()
    private val bodies = HashMap<PaintChunk, Body>()
    private var cursorProgram: Program? = null

    val chunksHeld: Int get() = bodies.size

    /** Returns the number of uploads. A chunk shared with the last frame keeps its buffers. */
    fun sync(input: RenderInput): Int {
        val painting = input.paint
        val active = painting?.session?.objectIndex?.let { input.meshes.getOrNull(it) }
        val next = buildMap {
            if (!input.preview) {
                for (mesh in input.visibleMeshes) {
                    val surface = if (mesh === active) painting?.surface else mesh.marks
                    if (surface != null && surface.triangleCount > 0) put(mesh.id, surface)
                }
            }
        }
        if (next == surfaces) return 0
        val wanted = HashSet<PaintChunk>()
        for (surface in next.values) wanted.addAll(surface.chunks.values)
        val iterator = bodies.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in wanted) {
                entry.value.delete()
                iterator.remove()
            }
        }
        var uploads = 0
        for (chunk in wanted) {
            if (chunk !in bodies) {
                bodies[chunk] = Body(chunk.positions, chunk.indices)
                uploads++
            }
        }
        surfaces = next
        return uploads
    }

    /** Use the same shader, model matrix and lights as the solid parts of this copy. */
    fun draw(id: Long, program: Program, filaments: IntArray) {
        val surface = surfaces[id] ?: return
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(-1f, -2f)
        GLES30.glDepthMask(false)
        for (chunk in surface.chunks.values) {
            val body = bodies.getValue(chunk)
            for (part in chunk.ranges) {
                program.rgba("u_color", PaintColors.of(part.kind, part.state, filaments))
                body.draw(part.first, part.count)
            }
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
    }

    /** The engine hit is already in plate mm, including the instance's scale and orientation. */
    fun drawCursor(stage: Stage, input: RenderInput): Boolean {
        val painting = input.paint ?: return false
        val hit = painting.cursor?.takeIf { it.hit } ?: return false
        val copies = input.visibleCopies.getOrNull(painting.session.objectIndex) ?: return false
        if (copies.none { it.index == painting.instanceIndex }) return false
        val point = hit.point
        val clip = Mat4.transform(stage.viewProjection, point.x.toFloat(), point.y.toFloat(), point.z.toFloat())
        val w = clip[3]
        if (w <= 0f || clip[2] !in -w..w) return false
        val mm = when (painting.brush.tool) {
            PaintTool.CIRCLE, PaintTool.SPHERE -> painting.brush.radius.toFloat()
            else -> 0f
        }
        // Keep a visible target even when a triangle tool has no radius or the brush is subpixel.
        val radius = max(6f * stage.scale, mm * stage.projection[5] * stage.height / (2f * w))
        val extent = radius + 2f * stage.scale + 1f
        val program = cursorProgram ?: Program(Shaders.LIGHT_VERTEX, CURSOR_FRAGMENT).also { cursorProgram = it }
        program.use()
        program.set("u_rect", clip[0] / w, clip[1] / w, 2f * extent / stage.width, 2f * extent / stage.height)
        program.set("u_ring", radius, extent, stage.scale)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        Gl.blendOver()
        stage.quad.draw()
        Gl.blendOff()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        return true
    }

    companion object {
        /** White centre line with a dark border on either side, visible on light and dark filaments. */
        const val CURSOR_FRAGMENT = """#version 300 es
precision highp float;
uniform vec3 u_ring; // radius, quad half-size, pixels per dp
in vec2 v_at;
out vec4 o_color;
void main() {
    float distanceToRing = abs(length(v_at) * u_ring.y - u_ring.x);
    float core = 1.0 - smoothstep(u_ring.z - 0.6, u_ring.z + 0.6, distanceToRing);
    float edge = 1.0 - smoothstep(2.0 * u_ring.z - 0.6, 2.0 * u_ring.z + 0.6, distanceToRing);
    float alpha = mix(0.82, 1.0, core) * edge;
    o_color = vec4(mix(vec3(0.02, 0.03, 0.07), vec3(1.0), core) * alpha, alpha);
}
"""
    }
}
