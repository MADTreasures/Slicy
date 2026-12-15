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
