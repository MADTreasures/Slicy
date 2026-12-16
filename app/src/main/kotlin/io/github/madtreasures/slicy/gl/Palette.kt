package io.github.madtreasures.slicy.gl

/** Colours of the 3D views as ARGB numbers. */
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

    // The light of the app: everything that glows runs from cyan over blue to purple.
    const val CYAN = 0xFF1FE5F0.toInt()
    const val BLUE = 0xFF3D7BFF.toInt()
    const val PURPLE = 0xFF9B4DFF.toInt()

    /** What the screen around the 3D views looks like; they fade into it at their borders. */
    const val BACKGROUND = 0xFF05070D.toInt()

    const val SELECTION = CYAN
    const val OUTSIDE = 0xFFFF5A5F.toInt()
    const val LEFT_NOZZLE = 0xFF58B4FF.toInt()
    const val RIGHT_NOZZLE = 0xFFFFA94D.toInt()

    class Theme(val background: Int, val plate: Int, val gridMinor: Int, val gridMajor: Int, val border: Int, val tower: Int)

    val dark = Theme(
        background = BACKGROUND,
        plate = 0xFF070A14.toInt(),
        gridMinor = 0xFF14233F.toInt(),
        gridMajor = 0xFF1F3A66.toInt(),
        border = BLUE,
        tower = 0xFFB4C6F0.toInt(),
    )

    /** The app is dark only; the name is left for those who still ask for it. */
    val light = dark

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
