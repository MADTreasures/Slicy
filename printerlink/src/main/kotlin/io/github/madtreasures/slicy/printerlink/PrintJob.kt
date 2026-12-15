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
    }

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
    ): JsonObject {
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
                source.amsId >= 128 -> { // AMS HT: one slot per unit
                    flat.add(JsonPrimitive(source.amsId + source.slotId))
                    detailed.add(sourceObject(source.amsId, source.slotId))
                }
                else -> {
                    flat.add(JsonPrimitive(source.amsId * 4 + source.slotId))
                    detailed.add(sourceObject(source.amsId, source.slotId))
                }
            }
        }
        val useAms = sources.values.any { !it.isExternal }
        val url = when (urlStyle) {
            UrlStyle.HOST_STYLE -> "ftp://$fileName"
            UrlStyle.PATH_STYLE -> "ftp:///$fileName"
        }
        val print = buildJsonObject {
            put("sequence_id", sequenceId)
            put("command", "project_file")
            put("param", "Metadata/plate_$plateIndex.gcode")
            put("url", url)
            put("file", fileName)
            put("md5", "")
            put("bed_type", "auto")
            put("timelapse", options.timelapse)
            put("bed_leveling", options.bedLeveling == Calibration.ON)
            put("auto_bed_leveling", options.bedLeveling.wireValue)
            put("flow_cali", options.flowCalibration == Calibration.ON)
            put("extrude_cali_flag", options.flowCalibration.wireValue)
            put("extrude_cali_manual_mode", 0)
            put("nozzle_offset_cali", if (dualNozzle) options.nozzleOffsetCalibration.wireValue else 0)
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
        }
        return buildJsonObject { put("print", print) }
    }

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
