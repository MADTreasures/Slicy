package io.github.madtreasures.slicy.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

private const val STROKE = 1.7f

/** Collects the lines of one icon. All icons are drawn on a grid of 24 x 24 with round line ends. */
private class IconBuilder(name: String) {
    val vector = ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)

    fun line(width: Float = STROKE, block: PathBuilder.() -> Unit) {
        vector.addPath(
            pathData = PathData(block),
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }

    fun solid(block: PathBuilder.() -> Unit) {
        vector.addPath(pathData = PathData(block), fill = SolidColor(Color.White))
    }
}

private fun icon(name: String, block: IconBuilder.() -> Unit): ImageVector = IconBuilder(name).apply(block).vector.build()

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
    arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
    close()
}

private fun PathBuilder.roundRect(left: Float, top: Float, right: Float, bottom: Float, r: Float) {
    moveTo(left + r, top)
    lineTo(right - r, top)
    arcToRelative(r, r, 0f, false, true, r, r)
    lineTo(right, bottom - r)
    arcToRelative(r, r, 0f, false, true, -r, r)
    lineTo(left + r, bottom)
    arcToRelative(r, r, 0f, false, true, -r, -r)
    lineTo(left, top + r)
    arcToRelative(r, r, 0f, false, true, r, -r)
    close()
}

/**
 * The thin line icons of the app. They are drawn here because the small icon set that comes with
 * the user interface library has filled shapes only, and none for nozzle, bed, fan or spool.
 */
object SlicyIcons {
    /** Three layers on top of each other: the sign of the app. */
    val Layers: ImageVector by lazy {
        icon("Layers") {
            line {
                moveTo(12f, 3.5f)
                lineTo(21f, 8f)
                lineTo(12f, 12.5f)
                lineTo(3f, 8f)
                close()
            }
            line {
                moveTo(3f, 12f)
                lineTo(12f, 16.5f)
                lineTo(21f, 12f)
            }
            line {
                moveTo(3f, 16f)
                lineTo(12f, 20.5f)
                lineTo(21f, 16f)
            }
        }
    }

    val Cube: ImageVector by lazy {
        icon("Cube") {
            line {
                moveTo(12f, 2.75f)
                lineTo(20f, 7.25f)
                lineTo(20f, 16.75f)
                lineTo(12f, 21.25f)
                lineTo(4f, 16.75f)
                lineTo(4f, 7.25f)
                close()
            }
            line {
                moveTo(4f, 7.25f)
                lineTo(12f, 11.75f)
                lineTo(20f, 7.25f)
                moveTo(12f, 11.75f)
                lineTo(12f, 21.25f)
            }
        }
    }

    val Camera: ImageVector by lazy {
        icon("Camera") {
            line {
                moveTo(4.5f, 7.5f)
                lineTo(7.5f, 7.5f)
                lineTo(9f, 5f)
                lineTo(15f, 5f)
                lineTo(16.5f, 7.5f)
                lineTo(19.5f, 7.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                lineTo(21.5f, 17.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                lineTo(4.5f, 19.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                lineTo(2.5f, 9.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                close()
            }
            line { circle(12f, 13.25f, 3.25f) }
        }
    }

    /** The heater block with the tip below it. */
    val Nozzle: ImageVector by lazy {
        icon("Nozzle") {
            line { roundRect(5f, 3.5f, 19f, 10.5f, 1.5f) }
            line {
                moveTo(8f, 10.5f)
                lineTo(8f, 13f)
                lineTo(12f, 17.5f)
                lineTo(16f, 13f)
                lineTo(16f, 10.5f)
            }
            line {
                moveTo(12f, 19.75f)
                lineTo(12f, 20.75f)
            }
        }
    }

    /** A plate with heat rising from it. */
    val Bed: ImageVector by lazy {
        icon("Bed") {
            for (x in listOf(7.5f, 12f, 16.5f)) {
                line {
                    moveTo(x, 4f)
                    curveToRelative(-1.5f, 1.5f, -1.5f, 2.5f, 0f, 4f)
                    curveToRelative(1.5f, 1.5f, 1.5f, 2.5f, 0f, 4f)
                }
            }
            line {
                moveTo(4.5f, 16f)
                lineTo(19.5f, 16f)
                lineTo(21.5f, 20f)
                lineTo(2.5f, 20f)
                close()
            }
        }
    }

    /** A light bulb: the printer's lamp while it is off. */
    val Lamp: ImageVector by lazy { icon("Lamp") { bulb() } }

    /** The light bulb with rays: the printer's lamp while it is on. */
    val LampOn: ImageVector by lazy {
        icon("LampOn") {
            bulb()
            line {
                moveTo(12f, 1.2f)
                lineTo(12f, 2.4f)
                moveTo(5.2f, 3.6f)
                lineTo(6.1f, 4.5f)
                moveTo(18.8f, 3.6f)
                lineTo(17.9f, 4.5f)
                moveTo(2.4f, 9.6f)
                lineTo(3.6f, 9.6f)
                moveTo(21.6f, 9.6f)
                lineTo(20.4f, 9.6f)
            }
        }
    }

    private fun IconBuilder.bulb() {
        line {
            moveTo(9.6f, 16.2f)
            lineTo(9.6f, 14.6f)
            curveTo(8f, 13.6f, 7f, 11.8f, 7f, 9.6f)
            arcToRelative(5f, 5f, 0f, false, true, 10f, 0f)
            curveTo(17f, 11.8f, 16f, 13.6f, 14.4f, 14.6f)
            lineTo(14.4f, 16.2f)
            close()
        }
        line {
            moveTo(9.8f, 18.8f)
            lineTo(14.2f, 18.8f)
            moveTo(10.8f, 21.3f)
            lineTo(13.2f, 21.3f)
        }
    }

    val Fan: ImageVector by lazy {
        icon("Fan") {
            // four blades, each swept to the same side
            for (quarter in 0 until 4) {
                line {
                    val turn = Math.toRadians(quarter * 90.0)
                    fun x(px: Float, py: Float): Float = 12f + (px * cos(turn) - py * sin(turn)).toFloat()
                    fun y(px: Float, py: Float): Float = 12f + (px * sin(turn) + py * cos(turn)).toFloat()
                    moveTo(x(0f, -1.7f), y(0f, -1.7f))
                    curveTo(x(-3.6f, -3f), y(-3.6f, -3f), x(-3.4f, -8.6f), y(-3.4f, -8.6f), x(0.4f, -8.6f), y(0.4f, -8.6f))
                    curveTo(x(3.8f, -8.6f), y(3.8f, -8.6f), x(4f, -4.2f), y(4f, -4.2f), x(1.7f, -1.9f), y(1.7f, -1.9f))
                }
            }
            line { circle(12f, 12f, 1.7f) }
        }
    }

    /** Filament wound in rings. */
    val Spool: ImageVector by lazy {
        icon("Spool") {
            line {
                moveTo(5f, 7f)
                arcToRelative(7f, 3f, 0f, true, false, 14f, 0f)
                arcToRelative(7f, 3f, 0f, true, false, -14f, 0f)
                close()
            }
            line {
                moveTo(5f, 7f)
                lineTo(5f, 17f)
                arcToRelative(7f, 3f, 0f, false, false, 14f, 0f)
                lineTo(19f, 7f)
            }
            line {
                moveTo(5f, 12f)
                arcToRelative(7f, 3f, 0f, false, false, 14f, 0f)
            }
        }
    }

    val Expand: ImageVector by lazy {
        icon("Expand") {
            line {
                moveTo(14.5f, 4f)
                lineTo(20f, 4f)
                lineTo(20f, 9.5f)
                moveTo(20f, 4f)
                lineTo(13.5f, 10.5f)
            }
            line {
                moveTo(9.5f, 20f)
                lineTo(4f, 20f)
                lineTo(4f, 14.5f)
                moveTo(4f, 20f)
                lineTo(10.5f, 13.5f)
            }
        }
    }

    val Printer: ImageVector by lazy {
        icon("Printer") {
            line {
                moveTo(7f, 16.5f)
                lineTo(5f, 16.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                lineTo(3f, 10.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                lineTo(19f, 8.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                lineTo(21f, 14.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                lineTo(17f, 16.5f)
            }
            line {
                moveTo(7f, 13.5f)
                lineTo(17f, 13.5f)
                lineTo(17f, 20f)
                lineTo(7f, 20f)
                close()
            }
            line {
                moveTo(7f, 8.5f)
                lineTo(7f, 4f)
                lineTo(17f, 4f)
                lineTo(17f, 8.5f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            line {
                moveTo(3f, 7f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                lineTo(9f, 5f)
                lineTo(11.5f, 7.5f)
                lineTo(19f, 7.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                lineTo(21f, 17.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                lineTo(5f, 19.5f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                close()
            }
        }
    }

    val Clock: ImageVector by lazy {
        icon("Clock") {
            line { circle(12f, 12f, 8.75f) }
            line {
                moveTo(12f, 7.25f)
                lineTo(12f, 12f)
                lineTo(15.25f, 13.75f)
            }
        }
    }

    val Person: ImageVector by lazy {
        icon("Person") {
            line { circle(12f, 8f, 3.75f) }
            line {
                moveTo(5f, 20f)
                curveTo(5f, 16.5f, 8f, 14.75f, 12f, 14.75f)
                curveTo(16f, 14.75f, 19f, 16.5f, 19f, 20f)
                close()
            }
        }
    }

    val Info: ImageVector by lazy {
        icon("Info") {
            line { circle(12f, 12f, 8.75f) }
            line {
                moveTo(12f, 11.25f)
                lineTo(12f, 16.25f)
            }
            solid { circle(12f, 7.9f, 1.05f) }
        }
    }

    val Gear: ImageVector by lazy {
        icon("Gear") {
            line {
                val teeth = 8
                for (tooth in 0 until teeth) {
                    val middle = tooth * 360f / teeth
                    val angles = floatArrayOf(middle - 14f, middle - 7.5f, middle + 7.5f, middle + 14f)
                    val radii = floatArrayOf(6.9f, 9.3f, 9.3f, 6.9f)
                    for (i in angles.indices) {
                        val angle = Math.toRadians(angles[i].toDouble())
                        val x = 12f + radii[i] * sin(angle).toFloat()
                        val y = 12f - radii[i] * cos(angle).toFloat()
                        if (tooth == 0 && i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
                close()
            }
            line { circle(12f, 12f, 3f) }
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            line(2f) {
                moveTo(6f, 9.25f)
                lineTo(12f, 15.25f)
                lineTo(18f, 9.25f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            line {
                moveTo(9.5f, 6f)
                lineTo(15.5f, 12f)
                lineTo(9.5f, 18f)
            }
        }
    }

    val Back: ImageVector by lazy {
        icon("Back") {
            line(2f) {
                moveTo(19.5f, 12f)
                lineTo(4.5f, 12f)
                moveTo(10.5f, 6f)
                lineTo(4.5f, 12f)
                lineTo(10.5f, 18f)
            }
        }
    }

    val Add: ImageVector by lazy {
        icon("Add") {
            line(2f) {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            line(2f) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Delete: ImageVector by lazy {
        icon("Delete") {
            line {
                moveTo(4.5f, 7f)
                lineTo(19.5f, 7f)
                moveTo(9.5f, 7f)
                lineTo(9.5f, 4.5f)
                lineTo(14.5f, 4.5f)
                lineTo(14.5f, 7f)
            }
            line {
                moveTo(6.5f, 7f)
                lineTo(7.4f, 20f)
                lineTo(16.6f, 20f)
                lineTo(17.5f, 7f)
                moveTo(10f, 10.5f)
                lineTo(10f, 16.5f)
                moveTo(14f, 10.5f)
                lineTo(14f, 16.5f)
            }
        }
    }

    val Edit: ImageVector by lazy {
        icon("Edit") {
            line {
                moveTo(4.5f, 19.5f)
                lineTo(5.5f, 15.5f)
                lineTo(16f, 5f)
                lineTo(19f, 8f)
                lineTo(8.5f, 18.5f)
                close()
                moveTo(13.75f, 7.25f)
                lineTo(16.75f, 10.25f)
            }
        }
    }

    val More: ImageVector by lazy {
        icon("More") {
            solid {
                circle(12f, 5.5f, 1.5f)
                circle(12f, 12f, 1.5f)
                circle(12f, 18.5f, 1.5f)
            }
        }
    }

    /** An arrow going round: back to the first view. */
    val ResetView: ImageVector by lazy {
        icon("ResetView") {
            line {
                moveTo(2.1f, 4.8f)
                lineTo(2.1f, 10.2f)
                lineTo(7.5f, 10.2f)
            }
            line {
                moveTo(4.36f, 14.7f)
                arcToRelative(8.1f, 8.1f, 0f, true, false, 1.92f, -8.42f)
                lineTo(2.1f, 10.2f)
            }
        }
    }

    val Warning: ImageVector by lazy {
        icon("Warning") {
            line {
                moveTo(12f, 4f)
                lineTo(21f, 19.5f)
                lineTo(3f, 19.5f)
                close()
                moveTo(12f, 10f)
                lineTo(12f, 14.25f)
            }
            solid { circle(12f, 16.9f, 0.95f) }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            solid {
                roundRect(6.5f, 4.5f, 10.25f, 19.5f, 0.9f)
                roundRect(13.75f, 4.5f, 17.5f, 19.5f, 0.9f)
            }
        }
    }

    val Stop: ImageVector by lazy { icon("Stop") { solid { roundRect(5.5f, 5.5f, 18.5f, 18.5f, 2.2f) } } }

    val Play: ImageVector by lazy {
        icon("Play") {
            solid {
                moveTo(8f, 4.75f)
                lineTo(19.5f, 12f)
                lineTo(8f, 19.25f)
                close()
            }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            line(2f) {
                moveTo(5f, 12.5f)
                lineTo(9.75f, 17.25f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val Search: ImageVector by lazy {
        icon("Search") {
            line { circle(10.75f, 10.75f, 6.25f) }
            line {
                moveTo(15.4f, 15.4f)
                lineTo(20f, 20f)
            }
        }
    }

    /** Shows what a field hides, such as the access code. */
    val Eye: ImageVector by lazy {
        icon("Eye") {
            line {
                moveTo(2.75f, 12f)
                curveTo(4.9f, 7.9f, 8.2f, 5.75f, 12f, 5.75f)
                curveTo(15.8f, 5.75f, 19.1f, 7.9f, 21.25f, 12f)
                curveTo(19.1f, 16.1f, 15.8f, 18.25f, 12f, 18.25f)
                curveTo(8.2f, 18.25f, 4.9f, 16.1f, 2.75f, 12f)
                close()
            }
            line { circle(12f, 12f, 3f) }
        }
    }

    /** Objects put in order on the plate. */
    val Arrange: ImageVector by lazy {
        icon("Arrange") {
            line {
                roundRect(4f, 4f, 10.5f, 10.5f, 1.2f)
                roundRect(13.5f, 4f, 20f, 10.5f, 1.2f)
                roundRect(4f, 13.5f, 10.5f, 20f, 1.2f)
                roundRect(13.5f, 13.5f, 20f, 20f, 1.2f)
            }
        }
    }

    val Sliders: ImageVector by lazy {
        icon("Sliders") {
            line {
                moveTo(4f, 7f)
                lineTo(13f, 7f)
                moveTo(17.5f, 7f)
                lineTo(20f, 7f)
                moveTo(4f, 12f)
                lineTo(6.5f, 12f)
                moveTo(11f, 12f)
                lineTo(20f, 12f)
                moveTo(4f, 17f)
                lineTo(13f, 17f)
                moveTo(17.5f, 17f)
                lineTo(20f, 17f)
            }
            line {
                circle(15.25f, 7f, 2.1f)
                circle(8.75f, 12f, 2.1f)
                circle(15.25f, 17f, 2.1f)
            }
        }
    }

    val Document: ImageVector by lazy {
        icon("Document") {
            line {
                moveTo(5.5f, 3.5f)
                lineTo(14f, 3.5f)
                lineTo(18.5f, 8f)
                lineTo(18.5f, 20.5f)
                lineTo(5.5f, 20.5f)
                close()
                moveTo(14f, 3.5f)
                lineTo(14f, 8f)
                lineTo(18.5f, 8f)
                moveTo(9f, 12.5f)
                lineTo(15f, 12.5f)
                moveTo(9f, 16f)
                lineTo(15f, 16f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            line {
                moveTo(12f, 3.25f)
                lineTo(19f, 6f)
                lineTo(19f, 11.5f)
                curveTo(19f, 15.6f, 16.2f, 18.9f, 12f, 20.75f)
                curveTo(7.8f, 18.9f, 5f, 15.6f, 5f, 11.5f)
                lineTo(5f, 6f)
                close()
            }
        }
    }

    val Code: ImageVector by lazy {
        icon("Code") {
            line {
                moveTo(8.5f, 7.5f)
                lineTo(4f, 12f)
                lineTo(8.5f, 16.5f)
                moveTo(15.5f, 7.5f)
                lineTo(20f, 12f)
                lineTo(15.5f, 16.5f)
            }
        }
    }

    val Minus: ImageVector by lazy {
        icon("Minus") {
            line(2f) {
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }
}
