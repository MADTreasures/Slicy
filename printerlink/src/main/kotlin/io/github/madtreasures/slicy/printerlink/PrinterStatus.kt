package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonObject

/** External spool holder of the right ("main") nozzle. */
const val EXTERNAL_SPOOL_RIGHT = 255

/** External spool holder of the left ("deputy") nozzle. */
const val EXTERNAL_SPOOL_LEFT = 254

/** Printer-side number of the right nozzle / extruder. The slicer calls this one extruder 2. */
const val NOZZLE_RIGHT = 0

/** Printer-side number of the left nozzle / extruder. The slicer calls this one extruder 1. */
const val NOZZLE_LEFT = 1

/** Converts between the slicer's extruder number (1 = left, 2 = right) and the printer's nozzle id. */
fun slicerExtruderToNozzle(extruder: Int): Int = if (extruder == 1) NOZZLE_LEFT else NOZZLE_RIGHT

fun nozzleToSlicerExtruder(nozzleId: Int): Int = if (nozzleId == NOZZLE_LEFT) 1 else 2

data class Nozzle(
    /** [NOZZLE_RIGHT] or [NOZZLE_LEFT]. */
    val id: Int,
    /** Diameter in mm, or null if the printer does not know it. */
    val diameter: Double?,
    /** Raw type code of the hotend, e.g. "HS01". */
    val typeCode: String,
    /** The slicer's name for the hotend's flow type: "Standard", "High Flow", ... or "" if unknown. */
    val flowType: String,
    val temperature: Int?,
    val targetTemperature: Int?,
    /** Filament currently loaded: AMS id and slot, or null. */
    val loadedAmsId: Int?,
    val loadedSlotId: Int?,
)

data class FilamentTray(
    /** 0..3 AMS unit, 128.. AMS HT unit, [EXTERNAL_SPOOL_LEFT] / [EXTERNAL_SPOOL_RIGHT] external spool. */
    val amsId: Int,
    val slotId: Int,
    /** True if the printer knows which filament is in this slot. */
    val loaded: Boolean,
    /** Material, e.g. "PLA". */
    val type: String,
    /** Filament id of the slicer preset, e.g. "GFA00". */
    val filamentId: String,
    /** Product name, e.g. "PLA Basic". */
    val name: String,
    /** "#RRGGBB" or null. */
    val color: String?,
    /** Remaining filament in percent, -1 if unknown. */
    val remaining: Int,
) {
    val isExternal: Boolean get() = amsId == EXTERNAL_SPOOL_LEFT || amsId == EXTERNAL_SPOOL_RIGHT
}

data class AmsUnit(
    val id: Int,
    /** 1 AMS, 2 AMS lite, 3 AMS 2 Pro, 4 AMS HT, 0 unknown. */
    val kind: Int,
    /** Nozzle this unit feeds, or null if unknown / not connected. */
    val nozzleId: Int?,
    val humidityLevel: Int?,
    val trays: List<FilamentTray>,
)

enum class StorageState { UNKNOWN, NONE, NORMAL, ABNORMAL, READ_ONLY }

data class HmsEntry(val attr: Long, val code: Long) {
    /** The code as shown by the printer and in Bambu Lab's documentation, e.g. "0500-0500-0001-0007". */
    val text: String
        get() {
            val hex = "%08X%08X".format(attr and 0xFFFFFFFFL, code and 0xFFFFFFFFL)
            return hex.chunked(4).joinToString("-")
        }
}

data class PrinterStatus(
    /** "IDLE", "PREPARE", "SLICING", "RUNNING", "PAUSE", "FINISH", "FAILED" or "" while unknown. */
    val gcodeState: String = "",
    val percent: Int = 0,
    val remainingMinutes: Int = 0,
    val layer: Int = 0,
    val totalLayers: Int = 0,
    val jobName: String = "",
    val jobId: String = "",
    /** Progress of receiving / preparing the print file, or null. */
    val preparePercent: Int? = null,
    /** Current stage number (see stage texts in the app), -1 if none. */
    val stage: Int = -1,
    val printError: Long = 0,
    val hms: List<HmsEntry> = emptyList(),
    val bedTemperature: Int? = null,
    val bedTargetTemperature: Int? = null,
    val chamberTemperature: Int? = null,
    val nozzles: List<Nozzle> = emptyList(),
    val activeNozzleId: Int? = null,
    val amsUnits: List<AmsUnit> = emptyList(),
    val externalSpools: List<FilamentTray> = emptyList(),
    val storage: StorageState = StorageState.UNKNOWN,
    /**
     * False if the printer only accepts commands signed by Bambu Lab's own software, i.e.
     * "Developer Mode" is switched off. Null while unknown.
     */
    val acceptsLanCommands: Boolean? = null,
    val firmware: String = "",
    val productName: String = "",
    val wifiSignal: String = "",
    val printType: String = "",
) {
    val isPrinting: Boolean get() = gcodeState in BUSY_STATES

    /** True if the printer is in a state in which a new job can be started. */
    val isReadyForJob: Boolean get() = gcodeState in READY_STATES

    val isDualNozzle: Boolean get() = nozzles.size >= 2

    fun nozzle(id: Int): Nozzle? = nozzles.firstOrNull { it.id == id }

    /** All filament slots that can feed the given nozzle. */
    fun traysForNozzle(nozzleId: Int): List<FilamentTray> {
        val single = !isDualNozzle
        val fromAms = amsUnits.filter { single || it.nozzleId == nozzleId }.flatMap { it.trays }
        val externalId = if (nozzleId == NOZZLE_LEFT && !single) EXTERNAL_SPOOL_LEFT else EXTERNAL_SPOOL_RIGHT
        return fromAms + externalSpools.filter { it.amsId == externalId }
    }

    fun tray(amsId: Int, slotId: Int): FilamentTray? =
        amsUnits.firstOrNull { it.id == amsId }?.trays?.firstOrNull { it.slotId == slotId }
            ?: externalSpools.firstOrNull { it.amsId == amsId }

    companion object {
        val BUSY_STATES = setOf("PREPARE", "SLICING", "RUNNING", "PAUSE")
        val READY_STATES = setOf("IDLE", "FINISH", "FAILED")

        /** HMS code that the printer raises when it drops a command because it is not signed. */
        const val HMS_COMMAND_NOT_SIGNED = "0500-0500-0001-0007"
    }
}

/** Builds a [PrinterStatus] from the printer's (merged) report. */
object StatusParser {
    /**
     * @param print the "print" object of the status report, with all partial updates merged in
     * @param version the "info" object of the answer to "get_version", if already received
     */
    fun parse(print: JsonObject, version: JsonObject? = null): PrinterStatus {
        val device = print.obj("device")
        val hms = print.arr("hms").orEmpty().mapNotNull { element ->
            val entry = element.asObject() ?: return@mapNotNull null
            HmsEntry(entry.long("attr") ?: return@mapNotNull null, entry.long("code") ?: return@mapNotNull null)
        }
        val (bed, bedTarget) = packedTemperature(device?.obj("bed")?.obj("info")?.long("temp") ?: device?.long("bed_temp"))
            ?: Pair(print.double("bed_temper")?.toInt(), print.double("bed_target_temper")?.toInt())
        val chamber = packedTemperature(device?.obj("ctc")?.obj("info")?.long("temp"))?.first
            ?: print.double("chamber_temper")?.toInt()

        val funBits = print.str("fun")
        val acceptsCommands = when {
            hms.any { it.text == PrinterStatus.HMS_COMMAND_NOT_SIGNED } -> false
            funBits != null -> !hexBit(funBits, 29)
            else -> null
        }

        val module = version?.arr("module").orEmpty().mapNotNull { it.asObject() }.firstOrNull { it.str("name") == "ota" }

        return PrinterStatus(
            gcodeState = print.str("gcode_state").orEmpty().uppercase(),
            percent = (print.int("mc_percent") ?: 0).coerceIn(0, 100),
            remainingMinutes = (print.int("mc_remaining_time") ?: 0).coerceAtLeast(0),
            layer = print.int("layer_num") ?: 0,
            totalLayers = print.int("total_layer_num") ?: 0,
            jobName = print.str("subtask_name").orEmpty(),
            jobId = print.str("subtask_id").orEmpty(),
            preparePercent = print.int("gcode_file_prepare_percent"),
            stage = print.int("stg_cur") ?: -1,
            printError = print.long("print_error") ?: 0,
            hms = hms,
            bedTemperature = bed,
            bedTargetTemperature = bedTarget,
            chamberTemperature = chamber,
            nozzles = parseNozzles(print, device),
            activeNozzleId = device?.obj("extruder")?.int("state")?.let { (it shr 4) and 0xF },
            amsUnits = parseAms(print.obj("ams")),
            externalSpools = parseExternalSpools(print),
            storage = parseStorage(print),
            acceptsLanCommands = acceptsCommands,
            firmware = module?.str("sw_ver").orEmpty(),
            productName = module?.str("product_name").orEmpty(),
            wifiSignal = print.str("wifi_signal").orEmpty(),
            printType = print.str("print_type").orEmpty(),
        )
    }

    /** Temperatures of the newer printers: low 16 bits = current, high 16 bits = target (°C). */
    private fun packedTemperature(value: Long?): Pair<Int, Int>? {
        if (value == null) return null
        return Pair((value and 0xFFFF).toInt(), ((value shr 16) and 0xFFFF).toInt())
    }

    private fun parseNozzles(print: JsonObject, device: JsonObject?): List<Nozzle> {
        val extruders = device?.obj("extruder")?.arr("info").orEmpty().mapNotNull { it.asObject() }
        val nozzleInfos = device?.obj("nozzle")?.arr("info").orEmpty().mapNotNull { it.asObject() }

        if (extruders.isEmpty()) {
            // older single nozzle report
            val diameter = print.double("nozzle_diameter")
            val temperature = print.double("nozzle_temper")?.toInt()
            if (diameter == null && temperature == null) return emptyList()
            return listOf(
                Nozzle(
                    id = NOZZLE_RIGHT,
                    diameter = diameter,
                    typeCode = print.str("nozzle_type").orEmpty(),
                    flowType = "",
                    temperature = temperature,
                    targetTemperature = print.double("nozzle_target_temper")?.toInt(),
                    loadedAmsId = null,
                    loadedSlotId = null,
                ),
            )
        }

        return extruders.mapNotNull { extruder ->
            val id = extruder.int("id") ?: return@mapNotNull null
            val current = extruder.int("hnow")
            val info = nozzleInfos.firstOrNull { it.int("id") == (current ?: id) } ?: nozzleInfos.firstOrNull { it.int("id") == id }
            val typeCode = info?.str("type").orEmpty()
            val (temperature, target) = packedTemperature(extruder.long("temp")) ?: Pair(null, null)
            val loaded = extruder.int("snow")
            val slot = loaded?.let { it and 0xFF }
            val ams = loaded?.let { (it shr 8) and 0xFF }
            val hasFilament = slot != null && slot != 0xFF
            Nozzle(
                id = id,
                diameter = info?.double("diameter") ?: diameterFromType(typeCode),
                typeCode = typeCode,
                flowType = flowType(typeCode),
                temperature = temperature,
                targetTemperature = target,
                loadedAmsId = if (hasFilament) ams else null,
                loadedSlotId = if (hasFilament) slot else null,
            )
        }.sortedBy { it.id }
    }

    /** Second letter of a hotend type code such as "HS01" or "HH01-0.4". */
    internal fun flowType(typeCode: String): String {
        if (typeCode.length < 4 || typeCode[0] != 'H') return ""
        return when (typeCode[1]) {
            'S', 'A', 'X' -> "Standard"
            'H', 'E' -> "High Flow"
            'U' -> "TPU High Flow"
            'T' -> "TPU285"
            'B' -> "E3D High Flow"
            else -> ""
        }
    }

    private fun diameterFromType(typeCode: String): Double? = typeCode.substringAfter('-', "").toDoubleOrNull()?.takeIf { it > 0 }

    private fun parseAms(ams: JsonObject?): List<AmsUnit> {
        if (ams == null) return emptyList()
        val existBits = ams.str("tray_exist_bits")
        return ams.arr("ams").orEmpty().mapNotNull { element ->
            val unit = element.asObject() ?: return@mapNotNull null
            val id = unit.int("id") ?: return@mapNotNull null
            val info = unit.str("info")
            val kind = if (info != null) hexBits(info, 0, 4) else 0
            val nozzle = if (info != null) hexBits(info, 8, 4).takeIf { it == NOZZLE_RIGHT || it == NOZZLE_LEFT } else NOZZLE_RIGHT
            val trays = unit.arr("tray").orEmpty().mapNotNull { trayElement ->
                val tray = trayElement.asObject() ?: return@mapNotNull null
                val slot = tray.int("id") ?: return@mapNotNull null
                val bit = if (id >= 128) 16 + (id - 128) + slot else id * 4 + slot
                parseTray(tray, id, slot, exists = if (existBits != null) hexBit(existBits, bit) else true)
            }
            AmsUnit(id = id, kind = kind, nozzleId = nozzle, humidityLevel = unit.int("humidity"), trays = trays)
        }.sortedBy { it.id }
    }

    private fun parseExternalSpools(print: JsonObject): List<FilamentTray> {
        val slots = print.arr("vir_slot").orEmpty().mapNotNull { it.asObject() }
        if (slots.isNotEmpty()) {
            return slots.mapNotNull { tray ->
                val id = tray.int("id") ?: return@mapNotNull null
                if (id != EXTERNAL_SPOOL_LEFT && id != EXTERNAL_SPOOL_RIGHT) return@mapNotNull null
                parseTray(tray, id, 0, exists = true)
            }.sortedByDescending { it.amsId }
        }
        val single = print.obj("vt_tray") ?: return emptyList()
        return listOf(parseTray(single, EXTERNAL_SPOOL_RIGHT, 0, exists = true))
    }

    private fun parseTray(tray: JsonObject, amsId: Int, slotId: Int, exists: Boolean): FilamentTray {
        val type = tray.str("tray_type").orEmpty()
        val rgba = tray.str("tray_color").orEmpty()
        val color = if (rgba.length >= 6 && rgba.take(6).all { Character.digit(it, 16) >= 0 }) "#" + rgba.take(6).uppercase() else null
        return FilamentTray(
            amsId = amsId,
            slotId = slotId,
            loaded = exists && type.isNotEmpty(),
            type = type,
            filamentId = tray.str("tray_info_idx").orEmpty(),
            name = tray.str("tray_sub_brands").orEmpty(),
            color = if (type.isEmpty()) null else color,
            remaining = tray.int("remain") ?: -1,
        )
    }

    private fun parseStorage(print: JsonObject): StorageState {
        fun fromBits(bits: Int) = when (bits) {
            0 -> StorageState.NONE
            1 -> StorageState.NORMAL
            2 -> StorageState.ABNORMAL
            else -> StorageState.READ_ONLY
        }
        // Newer printers (all four bit fields present) report the state in "aux".
        val aux = print.str("aux")
        if (aux != null && print.str("fun") != null && print.str("cfg") != null && print.str("stat") != null) {
            return fromBits(hexBits(aux, 12, 2))
        }
        val homeFlag = print.long("home_flag")
        if (homeFlag != null) return fromBits((((homeFlag and 0xFFFFFFFFL) shr 8) and 3).toInt())
        return when (print.bool("sdcard")) {
            true -> StorageState.NORMAL
            false -> StorageState.NONE
            null -> StorageState.UNKNOWN
        }
    }
}
