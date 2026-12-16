package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where a project filament is taken from: an AMS slot or an external spool. */
data class FilamentSource(val amsId: Int, val slotId: Int) {
    val isExternal: Boolean get() = amsId == EXTERNAL_SPOOL_LEFT || amsId == EXTERNAL_SPOOL_RIGHT
}

/** Setting of an optional calibration step before the print. */
enum class Calibration(val wireValue: Int) { OFF(0), ON(1), AUTO(2) }

data class PrintOptions(
    val bedLeveling: Calibration = Calibration.AUTO,
    val flowCalibration: Calibration = Calibration.AUTO,
    val nozzleOffsetCalibration: Calibration = Calibration.AUTO,
    val timelapse: Boolean = false,
)

/** A filament of the sliced file that needs a spool on the printer. */
data class JobFilament(
    /** 0-based index in the project's filament list. */
    val index: Int,
    /** Material, e.g. "PLA". */
    val type: String,
    /** "#RRGGBB". */
    val color: String,
    /** Filament id of the preset, e.g. "GFA00". */
    val filamentId: String,
    /** Printer-side nozzle that prints it: [NOZZLE_RIGHT] or [NOZZLE_LEFT]. */
    val nozzleId: Int,
)

object PrintJob {
    /** How the uploaded file is referenced in the start command. */
    enum class UrlStyle {
        /** "ftp://name" */
        HOST_STYLE,

        /** "ftp:///name" */
        PATH_STYLE,

        /**
         * "file:///sdcard/name": the place of the memory card in the printer's own file system.
         * One community sender uses this form for the X1, P1 and A1 series.
         */
        SD_CARD_FILE,
    }

    /** The address of a file in the root of the printer's storage, for the start command. */
    fun fileUrl(fileName: String, style: UrlStyle): String = when (style) {
        UrlStyle.HOST_STYLE -> "ftp://$fileName"
        UrlStyle.PATH_STYLE -> "ftp:///$fileName"
        UrlStyle.SD_CARD_FILE -> "file:///sdcard/$fileName"
    }

    /** Where to upload a print file so that [fileUrl] finds it. */
    fun uploadPath(fileName: String, model: PrinterModel): String = model.uploadDirectory.trimEnd('/') + "/" + fileName

    /**
     * Turns a model name into a file name that is safe for the printer: no directory parts, no
     * spaces or special characters (the printer parses the name as part of a URL), limited length.
     */
    fun remoteFileName(displayName: String): String {
        var base = displayName.substringAfterLast('/').substringAfterLast('\\').trim()
        for (suffix in listOf(".gcode.3mf", ".3mf", ".stl", ".step", ".stp", ".obj")) {
            if (base.lowercase().endsWith(suffix)) {
                base = base.dropLast(suffix.length)
                break
            }
        }
        val safe = StringBuilder()
        for (c in base) {
            when {
                c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' -> safe.append(c)
                c == 'ä' -> safe.append("ae")
                c == 'ö' -> safe.append("oe")
                c == 'ü' -> safe.append("ue")
                c == 'Ä' -> safe.append("Ae")
                c == 'Ö' -> safe.append("Oe")
                c == 'Ü' -> safe.append("Ue")
                c == 'ß' -> safe.append("ss")
                else -> if (safe.isNotEmpty() && safe.last() != '_') safe.append('_')
            }
        }
        val name = safe.toString().trim('_', '.').take(60).ifEmpty { "print" }
        return "$name.gcode.3mf"
    }

    /**
     * Builds the command that starts printing an uploaded .gcode.3mf file.
     *
     * @param fileName name of the file in the root of the printer's storage
     * @param plateIndex 1-based plate number inside the file
     * @param filamentCount number of filaments of the project (used or not)
     * @param sources the spool for each used filament, by 0-based filament index
     * @param jobId unique number for this job; echoed by the printer
     */
    fun startCommand(
        sequenceId: String,
        fileName: String,
        plateIndex: Int,
        filamentCount: Int,
        sources: Map<Int, FilamentSource>,
        options: PrintOptions,
        dualNozzle: Boolean,
        jobId: String,
        urlStyle: UrlStyle = UrlStyle.HOST_STYLE,
    ): JsonObject = buildStartCommand(
        sequenceId = sequenceId,
        fileName = fileName,
        plateIndex = plateIndex,
        filamentCount = filamentCount,
        sources = sources,
        bedLeveling = options.bedLeveling,
        flowCalibration = options.flowCalibration,
        nozzleOffsetCalibration = if (dualNozzle) options.nozzleOffsetCalibration else Calibration.OFF,
        timelapse = options.timelapse,
        jobId = jobId,
        url = fileUrl(fileName, urlStyle),
        amsKinds = emptyMap(),
    )

    /**
     * Builds the start command for any printer: what differs between the families is taken from
     * [printer], i.e. from the model table and from what the printer reported about itself.
     *
     * @param plateIndex 1-based plate number inside the file
     * @param printer see [PrinterStatus.capabilities]; [PrinterCapabilities.of] before a status exists
     * @param nozzleMapping the printer's table from [PrinterSession.requestNozzleMapping]
     *        ([NozzleMappingResult.Mapped.mapping]), or null. Like Bambu Studio, it is only sent
     *        to a printer with a hotend rack, only if it is not empty, and with at most 32
     *        entries (SelectMachine.cpp); otherwise the command is the same as without it.
     */
    fun startCommand(
        sequenceId: String,
        fileName: String,
        filamentCount: Int,
        sources: Map<Int, FilamentSource>,
        options: PrintOptions,
        printer: PrinterCapabilities,
        jobId: String,
        plateIndex: Int = 1,
        nozzleMapping: List<Int>? = null,
    ): JsonObject {
        // A printer with one nozzle has one external spool, and a job has to call it 255 even
        // though these printers report it as 254 (community finding: with 254 the firmware takes
        // the first AMS slot or fails with "Failed to get AMS mapping table"). Printers with a
        // hotend rack are different: they have one inlet per hotend.
        val fixed = if (printer.isDualNozzle || printer.nozzleRack) {
            sources
        } else {
            sources.mapValues { (_, source) -> if (source.amsId == EXTERNAL_SPOOL_LEFT) FilamentSource(EXTERNAL_SPOOL_RIGHT, 0) else source }
        }
        return buildStartCommand(
            sequenceId = sequenceId,
            fileName = fileName,
            plateIndex = plateIndex.coerceAtLeast(1),
            filamentCount = filamentCount,
            sources = fixed,
            bedLeveling = allowed(options.bedLeveling, printer.bedLeveling),
            flowCalibration = allowed(options.flowCalibration, printer.flowCalibration),
            // Bambu Studio offers this step where the printer description has
            // "support_nozzle_offset_calibration": two nozzles, or a hotend rack. Everywhere else
            // the field is sent as 0 (community senders do the same on every model).
            nozzleOffsetCalibration = if (printer.nozzleOffsetCalibration) options.nozzleOffsetCalibration else Calibration.OFF,
            timelapse = options.timelapse,
            jobId = jobId,
            url = fileUrl(fileName, printer.urlStyle),
            amsKinds = printer.amsKinds,
            nozzleMapping = if (printer.nozzleRack && !nozzleMapping.isNullOrEmpty()) nozzleMapping.take(NozzleMapping.MAX_FILAMENTS) else null,
        )
    }

    /**
     * What to send for a calibration step on a printer with the given choices (Bambu Studio,
     * SelectMachine.cpp: "support_bed_leveling" 1 offers on/off, 2 adds "auto"; the flow
     * calibration likewise). A printer that cannot decide by itself gets the step switched on
     * when "auto" is wanted; a printer without the step gets "off".
     */
    internal fun allowed(wanted: Calibration, choice: CalibrationChoice): Calibration = when (choice) {
        CalibrationChoice.NONE -> Calibration.OFF
        CalibrationChoice.ON_OFF -> if (wanted == Calibration.OFF) Calibration.OFF else Calibration.ON
        CalibrationChoice.ON_OFF_AUTO -> wanted
    }

    /**
     * Number of an AMS slot in the flat "ams_mapping", as Bambu Studio counts them
     * (DevMapping.cpp, _parse_tray_info): the AMS HT by its unit id, the AMS lite of the A2L
     * from 24, the AMS of the H3C from 28 and of the P3C from 37, all others unit * 4 + slot.
     * (One community sender uses the plain slot number 0..3 for the A2L instead; the printer
     * also gets the exact slot in "ams_mapping2".)
     */
    internal fun mappingTrayId(amsId: Int, slotId: Int, kind: Int): Int = when {
        kind == AmsUnit.KIND_AMS_LITE_A2 -> 24 + slotId
        kind == AmsUnit.KIND_AMS_3H -> 28 + slotId
        kind == AmsUnit.KIND_AMS_3P -> 37 + slotId
        amsId >= 128 -> amsId + slotId // AMS HT: one slot per unit
        else -> amsId * 4 + slotId
    }

    private fun buildStartCommand(
        sequenceId: String,
        fileName: String,
        plateIndex: Int,
        filamentCount: Int,
        sources: Map<Int, FilamentSource>,
        bedLeveling: Calibration,
        flowCalibration: Calibration,
        nozzleOffsetCalibration: Calibration,
        timelapse: Boolean,
        jobId: String,
        url: String,
        amsKinds: Map<Int, Int>,
        nozzleMapping: List<Int>? = null,
    ): JsonObject {
        // One entry per filament of the project. Bambu Studio sends both lists to every printer
        // (SelectMachine.cpp, get_ams_mapping_result): the flat one with -1 for "not used" and
        // for the external spools, the detailed one with 255/255 for "not used".
        val count = filamentCount.coerceIn(0, 32)
        val flat = ArrayList<JsonPrimitive>(count)
        val detailed = ArrayList<JsonObject>(count)
        for (i in 0 until count) {
            val source = sources[i]
            when {
                source == null -> {
                    flat.add(JsonPrimitive(-1))
                    detailed.add(sourceObject(255, 255))
                }
                source.isExternal -> {
                    flat.add(JsonPrimitive(-1))
                    detailed.add(sourceObject(source.amsId, 0))
                }
                else -> {
                    flat.add(JsonPrimitive(mappingTrayId(source.amsId, source.slotId, amsKinds[source.amsId] ?: AmsUnit.KIND_UNKNOWN)))
                    detailed.add(sourceObject(source.amsId, source.slotId))
                }
            }
        }
        // True as soon as one filament comes from an AMS (Bambu Studio, SelectMachine.cpp). A
        // printer without AMS refuses a job that says true (community finding), which cannot
        // happen here: without AMS there is no AMS slot to choose.
        val useAms = sources.values.any { !it.isExternal }
        val print = buildJsonObject {
            put("sequence_id", sequenceId)
            put("command", "project_file")
            // The plate to print: the name of its G-code inside the file.
            put("param", "Metadata/plate_$plateIndex.gcode")
            put("url", url)
            put("file", fileName)
            put("md5", "")
            put("bed_type", "auto")
            put("timelapse", timelapse)
            // Older firmware reads the two switches, newer firmware the two numbers
            // (0 off, 1 on, 2 automatic); Bambu Studio sends all four to every printer.
            put("bed_leveling", bedLeveling == Calibration.ON)
            put("auto_bed_leveling", bedLeveling.wireValue)
            put("flow_cali", flowCalibration == Calibration.ON)
            put("extrude_cali_flag", flowCalibration.wireValue)
            put("extrude_cali_manual_mode", 0)
            put("nozzle_offset_cali", nozzleOffsetCalibration.wireValue)
            put("vibration_cali", false)
            put("layer_inspect", true)
            put("use_ams", useAms)
            put("subtask_name", fileName.removeSuffix(".gcode.3mf").removeSuffix(".3mf"))
            put("profile_id", "0")
            put("project_id", jobId)
            put("subtask_id", jobId)
            put("task_id", jobId)
            put("ams_mapping", JsonArray(flat))
            put("ams_mapping2", JsonArray(detailed))
            // Bambu Studio hands the table to its closed network plugin, which writes the
            // command; community captures show it as this list. Where in the command it
            // stands is not known; JSON readers do not care.
            if (nozzleMapping != null) put("nozzle_mapping", JsonArray(nozzleMapping.map { JsonPrimitive(it) }))
        }
        return buildJsonObject { put("print", print) }
    }

    /**
     * Where the print file of a job may be found on the printer's file server. The printer only
     * reports the name of the job ("subtask_name") and of the G-code it runs ("gcode_file"), not
     * the path of the file. Several of these places can hold a file of that name (an older job
     * of the same name, say): [PrinterSession.fetchPrintFile] decides between them.
     *
     * Names (community senders agree on these): the job name itself if it already ends in
     * ".3mf", else with ".gcode.3mf" and ".3mf" added; the same for the last part of
     * "gcode_file", unless that is the G-code inside the file ("plate_1.gcode"). A name with
     * spaces is also tried with "_", which is what slicers send instead.
     *
     * Directories: the root, where this app and other senders upload to; "/cache", where the
     * printers keep jobs that were sent by other means (seen on X1 and H2D); then "/model",
     * "/data" and "/data/Metadata", where one community project has also found print files.
     */
    fun printFileCandidates(jobName: String, gcodeFile: String): List<String> {
        val names = LinkedHashSet<String>()

        fun add(raw: String) {
            val name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            // The names come from the printer and become part of an FTP command.
            if (name.isEmpty() || name == "." || name == ".." || name.length > 200 || name.any { it.isISOControl() }) return
            val lower = name.lowercase()
            when {
                lower.endsWith(".3mf") -> names.add(name)
                lower.endsWith(".gcode") -> {
                    names.add(name.dropLast(".gcode".length) + ".gcode.3mf")
                    names.add(name.dropLast(".gcode".length) + ".3mf")
                }
                else -> {
                    names.add("$name.gcode.3mf")
                    names.add("$name.3mf")
                }
            }
        }
        add(jobName)
        if (!Regex("""plate_\d+\.gcode""").matches(gcodeFile.substringAfterLast('/'))) add(gcodeFile)
        for (name in names.toList()) if (' ' in name) names.add(name.replace(' ', '_'))

        val paths = ArrayList<String>()
        for (directory in PRINT_FILE_DIRECTORIES) for (name in names) paths.add(directory + name)
        return paths
    }

    private val PRINT_FILE_DIRECTORIES = listOf("/", "/cache/", "/model/", "/data/", "/data/Metadata/")

    private fun sourceObject(amsId: Int, slotId: Int): JsonObject = buildJsonObject {
        put("ams_id", amsId)
        put("slot_id", slotId)
    }

    /** A fresh job number: positive, fits into 31 bits, never "0". */
    fun newJobId(nowMillis: Long = System.currentTimeMillis()): String = (nowMillis % 2_147_483_647L).coerceAtLeast(1).toString()

    /**
     * Proposes a spool for every filament of the job: same material, on the nozzle the
     * filament was sliced for, with the closest colour. Filaments without a suitable spool
     * are missing from the result.
     */
    fun suggestSources(filaments: List<JobFilament>, status: PrinterStatus): Map<Int, FilamentSource> {
        val result = LinkedHashMap<Int, FilamentSource>()
        val used = HashSet<FilamentSource>()
        for (filament in filaments) {
            val candidates = status.traysForNozzle(filament.nozzleId).filter { it.loaded && sameMaterial(it.type, filament.type) }
            val best = candidates.minByOrNull { tray ->
                var score = colorDistance(tray.color, filament.color)
                if (tray.filamentId.isNotEmpty() && tray.filamentId == filament.filamentId) score -= 20.0
                if (FilamentSource(tray.amsId, tray.slotId) in used) score += 1000.0
                score
            } ?: continue
            val source = FilamentSource(best.amsId, best.slotId)
            result[filament.index] = source
            used.add(source)
        }
        return result
    }

    /** "PLA" matches "PLA", but also e.g. "PLA-S" (support for PLA) is told apart from plain "PLA". */
    fun sameMaterial(trayType: String, jobType: String): Boolean = trayType.trim().equals(jobType.trim(), ignoreCase = true)

    /** Distance between two "#RRGGBB" colours, 0 (same) .. about 441 (black vs. white). */
    fun colorDistance(a: String?, b: String?): Double {
        val ca = parseColor(a) ?: return 300.0
        val cb = parseColor(b) ?: return 300.0
        val dr = (ca shr 16 and 0xFF) - (cb shr 16 and 0xFF)
        val dg = (ca shr 8 and 0xFF) - (cb shr 8 and 0xFF)
        val db = (ca and 0xFF) - (cb and 0xFF)
        return Math.sqrt((dr * dr + dg * dg + db * db).toDouble())
    }

    private fun parseColor(text: String?): Int? {
        val hex = text?.trim()?.removePrefix("#") ?: return null
        if (hex.length < 6) return null
        return hex.take(6).toIntOrNull(16)
    }
}
