package io.github.madtreasures.slicy.gl

import kotlin.math.abs

/** What the tests ask of the pictures of a print job. */
internal object JobPictures {
    /**
     * A pixel in the light of the layer in work: almost white, with a breath of cyan. (A side of a
     * body in the colours of the app that the light of the scene meets fully is as light, but its
     * blue is full: such a pixel is none of these.)
     */
    val layerLight = { r: Int, g: Int, b: Int -> r in 145..190 && g >= 236 && b in 240..252 }

    /** A pixel that glares: as light as the layer in work, or lighter. */
    val glaring = { r: Int, g: Int, b: Int -> r >= 140 && g >= 200 && b >= 200 }

    /** A pixel of a wire of what is to come, or of the light around one: brighter than the dark between the wires. */
    val wire = { r: Int, g: Int, b: Int -> g > 110 && b > 140 }

    /**
     * How many pixels of [picture] glare beside the job: in a row of the picture, further to the
     * left or to the right than anything that [done] shows of the finished job, seen from the same
     * place (with [margin] pixels to spare, also up and down), and not where the [plate] alone
     * glares. The light of the layer in work belongs on the model: a streak of light that reaches
     * beyond it is counted here.
     */
    fun lightOffTheModel(picture: GlPicture, done: GlPicture, plate: GlPicture, margin: Int = 4): Int {
        val width = picture.width
        val height = picture.height
        require(done.width == width && done.height == height && plate.width == width && plate.height == height)
        // Where the finished job is, row by row: from the first to the last pixel that differs from the plate alone.
        // (Not every pixel between them does: a dark side of a body may have the colour of what is behind it.)
        val first = IntArray(height) { Int.MAX_VALUE }
        val last = IntArray(height) { Int.MIN_VALUE }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val a = done.pixels[y * width + x]
                val b = plate.pixels[y * width + x]
                val differs = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) > 24 || abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) > 24 ||
                    abs((a and 0xFF) - (b and 0xFF)) > 24
                if (differs) {
                    if (first[y] == Int.MAX_VALUE) first[y] = x
                    last[y] = x
                }
            }
        }
        var count = 0
        for (y in 0 until height) {
            // the rows within the margin count as well
            var from = Int.MAX_VALUE
            var to = Int.MIN_VALUE
            for (row in (y - margin).coerceAtLeast(0)..(y + margin).coerceAtMost(height - 1)) {
                if (first[row] < from) from = first[row]
                if (last[row] > to) to = last[row]
            }
            for (x in 0 until width) {
                if (from != Int.MAX_VALUE && x >= from - margin && x <= to + margin) continue
                val p = picture.pixels[y * width + x]
                val q = plate.pixels[y * width + x]
                if (glaring((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF) && !glaring((q shr 16) and 0xFF, (q shr 8) and 0xFF, q and 0xFF)) count++
            }
        }
        return count
    }

    /** The colour in the middle of all colours of a picture: red, green and blue each for itself. */
    fun median(picture: GlPicture): IntArray {
        val channels = Array(3) { IntArray(picture.pixels.size) }
        for ((i, p) in picture.pixels.withIndex()) {
            channels[0][i] = (p shr 16) and 0xFF
            channels[1][i] = (p shr 8) and 0xFF
            channels[2][i] = p and 0xFF
        }
        return IntArray(3) { channels[it].also { c -> c.sort() }[picture.pixels.size / 2] }
    }

    /** The share (0..1) of the pixels of a picture whose colour is far from the one in the middle: what crosses an even surface. */
    fun apart(picture: GlPicture, tolerance: Int = 30): Float {
        val middle = median(picture)
        var count = 0
        for (p in picture.pixels) {
            if (abs(((p shr 16) and 0xFF) - middle[0]) > tolerance || abs(((p shr 8) and 0xFF) - middle[1]) > tolerance || abs((p and 0xFF) - middle[2]) > tolerance) count++
        }
        return count.toFloat() / picture.pixels.size
    }
}
