package io.github.madtreasures.slicy.core

import java.math.BigDecimal
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToLong

/** Numbers as the user reads them, in the conventions of the device's language. */
object Format {
    /** "1 h 23 min", "12 min", "45 s" */
    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val hours = s / 3600
        val minutes = (s % 3600) / 60
        return when {
            hours >= 24 -> "${hours / 24} d ${hours % 24} h"
            hours > 0 -> "$hours h $minutes min"
            minutes > 0 -> "$minutes min"
            else -> "$s s"
        }
    }

    fun minutes(minutes: Int): String = duration(minutes.toLong() * 60)

    fun grams(grams: Double): String =
        if (grams >= 1000) String.format(Locale.getDefault(), "%.2f kg", grams / 1000) else String.format(Locale.getDefault(), "%.1f g", grams)

    fun meters(meters: Double): String = String.format(Locale.getDefault(), "%.2f m", meters)

    /** "12.5" without needless digits: sizes in millimetres */
    fun mm(value: Double): String = decimals(value, 1)

    /** Like [mm] with up to two decimals, where tenths are too coarse: layers of 0.28 and 0.36 mm read apart. */
    fun fineMm(value: Double): String = decimals(value, 2)

    /**
     * A number with the digits that it has and with a point, as the engine writes the values of its settings: a limit
     * of 0.01 is not 0, and it reads like the value in the same dialog.
     */
    fun plain(value: Double): String =
        if (value.isFinite()) BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() else value.toString()

    /** [value] rounded to at most [most] decimals, without zeros at the end. */
    private fun decimals(value: Double, most: Int): String {
        var scaled = (value * 10.0.pow(most)).roundToLong()
        var digits = most
        while (digits > 0 && scaled % 10 == 0L) {
            scaled /= 10
            digits--
        }
        return if (digits == 0) scaled.toString() else String.format(Locale.getDefault(), "%.${digits}f", scaled / 10.0.pow(digits))
    }

    fun number(value: Long): String = String.format(Locale.getDefault(), "%,d", value)

    fun fileSize(bytes: Long): String = when {
        // counted in 1024s, named as the texts of the app name them
        bytes >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> String.format(Locale.getDefault(), "%.0f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** "#RRGGBB" to an ARGB colour; grey if the text is not a colour. */
    fun parseColor(text: String?): Int {
        val hex = text?.trim()?.removePrefix("#") ?: return 0xFF808080.toInt()
        if (hex.length < 6) return 0xFF808080.toInt()
        val rgb = hex.take(6).toIntOrNull(16) ?: return 0xFF808080.toInt()
        return 0xFF000000.toInt() or rgb
    }

    fun colorToHex(argb: Int): String = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)
}
