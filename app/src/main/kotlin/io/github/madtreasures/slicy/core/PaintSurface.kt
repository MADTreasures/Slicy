package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.PaintData
import io.github.madtreasures.slicy.engine.PaintKind

/** A drawing range in the index buffer of one chunk. */
internal class PaintRange(val kind: PaintKind, val state: Int, val first: Int, val count: Int)

/** Object coordinates, with indices local to this chunk. Shared unchanged across frames. */
internal class PaintChunk(val positions: FloatArray, val indices: IntArray, val ranges: List<PaintRange>)

/**
 * The complete painted surface at one revision. Apply display deltas on the engine thread so
 * the GL thread can skip any number of intermediate frames. Only changed chunks get new arrays.
 */
class PaintSurface private constructor(val revision: Int, internal val chunks: Map<Int, PaintChunk>) {
    constructor() : this(0, emptyMap())

    val triangleCount: Int = chunks.values.sumOf { it.indices.size / 3 }

    /** Outside a colour session the object mesh already shows its colours. */
    fun updated(data: PaintData, includeColors: Boolean = true): PaintSurface {
        if (!data.full && (data.revision < revision || (data.revision == revision && data.chunkCount == 0))) return this
        val ranges = HashMap<Int, MutableList<PaintRange>>()
        for (i in 0 until data.rangeCount) {
            val kind = PaintKind.of(data.rangeKind(i)) ?: continue
            if (!includeColors && kind == PaintKind.COLOR) continue
            val count = data.rangeIndexCount(i)
            if (count == 0) continue
            ranges.getOrPut(data.rangeChunk(i)) { ArrayList() }.add(PaintRange(kind, data.rangeState(i), data.rangeFirstIndex(i), count))
        }
        val next = if (data.full) HashMap<Int, PaintChunk>() else HashMap(chunks)
        for (i in 0 until data.chunkCount) {
            val id = data.chunkId(i)
            val parts = ranges[id]
            if (parts == null) {
                // A listed chunk with no ranges was erased.
                next.remove(id)
            } else {
                next[id] = data.chunk(i, parts, trimColors = !includeColors)
            }
        }
        return PaintSurface(data.revision, next)
    }

    private fun PaintData.chunk(index: Int, parts: List<PaintRange>, trimColors: Boolean): PaintChunk {
        var first = chunkFirstVertex(index)
        var end = first + chunkVertexCount(index)
        if (trimColors) {
            // objectPaint packs colour vertices before the marks. A small seam on a densely
            // painted part should not retain the colour mesh in memory a second time.
            first = end
            end = 0
            for (part in parts) {
                for (i in part.first until part.first + part.count) {
                    first = minOf(first, indices[i])
                    end = maxOf(end, indices[i] + 1)
                }
            }
        }
        val vertices = positions.copyOfRange(first * 3, end * 3)
        val local = IntArray(parts.sumOf { it.count })
        var offset = 0
        val ranges = parts.map { part ->
            val start = offset
            for (i in part.first until part.first + part.count) local[offset++] = indices[i] - first
            PaintRange(part.kind, part.state, start, part.count)
        }
        return PaintChunk(vertices, local, ranges)
    }
}
