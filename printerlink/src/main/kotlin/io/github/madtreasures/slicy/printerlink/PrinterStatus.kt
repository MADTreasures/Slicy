package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonObject

/** External spool holder of the right ("main") nozzle. */
const val EXTERNAL_SPOOL_RIGHT = 255

/** External spool holder of the left ("deputy") nozzle. */
const val EXTERNAL_SPOOL_LEFT = 254

/**
 * Lowest id of a filament inlet that is not an AMS slot. Printers that change their hotend from
 * a rack report more of them than the two external spools and number them downwards from 255.
 */
const val EXTERNAL_SPOOL_FIRST = 240

/** Printer-side number of the right nozzle / extruder. The slicer calls this one extruder 2. */
const val NOZZLE_RIGHT = 0

/** Printer-side number of the left nozzle / extruder. The slicer calls this one extruder 1. */
const val NOZZLE_LEFT = 1

/** Converts between the slicer's extruder number (1 = left, 2 = right) and the printer's nozzle id. */
fun slicerExtruderToNozzle(extruder: Int): Int = if (extruder == 1) NOZZLE_LEFT else NOZZLE_RIGHT

fun nozzleToSlicerExtruder(nozzleId: Int): Int = if (nozzleId == NOZZLE_LEFT) 1 else 2

// What a status has as capabilities when nothing gave it any (see PrinterStatus.isDualNozzle).
private val UNREPORTED_CAPABILITIES by lazy { PrinterCapabilities.of(PrinterModels.generic()) }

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
    /**
     * 0..3 AMS unit, 128.. AMS HT unit, 16, 32 or 36 for the AMS that belongs to some printers,
     * [EXTERNAL_SPOOL_LEFT] / [EXTERNAL_SPOOL_RIGHT] external spool, [EXTERNAL_SPOOL_FIRST] and
     * above for the other inlets of a printer with a hotend rack.
     */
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
    val isExternal: Boolean get() = amsId >= EXTERNAL_SPOOL_FIRST
}

data class AmsUnit(
    val id: Int,
    /** One of the KIND_ constants: 1 AMS, 2 AMS lite, 3 AMS 2 Pro, 4 AMS HT, ..., 0 unknown. */
    val kind: Int,
    /** Nozzle this unit feeds, or null if unknown / not connected. */
    val nozzleId: Int?,
    val humidityLevel: Int?,
    val trays: List<FilamentTray>,
) {
    /** Product name of the unit. */
    val name: String
        get() = when (kind) {
            KIND_AMS_LITE, KIND_AMS_LITE_A2 -> "AMS lite"
            KIND_AMS_2_PRO -> "AMS 2 Pro"
            KIND_AMS_HT -> "AMS HT"
            KIND_AMS_3H -> "AMS 3H"
            KIND_AMS_3P -> "AMS 3P"
            else -> "AMS"
        }

    companion object {
        const val KIND_UNKNOWN = 0
        const val KIND_AMS = 1
        const val KIND_AMS_LITE = 2
        const val KIND_AMS_2_PRO = 3
        const val KIND_AMS_HT = 4

        /** The AMS lite as the A2L reports it (unit id 16). */
        const val KIND_AMS_LITE_A2 = 5

        /** The AMS built into the H3C (nine slots, unit id 32). */
        const val KIND_AMS_3H = 6

        /**
         * The AMS built into the P3C (Bambu Studio: "AMS-3P", slots from bit 37). Unit id 36 is
         * only known from a recording that is an edited copy of an H3C one.
         */
        const val KIND_AMS_3P = 7

        /**
         * Bit of a slot in the bit fields of the status report such as "tray_exist_bits", as
         * Bambu Studio counts them (DevFilaSystem.cpp, DevAms::GetTrayId).
         */
        fun trayBit(amsId: Int, slotId: Int, kind: Int): Int = when {
            kind == KIND_AMS_LITE_A2 -> 24 + slotId
            kind == KIND_AMS_3H -> 28 + slotId
            kind == KIND_AMS_3P -> 37 + slotId
            kind == KIND_AMS_HT || amsId >= 128 -> 16 + (amsId - 128) + slotId
            else -> amsId * 4 + slotId
        }
    }
}

enum class StorageState { UNKNOWN, NONE, NORMAL, ABNORMAL, READ_ONLY }

/** Which of the two ways of reporting the status a printer uses. */
enum class StatusFormat {
    UNKNOWN,

    /** Single fields such as "nozzle_temper": first generation with older firmware. */
    FLAT,

    /** The "device" tree with one entry per extruder: all newer printers and newer firmware. */
    DEVICE_TREE,
}

/** What the printer says about its camera. */
data class CameraInfo(
    /** Null if the report does not say whether there is a camera. */
    val present: Boolean? = null,
    /** How to watch it in the local network; from the report, else from the model. */
    val kind: CameraKind = CameraKind.UNKNOWN,
    /**
     * "rtsp_url" as reported: an address, "disable", or "" if the printer reports none. A user
     * name or password in the address is left out, and anything that is not an address of the
     * form scheme://host[:port]/path without '@' and control characters after the host (or
     * "disable") is reported as "".
     */
    val rtspUrl: String = "",
    /** True if watching in the local network is switched off on the printer. */
    val liveViewDisabled: Boolean = false,
    /** E.g. "1080p", "" if unknown. */
    val resolution: String = "",
) {
    /**
     * The path of the reported RTSP address, e.g. "/streaming/live/1", or null if the printer
     * reported no address. A client has to connect to the address the user set up and must
     * take nothing but this path from the report: the host named in it is not checked.
     */
    val streamPath: String?
        get() {
            val match = STREAM_ADDRESS.find(rtspUrl.trim()) ?: return null
            val path = match.groupValues[1].substringBefore('?').substringBefore('#')
            if (path.any { it.isISOControl() || it == ' ' } || path.length > 200) return null
            return path.ifEmpty { "/" }
        }

    internal companion object {
        private val STREAM_ADDRESS = Regex("""^rtsps?://[^/?#]*(.*)$""", RegexOption.IGNORE_CASE)
        private val ADDRESS = Regex("""^([a-z][a-z0-9+.-]*://)([^/?#]*)(.*)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        /** A host name, an IPv4 address or a bracketed IPv6 address, then at most a port number. */
        private val HOST_AND_PORT = Regex("""^(\[[0-9a-f:.]+]|[a-z0-9._~%-]+)(:[0-9]{1,5})?$""", RegexOption.IGNORE_CASE)

        /**
         * The address without "user:password@": nothing secret may get into a status that is
         * shown. A value that is not an address of the form scheme://host[:port]/path is given
         * as "", since what in it could be a password cannot be told; only "disable" is kept as
         * it is.
         */
        fun withoutCredentials(address: String): String {
            val text = address.trim()
            if (text.isEmpty() || text.equals("disable", ignoreCase = true)) return text
            // A line break can start what a log or a screen shows as a line of its own.
            if (text.any { it.isISOControl() }) return ""
            val match = ADDRESS.matchEntire(text) ?: return ""
            val (scheme, authority, rest) = match.destructured
            val host = authority.substringAfterLast('@')
            // A password with '/', '?' or '#' in it ends the host part early: then the part that
            // is left looks like "user:pass" and the rest still holds an '@'. Such an address
            // cannot be told apart from one with an '@' in its path, so neither is kept.
            if (!HOST_AND_PORT.matches(host) || '@' in rest) return ""
            return scheme + host + rest
        }
    }
}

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
    /** The external spool holders: [EXTERNAL_SPOOL_RIGHT] and, with two nozzles, [EXTERNAL_SPOOL_LEFT]. */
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
    /** Part cooling fan in percent, null if not reported. */
    val partFanPercent: Int? = null,
    /** Auxiliary fan in percent, null if not reported or if the model has none. */
    val auxFanPercent: Int? = null,
    /** Chamber (exhaust) fan in percent, null if not reported or if the model has none. */
    val chamberFanPercent: Int? = null,
    /** Slot that feeds the printing nozzle at the moment, or null (see [activeTray]). */
    val activeAmsId: Int? = null,
    val activeSlotId: Int? = null,
    val camera: CameraInfo = CameraInfo(),
    /** Chamber light on or off, null if unknown. */
    val chamberLight: Boolean? = null,
    /** 1 silent, 2 standard, 3 sport, 4 ludicrous; 0 if unknown. */
    val speedLevel: Int = 0,
    /** File of the current job as the printer names it ("gcode_file"). */
    val gcodeFile: String = "",
    /** 1-based number of the plate of the print file that is being printed, or null. */
    val plateIndex: Int? = null,
    /** Number of plates in the print file, or null. */
    val plateCount: Int? = null,
    val statusFormat: StatusFormat = StatusFormat.UNKNOWN,
    /**
     * The model's defaults corrected by this report. A status that is built by hand without
     * them (tests, previews) has those of an unknown model that has not reported anything.
     */
    val capabilities: PrinterCapabilities = PrinterCapabilities.of(PrinterModels.generic()),
    /**
     * Filament inlets beyond the two external spools, highest id first. The H3C and the P3C,
     * which change their hotend from a rack, report them; Bambu Studio treats them as external
     * spools of their own (DevMapping.cpp: "hotend-rack virtual trays").
     */
    val rackSpools: List<FilamentTray> = emptyList(),
) {
    val isPrinting: Boolean get() = gcodeState in BUSY_STATES

    val model: PrinterModel get() = capabilities.model

    /** The filament that is being printed with, or null if none is loaded or it is not known. */
    val activeTray: FilamentTray?
        get() {
            val ams = activeAmsId ?: return null
            return tray(ams, activeSlotId ?: 0)
        }

    /** True if the printer is in a state in which a new job can be started. */
    val isReadyForJob: Boolean get() = gcodeState in READY_STATES

    /**
     * True if two extruders print.
     *
     * A status from the printer's reports, and any status that is given capabilities, says what
     * [capabilities] say: [nozzles] only shows what the reports listed last, and a report that
     * only names what changed may list one extruder of two. A copy keeps its capabilities, so a
     * copy with other nozzles needs matching ones too: copy(nozzles = ..., capabilities = ...).
     *
     * A status built by hand without capabilities and without a [statusFormat] (tests, previews)
     * has nothing else to go by and counts the nozzles it lists, also after copy().
     */
    val isDualNozzle: Boolean
        get() = if (statusFormat == StatusFormat.UNKNOWN && capabilities == UNREPORTED_CAPABILITIES) {
            nozzles.size >= 2
        } else {
            capabilities.isDualNozzle
        }

    fun nozzle(id: Int): Nozzle? = nozzles.firstOrNull { it.id == id }

    /**
     * All filament slots that can feed the given nozzle; with one extruder, all of them feed it.
     * How many extruders there are is [isDualNozzle]'s answer.
     */
    fun traysForNozzle(nozzleId: Int): List<FilamentTray> {
        val single = !isDualNozzle
        val fromAms = amsUnits.filter { single || it.nozzleId == nozzleId }.flatMap { it.trays }
        val externalId = if (nozzleId == NOZZLE_LEFT && !single) EXTERNAL_SPOOL_LEFT else EXTERNAL_SPOOL_RIGHT
        return fromAms + externalSpools.filter { it.amsId == externalId }
    }

    fun tray(amsId: Int, slotId: Int): FilamentTray? =
        amsUnits.firstOrNull { it.id == amsId }?.trays?.firstOrNull { it.slotId == slotId }
            ?: externalSpools.firstOrNull { it.amsId == amsId }
            ?: rackSpools.firstOrNull { it.amsId == amsId }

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
     * @param modelHint model code known from elsewhere (discovery, serial number); only used
     *        as long as the printer has not named its model itself
     */
    fun parse(print: JsonObject, version: JsonObject? = null, modelHint: String? = null): PrinterStatus {
        val device = print.obj("device")
        val hms = print.arr("hms").orEmpty().mapNotNull { element ->
            val entry = element.asObject() ?: return@mapNotNull null
            HmsEntry(entry.long("attr") ?: return@mapNotNull null, entry.long("code") ?: return@mapNotNull null)
        }
        val (bed, bedTarget) = packedTemperature(device?.obj("bed")?.obj("info")?.long("temp") ?: device?.long("bed_temp"))
            ?: Pair(print.double("bed_temper")?.toInt(), print.double("bed_target_temper")?.toInt())
        val chamber = packedTemperature(device?.obj("ctc")?.obj("info")?.long("temp"))?.first
            ?: print.double("chamber_temper")?.toInt()

        val funBits = print.str("fun")?.takeIf { it.isNotBlank() }
        // The four bit fields together mark the newer way of reporting (Bambu Studio: "new print data").
        val bitFields = funBits != null && print.str("aux") != null && print.str("cfg") != null && print.str("stat") != null
        val acceptsCommands = when {
            hms.any { it.text == PrinterStatus.HMS_COMMAND_NOT_SIGNED } -> false
            funBits != null -> !hexBit(funBits, 29)
            // Printers without "fun" report the same in bit 4 of "flag3" (community finding).
            print.long("flag3") != null -> (print.long("flag3")!! shr 4) and 1L == 0L
            else -> null
        }

        val modules = version?.arr("module").orEmpty().mapNotNull { it.asObject() }
        val module = modules.firstOrNull { it.str("name") == "ota" }
        val model = PrinterModels.byProductName(module?.str("product_name"))
            ?: modules.firstNotNullOfOrNull { PrinterModels.find(it.str("project_name")) }
            ?: PrinterModels.byCode(modelHint)

        val extruders = device?.obj("extruder")?.arr("info").orEmpty().mapNotNull { it.asObject() }
        val format = when {
            extruders.isNotEmpty() -> StatusFormat.DEVICE_TREE
            print.prim("nozzle_temper") != null || print.prim("gcode_state") != null -> StatusFormat.FLAT
            else -> StatusFormat.UNKNOWN
        }
        val activeNozzle = device?.obj("extruder")?.int("state")?.let { (it shr 4) and 0xF }
        val amsUnits = parseAms(print.obj("ams"), model)
        val virtualSlots = parseVirtualSlots(print)

        // The filament in use: newer printers name it per extruder, older ones in "tray_now".
        val legacyActive = if (extruders.isEmpty()) legacyActiveSlot(print.obj("ams")?.int("tray_now")) else null
        val nozzles = parseNozzles(print, device, extruders, legacyActive)
        val printing = nozzles.firstOrNull { it.id == (activeNozzle ?: NOZZLE_RIGHT) } ?: nozzles.firstOrNull()

        val fans = parseFans(print, device)
        val camera = parseCamera(print.obj("ipcam"), model)
        val gcodeFile = print.str("gcode_file").orEmpty()
        val storageKind = parseStorageKind(device) ?: model.storage

        val rack = when {
            bitFields -> hexBit(funBits, 60) // Bambu Studio: SetSupportNozzleRack
            else -> model.nozzleRack
        }
        // How many extruders print, as Bambu Studio reads it (DevExtruderSystem.cpp, ParseV2_0):
        // bits 0-3 of the extruder state, at most two, and one if the printer has more than two
        // filament inlets of its own (a hotend rack). Nothing else tells it: the single fields of
        // the older form describe one nozzle whatever the printer has (Bambu Studio only reads
        // them for one-nozzle printers), and a report that only names what changed may list one
        // extruder of two. So a known model keeps the number of its table entry until the state
        // says otherwise.
        val reportedExtruders = device?.obj("extruder")?.int("state")?.let { it and 0xF }?.takeIf { it > 0 }
            ?.let { if (virtualSlots.size > 2) 1 else it.coerceAtMost(2) }
        val nozzleCount = when {
            reportedExtruders != null -> reportedExtruders
            model.known -> model.nozzleCount
            nozzles.isNotEmpty() -> nozzles.size
            else -> model.nozzleCount
        }
        val capabilities = PrinterCapabilities(
            model = model,
            nozzleCount = nozzleCount,
            nozzleRack = rack,
            storage = storageKind,
            camera = camera.kind,
            amsMappingVersion = if (format == StatusFormat.DEVICE_TREE || amsUnits.any { it.kind >= AmsUnit.KIND_AMS_2_PRO }) 2 else model.amsMappingVersion,
            bedLeveling = when {
                model.known -> model.bedLeveling
                format == StatusFormat.FLAT -> CalibrationChoice.ON_OFF
                else -> model.bedLeveling
            },
            flowCalibration = when {
                // Never offered for the P1 series, whatever the printer reports (Bambu Studio).
                model.series == PrinterSeries.P1 -> CalibrationChoice.NONE
                flowCalibrationReported(print, bitFields) == false -> CalibrationChoice.NONE
                model.known -> model.flowCalibration
                format == StatusFormat.FLAT -> CalibrationChoice.ON_OFF
                else -> model.flowCalibration
            },
            nozzleOffsetCalibration = if (model.known) model.nozzleOffsetCalibration else nozzleCount >= 2 || rack,
            urlStyle = model.urlStyle,
            amsKinds = amsUnits.associate { it.id to it.kind },
        )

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
            // Printers without a chamber sensor report a fixed number.
            chamberTemperature = if (model.chamberSensor) chamber else null,
            nozzles = nozzles,
            activeNozzleId = activeNozzle,
            amsUnits = amsUnits,
            externalSpools = virtualSlots.filter { it.amsId == EXTERNAL_SPOOL_RIGHT || it.amsId == EXTERNAL_SPOOL_LEFT },
            storage = parseStorage(print),
            acceptsLanCommands = acceptsCommands,
            firmware = module?.str("sw_ver").orEmpty(),
            productName = module?.str("product_name").orEmpty(),
            wifiSignal = print.str("wifi_signal").orEmpty(),
            printType = print.str("print_type").orEmpty(),
            partFanPercent = fans.part,
            auxFanPercent = if (model.auxFan) fans.aux else null,
            chamberFanPercent = if (model.chamberFan) fans.chamber else null,
            activeAmsId = printing?.loadedAmsId,
            activeSlotId = printing?.loadedSlotId,
            camera = camera,
            chamberLight = parseChamberLight(print, bitFields),
            speedLevel = print.int("spd_lvl") ?: if (bitFields) hexBits(print.str("cfg"), 8, 3) else 0,
            gcodeFile = gcodeFile,
            plateIndex = print.int("plate_idx")?.takeIf { it > 0 } ?: plateOfFile(gcodeFile),
            plateCount = print.int("plate_cnt")?.takeIf { it > 0 },
            statusFormat = format,
            capabilities = capabilities,
            rackSpools = virtualSlots.filter { it.amsId != EXTERNAL_SPOOL_RIGHT && it.amsId != EXTERNAL_SPOOL_LEFT },
        )
    }

    /**
     * Whether the printer says that it can calibrate the flow dynamics before a print, null if
     * the report does not tell. Bambu Studio offers the step where this is true: bit 7 of "fun"
     * in the newer form of the report, else bit 16 of "home_flag" (DeviceManager.cpp,
     * parse_new_info and parse_home_flag; the newer form is read last and wins).
     */
    private fun flowCalibrationReported(print: JsonObject, bitFields: Boolean): Boolean? {
        if (bitFields) return hexBit(print.str("fun"), 7)
        val homeFlag = print.long("home_flag") ?: return null
        return ((homeFlag and 0xFFFFFFFFL) shr 16) and 1L == 1L
    }

    /** Temperatures of the newer printers: low 16 bits = current, high 16 bits = target (°C). */
    private fun packedTemperature(value: Long?): Pair<Int, Int>? {
        if (value == null) return null
        return Pair((value and 0xFFFF).toInt(), ((value shr 16) and 0xFFFF).toInt())
    }

    /**
     * "tray_now" of the older printers: 255 nothing, 254 external spool, 128.. an AMS HT unit,
     * otherwise unit * 4 + slot.
     */
    private fun legacyActiveSlot(trayNow: Int?): Pair<Int, Int>? = when {
        trayNow == null || trayNow < 0 || trayNow == 255 -> null
        // The only external spool of these printers is the right one in this module.
        trayNow == 254 -> Pair(EXTERNAL_SPOOL_RIGHT, 0)
        trayNow >= 128 -> Pair(trayNow, 0)
        else -> Pair(trayNow shr 2, trayNow and 3)
    }

    private fun parseNozzles(
        print: JsonObject,
        device: JsonObject?,
        extruders: List<JsonObject>,
        legacyActive: Pair<Int, Int>?,
    ): List<Nozzle> {
        val nozzleInfos = device?.obj("nozzle")?.arr("info").orEmpty().mapNotNull { it.asObject() }

        if (extruders.isEmpty()) {
            // older single nozzle report
            val diameter = print.double("nozzle_diameter")
            val temperature = print.double("nozzle_temper")?.toInt()
            if (diameter == null && temperature == null) return emptyList()
            val typeCode = print.str("nozzle_type").orEmpty()
            return listOf(
                Nozzle(
                    id = NOZZLE_RIGHT,
                    diameter = diameter,
                    typeCode = typeCode,
                    flowType = flowType(typeCode),
                    temperature = temperature,
                    targetTemperature = print.double("nozzle_target_temper")?.toInt(),
                    loadedAmsId = legacyActive?.first,
                    loadedSlotId = legacyActive?.second,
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

    private fun parseAms(ams: JsonObject?, model: PrinterModel): List<AmsUnit> {
        if (ams == null) return emptyList()
        val existBits = ams.str("tray_exist_bits")
        return ams.arr("ams").orEmpty().mapNotNull { element ->
            val unit = element.asObject() ?: return@mapNotNull null
            val id = unit.int("id") ?: return@mapNotNull null
            val info = unit.str("info")
            val kind = when {
                info != null -> hexBits(info, 0, 4)
                // Older firmware does not say what the unit is.
                id >= 128 -> AmsUnit.KIND_AMS_HT
                model.series == PrinterSeries.A1 -> AmsUnit.KIND_AMS_LITE
                else -> AmsUnit.KIND_UNKNOWN
            }
            val nozzle = if (info != null) hexBits(info, 8, 4).takeIf { it == NOZZLE_RIGHT || it == NOZZLE_LEFT } else NOZZLE_RIGHT
            // Where the unit's place in the bit field is not certain, the slot's own data decides.
            val bitsApply = existBits != null && (info != null || id < 4)
            val trays = unit.arr("tray").orEmpty().mapNotNull { trayElement ->
                val tray = trayElement.asObject() ?: return@mapNotNull null
                val slot = tray.int("id") ?: return@mapNotNull null
                parseTray(tray, id, slot, exists = if (bitsApply) hexBit(existBits, AmsUnit.trayBit(id, slot, kind)) else true)
            }
            AmsUnit(id = id, kind = kind, nozzleId = nozzle, humidityLevel = unit.int("humidity"), trays = trays)
        }.sortedBy { it.id }
    }

    /** The filament inlets that are not AMS slots ("virtual slots"), highest id first. */
    private fun parseVirtualSlots(print: JsonObject): List<FilamentTray> {
        val slots = print.arr("vir_slot").orEmpty().mapNotNull { it.asObject() }
        if (slots.isNotEmpty()) {
            return slots.mapNotNull { tray ->
                val id = tray.int("id") ?: return@mapNotNull null
                if (id < EXTERNAL_SPOOL_FIRST || id > EXTERNAL_SPOOL_RIGHT) return@mapNotNull null
                parseTray(tray, id, 0, exists = true)
            }.sortedByDescending { it.amsId }
        }
        // Older printers have one external spool. They call it 254, but a print job has to
        // name it 255 like the right spool of the newer ones.
        val single = print.obj("vt_tray") ?: return emptyList()
        return listOf(parseTray(single, EXTERNAL_SPOOL_RIGHT, 0, exists = true))
    }

    private fun parseTray(tray: JsonObject, amsId: Int, slotId: Int, exists: Boolean): FilamentTray {
        val type = tray.str("tray_type").orEmpty()
        val rgba = tray.str("tray_color").orEmpty()
        val color = if (rgba.length >= 6 && rgba.take(6).all { Character.digit(it, 16) >= 0 }) "#" + rgba.take(6).uppercase() else null
        // Bit 0 of "state" (where reported): there is a spool in the slot.
        val state = tray.int("state")
        val spool = state == null || amsId >= EXTERNAL_SPOOL_FIRST || state and 1 == 1
        return FilamentTray(
            amsId = amsId,
            slotId = slotId,
            loaded = exists && spool && type.isNotEmpty(),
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

    /** Some printers list their storage devices; the name tells a USB stick from a memory card. */
    private fun parseStorageKind(device: JsonObject?): StorageKind? {
        val names = device?.arr("storage").orEmpty().mapNotNull { it.asObject()?.str("name")?.lowercase() }
        return when {
            names.any { it.contains("usb") } -> StorageKind.USB
            names.any { it.contains("sd") } -> StorageKind.SD_CARD
            else -> null
        }
    }

    private class Fans(val part: Int?, val aux: Int?, val chamber: Int?)

    /**
     * Fan speeds as Bambu Studio reads them (DevFan.cpp): from the air duct parts where the
     * printer has them, else from "fan_gear" (one byte per fan, 0..255), else from the single
     * fields with steps 0..15.
     */
    private fun parseFans(print: JsonObject, device: JsonObject?): Fans {
        val parts = device?.obj("airduct")?.arr("parts").orEmpty().mapNotNull { it.asObject() }
        if (parts.isNotEmpty()) {
            // id: bits 0-3 kind of part (0 = fan), bits 4-11 number of the fan; state: percent
            fun fan(number: Int): Int? = parts.firstOrNull { part ->
                val id = part.int("id") ?: return@firstOrNull false
                id and 0xF == 0 && (id shr 4) and 0xFF == number
            }?.int("state")?.let { (it and 0xFF).coerceIn(0, 100) }
            return Fans(part = fan(1), aux = fan(2), chamber = fan(3))
        }
        val gear = print.long("fan_gear")
        if (gear != null) {
            fun byte(shift: Int): Int = Math.round(((gear shr shift) and 0xFF) * 100 / 255.0).toInt()
            return Fans(part = byte(0), aux = byte(8), chamber = byte(16))
        }
        fun step(key: String): Int? = print.int(key)?.let { ((it.coerceIn(0, 15) * 2) / 3) * 10 }
        return Fans(part = step("cooling_fan_speed"), aux = step("big_fan1_speed"), chamber = step("big_fan2_speed"))
    }

    /**
     * The camera as Bambu Studio decides it (DeviceManager.cpp, "ipcam"): the reported RTSP
     * address wins ("disable": switched off on the printer, empty: none), a printer that reports
     * no address uses what its model description says.
     */
    private fun parseCamera(ipcam: JsonObject?, model: PrinterModel): CameraInfo {
        if (ipcam == null) return CameraInfo(kind = model.camera)
        val url = ipcam.str("rtsp_url")?.trim()
        val local = ipcam.obj("liveview")?.str("local")?.lowercase()
        val kind = when {
            url != null && url.isEmpty() -> CameraKind.NONE
            url != null && url.startsWith("rtsps", ignoreCase = true) -> CameraKind.RTSPS
            url != null && url.startsWith("rtsp", ignoreCase = true) -> CameraKind.RTSP
            // "disable", or an address that this module cannot read: the model tells the kind
            url != null -> if (model.camera == CameraKind.UNKNOWN || model.camera == CameraKind.NONE) CameraKind.RTSPS else model.camera
            local == "local" -> CameraKind.JPEG_STREAM
            local == "rtsps" -> CameraKind.RTSPS
            local == "rtsp" -> CameraKind.RTSP
            local == "none" -> CameraKind.NONE
            else -> model.camera
        }
        return CameraInfo(
            present = ipcam.str("ipcam_dev")?.let { it == "1" },
            kind = kind,
            rtspUrl = CameraInfo.withoutCredentials(url.orEmpty()),
            liveViewDisabled = url == "disable" || local == "disabled",
            resolution = ipcam.str("resolution").orEmpty(),
        )
    }

    private fun parseChamberLight(print: JsonObject, bitFields: Boolean): Boolean? {
        val lights = print.arr("lights_report").orEmpty().mapNotNull { it.asObject() }
        val mode = lights.firstOrNull { it.str("node") == "chamber_light" }?.str("mode")?.lowercase()
        return when {
            mode == "on" || mode == "flashing" -> true
            mode == "off" -> false
            bitFields -> hexBit(print.str("cfg"), 7) // Bambu Studio: SetChamberLight
            else -> null
        }
    }

    /** The plate number in a name such as "/data/Metadata/plate_3.gcode". */
    internal fun plateOfFile(gcodeFile: String): Int? =
        Regex("""plate_(\d{1,4})\.gcode$""").find(gcodeFile)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
}
