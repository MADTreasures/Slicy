package io.github.madtreasures.slicy.engine

import kotlinx.serialization.json.JsonObject

// Types of the painting functions of [EngineSession] (beginPainting() .. objectPaint()).
//
// Coordinates: rays, hit points and normals are in plate coordinates (mm, the space of
// SceneInstance.matrix); display data and PaintHit.objectPoint are in object coordinates, the
// space of [MeshData] from EngineSession.objectMesh.

/** What is painted. [id] is the engine's number of the kind, [key] its name in the scene description. */
enum class PaintKind(val id: Int, val key: String) {
    /** colours: the state is the filament (1-based) */
    COLOR(0, "color"),

    /** support enforcers and blockers */
    SUPPORT(1, "support"),

    /** seam enforcers and blockers */
    SEAM(2, "seam");

    companion object {
        fun of(id: Int): PaintKind? = entries.firstOrNull { it.id == id }
        fun of(key: String): PaintKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Paint states. Colour painting uses the filament number (1 .. number of project filaments) as the
 * state; support and seam painting use [ENFORCER] and [BLOCKER]. [NONE] erases. Colour paint with a
 * filament above the project's filament count (left by removed filaments, or from a project file) is
 * reported and shown as the last filament, as [MeshData] from EngineSession.objectMesh shows it.
 */
object PaintState {
    const val NONE = 0
    const val ENFORCER = 1
    const val BLOCKER = 2
}

/** Shape of the brush. */
enum class PaintTool(val id: Int) {
    /** a circle on the screen: paints the surface inside the circle that faces the camera (not the back of thin walls) */
    CIRCLE(0),

    /** a ball around the touched point: paints the surface inside it, also where the view does not reach */
    SPHERE(1),

    /** single triangles of the mesh (after the splits that earlier strokes made) */
    TRIANGLE(2),
}

/** A ray in plate coordinates (mm): from the camera through the touched point of the screen. */
data class Ray(val origin: Vec3, val direction: Vec3)

/**
 * The brush of a stroke. [radius] in mm (plate coordinates), ignored by [PaintTool.TRIANGLE];
 * [state] see [PaintState]. The engine accepts radii from [PaintSessionInfo.radiusMin] to
 * [PaintSessionInfo.radiusMax] (0.05 .. 8 mm).
 */
data class Brush(val tool: PaintTool, val radius: Double, val state: Int) {
    companion object {
        /** The radius range and default of Bambu Studio's brush (mm); its slider steps by 0.2 mm. */
        const val RADIUS_MIN = 0.4
        const val RADIUS_MAX = 8.0
        const val RADIUS_DEFAULT = 1.0
    }
}

/**
 * Where a ray meets the object, from [EngineSession.paintHover] and [EngineSession.paintStroke].
 *
 * @param part model part ([ScenePart.index]), -1 without hit
 * @param facet triangle of the part's mesh, -1 without hit
 * @param state paint state at the point (of the session's kind), as the display shows it
 * @param point plate coordinates
 * @param normal plate coordinates, unit length, pointing out of the part
 * @param objectPoint object coordinates (as [MeshData])
 * @param changed the stroke changed the painting
 * @param revision display revision after the call: above the revision of the shown display data if there is
 *   something new to fetch with [EngineSession.paintDisplay]
 */
data class PaintHit(
    val hit: Boolean,
    val part: Int,
    val facet: Int,
    val state: Int,
    val point: Vec3,
    val normal: Vec3,
    val objectPoint: Vec3,
    val changed: Boolean,
    val revision: Int,
) {
    companion object {
        internal fun of(v: DoubleArray): PaintHit {
            fun at(i: Int) = v.getOrElse(i) { 0.0 }
            return PaintHit(
                hit = at(0) != 0.0,
                part = at(1).toInt(),
                facet = at(2).toInt(),
                state = at(3).toInt(),
                point = Vec3(at(4), at(5), at(6)),
                normal = Vec3(at(7), at(8), at(9)),
                objectPoint = Vec3(at(12), at(13), at(14)),
                changed = at(10) != 0.0,
                revision = at(11).toInt(),
            )
        }
    }
}

/** A model part in a painting session. Chunks [firstChunk] until [firstChunk] + [chunks] belong to it. */
data class PaintSessionPart(val index: Int, val name: String, val triangles: Int, val firstChunk: Int, val chunks: Int)

/** State of the open painting session. */
class PaintSessionInfo(
    val objectIndex: Int,
    val kind: PaintKind,
    /** highest state that a stroke accepts: the number of filaments for colours, 2 otherwise */
    val maxState: Int,
    val parts: List<PaintSessionPart>,
    /** number of display chunks (ids 0 until chunks) */
    val chunks: Int,
    /** current display revision (see [EngineSession.paintDisplay]) */
    val revision: Int,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val undoSteps: Int,
    val redoSteps: Int,
    /** the session has changes that [EngineSession.endPainting] would apply */
    val modified: Boolean,
    /** a stroke is open (no [EngineSession.endStroke] yet) */
    val stroke: Boolean,
    /** brush radii that the engine accepts (mm) */
    val radiusMin: Double,
    val radiusMax: Double,
    /** memory of the undo and redo steps (bytes): at most 64 MB, unless the newest step alone is larger */
    val historyBytes: Long = 0,
) {
    companion object {
        fun parse(text: String): PaintSessionInfo? {
            val o = parseObject(text)
            if (o.isEmpty()) return null
            return parse(o)
        }

        internal fun parse(o: JsonObject) = PaintSessionInfo(
            objectIndex = o.int("object"),
            kind = PaintKind.of(o.str("kind")) ?: PaintKind.COLOR,
            maxState = o.int("max_state"),
            parts = o.objects("parts").map {
                PaintSessionPart(it.int("index"), it.str("name"), it.int("triangles"), it.int("first_chunk"), it.int("chunks"))
            },
            chunks = o.int("chunks"),
            revision = o.int("revision"),
            canUndo = o.bool("can_undo"),
            canRedo = o.bool("can_redo"),
            undoSteps = o.int("undo_steps"),
            redoSteps = o.int("redo_steps"),
            modified = o.bool("modified"),
            stroke = o.bool("stroke"),
            radiusMin = o.double("radius_min"),
            radiusMax = o.double("radius_max"),
            historyBytes = o.long("history_bytes"),
        )
    }
}

/** Which kinds of paint an object or a part carries. */
data class PaintKinds(val color: Boolean = false, val support: Boolean = false, val seam: Boolean = false) {
    val any: Boolean get() = color || support || seam

    operator fun contains(kind: PaintKind): Boolean = when (kind) {
        PaintKind.COLOR -> color
        PaintKind.SUPPORT -> support
        PaintKind.SEAM -> seam
    }

    companion object {
        val NONE = PaintKinds()

        internal fun parse(o: JsonObject?): PaintKinds =
            if (o == null) NONE else PaintKinds(o.bool("color"), o.bool("support"), o.bool("seam"))
    }
}

/** The painting session that is open, as the scene describes it. */
data class PaintSessionRef(val objectIndex: Int, val kind: PaintKind) {
    companion object {
        internal fun parse(o: JsonObject?): PaintSessionRef? =
            o?.let { PaintSessionRef(it.int("object"), PaintKind.of(it.str("kind")) ?: PaintKind.COLOR) }
    }
}

/**
 * Painted triangles for display, in object coordinates (as [MeshData]), one indexed triangle set
 * per (chunk, kind, state). Unpainted surface is not included: draw it from [MeshData].
 *
 * From [EngineSession.paintDisplay]: with [full] the data replaces everything shown for the session,
 * otherwise only the chunks listed in [chunks] (a listed chunk without ranges has no paint anymore).
 * From [EngineSession.objectPaint]: always [full]; one chunk per painted part, its id is the part index
 * ([ScenePart.index]).
 *
 * Created by the native library: the constructor signature must not change.
 */
class PaintData(
    /** revision of the data, the `since` of the next [EngineSession.paintDisplay] */
    val revision: Int,
    val full: Boolean,
    /** 3 ints per chunk: chunk id, first vertex, vertex count (the vertices that its ranges use) */
    val chunks: IntArray,
    /** 3 floats per vertex, object coordinates in mm */
    val positions: FloatArray,
    /** 3 per triangle, into [positions] */
    val indices: IntArray,
    /** 5 ints per range: chunk id, kind ([PaintKind.id]), state, first index, index count */
    val ranges: IntArray,
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
    val chunkCount: Int get() = chunks.size / 3
    val rangeCount: Int get() = ranges.size / 5
    fun chunkId(chunk: Int): Int = chunks[chunk * 3]
    fun chunkFirstVertex(chunk: Int): Int = chunks[chunk * 3 + 1]
    fun chunkVertexCount(chunk: Int): Int = chunks[chunk * 3 + 2]
    fun rangeChunk(range: Int): Int = ranges[range * 5]
    fun rangeKind(range: Int): Int = ranges[range * 5 + 1]
    fun rangeState(range: Int): Int = ranges[range * 5 + 2]
    fun rangeFirstIndex(range: Int): Int = ranges[range * 5 + 3]
    fun rangeIndexCount(range: Int): Int = ranges[range * 5 + 4]
}
