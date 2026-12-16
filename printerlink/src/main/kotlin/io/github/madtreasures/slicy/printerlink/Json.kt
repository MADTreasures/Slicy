package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Lenient accessors: the printer firmware reports many values either as numbers or as strings,
// depending on model and version.

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }

fun JsonObject.str(key: String): String? = prim(key)?.content

fun JsonObject.long(key: String): Long? = prim(key)?.content?.trim()?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

fun JsonObject.int(key: String): Int? = long(key)?.toInt()

fun JsonObject.double(key: String): Double? = prim(key)?.content?.trim()?.toDoubleOrNull()

fun JsonObject.bool(key: String): Boolean? = prim(key)?.let {
    when (it.content.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }
}

fun JsonElement.asObject(): JsonObject? = this as? JsonObject

/**
 * Merges a partial status message into the last known state: objects are merged key by key,
 * everything else (numbers, strings, arrays) is replaced by the new value.
 */
fun mergeJson(base: JsonObject, patch: JsonObject): JsonObject {
    if (base.isEmpty()) return patch
    if (patch.isEmpty()) return base
    val out = LinkedHashMap<String, JsonElement>(base)
    for ((key, value) in patch) {
        val old = out[key]
        out[key] = if (old is JsonObject && value is JsonObject) mergeJson(old, value) else value
    }
    return JsonObject(out)
}

/**
 * Merges a status report into the last known state of the printer. Not every printer sends its
 * whole state each time: the P1 and A1 series only send what changed, so nothing may be dropped
 * because a report does not mention it.
 *
 * The rules follow Bambu Studio, which works in two steps. Its JSON difference (json_diff.cpp)
 * compares objects key by key and treats everything else, lists included, as one value: a list
 * in a report is always the whole list, and [mergeJson] is the matching way to apply a report.
 * It then reads the result into objects that live on (DeviceManager.cpp and DeviceCore/): a
 * value is only changed by a report that names it. That is why a complete report ("msg": 0)
 * is merged like any other: it starts the JSON difference anew, but what it leaves out keeps
 * its last value in Bambu Studio as well.
 *
 * Two lists are read into such objects by number, and are merged here the same way:
 * - the AMS units (DevFilaSystem.cpp): a unit that is no longer in the list is gone; a unit that
 *   comes without its slots keeps the slots it had; the slots of a unit always come as the whole
 *   list of complete slots, so a slot with nothing but its number is empty;
 * - the filament inlets that are not AMS slots, "vir_slot" (DevFilaSystem.cpp,
 *   ParseVirtualTrayInfos): each listed inlet replaces the one with its number as a whole, an
 *   inlet that is not listed stays, none is ever removed.
 */
fun mergeReport(base: JsonObject, patch: JsonObject): JsonObject {
    var merged = mergeJson(base, patch)
    val oldUnits = base.obj("ams")?.arr("ams")
    val newUnits = patch.obj("ams")?.arr("ams")
    if (oldUnits != null && newUnits != null) {
        val units = newUnits.map { element ->
            val unit = element as? JsonObject ?: return@map element
            val old = oldUnits.firstOrNull { (it as? JsonObject)?.str("id") == unit.str("id") } as? JsonObject
            // Key by key: what the unit does not mention stays, its list of slots is replaced.
            if (old == null) unit else mergeJson(old, unit)
        }
        val ams = merged.obj("ams")
        if (ams != null) merged = merged.with("ams", ams.with("ams", JsonArray(units)))
    }
    val oldInlets = base.arr("vir_slot")
    val newInlets = patch.arr("vir_slot")
    if (oldInlets != null && newInlets != null) {
        val listed = newInlets.mapNotNull { (it as? JsonObject)?.str("id") }.toSet()
        // the inlets that this report does not name, in their old order, then the listed ones
        val kept = oldInlets.filter { element ->
            val id = (element as? JsonObject)?.str("id")
            id != null && id !in listed
        }
        merged = merged.with("vir_slot", JsonArray(kept + newInlets))
    }
    return merged
}

private fun JsonObject.with(key: String, value: JsonElement): JsonObject = JsonObject(LinkedHashMap<String, JsonElement>(this).apply { put(key, value) })

/**
 * Bit `bit` of a hexadecimal bit field such as "fun" or "aux". These strings have no prefix
 * and may be longer than 64 bits, so they are read digit by digit.
 */
fun hexBit(hex: String?, bit: Int): Boolean {
    if (hex == null || bit < 0) return false
    val text = hex.trim().removePrefix("0x").removePrefix("0X")
    val index = text.length - 1 - bit / 4
    if (index < 0) return false
    val digit = Character.digit(text[index], 16)
    if (digit < 0) return false
    return (digit shr (bit % 4)) and 1 == 1
}

fun hexBits(hex: String?, start: Int, count: Int): Int {
    var value = 0
    for (i in 0 until count) if (hexBit(hex, start + i)) value = value or (1 shl i)
    return value
}
