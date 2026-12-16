package io.github.madtreasures.slicy.printerlink

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.TreeMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Printers that change their hotend from a rack (H2C, H3C, P3C) choose by themselves which of
// their hotends prints what. Bambu Studio asks them for this choice before it starts a job
// ("get_auto_nozzle_mapping", DevMappingNozzle.cpp) and passes the answer on in the start
// command ("nozzle_mapping", SelectMachine.cpp). The names below follow Bambu Studio's.

/** Flow type of a nozzle as the slicer names it (Bambu Studio: NozzleVolumeType, PrintConfig.hpp). */
enum class NozzleVolumeType(
    /** The number of the type in Bambu Studio. */
    val code: Int,
    /** The name in printer profiles and project files. */
    val configName: String,
) {
    STANDARD(0, "Standard"),
    HIGH_FLOW(1, "High Flow"),
    HYBRID(2, "Hybrid"),
    TPU_HIGH_FLOW(3, "TPU High Flow"),
    TPU_285(4, "TPU285"),
    E3D_HIGH_FLOW(5, "E3D High Flow"),
    ;

    companion object {
        fun ofCode(code: Int): NozzleVolumeType? = entries.firstOrNull { it.code == code }

        fun ofConfigName(name: String): NozzleVolumeType? = entries.firstOrNull { it.configName == name }
    }
}

/** A logical nozzle of a sliced plate (Bambu Studio: MultiNozzleUtils::NozzleInfo). */
data class LogicNozzle(
    /** "diameter" as the slicer writes it, e.g. "0.4". */
    val diameter: String,
    /** "volume_type". */
    val volumeType: NozzleVolumeType,
    /** "extruder_id": the slicer's extruder, [NozzleMapping.LOGIC_LEFT_EXTRUDER] (or the only one) or [NozzleMapping.LOGIC_RIGHT_EXTRUDER]. */
    val extruderId: Int,
    /** "group_id": the number of the logical nozzle. */
    val groupId: Int,
)

/**
 * What the nozzle mapping needs to know about the plate that is to be printed (Bambu Studio:
 * DevSliceContext, filled from the slicer's nozzle grouping and the G-code of the plate).
 */
data class NozzleSliceContext(
    /** "used_logic_nozzles": the logical nozzles the plate prints with. */
    val usedLogicNozzles: List<LogicNozzle>,
    /** "nozzles_by_filament": the logical nozzles of each used filament, by its 0-based index in the project. */
    val nozzlesByFilament: Map<Int, List<LogicNozzle>>,
    /** "filament_change_sequence": 0-based filament indices in the order the plate uses them. */
    val filamentChangeSequence: List<Int>,
    /** "support_dynamic_nozzle_map": the plate lets the printer print one filament with more than one nozzle. */
    val supportDynamicNozzleMap: Boolean,
) {
    /** Bambu Studio: DevSliceContext::Valid. */
    val isValid: Boolean get() = usedLogicNozzles.isNotEmpty() || nozzlesByFilament.isNotEmpty()
}

/**
 * A used filament of the plate and the spool chosen for it (Bambu Studio: an entry of the
 * filament mapping, FilamentInfo; these values come from the spool once it is chosen).
 */
data class MappedFilament(
    /** "id": 0-based index of the filament in the project. */
    val id: Int,
    val amsId: Int,
    val slotId: Int,
    /** "filament_id": what the printer reports for the spool ("tray_info_idx"), e.g. "GFA00". */
    val filamentId: String,
    /** "color": what the printer reports for the spool ("tray_color"), e.g. "FFFFFFFF". */
    val color: String,
)

/** A nozzle (hotend) that the printer reported, as the request describes it (Bambu Studio: DevNozzle). */
data class PhysicalNozzle(
    /** 0 right extruder, 1 left extruder, 16 and above the places of the rack. */
    val pos: Int,
    val diameter: Float,
    /** "Standard", "High Flow", "TPU High Flow", "TPU285", "E3D High Flow" or "". */
    val flow: String,
    val wear: Float,
    /** "fila_id": the filament in the nozzle, "" if none. */
    val filamentId: String,
    /** "color_m": the colour of that filament. */
    val color: String,
    /** The printer says that it is there and in order (Bambu Studio: DevNozzle::IsNormal). Only these are sent. */
    val normal: Boolean,
)

/** Bambu Studio's names for the numbers in [NozzleMappingAnswer.errno] (DevMappingNozzle.h, ErrNoV1). */
enum class NozzleMappingErrno(val code: Int) {
    SUCCESS(0),
    BAD_REQUEST_3MF(1),
    BAD_REQUEST_VERSION(2),
    BAD_REQUEST_GROUP_ID(3),
    NO_VALID_NOZZLES(4),
    BAD_REQUEST_READ_FAIL(5),
    RACK_CALIBRATION_FAILED(6),
    RACK_MOVING(7),
    RACK_FULL(8),
    NOT_ENOUGH_NOZZLES(9),
    ;

    companion object {
        fun of(code: Int): NozzleMappingErrno? = entries.firstOrNull { it.code == code }
    }
}

/** The printer's answer to a "get_auto_nozzle_mapping" request (Bambu Studio: ParseAutoNozzleMapping). */
data class NozzleMappingAnswer(
    val sequenceId: String,
    /**
     * "result": "success"; "failed" if the printer did not take the request (see [reason]);
     * "fail" if it could not work out the table (see [errno]); "" if the answer has none.
     */
    val result: String,
    val reason: String,
    val errno: Int,
    /** "detail" as sent, or null. */
    val detail: JsonElement?,
    /** "type": "auto" or "manual". */
    val type: String,
    /** "version" of the answer: 0 = by filament, 1 = by logical nozzle. */
    val version: Int,
    /**
     * "mapping": with version 0 the nozzle (see [PhysicalNozzle.pos]) of each filament, by its
     * 0-based index in the project; with version 1 the nozzle of each logical nozzle, by its
     * number. -1 where there is none. Null if the answer has no list of numbers.
     */
    val mapping: List<Int>?,
    /** "err_code", which the printers add when they refuse a command (as in [CommandReply.errorCode]), or null. */
    val errorCode: Long? = null,
) {
    /** Bambu Studio only treats an answer with a "result" as an answer (DevNozzleMappingCtrl::HasResult). */
    val hasResult: Boolean get() = result.isNotEmpty()

    /**
     * "failed" (the printer did not take the request) or "fail" (it could not work out a
     * table). Bambu Studio's checks before a start stop there: it shows the error and does not
     * send the job.
     */
    val failed: Boolean get() = result == "failed" || result == "fail"

    /**
     * The answer holds a table for the start command. Any other answer that has a result, is not
     * [failed] ("fail" or "failed") and has no table is an error for Bambu Studio ("empty
     * table"), but not one that keeps it from sending the job (see [NozzleMappingResult.NoTable]).
     */
    val usable: Boolean get() = hasResult && !failed && !mapping.isNullOrEmpty()

    /** The printer refuses commands that are not signed: "Developer Mode" is off (as [CommandReply.notSigned]). */
    val notSigned: Boolean get() = reason.contains("verify failed", ignoreCase = true) || errorCode == 0x05024007L

    /** [errno] by Bambu Studio's names. */
    val errnoName: NozzleMappingErrno? get() = NozzleMappingErrno.of(errno)
}

/** What [PrinterSession.requestNozzleMapping] found out. */
sealed class NozzleMappingResult {
    /** No mapping is asked for: the printer has no hotend rack, or Bambu Studio would not ask for this plate. Start without one. */
    object NotNeeded : NozzleMappingResult()

    /** The printer sent its table: pass [mapping] to [PrintJob.startCommand]. */
    data class Mapped(val answer: NozzleMappingAnswer) : NozzleMappingResult() {
        val mapping: List<Int> get() = answer.mapping.orEmpty()
    }

    /**
     * The printer did not take the request ("failed", see [NozzleMappingAnswer.reason]) or could
     * not work out a table ("fail", see [NozzleMappingAnswer.errno]). Bambu Studio shows the
     * error and does not send the job (SelectMachine.cpp, CheckErrorSyncNozzleMappingResultV0/V1).
     */
    data class Failed(val answer: NozzleMappingAnswer) : NozzleMappingResult()

    /**
     * The printer answered without an error, but without a table: "mapping" is missing, empty or
     * not a list of numbers. Bambu Studio shows this as an error ("empty table") and still lets
     * the job be sent: its checks go on as after a table (SelectMachine.cpp,
     * CheckErrorSyncNozzleMappingResultV0/V1). For a missing or empty "mapping" it sends the job
     * without "nozzle_mapping", as this module's start command does then.
     *
     * A "mapping" that is there but not a list of numbers, such as [16,"17"], "16,17" or
     * {"0":16}, Bambu Studio would pass on into the start command as it came: it keeps the raw
     * value before it reads the numbers from it (DevMappingNozzle.cpp, ParseAutoNozzleMapping),
     * and the start command only checks that this value is not empty (SelectMachine.cpp,
     * on_send_print). This module deliberately does not: it only sends a table that it could read
     * as numbers, so such a job starts without "nozzle_mapping". Whether to allow a start
     * without a table is the app's choice.
     */
    data class NoTable(val answer: NozzleMappingAnswer) : NozzleMappingResult()

    /** The printer refuses commands of this app: "Developer Mode" is off (as [StartResult.NotSigned]). */
    object NotSigned : NozzleMappingResult()

    /** The request could not be made: Bambu Studio does not send the job then either. */
    data class NotSent(val problem: Problem) : NozzleMappingResult()

    /** No answer within the waiting time. */
    object NoAnswer : NozzleMappingResult()

    /**
     * There was no connection to the printer, the connection broke while waiting, or the session
     * was closed. An answer sent over a broken connection is lost: ask again once it is back.
     */
    object Disconnected : NozzleMappingResult()

    object Cancelled : NozzleMappingResult()

    enum class Problem {
        /** The plate's nozzle data is missing ([NozzleSliceContext.isValid], or no used logical nozzle for version 1). */
        PLATE_DATA_MISSING,

        /**
         * Version 0 needs a spool for every filament the plate uses, in a slot that the printer
         * reports: one is missing, or its slot is not in the report (Bambu Studio: the filament
         * mapping is not valid, DevMappingUtil::is_valid_mapping_result; it does not ask then).
         */
        SOURCES_MISSING,

        /** The printer has not reported its state yet (version 0 describes its nozzles). */
        PRINTER_STATUS_MISSING,
    }
}

/** The two forms of the request (Bambu Studio: DevNozzleMappingCtrl::NozzleMappingVersion). */
enum class NozzleMappingVersion(val wireValue: Int) {
    /** Asks for a nozzle per filament. */
    V0(0),

    /** Asks for a nozzle per logical nozzle; for plates with a dynamic nozzle map. */
    V1(1),
}

object NozzleMapping {
    const val COMMAND = "get_auto_nozzle_mapping"

    /** The slicer's extruders (DevDefs.h): the left one, which is also the only one of a printer with one. */
    const val LOGIC_LEFT_EXTRUDER = 0
    const val LOGIC_RIGHT_EXTRUDER = 1

    /** Most filaments a request or a start command can name (Bambu Studio: MAX_PHYSICAL_FILAMENT_COUNT). */
    const val MAX_FILAMENTS = 32

    /** Bambu Studio asks again after this long while no answer has come (SelectMachine.cpp). */
    const val RESEND_AFTER_MS = 10_000L

    /**
     * Which request Bambu Studio sends before it starts this plate on this printer, or null if it
     * sends none (SelectMachine.cpp, CheckErrorSyncNozzleMappingResultV1 and ...V0):
     * - none if the printer has no hotend rack (bit 60 of "fun"), whatever the plate;
     * - [NozzleMappingVersion.V1] if the plate has a dynamic nozzle map;
     * - none if the plate uses no nozzle of the slicer's right extruder. That is always so on the
     *   H3C and the P3C, whose slicer profiles put every nozzle on the one extruder 0;
     * - [NozzleMappingVersion.V0] otherwise (also if the plate data is missing: Bambu Studio then
     *   fails to make the request and does not send the job).
     */
    fun versionFor(printer: PrinterCapabilities, context: NozzleSliceContext): NozzleMappingVersion? = when {
        !printer.nozzleRack -> null
        context.supportDynamicNozzleMap -> NozzleMappingVersion.V1
        context.isValid && context.usedLogicNozzles.none { it.extruderId == LOGIC_RIGHT_EXTRUDER } -> null
        else -> NozzleMappingVersion.V0
    }

    /**
     * The request of version 0 (Bambu Studio: CtrlGetAutoNozzleMappingV0), or null where Bambu
     * Studio makes none: without plate data or without a filament mapping. Keys are in the order
     * Bambu Studio's JSON library writes them (sorted), so the text is the same as Bambu Studio's.
     *
     * @param filaments the used filaments and their spools, in the order of the project
     * @param flowCalibration the flow calibration choice of the start command ("calibration")
     * @param extrudeCaliManualMode as "extrude_cali_manual_mode" of the start command
     * @param nozzles what the printer reported, see [reportedNozzles]
     * @param replaceTarget "tar_id" of the report, see [replaceTarget]
     */
    fun requestV0(
        sequenceId: String,
        context: NozzleSliceContext,
        filaments: List<MappedFilament>,
        flowCalibration: Calibration,
        extrudeCaliManualMode: Int,
        nozzles: List<PhysicalNozzle>,
        replaceTarget: Int?,
    ): JsonObject? {
        if (!context.isValid || filaments.isEmpty()) return null
        // The printer only knows the filaments it can be given (32); the three lists keep to them.
        fun physical(id: Int) = id in 0 until MAX_FILAMENTS

        // "filament_seq": by 1-based filament number where in the change sequence the filament
        // comes first; -1 for numbers without one, among them 0.
        val firstUse = HashMap<Int, Int>()
        var highest = 0
        context.filamentChangeSequence.forEachIndexed { index, id ->
            if (physical(id) && id !in firstUse) {
                firstUse[id] = index
                highest = maxOf(highest, id + 1)
            }
        }
        val filamentSeq = (0..highest).map { number -> JsonPrimitive(if (number == 0) -1 else firstUse[number - 1] ?: -1) }

        // "ams_mapping": by 1-based filament number the spool as (ams_id << 8) | slot_id, 0xFFFF for none.
        val amsMapping = IntArray(MAX_FILAMENTS + 1) { 0xFFFF }
        for (filament in filaments) if (physical(filament.id)) amsMapping[filament.id + 1] = (filament.amsId shl 8) or filament.slotId

        // "fila_info": one entry for each logical nozzle of each filament.
        val filaInfo = ArrayList<JsonObject>()
        for (filament in filaments) {
            if (!physical(filament.id)) continue
            for (nozzle in context.nozzlesByFilament[filament.id].orEmpty()) {
                filaInfo.add(
                    buildJsonObject {
                        put("cate", filament.filamentId)
                        put("color", filament.color)
                        put("direction", if (nozzle.extruderId == LOGIC_LEFT_EXTRUDER) 1 else 2)
                        put("group", nozzle.groupId)
                        put("id", filament.id + 1)
                        put("nozzle_d", diameterText(nozzle.diameter))
                        put("nozzle_v", flowName(nozzle.volumeType))
                    },
                )
            }
        }

        // "nozzle_info": the nozzles that are there and in order.
        val nozzleInfo = nozzles.filter { it.normal }.map { nozzle ->
            buildJsonObject {
                put("cate", nozzle.filamentId)
                put("color", nozzle.color)
                put("nozzle_d", diameterText(nozzle.diameter))
                put("nozzle_v", nozzle.flow)
                // The hotend on the right extruder is named by its place in the rack while
                // the printer reports one ("special case of tar_id", DevMappingNozzle.cpp).
                put("pos", if (nozzle.pos == 0 && replaceTarget != null) replaceTarget else nozzle.pos)
                // Bambu Studio keeps the wear as a 32-bit number and writes it widened.
                put("wear", nozzle.wear.toDouble())
            }
        }

        val print = buildJsonObject {
            put("ams_mapping", JsonArray(amsMapping.map { JsonPrimitive(it) }))
            put("calibration", flowCalibration.wireValue)
            put("command", COMMAND)
            put("extrude_cali_manual_mode", extrudeCaliManualMode)
            // An empty list is written as null by Bambu Studio's JSON library.
            put("fila_info", if (filaInfo.isEmpty()) JsonNull else JsonArray(filaInfo))
            put("filament_seq", JsonArray(filamentSeq))
            put("nozzle_info", if (nozzleInfo.isEmpty()) JsonNull else JsonArray(nozzleInfo))
            put("sequence_id", sequenceId)
        }
        return buildJsonObject { put("print", print) }
    }

    /**
     * The request of version 1 (Bambu Studio: CtrlGetAutoNozzleMappingV1): one entry per logical
     * nozzle; nozzles without a diameter and those of the types "TPU285" and "Hybrid" are left
     * out, as there. Null if there are no logical nozzles.
     */
    fun requestV1(sequenceId: String, usedLogicNozzles: List<LogicNozzle>): JsonObject? {
        if (usedLogicNozzles.isEmpty()) return null
        val groups = HashSet<Int>()
        val groupInfo = ArrayList<JsonObject>()
        for (nozzle in usedLogicNozzles) {
            if (!groups.add(nozzle.groupId)) continue
            if (nozzle.diameter.isEmpty()) continue
            val volume = when (nozzle.volumeType) {
                NozzleVolumeType.HIGH_FLOW -> "High Flow"
                NozzleVolumeType.STANDARD -> "Standard"
                // not the name of the type: the printer's name for it in this request
                NozzleVolumeType.TPU_HIGH_FLOW -> "TPU Flow"
                NozzleVolumeType.E3D_HIGH_FLOW -> "E3D High Flow"
                NozzleVolumeType.TPU_285, NozzleVolumeType.HYBRID -> continue
            }
            groupInfo.add(
                buildJsonObject {
                    put("dia", leadingNumber(nozzle.diameter))
                    put("ext", nozzle.extruderId + 1)
                    put("id", nozzle.groupId)
                    put("vol", volume)
                },
            )
        }
        val print = buildJsonObject {
            put("command", COMMAND)
            put("group_info", if (groupInfo.isEmpty()) JsonNull else JsonArray(groupInfo))
            put("sequence_id", sequenceId)
            put("version", NozzleMappingVersion.V1.wireValue)
        }
        return buildJsonObject { put("print", print) }
    }

    /**
     * Reads an answer like Bambu Studio's ParseAutoNozzleMapping: text fields only from strings,
     * numbers only from numbers, the table only from a list of numbers; whatever else the
     * answer holds is ignored.
     *
     * @param print the "print" object of the answer
     */
    fun parseAnswer(print: JsonObject): NozzleMappingAnswer = NozzleMappingAnswer(
        sequenceId = print.text("sequence_id").orEmpty(),
        result = print.text("result").orEmpty(),
        reason = print.text("reason").orEmpty(),
        errno = print.whole("errno") ?: 0,
        detail = print["detail"],
        type = print.text("type").orEmpty(),
        version = print.whole("version") ?: 0,
        mapping = (print["mapping"] as? JsonArray)?.let { list ->
            list.map { element -> (element as? JsonPrimitive)?.let { wholeNumber(it) } ?: return@let null }
        },
        // read as for every other command answer ([CommandReply.errorCode])
        errorCode = print.long("err_code"),
    )

    /** True if [print] is an answer to a request with the sequence id [sequenceId]. Like Bambu Studio, only a string matches. */
    fun isAnswerTo(print: JsonObject, sequenceId: String): Boolean = print.text("command") == COMMAND && print.text("sequence_id") == sequenceId

    /**
     * The nozzles in the printer's report ("device"."nozzle"), in the order Bambu Studio sends
     * them: the extruders' first, then the rack's, each by number (DevNozzleSystemParser::ParseV2_0).
     *
     * @param print the merged "print" object of the status reports
     */
    fun reportedNozzles(print: JsonObject): List<PhysicalNozzle> {
        val report = print.obj("device")?.obj("nozzle") ?: return emptyList()
        val exist = report.long("exist")
        val extruders = TreeMap<Int, PhysicalNozzle>()
        val rack = TreeMap<Int, PhysicalNozzle>()
        for (element in report.arr("info").orEmpty()) {
            val info = element.asObject() ?: continue
            val id = info.int("id") ?: continue
            // The low hex digit is the number, a high digit of 1 marks a place in the rack.
            val number = id and 0xF
            val inRack = (id shr 4) and 0xF == 1
            val exists = exist == null || (id in 0..62 && (exist shr id) and 1L == 1L)
            val stat = info.int("stat") ?: 0
            val typeCode = info.str("type").orEmpty()
            val nozzle = PhysicalNozzle(
                pos = if (inRack) number + 0x10 else number,
                diameter = typeDiameter(typeCode) ?: reportedDiameter(info["diameter"]),
                flow = reportedFlow(typeCode),
                wear = info.double("wear")?.toFloat() ?: 0f,
                filamentId = info.str("fila_id").orEmpty(),
                color = info.str("color_m").orEmpty(),
                normal = exists && (stat shr 1) and 3 == 0,
            )
            if (inRack) rack[number] = nozzle else extruders[number] = nozzle
        }
        return extruders.values + rack.values
    }

    /** "tar_id" of the report: the place in the rack of the hotend on the right extruder, or null. */
    fun replaceTarget(print: JsonObject): Int? = print.obj("device")?.obj("nozzle")?.int("tar_id")

    /**
     * The used filaments with the values that the printer reports for their spools, in the
     * order of the project. A spool that the report does not name gets "" for both.
     *
     * @param print the merged "print" object of the status reports
     * @param sources the spool of each used filament, as for [PrintJob.startCommand]
     */
    fun mappedFilaments(print: JsonObject, sources: Map<Int, FilamentSource>): List<MappedFilament> =
        sources.entries.sortedBy { it.key }.map { (id, source) ->
            val tray = reportedTray(print, source.amsId, source.slotId)
            MappedFilament(
                id = id,
                amsId = source.amsId,
                slotId = source.slotId,
                // Bambu Studio takes the filament id only from a slot that also names its material.
                filamentId = if (tray?.containsKey("tray_type") == true) tray.str("tray_info_idx").orEmpty() else "",
                color = tray?.str("tray_color").orEmpty(),
            )
        }

    /**
     * True if the printer's report lists the slot of [source]: an AMS slot, empty or not, or an
     * inlet such as an external spool (Bambu Studio: _is_mapping_slot_on_machine, DevMapping.cpp).
     *
     * @param print the merged "print" object of the status reports
     */
    fun isReported(print: JsonObject, source: FilamentSource): Boolean = reportedTray(print, source.amsId, source.slotId) != null

    private fun reportedTray(print: JsonObject, amsId: Int, slotId: Int): JsonObject? {
        if (amsId < EXTERNAL_SPOOL_FIRST) {
            val unit = print.obj("ams")?.arr("ams").orEmpty().mapNotNull { it.asObject() }.firstOrNull { it.int("id") == amsId }
            return unit?.arr("tray").orEmpty().mapNotNull { it.asObject() }.firstOrNull { it.int("id") == slotId }
        }
        val inlets = print.arr("vir_slot")
        if (inlets != null) return inlets.mapNotNull { it.asObject() }.firstOrNull { it.int("id") == amsId }
        // The older printers report their one external spool as 254; a job names it 255.
        return if (amsId == EXTERNAL_SPOOL_RIGHT) print.obj("vt_tray") else null
    }

    /**
     * Bambu Studio sends diameters with two decimals (DevUtil.h, s_get_diameter_str), rounded like
     * printf. A text that is not a plain number is sent as it is.
     */
    internal fun diameterText(diameter: String): String {
        if (!PLAIN_NUMBER.matches(diameter)) return diameter
        return diameterText(diameter.toFloatOrNull() ?: return diameter)
    }

    private val PLAIN_NUMBER = Regex("""[+-]?([0-9]+(\.[0-9]*)?|\.[0-9]+)([eE][+-]?[0-9]+)?""")

    internal fun diameterText(diameter: Float): String {
        if (diameter.isNaN() || diameter.isInfinite()) return diameter.toString()
        return BigDecimal(diameter.toDouble()).setScale(2, RoundingMode.HALF_EVEN).toPlainString()
    }

    /** The flow names of the request (DevNozzle::ToNozzleVolumeString); "Hybrid" has none. */
    internal fun flowName(type: NozzleVolumeType): String = when (type) {
        NozzleVolumeType.STANDARD -> "Standard"
        NozzleVolumeType.HIGH_FLOW -> "High Flow"
        NozzleVolumeType.TPU_HIGH_FLOW -> "TPU High Flow"
        NozzleVolumeType.TPU_285 -> "TPU285"
        NozzleVolumeType.E3D_HIGH_FLOW -> "E3D High Flow"
        NozzleVolumeType.HYBRID -> ""
    }

    /**
     * The flow of a reported hotend type as Bambu Studio reads it (s_parse_nozzle_type): the
     * second letter of codes like "HS01"; "Standard" where nothing tells otherwise, and none for
     * "N/A" and for tools other than hotends.
     */
    internal fun reportedFlow(typeCode: String): String = when {
        typeCode == "N/A" -> ""
        typeCode in MATERIAL_NAMES || typeCode.length < 4 -> "Standard"
        typeCode[0] != 'H' -> ""
        else -> when (typeCode[1]) {
            'H', 'E' -> "High Flow"
            'U' -> "TPU High Flow"
            'T' -> "TPU285"
            'B' -> "E3D High Flow"
            else -> "Standard"
        }
    }

    // Hotend types that a printer reports by their material (PrintConfig.hpp, NozzleTypeStrToEumn).
    private val MATERIAL_NAMES = setOf("undefine", "hardened_steel", "stainless_steel", "tungsten_carbide", "brass", "E3D")

    /** The diameter in a type code such as "HS01-0.4", rounded to 0.1 mm as Bambu Studio does. */
    private fun typeDiameter(typeCode: String): Float? {
        if (typeCode.length < 4 || typeCode[0] != 'H' || typeCode in MATERIAL_NAMES) return null
        val dash = typeCode.indexOf('-')
        if (dash < 0 || dash + 1 >= typeCode.length) return null
        val value = leadingFloat(typeCode.substring(dash + 1))
        return if (value > 0f) Math.round(value * 10f) / 10f else null
    }

    /**
     * "diameter" of a reported nozzle as Bambu Studio reads it: 0 without one, the number, the
     * number at the start of a text, and for anything else its default of 0.4.
     */
    private fun reportedDiameter(value: JsonElement?): Float = when {
        value == null -> 0f
        value !is JsonPrimitive || value is JsonNull -> 0.4f
        value.isString -> leadingFloat(value.content)
        value.content == "true" || value.content == "false" -> 0.4f
        else -> value.content.toDoubleOrNull()?.toFloat() ?: 0.4f
    }

    /** The number at the start of a text such as "0.4", 0 if there is none (Bambu Studio: string_to_double_decimal_point). */
    private fun leadingNumber(text: String): Double =
        NUMBER_PREFIX.find(text)?.value?.toDoubleOrNull() ?: 0.0

    /** The same for a 32-bit number (Bambu Studio: DevUtil::string_to_float). */
    private fun leadingFloat(text: String): Float =
        NUMBER_PREFIX.find(text)?.value?.toFloatOrNull() ?: 0f

    private val NUMBER_PREFIX = Regex("""^-?([0-9]+(\.[0-9]*)?|\.[0-9]+)([eE][+-]?[0-9]+)?""")

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.whole(key: String): Int? = (this[key] as? JsonPrimitive)?.let { wholeNumber(it) }

    /** A JSON number (a fraction cut off) or a truth value as 1 / 0, as Bambu Studio's JSON library reads an int. */
    private fun wholeNumber(value: JsonPrimitive): Int? {
        if (value.isString || value is JsonNull) return null
        return when (value.content) {
            "true" -> 1
            "false" -> 0
            else -> value.content.toLongOrNull()?.toInt() ?: value.content.toDoubleOrNull()?.toLong()?.toInt()
        }
    }
}
