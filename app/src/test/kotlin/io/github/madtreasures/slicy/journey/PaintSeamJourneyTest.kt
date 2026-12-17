package io.github.madtreasures.slicy.journey

import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.Vec3
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaintSeamJourneyTest : PaintSupportAndSeamJourney() {
    @Test
    fun alignedOuterWallsStartOnTheEnforcedStripeAndAvoidABlockedCorner() {
        openCube()
        val copy = engine.scene.objects.single().instances.single()
        val setting = runBlocking {
            app.engine.describeSettings(EngineSession.SCOPE_PROCESS, listOf("seam_position")).single()
        }
        assertEquals("aligned", setting.value)
        val label = text(R.string.paint_seam_setting, setting.displayValue())
        fun corner(point: Vec3) = hypot(point.x - copy.max.x, point.y - copy.max.y)

        val plain = sliceAndReadSeams()
        assertTrue("outer walls: ${plain.size}", plain.size >= 90)
        assertTrue("plain seams at the back right", plain.count { corner(it) < 1.0 } > 0.9 * plain.size)

        val heights = (1..19 step 2).map { it.toDouble() }
        enter(PaintKind.SEAM)
        radius(2.0)
        lookAt(0f, 0f)
        stroke(heights.map { front(0.0, it) })
        history(1)
        assertEquals(setOf(PaintState.ENFORCER), states())
        done()
        assertNull(engine.slice)
        assertShown(label)
        readInfo(label, text(R.string.paint_seam_setting_info))
        val enforced = sliceAndReadSeams()
        assertEquals(plain.size, enforced.size)
        val middle = (copy.min.x + copy.max.x) / 2
        val offStripe = enforced.filter { abs(it.x - middle) > 2.0 || abs(it.y - copy.min.y) > 0.5 }
        assertTrue("seam outside the enforcer: ${offStripe.firstOrNull()}", offStripe.isEmpty())

        // Replace the stripe with a blocker on both faces of the originally preferred corner.
        enter(PaintKind.SEAM)
        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        history(1)
        assertEquals(0, paint.surface.triangleCount)
        press(R.string.paint_block)
        radius(3.0)
        lookAt(180f, 0f)
        stroke(heights.map { Vec3(copy.max.x - 2.5, copy.max.y, it) })
        history(2)
        lookAt(270f, 0f)
        stroke(heights.map { Vec3(copy.max.x, copy.max.y - 2.5, it) })
        history(3)
        assertEquals(setOf(PaintState.BLOCKER), states())
        done()
        assertNull(engine.slice)
        assertShown(label)
        val blocked = sliceAndReadSeams()
        assertEquals(plain.size, blocked.size)
        val near = blocked.filter { corner(it) < 3.0 }
        assertTrue("seam in the blocked corner: ${near.firstOrNull()}", near.isEmpty())
    }

    private fun states(): Set<Int> =
        paint.surface.chunks.values.flatMap { chunk -> chunk.ranges.map { it.state } }.toSet()

    /** The seam is the starting position of the first extrusion of each outer wall. */
    private fun sliceAndReadSeams(): List<Vec3> {
        val outcome = sliceAndReturn()
        val starts = ArrayList<Vec3>()
        val moves = setOf("G0", "G1", "G2", "G3")
        var position = Vec3.ZERO
        var outer = false
        ZipFile(outcome.file).use { zip ->
            val entry = checkNotNull(zip.getEntry("Metadata/plate_1.gcode"))
            zip.getInputStream(entry).bufferedReader().forEachLine { line ->
                if (line.startsWith("; FEATURE:")) outer = line.trim() == "; FEATURE: Outer wall"
                val words = line.substringBefore(';').trim().split(' ', '\t')
                if (words.first() !in moves) return@forEachLine
                fun axis(letter: Char) = words.firstOrNull { it.startsWith(letter) }?.drop(1)?.toDoubleOrNull()
                val x = axis('X')
                val y = axis('Y')
                if (outer && (x != null || y != null) && (axis('E') ?: 0.0) > 0) {
                    starts.add(position)
                    outer = false
                }
                position = Vec3(x ?: position.x, y ?: position.y, axis('Z') ?: position.z)
            }
        }
        return starts
    }
}
