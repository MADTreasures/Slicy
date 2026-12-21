package io.github.madtreasures.slicy.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

// Typed views of the JSON documents that the engine returns. Parsing is lenient: a missing or
// unexpected value becomes an empty default instead of an error.

internal fun parseObject(text: String): JsonObject = Json.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())

internal fun parseArray(text: String): JsonArray = Json.parseToJsonElement(text) as? JsonArray ?: JsonArray(emptyList())

private fun JsonObject.primitive(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

internal fun JsonObject.str(key: String, default: String = ""): String = primitive(key)?.content ?: default

internal fun JsonObject.int(key: String, default: Int = 0): Int =
    primitive(key)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() } ?: default

internal fun JsonObject.long(key: String, default: Long = 0): Long =
    primitive(key)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: default

internal fun JsonObject.double(key: String, default: Double = 0.0): Double = primitive(key)?.doubleOrNull ?: default

internal fun JsonObject.doubleOrNull(key: String): Double? = primitive(key)?.doubleOrNull

internal fun JsonObject.bool(key: String, default: Boolean = false): Boolean = primitive(key)?.booleanOrNull ?: default

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content } ?: emptyList()

internal fun JsonObject.ints(key: String): List<Int> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.let { p -> p.intOrNull ?: p.doubleOrNull?.toInt() } } ?: emptyList()

private fun JsonElement?.doubles(): List<Double> =
    (this as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: 0.0 } ?: emptyList()

private fun JsonElement?.vec3(): Vec3 {
    val v = doubles()
    return Vec3(v.getOrElse(0) { 0.0 }, v.getOrElse(1) { 0.0 }, v.getOrElse(2) { 0.0 })
}

private fun JsonElement?.points(): List<Point2> =
    (this as? JsonArray)?.map { p -> p.doubles().let { Point2(it.getOrElse(0) { 0.0 }, it.getOrElse(1) { 0.0 }) } } ?: emptyList()

data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun get(axis: Int): Double = when (axis) {
        0 -> x
        1 -> y
        else -> z
    }

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val ONE = Vec3(1.0, 1.0, 1.0)
    }
}

data class Point2(val x: Double, val y: Double)

// --- presets ------------------------------------------------------------------------------------

data class PrinterPreset(val name: String, val model: String, val nozzle: String)

/** The printer preset of a model for one nozzle size. */
data class PrinterModelPreset(
    /** nozzle diameter as the profiles write it ("0.4") */
    val nozzle: String,
    /** name for [EngineSession.selectPrinter] */
    val name: String,
)

/** The printable volume of a printer model in mm. */
data class BedSize(val width: Double, val depth: Double, val height: Double, val min: Point2 = Point2(0.0, 0.0))

/** A printer model of the profiles with what is needed to offer it for selection. */
data class PrinterModel(
    /** "Bambu Lab A1 mini" */
    val name: String,
    /** model id of the profiles ("N1"); a printer of the model can also show up under the other [modelIds] */
    val modelId: String,
    /** the generation that the model belongs to ("A1", "H2", ...) */
    val series: String,
    /** nozzle sizes that there are presets for, smallest first */
    val nozzleDiameters: List<String>,
    /** the nozzle size that the printers are delivered with */
    val defaultNozzle: String,
    val presets: List<PrinterModelPreset>,
    /** nozzles that filaments are assigned to (1 or 2) */
    val nozzleCount: Int,
    /** per nozzle the hotends that it can hold ready; more than one is a nozzle rack */
    val nozzleSlots: List<Int>,
    /** the nozzle that prints unless the user chooses otherwise (1-based) */
    val mainExtruder: Int,
    val bed: BedSize,
    /** "corexy" or "i3" (the plate moves) */
    val structure: String,
    /** keys of the build plates that the model can use */
    val bedTypes: List<String>,
    val defaultBedType: String,
    /**
     * the ids that Bambu Studio's printer descriptions give for the model, [modelId] first: the type that the X1
     * models report ("3DPrinter-X1-Carbon"), later revisions ("O1D-V2") and earlier ids ("O1C" of the H2C)
     */
    val modelIds: List<String> = listOf(modelId),
    /** the first three characters of the serial numbers of the model's printers ("094") */
    val serialPrefixes: List<String> = emptyList(),
    /**
     * what Bambu Studio calls the two nozzles of a model with two, first nozzle first: "left", "right" or (X2D) "main",
     * "auxiliary"; empty for a model with one nozzle
     */
    val nozzleNames: List<String> = emptyList(),
) {
    /** The name without the vendor: "A1 mini". */
    val shortName: String get() = name.removePrefix("Bambu Lab ")
    val hasNozzleRack: Boolean get() = nozzleSlots.any { it > 1 }

    /** Whether a printer that reports [id] as its model is of this model. */
    fun hasId(id: String): Boolean = id.isNotEmpty() && (id == modelId || id in modelIds)

    fun presetFor(nozzle: String): String? = presets.firstOrNull { it.nozzle == nozzle }?.name

    companion object {
        fun parse(o: JsonObject): PrinterModel {
            val bed = o.obj("bed")
            val min = (bed?.get("min") as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: 0.0 } ?: emptyList()
            val count = o.int("nozzle_count", 1)
            return PrinterModel(
                name = o.str("name"),
                modelId = o.str("model_id"),
                series = o.str("series"),
                nozzleDiameters = o.strings("nozzle_diameters"),
                defaultNozzle = o.str("default_nozzle", "0.4"),
                presets = o.objects("presets").map { PrinterModelPreset(it.str("nozzle"), it.str("name")) },
                nozzleCount = count,
                nozzleSlots = o.ints("nozzle_slots").ifEmpty { List(count) { 1 } },
                mainExtruder = o.int("main_extruder", 1),
                bed = BedSize(
                    width = bed?.double("width") ?: 0.0,
                    depth = bed?.double("depth") ?: 0.0,
                    height = bed?.double("height") ?: 0.0,
                    min = Point2(min.getOrElse(0) { 0.0 }, min.getOrElse(1) { 0.0 }),
                ),
                structure = o.str("structure"),
                bedTypes = o.strings("bed_types"),
                defaultBedType = o.str("default_bed_type"),
                modelIds = o.strings("model_ids").ifEmpty { listOf(o.str("model_id")) },
                serialPrefixes = o.strings("serial_prefixes"),
                nozzleNames = o.strings("nozzle_names"),
            )
        }

        fun parseList(text: String): List<PrinterModel> = parseArray(text).filterIsInstance<JsonObject>().map(::parse)
    }
}

data class ProcessPreset(val name: String, val label: String, val layerHeight: Double, val isDefault: Boolean)

data class FilamentPreset(
    val name: String,
    val label: String,
    val type: String,
    val vendor: String,
    /** Bambu's id of the material (e.g. "GFA00"), which the printer knows as well */
    val id: String,
    val isSupport: Boolean,
    val tempMin: Int,
    val tempMax: Int,
)

/**
 * A nozzle of the printer. [index] 1 is the left nozzle of a dual nozzle printer, 2 the right one.
 *
 * @param nozzleType kind of the hotend ("Standard", "High Flow", ...); "Hybrid" for a rack with hotends of several
 *   kinds, see [nozzleKinds]
 * @param nozzleTypes the kinds that [EngineSession.setNozzleVolumeType] accepts for this nozzle: those of the printer
 *   profile that are made in the selected nozzle size (0.2 mm comes as "Standard" only); "Hybrid" among them
 *   is the mix of kinds that the rack of the printer comes with (the H3C: 8 standard hotends and one for 2.85 mm TPU)
 * @param nozzleSlots hotends that the nozzle can hold ready; more than one is a nozzle rack
 * @param nozzleCount hotends that it has at hand, see [EngineSession.setNozzleCount]
 * @param nozzleKinds the hotends at hand by kind ({"Standard": 8, "TPU285": 1})
 */
data class ExtruderInfo(
    val index: Int,
    val nozzleDiameter: Double,
    val nozzleType: String,
    val nozzleTypes: List<String>,
    val nozzleSlots: Int = 1,
    val nozzleCount: Int = 1,
    val nozzleKinds: Map<String, Int> = emptyMap(),
)

data class BedTypeInfo(val key: String, val label: String)

/** A filament of the project: what the objects on the plate are printed with. */
data class ProjectFilament(
    val preset: String,
    val label: String,
    val type: String,
    val id: String,
    /** "#RRGGBB" */
    val color: String,
    /** nozzle that prints the filament (1 = left, 2 = right) */
    val extruder: Int,
    val modified: Boolean,
)

data class Catalog(
    val engineVersion: String,
    /** the presets of the selected printer model, one per nozzle size; the other models are in [printerModels] */
    val printers: List<PrinterPreset>,
    val printer: String,
    val printerModelId: String,
    val processes: List<ProcessPreset>,
    val process: String,
    val processModified: Boolean,
    val filaments: List<FilamentPreset>,
    val projectFilaments: List<ProjectFilament>,
    val extruders: List<ExtruderInfo>,
    val mainExtruder: Int,
    val bedTypes: List<BedTypeInfo>,
    val bedType: String,
    /** all printer models of the profiles, in the order of the profiles */
    val printerModels: List<PrinterModel> = emptyList(),
    /** name of the model of the selected printer, see [currentModel] */
    val printerModel: String = "",
) {
    val currentPrinter: PrinterPreset? get() = printers.firstOrNull { it.name == printer }
    val currentProcess: ProcessPreset? get() = processes.firstOrNull { it.name == process }
    val currentModel: PrinterModel? get() = printerModels.firstOrNull { it.name == printerModel }

    /** The model of a printer that reports [modelId] ("O1D", "3DPrinter-X1-Carbon"), if the profiles know it; see [PrinterModel.modelIds]. */
    fun printerModelById(modelId: String): PrinterModel? = printerModels.firstOrNull { it.hasId(modelId) }

    /** The model of a printer by its serial number, if the profiles know it; see [PrinterModel.serialPrefixes]. */
    fun printerModelBySerial(serial: String): PrinterModel? =
        serial.take(3).takeIf { it.length == 3 }?.let { prefix -> printerModels.firstOrNull { prefix in it.serialPrefixes } }

    fun filamentPreset(name: String): FilamentPreset? = filaments.firstOrNull { it.name == name }

    companion object {
        val EMPTY = Catalog("", emptyList(), "", "", emptyList(), "", false, emptyList(), emptyList(), emptyList(), 1, emptyList(), "")

        fun parse(text: String): Catalog {
            val o = parseObject(text)
            return Catalog(
                engineVersion = o.str("engine_version"),
                printers = o.objects("printers").map { PrinterPreset(it.str("name"), it.str("model"), it.str("nozzle")) },
                printer = o.str("printer"),
                printerModelId = o.str("printer_model_id"),
                processes = o.objects("processes").map {
                    ProcessPreset(it.str("name"), it.str("label", it.str("name")), it.double("layer_height"), it.bool("default"))
                },
                process = o.str("process"),
                processModified = o.bool("process_modified"),
                filaments = o.objects("filaments").map {
                    FilamentPreset(
                        name = it.str("name"),
                        label = it.str("label", it.str("name")),
                        type = it.str("type"),
                        vendor = it.str("vendor"),
                        id = it.str("id"),
                        isSupport = it.bool("support"),
                        tempMin = it.int("temp_min"),
                        tempMax = it.int("temp_max"),
                    )
                },
                projectFilaments = o.objects("project_filaments").map {
                    ProjectFilament(
                        preset = it.str("preset"),
                        label = it.str("label", it.str("preset")),
                        type = it.str("type"),
                        id = it.str("id"),
                        color = it.str("color", "#FFFFFF"),
                        extruder = it.int("extruder", 1),
                        modified = it.bool("modified"),
                    )
                },
                extruders = o.objects("extruders").map {
                    ExtruderInfo(
                        index = it.int("index", 1),
                        nozzleDiameter = it.double("nozzle_diameter", 0.4),
                        nozzleType = it.str("nozzle_type"),
                        nozzleTypes = it.strings("nozzle_types"),
                        nozzleSlots = it.int("nozzle_slots", 1),
                        nozzleCount = it.int("nozzle_count", 1),
                        nozzleKinds = it.obj("nozzle_kinds")
                            ?.mapNotNull { (kind, number) -> (number as? JsonPrimitive)?.intOrNull?.let { kind to it } }
                            ?.toMap() ?: emptyMap(),
                    )
                },
                mainExtruder = o.int("main_extruder", 1),
                bedTypes = o.objects("bed_types").map { BedTypeInfo(it.str("key"), it.str("label", it.str("key"))) },
                bedType = o.str("bed_type"),
                printerModels = o.objects("printer_models").map(PrinterModel::parse),
                printerModel = o.str("printer_model"),
            )
        }
    }
}

// --- settings -----------------------------------------------------------------------------------

enum class SettingType { FLOAT, INT, BOOL, PERCENT, FLOAT_OR_PERCENT, ENUM, STRING, POINT, OTHER }

/** One option of the engine with its current value in the engine's text form ("0.2", "1", "15%", "grid"). */
data class SettingInfo(
    val key: String,
    val label: String,
    val tooltip: String,
    val unit: String,
    val type: SettingType,
    val value: String,
    /** value of the selected preset */
    val default: String,
    val modified: Boolean,
    val nullable: Boolean,
    val min: Double?,
    val max: Double?,
    val enumValues: List<String>,
    val enumLabels: List<String>,
) {
    val isOn: Boolean get() = value == "1" || value == "true"

    /** Text for the value as the user reads it. */
    fun displayValue(value: String = this.value): String = when (type) {
        SettingType.ENUM -> enumValues.indexOf(value).let { if (it >= 0 && it < enumLabels.size) enumLabels[it] else value }
        else -> value
    }

    companion object {
        fun parseList(text: String): List<SettingInfo> = parseArray(text).filterIsInstance<JsonObject>().map { o ->
            SettingInfo(
                key = o.str("key"),
                label = o.str("label", o.str("key")),
                tooltip = o.str("tooltip"),
                unit = o.str("unit"),
                type = when (o.str("type")) {
                    "float" -> SettingType.FLOAT
                    "int" -> SettingType.INT
                    "bool" -> SettingType.BOOL
                    "percent" -> SettingType.PERCENT
                    "float_or_percent" -> SettingType.FLOAT_OR_PERCENT
                    "enum" -> SettingType.ENUM
                    "string" -> SettingType.STRING
                    "point" -> SettingType.POINT
                    else -> SettingType.OTHER
                },
                value = o.str("value"),
                default = o.str("default"),
                modified = o.bool("modified"),
                nullable = o.bool("nullable"),
                min = o.doubleOrNull("min"),
                max = o.doubleOrNull("max"),
                enumValues = o.strings("enum_values"),
                enumLabels = o.strings("enum_labels"),
            )
        }
    }
}

// --- scene --------------------------------------------------------------------------------------

/** The build plate. Coordinates in mm. */
data class Bed(
    val min: Point2,
    val max: Point2,
    val height: Double,
    val area: List<Point2>,
    /** per nozzle the part of the plate that it reaches (dual nozzle printers), left nozzle first */
    val extruderAreas: List<List<Point2>>,
    val extruderHeights: List<Double>,
    /** corners of rectangles that the printer needs for itself, four points each */
    val exclude: List<Point2>,
) {
    val width: Double get() = max.x - min.x
    val depth: Double get() = max.y - min.y
    val center: Point2 get() = Point2((min.x + max.x) / 2, (min.y + max.y) / 2)

    companion object {
        val DEFAULT = Bed(Point2(0.0, 0.0), Point2(350.0, 320.0), 325.0, emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/** One copy of an object on the plate. */
class SceneInstance(
    val index: Int,
    /** completely inside the printable volume */
    val inside: Boolean,
    /** 4x4 transformation from object to plate coordinates, column-major */
    val matrix: FloatArray,
    val min: Vec3,
    val max: Vec3,
    val offset: Vec3,
    /** radians, XYZ euler angles */
    val rotation: Vec3,
    val scale: Vec3,
    /** the plate that the copy lies on (0-based); its coordinates are those on that plate */
    val plate: Int = 0,
)

/**
 * @param painted the part has colour paint
 * @param paint the kinds of paint that the part has
 */
data class ScenePart(val index: Int, val name: String, val filament: Int, val painted: Boolean, val paint: PaintKinds = PaintKinds.NONE)

class SceneObject(
    val index: Int,
    val name: String,
    /** filament of the object (1-based); parts may use other ones */
    val filament: Int,
    /** all filaments that the object is printed with */
    val filaments: List<Int>,
    val painted: Boolean,
    /**
     * size in mm of the first copy on the current plate, or of the first copy if the object has none there (copies on
     * other plates can be turned differently)
     */
    val size: Vec3,
    val triangles: Long,
    val instances: List<SceneInstance>,
    val parts: List<ScenePart>,
    /** the plates that the object has copies on */
    val plates: List<Int> = emptyList(),
    /** the kinds of paint that the object has (painted = colour paint) */
    val paint: PaintKinds = PaintKinds.NONE,
    /**
     * whether its support enforcers take effect (see [SupportEnforcers]); the enforcers of an open support session on
     * the object count as the session has them
     */
    val supportEnforcers: SupportEnforcers = SupportEnforcers.NONE,
)

/** Space on the plate that is reserved for the prime tower of a multi filament print. */
data class WipeTower(val x: Double, val y: Double, val width: Double, val depth: Double, val height: Double, val brim: Double)

/**
 * The objects of all plates. Every copy lies on one plate ([SceneInstance.plate]); [allInside], [filamentsUsed] and
 * [wipeTower] are those of the current plate.
 */
class Scene(
    val bed: Bed,
    val objects: List<SceneObject>,
    val allInside: Boolean,
    /** filaments (1-based) that the objects on the plate use */
    val filamentsUsed: List<Int>,
    val triangles: Long,
    val wipeTower: WipeTower?,
    /** the plates of the project, at least one */
    val plates: List<ScenePlate> = emptyList(),
    /** the plate that the functions of the scene act on */
    val currentPlate: Int = 0,
    /**
     * height ranges of the objects whose own layer height the nozzles that print them cannot print: the slice prints
     * them with the nearest one that they can print, the objects keep their own (for another nozzle)
     */
    val rangeChanges: List<LayerRangeChange> = emptyList(),
    /** the painting session that is open, if any */
    val paintSession: PaintSessionRef? = null,
) {
    val isEmpty: Boolean get() = objects.isEmpty()

    companion object {
        val EMPTY = Scene(Bed.DEFAULT, emptyList(), true, emptyList(), 0, null)

        fun parse(text: String): Scene {
            val o = parseObject(text)
            val b = o.obj("bed")
            val bed = if (b == null) Bed.DEFAULT else Bed(
                min = b["min"].points1(),
                max = b["max"].points1(),
                height = b.double("height"),
                area = b["area"].points(),
                extruderAreas = (b["extruder_areas"] as? JsonArray)?.map { it.points() } ?: emptyList(),
                extruderHeights = b["extruder_heights"].doubles(),
                exclude = b["exclude"].points(),
            )
            val objects = o.objects("objects").map { obj ->
                SceneObject(
                    index = obj.int("index"),
                    name = obj.str("name"),
                    filament = obj.int("filament", 1),
                    filaments = obj.ints("filaments"),
                    painted = obj.bool("painted"),
                    size = obj["size"].vec3(),
                    triangles = obj.long("triangles"),
                    instances = obj.objects("instances").map { inst ->
                        val m = inst["matrix"].doubles()
                        SceneInstance(
                            index = inst.int("index"),
                            inside = inst.bool("inside", true),
                            matrix = FloatArray(16) { i -> m.getOrElse(i) { if (i % 5 == 0) 1.0 else 0.0 }.toFloat() },
                            min = inst["min"].vec3(),
                            max = inst["max"].vec3(),
                            offset = inst["offset"].vec3(),
                            rotation = inst["rotation"].vec3(),
                            scale = inst["scale"].let { if (it is JsonArray) it.vec3() else Vec3.ONE },
                            plate = inst.int("plate"),
                        )
                    },
                    parts = obj.objects("parts").map {
                        ScenePart(it.int("index"), it.str("name"), it.int("filament", 1), it.bool("painted"), PaintKinds.parse(it.obj("paint")))
                    },
                    plates = obj.ints("plates"),
                    paint = PaintKinds.parse(obj.obj("paint")),
                    supportEnforcers = SupportEnforcers.of(obj.str("support_enforcers", SupportEnforcers.NONE.key)),
                )
            }
            val tower = o.obj("wipe_tower")?.let(::parseWipeTower)
            return Scene(
                bed, objects, o.bool("all_inside", true), o.ints("filaments_used"), o.long("triangles"), tower,
                plates = o.objects("plates").map(ScenePlate::parse),
                currentPlate = o.int("current_plate"),
                rangeChanges = o.objects("range_changes").map {
                    LayerRangeChange(it.int("object"), it.str("name"), it.double("min_z"), it.double("max_z"), it.double("from"), it.double("to"))
                },
                paintSession = PaintSessionRef.parse(o.obj("paint_session")),
            )
        }

        private fun JsonElement?.points1(): Point2 = doubles().let { Point2(it.getOrElse(0) { 0.0 }, it.getOrElse(1) { 0.0 }) }
    }
}

internal fun parseWipeTower(o: JsonObject) =
    WipeTower(o.double("x"), o.double("y"), o.double("width"), o.double("depth"), o.double("height"), o.double("brim"))

// --- plates -------------------------------------------------------------------------------------

/** A plate of the project. Plates count from 0. */
data class ScenePlate(
    val index: Int,
    val name: String,
    /** objects with a copy on the plate */
    val objects: Int,
    /** copies on the plate */
    val instances: Int,
    /** filaments (1-based) that the copies on the plate use */
    val filaments: List<Int>,
    /** every copy on the plate is inside the printable volume */
    val allInside: Boolean,
    /** the place of the prime tower of the plate, if it needs one */
    val wipeTower: WipeTower?,
    /**
     * the plate has the result of a slice that succeeded ([EngineSession.slice], [EngineSession.sliceAll]), and nothing
     * that the slice depends on has changed since: the copies on the plate (which ones, where, their objects with parts,
     * settings and painting), the place of its prime tower and the configuration (printer, process, filaments,
     * settings). A change of one plate leaves the results of the other plates valid; another configuration drops all.
     * A slice whose print file could not be written ([EngineException.EXPORT] from [EngineSession.slice]) is kept as
     * well; one whose G-code file has gone from the engine's temporary directory is not.
     */
    val sliced: Boolean,
    /** what that slice gave, as [EngineSession.slice] returns it but without [SliceResult.output] and [SliceResult.size]; null if not [sliced] */
    val summary: SliceResult? = null,
    /**
     * why the plate cannot be sliced, if its last slice failed for a reason that stays while the plate does not change
     * ([EngineException.VALIDATION], [EngineException.OUTSIDE_PLATE], [EngineException.EMPTY_PLATE]); null otherwise.
     * Other failures ([EngineException.SLICING], [EngineException.CANCELED], ...) are reported by the call only, and
     * the plate is sliced again.
     */
    val sliceError: PlateSliceError? = null,
) {
    val isEmpty: Boolean get() = instances == 0

    companion object {
        fun parse(o: JsonObject) = ScenePlate(
            index = o.int("index"),
            name = o.str("name"),
            objects = o.int("objects"),
            instances = o.int("instances"),
            filaments = o.ints("filaments"),
            allInside = o.bool("all_inside", true),
            wipeTower = o.obj("wipe_tower")?.let(::parseWipeTower),
            sliced = o.bool("sliced"),
            summary = o.obj("summary")?.let { SliceResult.parse(it) },
            sliceError = o.obj("slice_error")?.let(PlateSliceError::parse),
        )
    }
}

/**
 * Why the slice of a plate failed.
 * @param code as [EngineException.code] ([EngineException.VALIDATION], [EngineException.OUTSIDE_PLATE], ...)
 * @param message the engine's text in the selected language
 */
data class PlateSliceError(val code: String, val message: String) {
    companion object {
        internal fun parse(o: JsonObject) = PlateSliceError(o.str("code", EngineException.ERROR), o.str("message"))
    }
}

/**
 * The plates of the project and which of them is the current one.
 * @param toolpathsPlate the plate whose tool paths [EngineSession.toolpaths] returns (those of the last
 * [EngineSession.slice], or of the plate given to [EngineSession.loadPlateToolpaths]), -1 if none. They can be those of
 * a result that is not valid anymore ([ScenePlate.sliced]).
 */
data class PlateList(val currentPlate: Int, val maxPlates: Int, val plates: List<ScenePlate>, val toolpathsPlate: Int = -1) {
    val current: ScenePlate? get() = plates.getOrNull(currentPlate)

    companion object {
        fun parse(text: String): PlateList {
            val o = parseObject(text)
            return PlateList(
                o.int("current_plate"),
                o.int("max_plates", 36),
                o.objects("plates").map(ScenePlate::parse),
                o.int("toolpaths_plate", -1),
            )
        }
    }
}

/**
 * A height range of an object whose layer height the nozzles that print it cannot print.
 * @param objectIndex index of the object in the scene
 * @param from the layer height of the range, [to] the one that the slice prints it with (mm)
 */
data class LayerRangeChange(val objectIndex: Int, val name: String, val minZ: Double, val maxZ: Double, val from: Double, val to: Double)

/** A picture of a plate: RGBA, 8 bits per channel, top row first. */
class PlateThumbnail(val width: Int, val height: Int, val rgba: ByteArray)

// --- import -------------------------------------------------------------------------------------

/**
 * A plate of a project file (plates of a file count from 1).
 * @param settings what the plate has set for itself (bed type, print sequence ...). The engine has these settings for
 * the whole project only and does not take them over.
 * @param layerChanges pauses and changes of the filament that the file plans at layers of the plate (Bambu Studio's
 * layer slider). [ImportInfo.lostLayerChanges] says when the import takes them over.
 * @param layerSkipped what the import never takes over of that kind: G-code that the file inserts at a layer, and
 * changes without a usable filament
 */
data class ImportPlate(
    val index: Int,
    val name: String,
    val objects: Int,
    val settings: List<ImportSetting> = emptyList(),
    val layerChanges: Int = 0,
    val layerSkipped: Int = 0,
)

data class ImportFilament(val color: String, val type: String, val preset: String)

/**
 * A setting of a project file that differs from the profile it is based on.
 *
 * @param value as the file has it ("0", "arachne")
 * @param display the name of the value, if it is one of a list of choices ("Arachne"), else ""
 */
data class ImportSetting(
    val key: String,
    val label: String,
    val value: String,
    val isSwitch: Boolean = false,
    val display: String = "",
    val unit: String = "",
)

/** What a file contains, before it is put onto the plate. */
data class ImportInfo(
    /** a 3MF project with settings, as opposed to plain geometry */
    val isProject: Boolean,
    val name: String,
    val objects: Int,
    val triangles: Long,
    val plates: List<ImportPlate>,
    val filaments: List<ImportFilament>,
    /** settings of the project that differ from the defaults */
    val settings: List<ImportSetting>,
    /** "m" or "in" if the size suggests that the file is not in millimetres */
    val unitHint: String,
    val printer: String,
    val process: String,
    val layerHeight: Double?,
    /** [ImportOptions.keepPlates] can keep the plates of the file (it says how large they are) */
    val keepsPlates: Boolean = false,
) {
    /** The file plans something at layers of its plates: pauses, changes of the filament or G-code. */
    val hasLayerChanges: Boolean get() = plates.any { it.layerChanges > 0 || it.layerSkipped > 0 }

    /**
     * How many of the pauses, filament changes and G-codes that the file plans at layers the import with [options]
     * leaves out. Pauses and filament changes go along where it is clear what they belong to: each plate keeps its
     * own when the plates are kept, and those of the only plate of the import go to the current plate if that is
     * empty ([targetEmpty]). They are left out when several plates go onto one plate or the plate holds objects
     * already. G-code at a layer is never taken over. (The engine decides; this says the same beforehand.)
     */
    fun lostLayerChanges(options: ImportOptions, targetEmpty: Boolean): Int {
        val asPlates = options.keepPlates && options.plate <= 0 && keepsPlates
        val imported = if (options.plate > 0 && plates.size > 1) plates.filter { it.index == options.plate } else plates
        val kept = asPlates || (targetEmpty && (plates.size <= 1 || options.plate > 0))
        return imported.sumOf { it.layerSkipped + if (kept) 0 else it.layerChanges }
    }

    companion object {
        fun parse(text: String): ImportInfo {
            val o = parseObject(text)
            return ImportInfo(
                isProject = o.bool("project"),
                name = o.str("name"),
                objects = o.int("objects"),
                triangles = o.long("triangles"),
                plates = o.objects("plates").map {
                    ImportPlate(
                        it.int("index"), it.str("name"), it.int("objects"), parseSettings(it.objects("settings")),
                        layerChanges = it.int("layer_changes"), layerSkipped = it.int("layer_skipped"),
                    )
                },
                filaments = o.objects("filaments").map { ImportFilament(it.str("color", "#FFFFFF"), it.str("type"), it.str("preset")) },
                settings = parseSettings(o.objects("settings")),
                unitHint = o.str("unit_hint"),
                printer = o.str("printer"),
                process = o.str("process"),
                layerHeight = o.doubleOrNull("layer_height"),
                keepsPlates = o.bool("keeps_plates"),
            )
        }

        private fun parseSettings(list: List<JsonObject>) = list.map {
            ImportSetting(it.str("key"), it.str("label", it.str("key")), it.str("value"), it.bool("bool"), it.str("display"), it.str("unit"))
        }
    }
}

/** How a pending import is put onto the current plate. */
data class ImportOptions(
    /** 0 = everything, otherwise only the objects of this plate of a project with several plates */
    val plate: Int = 0,
    /** factor for plain geometry in another unit (1000 for metres, 25.4 for inches) */
    val scale: Double = 1.0,
    val useFilaments: Boolean = true,
    val useSettings: Boolean = true,
    /**
     * with [plate] 0: the plates of a project become plates of the scene, with their names and the objects where the
     * author put them, instead of everything going onto the current plate (see [EngineSession.importPending])
     */
    val keepPlates: Boolean = false,
) {
    fun toJson(): String =
        """{"plate":$plate,"scale":$scale,"use_filaments":$useFilaments,"use_settings":$useSettings,"keep_plates":$keepPlates}"""
}

// --- slicing ------------------------------------------------------------------------------------

data class SliceFilament(
    /** 0-based index into the project filaments */
    val index: Int,
    val preset: String,
    val type: String,
    val id: String,
    val color: String,
    /** nozzle that prints it (1 = left, 2 = right) */
    val extruder: Int,
    val usedGrams: Double,
    val usedMeters: Double,
    val forObject: Boolean,
    val forSupport: Boolean,
)

/** A kind of line in the preview (outer wall, infill, support, ...). */
data class SliceRole(val id: Int, val name: String, val timeSeconds: Double)

/**
 * A warning of the slice with what identifies it: [key] is the slicer's name of the message
 * ("not_support_traditional_timelapse") and [code] the number that the print file and Bambu Studio use for it
 * ("10018003"); both are empty for warnings that have none.
 */
data class SliceWarning(val text: String, val key: String = "", val code: String = "")

data class SliceResult(
    /** the .gcode.3mf file */
    val output: String,
    val size: Long,
    /** false if the result must not be printed; [errors] says why */
    val printable: Boolean,
    val errors: List<String>,
    val warnings: List<String>,
    val timeSeconds: Long,
    val prepareTimeSeconds: Long,
    val firstLayerTimeSeconds: Long,
    val weightGrams: Double,
    val lengthMeters: Double,
    val cost: Double,
    val layers: Int,
    val height: Double,
    val filaments: List<SliceFilament>,
    val filamentChanges: Int,
    val roles: List<SliceRole>,
    /** plate type as the printer calls it ("textured_plate", ...) */
    val bedType: String,
    val nozzleDiameter: Double,
    val printerModelId: String,
    val supportUsed: Boolean,
    val wipeTower: Boolean,
    /** the printer preset that the plate was sliced for */
    val printer: String = "",
    /** name of its model ("Bambu Lab A1 mini") */
    val printerModel: String = "",
    /** [warnings] with what identifies them, in the same order */
    val warningDetails: List<SliceWarning> = warnings.map { SliceWarning(it) },
    /** how the slice spreads the filaments over the hotends; null where the slicer makes no such grouping */
    val nozzleGrouping: NozzleGrouping? = null,
    /** pauses at a layer that the G-code holds (planned in the project that was imported) */
    val pauses: Int = 0,
) {
    fun roleName(id: Int): String = roles.firstOrNull { it.id == id }?.name ?: ""

    companion object {
        /** Lines of this kind are machine movements (start and end sequence), hidden in the preview by default. */
        const val ROLE_CUSTOM = 19

        fun parse(text: String): SliceResult = parse(parseObject(text))

        internal fun parse(o: JsonObject): SliceResult {
            return SliceResult(
                output = o.str("output"),
                size = o.long("size"),
                printable = o.bool("printable"),
                errors = o.strings("errors"),
                warnings = o.strings("warnings"),
                timeSeconds = o.long("time_s"),
                prepareTimeSeconds = o.long("prepare_time_s"),
                firstLayerTimeSeconds = o.long("first_layer_time_s"),
                weightGrams = o.double("weight_g"),
                lengthMeters = o.double("length_m"),
                cost = o.double("cost"),
                layers = o.int("layers"),
                height = o.double("height"),
                filaments = o.objects("filaments").map {
                    SliceFilament(
                        index = it.int("index"),
                        preset = it.str("preset"),
                        type = it.str("type"),
                        id = it.str("id"),
                        color = it.str("color", "#FFFFFF"),
                        extruder = it.int("extruder", 1),
                        usedGrams = it.double("used_g"),
                        usedMeters = it.double("used_m"),
                        forObject = it.bool("for_object", true),
                        forSupport = it.bool("for_support"),
                    )
                },
                filamentChanges = o.int("filament_changes"),
                roles = o.objects("roles").map { SliceRole(it.int("id"), it.str("name"), it.double("time_s")) },
                bedType = o.str("bed_type"),
                nozzleDiameter = o.double("nozzle_diameter", 0.4),
                printerModelId = o.str("printer_model_id"),
                supportUsed = o.bool("support_used"),
                wipeTower = o.bool("wipe_tower"),
                printer = o.str("printer"),
                printerModel = o.str("printer_model"),
                warningDetails = o.objects("warning_details")
                    .map { SliceWarning(it.str("text"), it.str("key"), it.str("code")) }
                    .ifEmpty { o.strings("warnings").map { SliceWarning(it) } },
                nozzleGrouping = o.obj("nozzle_grouping")?.let(NozzleGrouping::parse),
                pauses = o.int("pauses"),
            )
        }
    }
}

/**
 * A hotend as the slicer's grouping of filaments onto nozzles sees it (a logical nozzle).
 * @param diameter as the slicer writes it ("0.4")
 * @param volumeType kind of hotend: 0 Standard, 1 High Flow, 2 Hybrid, 3 TPU High Flow, 4 TPU 285, 5 E3D High Flow
 * @param extruderId the slicer's logical extruder: 0 = left (or the only one), 1 = right
 * @param groupId the number of the logical nozzle that filaments are grouped onto
 */
data class SliceNozzle(val diameter: String, val volumeType: Int, val extruderId: Int, val groupId: Int) {
    companion object {
        internal fun parse(o: JsonObject) = SliceNozzle(o.str("diameter"), o.int("volume_type"), o.int("extruder_id", -1), o.int("group_id", -1))
    }
}

/**
 * How the slice of a plate spreads its filaments over the hotends. This is what Bambu Studio sends a printer with a
 * rack of hotends before a job, to have the filaments mapped onto its hotends; the fields have the names and the
 * meaning of Bambu Studio's (DevSliceContext: used_logic_nozzles, nozzles_by_filament, filament_change_sequence,
 * support_dynamic_nozzle_map).
 */
data class NozzleGrouping(
    /** the hotends that the slice uses */
    val usedLogicNozzles: List<SliceNozzle>,
    /** per used filament (0-based index of the project filament): the hotends that print it */
    val nozzlesByFilament: Map<Int, List<SliceNozzle>>,
    /** 0-based filaments in the order in which the G-code loads them */
    val filamentChangeSequence: List<Int>,
    /** a filament can print with more than one hotend: the printer may switch between them (dynamic nozzle map) */
    val supportDynamicNozzleMap: Boolean,
) {
    /** as Bambu Studio's DevSliceContext::Valid(): there is something to map */
    val isValid: Boolean get() = usedLogicNozzles.isNotEmpty() || nozzlesByFilament.isNotEmpty()

    companion object {
        internal fun parse(o: JsonObject): NozzleGrouping {
            val byFilament = buildList<Pair<Int, List<SliceNozzle>>> {
                o.obj("nozzles_by_filament")?.forEach { (key, value) ->
                    val filament = key.toIntOrNull() ?: return@forEach
                    add(filament to ((value as? JsonArray)?.filterIsInstance<JsonObject>()?.map(SliceNozzle::parse) ?: emptyList()))
                }
            }.sortedBy { it.first }.toMap()
            return NozzleGrouping(
                usedLogicNozzles = o.objects("used_logic_nozzles").map(SliceNozzle::parse),
                nozzlesByFilament = byFilament,
                filamentChangeSequence = o.ints("filament_change_sequence"),
                supportDynamicNozzleMap = o.bool("support_dynamic_nozzle_map"),
            )
        }
    }
}

// --- several plates -----------------------------------------------------------------------------

/**
 * What [EngineSession.sliceAll] did with a plate.
 * @param plate 0-based
 * @param summary the summary of the plate's slice (also when that was still valid and not made again), null if it failed
 * @param error why the slice failed, null if it succeeded
 */
data class PlateSliceOutcome(val plate: Int, val summary: SliceResult?, val error: PlateSliceError?) {
    val printable: Boolean get() = summary?.printable == true
}

/**
 * The result of [EngineSession.sliceAll].
 * @param plates the plates with copies on them, in their order
 * @param printable the 0-based plates whose slice can be printed
 */
data class SliceAllResult(val plates: List<PlateSliceOutcome>, val printable: List<Int>) {
    companion object {
        fun parse(text: String): SliceAllResult {
            val o = parseObject(text)
            return SliceAllResult(
                plates = o.objects("plates").map {
                    PlateSliceOutcome(it.int("plate"), it.obj("summary")?.let { s -> SliceResult.parse(s) }, it.obj("error")?.let(PlateSliceError::parse))
                },
                printable = o.ints("printable"),
            )
        }
    }
}

/**
 * The result of [EngineSession.exportPlates].
 * @param plates the 0-based plates that the file holds; plate p is plate p + 1 of the file (Metadata/plate_(p+1).gcode)
 * @param withModel the file holds the objects of all plates as well
 */
data class PlateExport(val output: String, val size: Long, val plates: List<Int>, val withModel: Boolean) {
    /** The entry of the G-code of a plate (0-based) in the file, what a printer is asked to print. */
    fun gcodeEntry(plate: Int): String = "Metadata/plate_${plate + 1}.gcode"

    companion object {
        fun parse(text: String): PlateExport {
            val o = parseObject(text)
            return PlateExport(o.str("output"), o.long("size"), o.ints("plates"), o.bool("with_model"))
        }
    }
}

// --- G-code files -------------------------------------------------------------------------------

/**
 * The use of a filament by a G-code file, from the extruded volume.
 * @param index 0-based filament of the file
 * @param type material and [color] as the header of the file says, "" if it does not
 */
data class GcodeFilament(val index: Int, val usedMeters: Double, val usedGrams: Double, val type: String, val color: String)

/** What a G-code file read by [EngineSession.loadGcode] contains, as far as the file tells. */
data class GcodeSummary(
    val layers: Int,
    /** mm */
    val height: Double,
    /** the estimate of Bambu Studio's G-code processor (normal mode) */
    val timeSeconds: Long,
    val prepareTimeSeconds: Long,
    val filaments: List<GcodeFilament>,
    val lengthMeters: Double,
    /** 0 where the file does not give the density of its filaments */
    val weightGrams: Double,
    /** the program that wrote the file as its header says ("BambuStudio 02.09.02.65"), "" if unknown */
    val producer: String,
    /** printer model from the header of the file ("Bambu Lab H2D"), "" if it does not say */
    val printerModel: String,
    /** printer preset from the header of the file, "" if it does not say */
    val printer: String,
    /** nozzle diameters (mm) from the header of the file, empty if it does not say */
    val nozzleDiameters: List<Double>,
    /** false if a file of Bambu Studio lacks its last lines (cut off), null for files of other programs */
    val complete: Boolean?,
    /** what the extrusions cover (mm, plate coordinates) */
    val min: Vec3,
    val max: Vec3,
    /** kinds of lines that occur, for the legend of the layer preview */
    val roles: List<SliceRole>,
) {
    fun roleName(id: Int): String = roles.firstOrNull { it.id == id }?.name ?: ""

    companion object {
        fun parse(text: String): GcodeSummary {
            val o = parseObject(text)
            val bbox = o.obj("bbox")
            return GcodeSummary(
                layers = o.int("layers"),
                height = o.double("height"),
                timeSeconds = o.long("time_s"),
                prepareTimeSeconds = o.long("prepare_time_s"),
                filaments = o.objects("filaments").map {
                    GcodeFilament(it.int("index"), it.double("used_m"), it.double("used_g"), it.str("type"), it.str("color"))
                },
                lengthMeters = o.double("length_m"),
                weightGrams = o.double("weight_g"),
                producer = o.str("producer"),
                printerModel = o.str("printer_model"),
                printer = o.str("printer"),
                nozzleDiameters = o["nozzle_diameter"].doubles(),
                complete = (o["complete"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull,
                min = bbox?.get("min").vec3(),
                max = bbox?.get("max").vec3(),
                roles = o.objects("roles").map { SliceRole(it.int("id"), it.str("name"), it.double("time_s")) },
            )
        }
    }
}

/** A G-code file read by [EngineSession.loadGcode]: its tool paths in the form of a slice's, and what it tells. */
class LoadedGcode(val summary: GcodeSummary, val toolpaths: ToolpathData)

// --- print files --------------------------------------------------------------------------------

/**
 * A filament of a plate of a print file.
 * @param index 0-based filament of the file
 * @param groupIds the hotends ([SliceNozzle.groupId]) that print it
 * @param nozzleDiameter mm, 0 if the file does not say
 */
data class PrintFileFilament(
    val index: Int,
    val type: String,
    val color: String,
    val usedGrams: Double,
    val usedMeters: Double,
    val groupIds: List<Int>,
    val nozzleDiameter: Double,
)

/**
 * A plate of a print file as Bambu Studio's reader of print files sees it.
 * @param plate 1-based, as in the file
 * @param gcode the entry with the G-code of the plate ("Metadata/plate_1.gcode"), "" if the plate has none
 * @param hasGcode that entry is in the file
 * @param md5Matches the G-code matches its checksum entry; null if there is no checksum entry
 * @param thumbnail the entry of the picture of the plate
 */
data class PrintFilePlate(
    val plate: Int,
    val gcode: String,
    val hasGcode: Boolean,
    val md5Matches: Boolean?,
    val predictionSeconds: Long?,
    val weightGrams: Double?,
    val printerModelId: String,
    val filaments: List<PrintFileFilament>,
    val nozzles: List<SliceNozzle>,
    val filamentChangeSequence: List<Int>,
    val thumbnail: String,
)

/** What [EngineSession.readPrintFile] finds in a .gcode.3mf. */
data class PrintFileInfo(val printerModel: String, val printerSettings: String, val plates: List<PrintFilePlate>) {
    companion object {
        fun parse(text: String): PrintFileInfo {
            val o = parseObject(text)
            return PrintFileInfo(
                printerModel = o.str("printer_model"),
                printerSettings = o.str("printer_settings"),
                plates = o.objects("plates").map { p ->
                    PrintFilePlate(
                        plate = p.int("plate"),
                        gcode = p.str("gcode"),
                        hasGcode = p.bool("has_gcode"),
                        md5Matches = (p["md5_matches"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull,
                        predictionSeconds = p.doubleOrNull("prediction_s")?.toLong(),
                        weightGrams = p.doubleOrNull("weight_g"),
                        printerModelId = p.str("printer_model_id"),
                        filaments = p.objects("filaments").map {
                            PrintFileFilament(
                                it.int("index"), it.str("type"), it.str("color"), it.double("used_g"), it.double("used_m"),
                                it.ints("group_id"), it.double("nozzle_diameter"),
                            )
                        },
                        nozzles = p.objects("nozzles").map(SliceNozzle::parse),
                        filamentChangeSequence = p.ints("filament_change_sequence"),
                        thumbnail = p.str("thumbnail"),
                    )
                },
            )
        }
    }
}
