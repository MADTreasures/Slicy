package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.PaintHit
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray

/** The editor survives a view recreation. Its copy index is global, like the engine's. */
data class Painting(
    val session: PaintSessionInfo,
    val instanceIndex: Int,
    val brush: Brush,
    val surface: PaintSurface,
    val cursor: PaintHit? = null,
    val pending: Boolean = false,
)

internal fun PaintSessionInfo.initialBrush(filament: Int): Brush {
    val state = when (kind) {
        PaintKind.COLOR -> if (filament == 1 && maxState > 1) 2 else 1
        PaintKind.SUPPORT, PaintKind.SEAM -> PaintState.ENFORCER
    }
    return Brush(PaintTool.CIRCLE, Brush.RADIUS_DEFAULT, state)
}

/** Tool switches and swatches reuse the other brush fields, including the bucket mode. */
internal fun PaintSessionInfo.checkedBrush(brush: Brush): Brush? {
    if (brush.tool != PaintTool.TRIANGLE && brush.tool !in tools) return null
    if (brush.state !in PaintState.NONE..maxState || !brush.radius.isFinite()) return null
    if (brush.height !in heightMin..heightMax || brush.overhangAngle !in 0.0..angleMax) return null
    if (kind != PaintKind.SUPPORT && brush.overhangAngle != 0.0) return null
    val sameColor = brush.fillAngle == Brush.SAME_COLOR && PaintTool.BUCKET_FILL in tools
    if (!sameColor && brush.fillAngle !in 0.0..angleMax) return null
    return brush.copy(radius = brush.radius.coerceIn(radiusMin, radiusMax))
}

internal sealed interface PaintEdit {
    /** Capture the brush at input time. A tool switch must not affect samples already queued. */
    data class Samples(val rays: List<Ray>, val brush: Brush, val start: Boolean, val end: Boolean) : PaintEdit
    data class FillGaps(val area: Double) : PaintEdit
    data class HeightRange(val bottom: Double, val brush: Brush) : PaintEdit
    data object Undo : PaintEdit
    data object Redo : PaintEdit
    data object Clear : PaintEdit
}

/**
 * One UI producer, one engine consumer. Batch only compatible consecutive input, stopping at
 * gesture boundaries. The lock is released before calling JNI, even for a large fill or undo.
 */
internal class PaintQueue {
    private val edits = ArrayDeque<PaintEdit>()

    @Synchronized
    fun add(edit: PaintEdit) {
        if (edit is PaintEdit.Samples && edit.rays.size > MAX_BATCH) {
            val last = edit.rays.lastIndex / MAX_BATCH
            edit.rays.chunked(MAX_BATCH).forEachIndexed { i, rays ->
                edits.addLast(edit.copy(rays = rays, start = edit.start && i == 0, end = edit.end && i == last))
            }
        } else {
            edits.addLast(edit)
        }
    }

    @Synchronized
    fun hasEdits() = edits.isNotEmpty()

    @Synchronized
    fun clear() = edits.clear()

    @Synchronized
    fun take(): PaintEdit {
        val first = edits.removeFirst()
        if (first !is PaintEdit.Samples || first.end || edits.isEmpty()) return first
        val rays = first.rays.toMutableList()
        var end = false
        while (!end) {
            val next = edits.firstOrNull() as? PaintEdit.Samples ?: break
            if (next.start || next.brush != first.brush || rays.size + next.rays.size > MAX_BATCH) break
            edits.removeFirst()
            rays.addAll(next.rays)
            end = next.end
        }
        return first.copy(rays = rays, end = end)
    }

    companion object {
        const val MAX_BATCH = 64
    }
}

/** Never transfer a full object mesh or read the project scene during a stroke. */
internal fun EngineSession.editPainting(paint: Painting, edit: PaintEdit): Painting {
    var cursor: PaintHit? = null
    when (edit) {
        is PaintEdit.Samples -> {
            if (edit.rays.isNotEmpty()) {
                val hit = paintStroke(paint.instanceIndex, edit.rays, edit.brush, edit.start)
                if (hit.hit && !edit.end) cursor = hit
            }
            if (edit.end || (edit.start && edit.rays.isEmpty())) endStroke()
        }
        PaintEdit.Undo -> paintUndo()
        PaintEdit.Redo -> paintRedo()
        PaintEdit.Clear -> paintClear()
        is PaintEdit.FillGaps -> fillGaps(edit.area)
        is PaintEdit.HeightRange -> paintHeightRange(
            paint.instanceIndex, edit.bottom, edit.brush.height, edit.brush.state, edit.brush.overhangAngle,
        )
    }
    val session = paintState() ?: throw EngineException(EngineException.PAINT_SESSION, "No painting session")
    val surface = paint.surface
    val next = if (session.revision > surface.revision) surface.updated(paintDisplay(surface.revision)) else surface
    return paint.copy(session = session, surface = next, cursor = cursor)
}
