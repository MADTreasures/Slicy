package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.NozzleGrouping
import io.github.madtreasures.slicy.engine.SliceNozzle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** How a job went, as far as the app saw it. */
enum class JobOutcome {
    /** started on the printer; the printer has not been seen working on it yet */
    SENT,

    /** the printer was seen preparing or printing it */
    PRINTING,

    FINISHED,

    /** the printer ended it with an error */
    FAILED,

    /** stopped before its end, from the app or at the printer */
    CANCELLED,

    /** the app did not see how it ended: it was not connected then, or the printer had moved on */
    UNKNOWN,
    ;

    /** The printer may still be working on it: what it reports can change the outcome. */
    val open: Boolean get() = this == SENT || this == PRINTING
}

/** The printer a job was sent to, as it was set up then. */
data class JobPrinter(
    /** the id of the printer in the app's list; it may have been removed since */
    val id: String,
    val name: String,
    /** the model id the printer was set up with ("" if it was not known) */
    val model: String,
    val serial: String,
)

/** A filament that a job uses: what it takes to give it a spool again. */
data class JobFilamentUse(
    /** 0-based index into the filaments of the project */
    val index: Int,
    val preset: String,
    val type: String,
    /** the filament's id as the printer knows it ("GFA00"), or "" */
    val id: String,
    /** "#RRGGBB" */
    val color: String,
    /** the slicer's number of the nozzle that prints it (1 = left, 2 = right) */
    val extruder: Int,
    val usedGrams: Double,
    val usedMeters: Double,
)

/** What the slicer estimated for a job, and what the print file was made for. */
data class JobEstimate(
    val timeSeconds: Long = 0,
    val weightGrams: Double = 0.0,
    val lengthMeters: Double = 0.0,
    val layers: Int = 0,
    /** mm */
    val height: Double = 0.0,
    val filaments: List<JobFilamentUse> = emptyList(),
    /** how many filaments the project had; the printer is told so when the job starts */
    val filamentCount: Int = 0,
    /** the printer model the print file was sliced for ("" if not known) */
    val printerModelId: String = "",
    /** its name ("Bambu Lab H2D"), for the screen */
    val printerModelName: String = "",
    /** mm */
    val nozzleDiameter: Double = 0.0,
    /** bytes */
    val fileSize: Long = 0,
    /** The plate's logical nozzles. A rack printer maps these to its current hotends again on each reprint. */
    val nozzleGrouping: NozzleGrouping? = null,
)

/** One job that was sent to a printer and started there. */
data class JobRecord(
    /** also the name of the job's folder; sorts by the time it was sent */
    val id: String,
    /** the name of the job as the app shows it */
    val name: String,
    /** milliseconds since 1970 */
    val sentAt: Long,
    val printer: JobPrinter,
    /** the plate of the print file that was started (counted from 1) */
    val plate: Int,
    val estimate: JobEstimate,
    /** the name of the print file on the printer's storage ("Teil.gcode.3mf") */
    val fileName: String,
    /** the number the job was started under; printers that echo it report it as the id of their job */
    val jobId: String,
    val outcome: JobOutcome = JobOutcome.SENT,
    /** when the app saw the [outcome], milliseconds since 1970 */
    val outcomeAt: Long = sentAt,
    /** when the app told the printer to stop it, milliseconds since 1970; 0 if it never did */
    val stopRequestedAt: Long = 0,
    /** the printer reported the job by its [jobId]: it echoes the numbers of its jobs, and another number is another job */
    val idSeen: Boolean = false,
    /** the printer said that the job was cancelled (it says so only for a few seconds) */
    val cancelSeen: Boolean = false,
    /** the size of the job's snapshot as it was written; 0 if it has none or the size is not known */
    val snapshotBytes: Long = 0,
    /** Size at write time of each other plate's snapshot, by 1-based plate number. */
    val otherSnapshotBytes: Map<Int, Long> = emptyMap(),
    /** A terminal print_error takes precedence over a later cancellation echo. */
    val failureCode: Long = 0,
    /** Cancellation messages already present during printing, one bit per known HMS code. */
    val busyCancelMessages: Int = 0,
    /** A cancellation still in print_error from the start of preparation. */
    val preparationCancel: Long = 0,
    /** Unknown solely because the estimate elapsed, without a report of the job's end. */
    val expired: Boolean = false,
) {
    /** The name of the job as the printer reports it ("subtask_name"): the file name without its ending. */
    val printerJobName: String get() = fileName.removeSuffix(PRINT_FILE_ENDING)

    fun toJson(): String = JsonObject(
        mapOf(
            "format" to JsonPrimitive(FORMAT),
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive(name),
            "sent_at" to JsonPrimitive(sentAt),
            "printer" to JsonObject(
                mapOf(
                    "id" to JsonPrimitive(printer.id),
                    "name" to JsonPrimitive(printer.name),
                    "model" to JsonPrimitive(printer.model),
                    "serial" to JsonPrimitive(printer.serial),
                ),
            ),
            "plate" to JsonPrimitive(plate),
            "estimate" to JsonObject(
                mapOf(
                    "time_s" to JsonPrimitive(estimate.timeSeconds),
                    "weight_g" to JsonPrimitive(finite(estimate.weightGrams)),
                    "length_m" to JsonPrimitive(finite(estimate.lengthMeters)),
                    "layers" to JsonPrimitive(estimate.layers),
                    "height_mm" to JsonPrimitive(finite(estimate.height)),
                    "filament_count" to JsonPrimitive(estimate.filamentCount),
                    "printer_model_id" to JsonPrimitive(estimate.printerModelId),
                    "printer_model_name" to JsonPrimitive(estimate.printerModelName),
                    "nozzle_mm" to JsonPrimitive(finite(estimate.nozzleDiameter)),
                    "file_size" to JsonPrimitive(estimate.fileSize),
                    "nozzle_grouping" to (estimate.nozzleGrouping?.toJson() ?: JsonNull),
                    "filaments" to JsonArray(
                        estimate.filaments.map {
                            JsonObject(
                                mapOf(
                                    "index" to JsonPrimitive(it.index),
                                    "preset" to JsonPrimitive(it.preset),
                                    "type" to JsonPrimitive(it.type),
                                    "id" to JsonPrimitive(it.id),
                                    "color" to JsonPrimitive(it.color),
                                    "extruder" to JsonPrimitive(it.extruder),
                                    "used_g" to JsonPrimitive(finite(it.usedGrams)),
                                    "used_m" to JsonPrimitive(finite(it.usedMeters)),
                                ),
                            )
                        },
                    ),
                ),
            ),
            "file_name" to JsonPrimitive(fileName),
            "job_id" to JsonPrimitive(jobId),
            "outcome" to JsonPrimitive(outcome.name),
            "outcome_at" to JsonPrimitive(outcomeAt),
            "stop_requested_at" to JsonPrimitive(stopRequestedAt),
            "id_seen" to JsonPrimitive(idSeen),
            "cancel_seen" to JsonPrimitive(cancelSeen),
            "failure_code" to JsonPrimitive(failureCode),
            "busy_cancel_messages" to JsonPrimitive(busyCancelMessages),
            "preparation_cancel" to JsonPrimitive(preparationCancel),
            "expired" to JsonPrimitive(expired),
            "snapshot_bytes" to JsonPrimitive(snapshotBytes),
            "other_snapshot_bytes" to buildJsonObject {
                for ((plate, bytes) in otherSnapshotBytes) put(plate.toString(), bytes)
            },
        ),
    ).toString()

    companion object {
        /** The version of the record's file; a record of a later version is not read. */
        const val FORMAT = 1

        const val PRINT_FILE_ENDING = ".gcode.3mf"

        /** Longest text that is taken over from a record: a record is small, a broken one may not be. */
        private const val MAX_TEXT = 1024

        /** Reads a record; null if the text is none, of a later version, or lacks what a record needs. */
        fun parse(text: String): JobRecord? = runCatching {
            val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
            if (o.int("format") != FORMAT) return null
            val id = o.text("id") ?: return null
            val sentAt = o.long("sent_at") ?: return null
            val p = o["printer"] as? JsonObject ?: return null
            val e = o["estimate"] as? JsonObject ?: JsonObject(emptyMap())
            val outcome = o.text("outcome")?.let { name -> JobOutcome.entries.firstOrNull { it.name == name } } ?: return null
            val plate = o.int("plate")?.takeIf { it >= 1 } ?: 1
            JobRecord(
                id = id,
                name = o.text("name").orEmpty(),
                sentAt = sentAt,
                printer = JobPrinter(p.text("id").orEmpty(), p.text("name").orEmpty(), p.text("model").orEmpty(), p.text("serial").orEmpty()),
                plate = plate,
                estimate = JobEstimate(
                    timeSeconds = e.long("time_s") ?: 0,
                    weightGrams = e.double("weight_g") ?: 0.0,
                    lengthMeters = e.double("length_m") ?: 0.0,
                    layers = e.int("layers") ?: 0,
                    height = e.double("height_mm") ?: 0.0,
                    filamentCount = e.int("filament_count") ?: 0,
                    printerModelId = e.text("printer_model_id").orEmpty(),
                    printerModelName = e.text("printer_model_name").orEmpty(),
                    nozzleDiameter = e.double("nozzle_mm") ?: 0.0,
                    fileSize = e.long("file_size") ?: 0,
                    nozzleGrouping = (e["nozzle_grouping"] as? JsonObject)?.grouping(),
                    filaments = (e["filaments"] as? JsonArray).orEmpty().mapNotNull { element ->
                        val f = element as? JsonObject ?: return@mapNotNull null
                        JobFilamentUse(
                            index = f.int("index") ?: return@mapNotNull null,
                            preset = f.text("preset").orEmpty(),
                            type = f.text("type").orEmpty(),
                            id = f.text("id").orEmpty(),
                            color = f.text("color").orEmpty(),
                            extruder = f.int("extruder") ?: 1,
                            usedGrams = f.double("used_g") ?: 0.0,
                            usedMeters = f.double("used_m") ?: 0.0,
                        )
                    },
                ),
                fileName = o.text("file_name").orEmpty(),
                jobId = o.text("job_id").orEmpty(),
                outcome = outcome,
                outcomeAt = o.long("outcome_at") ?: sentAt,
                stopRequestedAt = o.long("stop_requested_at")?.coerceAtLeast(0) ?: 0,
                idSeen = o.flag("id_seen"),
                cancelSeen = o.flag("cancel_seen"),
                failureCode = o.long("failure_code") ?: 0,
                busyCancelMessages = o.int("busy_cancel_messages") ?: 0,
                preparationCancel = o.long("preparation_cancel") ?: 0,
                expired = o.flag("expired"),
                snapshotBytes = o.long("snapshot_bytes")?.coerceAtLeast(0) ?: 0,
                otherSnapshotBytes = buildMap {
                    val sizes = o["other_snapshot_bytes"] as? JsonObject ?: return@buildMap
                    for ((key, value) in sizes) {
                        val number = key.toIntOrNull() ?: continue
                        val bytes = (value as? JsonPrimitive)?.longOrNull ?: continue
                        if (number in 1..EngineSession.MAX_PLATES && number != plate && bytes > 0) put(number, bytes)
                    }
                },
            )
        }.getOrNull()

        private fun NozzleGrouping.toJson() = buildJsonObject {
            fun nozzles(items: List<SliceNozzle>) = JsonArray(items.map {
                buildJsonObject {
                    put("diameter", it.diameter)
                    put("volume_type", it.volumeType)
                    put("extruder_id", it.extruderId)
                    put("group_id", it.groupId)
                }
            })
            put("used_logic_nozzles", nozzles(usedLogicNozzles))
            put("nozzles_by_filament", buildJsonObject {
                for ((index, items) in nozzlesByFilament) put(index.toString(), nozzles(items))
            })
            put("filament_change_sequence", JsonArray(filamentChangeSequence.map { JsonPrimitive(it) }))
            put("support_dynamic_nozzle_map", supportDynamicNozzleMap)
        }

        /** A damaged grouping must never become a partial mapping request. Keep the rest of the job. */
        private fun JsonObject.grouping(): NozzleGrouping? = runCatching {
            fun nozzles(list: JsonElement?) = (list as JsonArray).map { element ->
                val item = element as JsonObject
                SliceNozzle(
                    item.text("diameter")!!, item.int("volume_type")!!,
                    item.int("extruder_id")!!, item.int("group_id")!!,
                )
            }
            NozzleGrouping(
                usedLogicNozzles = nozzles(this["used_logic_nozzles"]),
                nozzlesByFilament = (this["nozzles_by_filament"] as JsonObject).entries.associate { (key, value) ->
                    key.toInt() to nozzles(value)
                },
                filamentChangeSequence = (this["filament_change_sequence"] as JsonArray).map { (it as JsonPrimitive).content.toInt() },
                supportDynamicNozzleMap = (this["support_dynamic_nozzle_map"] as JsonPrimitive).boolean,
            )
        }.getOrNull()

        /** JSON has no room for numbers that are none or endless. */
        private fun finite(value: Double): Double = if (value.isFinite()) value else 0.0

        private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

        private fun JsonObject.text(key: String): String? = primitive(key)?.takeIf { it.isString }?.content?.take(MAX_TEXT)

        private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull

        private fun JsonObject.long(key: String): Long? = primitive(key)?.longOrNull

        private fun JsonObject.double(key: String): Double? = primitive(key)?.doubleOrNull?.takeIf { it.isFinite() }

        private fun JsonObject.flag(key: String): Boolean = primitive(key)?.takeIf { !it.isString }?.content == "true"

        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}
