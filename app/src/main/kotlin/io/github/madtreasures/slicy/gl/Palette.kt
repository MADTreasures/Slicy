package io.github.madtreasures.slicy.gl

/** Colours of the 3D view as ARGB numbers. */
object Palette {
    /** By the id of the kind of line (see SliceRole.id): walls, infill, support, ... */
    private val roles = intArrayOf(
        0xFFE6B3B3.toInt(), // 0 none
        0xFFFFE64D.toInt(), // 1 inner wall
        0xFFFF7D38.toInt(), // 2 outer wall
        0xFF3D5AFE.toInt(), // 3 overhang wall
        0xFFB03029.toInt(), // 4 sparse infill
        0xFF9654CC.toInt(), // 5 internal solid infill
        0xFFCC6FA0.toInt(), // 6 floating vertical shell
        0xFFF04040.toInt(), // 7 top surface
        0xFF665CC7.toInt(), // 8 bottom surface
        0xFFFF8C69.toInt(), // 9 ironing
        0xFF4D80BA.toInt(), // 10 bridge
        0xFFFFFFFF.toInt(), // 11 gap infill
        0xFF00876E.toInt(), // 12 skirt
        0xFF2A6FB0.toInt(), // 13 brim
        0xFF00E000.toInt(), // 14 support
        0xFF008000.toInt(), // 15 support interface
        0xFF1F6121.toInt(), // 16 support transition
        0xFF40A040.toInt(), // 17 support ironing
        0xFFB3E3AB.toInt(), // 18 prime tower
        0xFF5ED194.toInt(), // 19 custom
        0xFF8D8D8D.toInt(), // 20 flush
        0xFFC0C0C0.toInt(), // 21 mixed
    )

    fun role(id: Int): Int = roles.getOrElse(id) { 0xFFC0C0C0.toInt() }

    const val SELECTION = 0xFF00AE42.toInt()
    const val OUTSIDE = 0xFFE5484D.toInt()
    const val LEFT_NOZZLE = 0xFF4D9DE0.toInt()
    const val RIGHT_NOZZLE = 0xFFE39B3B.toInt()

    class Theme(val background: Int, val plate: Int, val gridMinor: Int, val gridMajor: Int, val border: Int, val tower: Int)

    val dark = Theme(
        background = 0xFF15191A.toInt(),
        plate = 0xFF262C29.toInt(),
        gridMinor = 0xFF343B37.toInt(),
        gridMajor = 0xFF48524C.toInt(),
        border = 0xFF7C8C82.toInt(),
        tower = 0xFFB9C4BD.toInt(),
    )

    val light = Theme(
        background = 0xFFEDF0ED.toInt(),
        plate = 0xFFD5DBD6.toInt(),
        gridMinor = 0xFFC3CAC5.toInt(),
        gridMajor = 0xFFA9B3AC.toInt(),
        border = 0xFF66736B.toInt(),
        tower = 0xFF6C7A72.toInt(),
    )

    fun red(color: Int): Float = ((color shr 16) and 0xFF) / 255f

    fun green(color: Int): Float = ((color shr 8) and 0xFF) / 255f

    fun blue(color: Int): Float = (color and 0xFF) / 255f

    /** Blends two colours; [amount] 0 gives [a], 1 gives [b]. */
    fun mix(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + (y - x) * t).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
