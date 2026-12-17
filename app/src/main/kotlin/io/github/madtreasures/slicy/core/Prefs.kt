package io.github.madtreasures.slicy.core

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.madtreasures.slicy.engine.FilamentChoice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A rack belongs to the model. A single hotend is selected per nozzle diameter. */
data class HotendChoice(
    val modelId: String,
    val extruder: Int,
    val diameter: String,
    val kind: String = "",
    val count: Int = 0,
)

/**
 * What the user has chosen in the slicer part of the app: presets, filaments and the settings
 * that differ from the presets. Restored at the next start.
 */
data class Selections(
    val printer: String = "",
    val process: String = "",
    val bedType: String = "",
    /** kind of hotend per nozzle (1 = left, 2 = right) */
    val nozzleTypes: Map<Int, String> = emptyMap(),
    val filaments: List<FilamentChoice> = emptyList(),
    val processOverrides: Map<String, String> = emptyMap(),
    /** per filament of [filaments] */
    val filamentOverrides: List<Map<String, String>> = emptyList(),
    val printerModelId: String = "",
    val nozzle: String = "",
    val hotends: List<HotendChoice> = emptyList(),
) {
    fun toJson(): String = JsonObject(
        mapOf(
            "printer" to JsonPrimitive(printer),
            "printer_model_id" to JsonPrimitive(printerModelId),
            "nozzle" to JsonPrimitive(nozzle),
            "hotends" to JsonArray(
                hotends.map {
                    JsonObject(
                        mapOf(
                            "model" to JsonPrimitive(it.modelId),
                            "extruder" to JsonPrimitive(it.extruder),
                            "diameter" to JsonPrimitive(it.diameter),
                            "kind" to JsonPrimitive(it.kind),
                            "count" to JsonPrimitive(it.count),
                        ),
                    )
                },
            ),
            "process" to JsonPrimitive(process),
            "bed_type" to JsonPrimitive(bedType),
            "nozzle_types" to JsonObject(nozzleTypes.entries.associate { it.key.toString() to JsonPrimitive(it.value) }),
            "filaments" to JsonArray(
                filaments.map {
                    JsonObject(mapOf("preset" to JsonPrimitive(it.preset), "color" to JsonPrimitive(it.color), "extruder" to JsonPrimitive(it.extruder)))
                },
            ),
            "process_overrides" to stringMap(processOverrides),
            "filament_overrides" to JsonArray(filamentOverrides.map { stringMap(it) }),
        ),
    ).toString()

    companion object {
        private fun stringMap(map: Map<String, String>) = JsonObject(map.mapValues { JsonPrimitive(it.value) })

        private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

        private fun JsonElement?.strings(): Map<String, String> =
            (this as? JsonObject)?.mapNotNull { (key, value) -> value.text()?.let { key to it } }?.toMap() ?: emptyMap()

        /** Lenient: anything unreadable becomes the default. */
        fun fromJson(text: String?): Selections {
            if (text.isNullOrBlank()) return Selections()
            val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return Selections()
            return Selections(
                printer = o["printer"].text().orEmpty(),
                printerModelId = o["printer_model_id"].text().orEmpty(),
                nozzle = o["nozzle"].text().orEmpty(),
                hotends = (o["hotends"] as? JsonArray)?.mapNotNull { element ->
                    val item = element as? JsonObject ?: return@mapNotNull null
                    HotendChoice(
                        modelId = item["model"].text()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                        extruder = (item["extruder"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null,
                        diameter = item["diameter"].text().orEmpty(),
                        kind = item["kind"].text().orEmpty(),
                        count = (item["count"] as? JsonPrimitive)?.intOrNull ?: 0,
                    )
                }.orEmpty(),
                process = o["process"].text().orEmpty(),
                bedType = o["bed_type"].text().orEmpty(),
                nozzleTypes = o["nozzle_types"].strings().mapNotNull { (key, value) -> key.toIntOrNull()?.let { it to value } }.toMap(),
                filaments = (o["filaments"] as? JsonArray)?.mapNotNull { element ->
                    val f = element as? JsonObject ?: return@mapNotNull null
                    val preset = f["preset"].text()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    FilamentChoice(preset, f["color"].text() ?: "#FFFFFF", (f["extruder"] as? JsonPrimitive)?.intOrNull ?: 1)
                } ?: emptyList(),
                processOverrides = o["process_overrides"].strings(),
                filamentOverrides = (o["filament_overrides"] as? JsonArray)?.map { it.strings() } ?: emptyList(),
            )
        }
    }
}

/** Small values that the app remembers. Everything stays in the app's private storage. */
class Prefs(context: Context) {
    private val store: SharedPreferences = context.getSharedPreferences("slicy", Context.MODE_PRIVATE)

    val profileUntouched: Boolean get() = !store.contains(KEY_SELECTIONS)

    var selections: Selections
        get() = Selections.fromJson(store.getString(KEY_SELECTIONS, null))
        set(value) = store.edit { putString(KEY_SELECTIONS, value.toJson()) }

    /** The printer that jobs are sent to. */
    var activePrinterId: String
        get() = store.getString(KEY_ACTIVE_PRINTER, "").orEmpty()
        set(value) = store.edit { putString(KEY_ACTIVE_PRINTER, value) }

    var askedForNotifications: Boolean
        get() = store.getBoolean(KEY_ASKED_NOTIFICATIONS, false)
        set(value) = store.edit { putBoolean(KEY_ASKED_NOTIFICATIONS, value) }

    var askedForLocalNetwork: Boolean
        get() = store.getBoolean(KEY_ASKED_LOCAL_NETWORK, false)
        set(value) = store.edit { putBoolean(KEY_ASKED_LOCAL_NETWORK, value) }

    /** Calibration steps before a print: "auto", "on" or "off". */
    fun sendOption(name: String, default: String): String = store.getString("send_$name", default) ?: default

    fun setSendOption(name: String, value: String) = store.edit { putString("send_$name", value) }

    private companion object {
        const val KEY_SELECTIONS = "selections"
        const val KEY_ACTIVE_PRINTER = "active_printer"
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
        const val KEY_ASKED_LOCAL_NETWORK = "asked_local_network"
    }
}
