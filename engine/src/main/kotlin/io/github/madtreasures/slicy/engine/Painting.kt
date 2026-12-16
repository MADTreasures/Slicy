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

    /**
     * support enforcers and blockers. Enforcers take effect only while the object's supports are on
     * ([SceneObject.supportEnforcers]); with an automatic support type they add to the automatic supports.
     */
    SUPPORT(1, "support"),

    /**
     * seam enforcers and blockers; the seam position (setting "seam_position") decides how far they reach. With
     * aligned, nearest and back the points of a wall within one line width of an enforcer come first and those near a
     * blocker last (a blocker beats an enforcer): where a layer's wall passes an enforcer the seam lies on it, and it
     * lies on a blocker only if the wall has no other point. Among the points of the best kind the position chooses as
     * usual; aligned takes the middle of an enforced stretch. With random the paint only picks the stretch of wall that
     * the seam starts from: from a point of the best kind the seam moves a random length along the wall towards the
     * next point of the wall, so it can lie beside an enforcer (mostly on the same face) and inside a blocker. Layers
     * whose walls pass no painted area keep the seam of the position.
     */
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

    /**
     * smart fill: the surface around the touched triangle up to edges sharper than [Brush.fillAngle], whatever its
     * paint (Bambu Studio's support "Fill")
     */
    SMART_FILL(3),

    /**
     * bucket fill: the touching paint of the touched state, up to edges sharper than [Brush.fillAngle] (no edge
     * detection with [Brush.SAME_COLOR]); Bambu Studio's colour "Fill". With [Brush.overhangAngle] it spreads over
     * overhangs only, as the smart fill does: the area that it fills ends at the first surface that is no overhang
     * (Bambu Studio's bucket fill has no such option).
     */
    BUCKET_FILL(4),

    /**
     * height range: a band of all parts from the plate height of the touched point up [Brush.height] mm; the samples
     * of a stroke paint from their lowest to their highest point
     */
    HEIGHT_RANGE(5);

    companion object {
        fun of(id: Int): PaintTool? = entries.firstOrNull { it.id == id }
    }
}

/** A ray in plate coordinates (mm): from the camera through the touched point of the screen. */
data class Ray(val origin: Vec3, val direction: Vec3)

/**
 * The brush of a stroke. [radius] in mm (plate coordinates), used by [PaintTool.CIRCLE] and [PaintTool.SPHERE]
 * only; [state] see [PaintState]. The engine accepts radii from [PaintSessionInfo.radiusMin] to
 * [PaintSessionInfo.radiusMax] (0.05 .. 8 mm).
 *
 * @param fillAngle [PaintTool.SMART_FILL] and [PaintTool.BUCKET_FILL]: a fill crosses an edge only between triangles
 *   whose normals differ by at most this angle (degrees, 0 .. 90); [SAME_COLOR] (below 0, bucket fill only): no edge
 *   detection
 * @param overhangAngle "on overhangs only", for every tool: paint only surface that faces down and is tilted less than
 *   this angle from horizontal (degrees, 0 .. 90; 0: everywhere), as the part looks on the plate in the painted copy.
 *   The brushes and the fills start only on such surface and spread over it only; the height range paints the band
 *   where it is such surface. [PaintSessionInfo.overhangAngle] is the angle that Bambu Studio starts with.
 * @param height [PaintTool.HEIGHT_RANGE]: height of the band in mm ([HEIGHT_MIN] .. [HEIGHT_MAX])
 */
data class Brush(
    val tool: PaintTool,
    val radius: Double,
    val state: Int,
    val fillAngle: Double = FILL_ANGLE_DEFAULT,
    val overhangAngle: Double = 0.0,
    val height: Double = HEIGHT_DEFAULT,
) {
    companion object {
        /** The radius range and default of Bambu Studio's brush (mm); its slider steps by 0.2 mm. */
        const val RADIUS_MIN = 0.4
        const val RADIUS_MAX = 8.0
        const val RADIUS_DEFAULT = 1.0

        /** Bambu Studio's smart fill angle (degrees): 0 .. 90, default 30, steps of 1. */
        const val FILL_ANGLE_DEFAULT = 30.0
        const val ANGLE_MAX = 90.0

        /** [fillAngle] of a bucket fill without edge detection (Bambu Studio's "same colour" mode). */
        const val SAME_COLOR = -1.0

        /** Bambu Studio's height range (mm): 0.1 .. 8, default 0.2, steps of 0.2. */
        const val HEIGHT_MIN = 0.1
        const val HEIGHT_MAX = 8.0
        const val HEIGHT_DEFAULT = 0.2
        const val HEIGHT_STEP = 0.2

        /** Bambu Studio's gap area for gap fill (mm²): 0 .. 5, steps of 0.2 (see [EngineSession.paintGaps]). */
        const val GAP_AREA_MAX = 5.0
        const val GAP_AREA_STEP = 0.2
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
    /** the stroke tools that Bambu Studio offers for the [kind], in the order of its tool bar (the engine takes all) */
    val tools: List<PaintTool> = emptyList(),
    /** Bambu Studio offers gap fill for the [kind] ([EngineSession.fillGaps]) */
    val gapFill: Boolean = false,
    /**
     * the angle that Bambu Studio starts "on overhangs only" with ([Brush.overhangAngle]): for supports the object's
     * support threshold angle if its supports are on with an automatic type, else 0
     */
    val overhangAngle: Double = 0.0,
    /** ranges of [Brush.fillAngle] / [Brush.overhangAngle], [Brush.height] and the gap area that the engine accepts */
    val angleMax: Double = Brush.ANGLE_MAX,
    val heightMin: Double = Brush.HEIGHT_MIN,
    val heightMax: Double = Brush.HEIGHT_MAX,
    val gapAreaMax: Double = Brush.GAP_AREA_MAX,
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
            tools = o.ints("tools").mapNotNull { PaintTool.of(it) },
            gapFill = o.bool("gap_fill"),
            overhangAngle = o.double("overhang_angle"),
            angleMax = o.double("angle_max", Brush.ANGLE_MAX),
            heightMin = o.double("height_min", Brush.HEIGHT_MIN),
            heightMax = o.double("height_max", Brush.HEIGHT_MAX),
            gapAreaMax = o.double("gap_area_max", Brush.GAP_AREA_MAX),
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

/**
 * What the support enforcers of an object do ([SceneObject.supportEnforcers]); [key] is the scene's name of the value.
 */
enum class SupportEnforcers(val key: String) {
    /**
     * the object has no support enforcers (painted, or enforcer parts). While a support session paints the object, its
     * enforcers count as the session has them: the state follows the strokes (with a new scene description) and goes
     * back if the session ends without applying them.
     */
    NONE("none"),

    /**
     * it has some, but its supports are off: they do nothing, and slicing warns. [EngineSession.enableSupportForEnforcers]
     * is the fix (the app's "turn supports on").
     */
    SUPPORTS_OFF("supports_off"),

    /** supports are on with an automatic type: the enforcers add support to the automatic supports */
    AUTO("auto"),

    /** supports are on with a manual type: only the enforcers get support */
    MANUAL("manual");

    companion object {
        fun of(key: String): SupportEnforcers = entries.firstOrNull { it.key == key } ?: NONE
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
