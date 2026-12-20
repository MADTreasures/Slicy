package io.github.madtreasures.slicy.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * A flat part while it is printed, as the dashboard and the full screen show it: a bar 160 mm
 * long and 13 layers tall in the middle of a large plate, seen as the view frames it and from
 * further away and further above. What is printed of it is a body in the colour of its filament,
 * what is to come is wires that the plate is seen through, and the layer in work glows on the
 * part itself: no light may lie across the picture beside it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RigGles20::class, RigGles30::class])
class JobFlatPartTest {
    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    private val density = 3f
    private val green = 0xFF00AE42.toInt()
    private val layers = 13
    private val bar = TestModels.extruded(floatArrayOf(0f, 0f, 28f, 0f, 28f, 14f, 132f, 14f, 132f, 0f, 160f, 0f, 160f, 22f, 0f, 22f), 2.6f)
    private val matrix = TestModels.placed(95f, 149f)

    private fun sceneIn(color: Int) = JobScene(
        bed = TestModels.h2dBed, meshes = listOf(JobMesh(bar.positions, bar.indices, matrix, color)), layerHeights = FloatArray(layers) { (it + 1) * 0.2f },
    )

    private val geometry = JobGeometry(sceneIn(green))
    private val plate = JobGeometry(JobScene(bed = TestModels.h2dBed))

    private class View(val name: String, val width: Int, val height: Int, val camera: Camera)

    /** The dashboard and the full screen of a phone: as the view frames the job itself, and as a finger may turn it. */
    private val views = listOf(
        View("dash-framed", 1080, 480, JobView.framed(geometry, 1080, 480)),
        View("dash-plate", 1080, 480, Camera.fit(0f, 0f, 350f, 320f, 1080f / 480f).copy(yaw = 0f, pitch = 30f)),
        View("full-framed", 1080, 2340, JobView.framed(geometry, 1080, 2340)),
        View("full-plate", 1080, 2340, Camera(175f, 160f, 0f, 1050f, 40f, 48f)),
    )

    private fun view(name: String) = views.first { it.name == name }

    private fun draw(geometry: JobGeometry, progress: JobProgress, view: View): GlPicture {
        var failure: String? = null
        val picture = GlRig.draw(view.width, view.height) {
            JobRenderer().also { renderer ->
                renderer.onFailure = { failure = it }
                renderer.geometry = geometry
                renderer.camera = view.camera
                renderer.progress = progress
                renderer.density = density
            }
        }
        assertTrue("the renderer failed: $failure", failure == null)
        return picture
    }

    private fun layer(number: Int) = JobProgress.layer(number, layers)

    /** The part of a picture in which a place (mm) of the plate appears. */
    private fun patch(picture: GlPicture, view: View, x: Float, y: Float, z: Float, halfWidth: Int, halfHeight: Int): GlPicture {
        val p = view.camera.pixel(x, y, z, view.width, view.height)
        return picture.around(p[0], p[1], halfWidth, halfHeight)
    }

    @Test
    fun theLightOfTheLayerInWorkStaysOnThePart() {
        // The layer in work used to be a streak of light across the picture: level with the part only when the part
        // was looked at from its side, and reaching far beyond both of its ends.
        val counts = ArrayList<String>()
        for (view in views) {
            val empty = draw(plate, JobProgress.NONE, view)
            val done = GlRig.keep(draw(geometry, JobProgress.DONE, view), "flat-${view.name}-done")
            for (number in intArrayOf(0, 2, 7, 13)) {
                val progress = if (number == 0) JobProgress.NONE else layer(number)
                val picture = GlRig.keep(draw(geometry, progress, view), "flat-${view.name}-%02d".format(number))
                val beside = JobPictures.lightOffTheModel(picture, done, empty)
                counts.add("${view.name} layer $number: $beside")
                assertEquals("${view.name}, layer $number: pixels that glare beside the part", 0, beside)
            }
            assertEquals(view.name, 0, JobPictures.lightOffTheModel(done, done, empty))
        }
        println("the flat part, glaring pixels beside it: $counts")
    }

    @Test
    fun whatIsPrintedHasTheColourOfItsFilamentAndWhatIsToComeIsWires() {
        // from above, as in the full screen: the wide end of the bar, well inside its outline
        val view = view("full-plate")
        val x = 109f
        val y = 160f
        val shares = ArrayList<String>()
        fun top(progress: JobProgress, z: Float) = patch(draw(geometry, progress, view), view, x, y, z, 14, 9)

        // Nothing printed: wires where the top of the part will be, and the plate between them.
        val nothing = top(JobProgress.NONE, 2.6f)
        val wires = nothing.share(JobPictures.wire)
        val dark = nothing.share { r, g, b -> maxOf(r, g, b) < 110 }
        shares.add("nothing printed: wires $wires, dark $dark")
        assertTrue("$shares", wires in 0.03f..0.5f && dark > 0.4f)

        // While it is printed: the layer in work in the colour of the filament, neither darkened nor washed out,
        // with the wires of what is to come still above it.
        for (number in intArrayOf(2, 7, 12)) {
            val surface = top(layer(number), number * 0.2f)
            val colour = JobPictures.median(surface)
            val above = surface.share { _, _, b -> b > 150 }
            shares.add("layer $number: ${colour.toList()}, wires above it $above")
            assertTrue("$shares", colour[1] in 150..235 && colour[1] - colour[0] > 90 && colour[1] - colour[2] > 60)
            assertTrue("$shares", above in 0.03f..0.5f)
        }

        // The last layer and the finished part: nothing is to come, so there are no wires.
        for (progress in listOf(layer(13), JobProgress.DONE)) {
            val surface = top(progress, 2.6f)
            val colour = JobPictures.median(surface)
            shares.add("$progress: ${colour.toList()}")
            assertTrue("$shares", colour[1] in 150..245 && colour[1] - colour[0] > 90 && colour[1] - colour[2] > 60)
            assertEquals("$shares", 0f, surface.share { _, _, b -> b > 150 }, 0f)
        }
        println("the flat part from above: $shares")
    }

    @Test
    fun theLayerInWorkGlowsAroundThePartAndEveryLayerIsSeen() {
        val view = view("dash-framed")
        val greenBody = { r: Int, g: Int, b: Int -> g > 120 && g > r + 60 && g > b + 40 }
        val report = ArrayList<String>()
        val pictures = intArrayOf(2, 7, 12).associateWith { draw(geometry, layer(it), view) }
        val done = draw(geometry, JobProgress.DONE, view)
        val nothing = draw(geometry, JobProgress.NONE, view)

        // a line of light around the part, at the height of the layer
        for ((number, picture) in pictures) {
            val light = picture.count(condition = JobPictures.layerLight)
            // the corner of the part that is nearest to the viewer, at the top of the layer and at the plate
            val level = number * 0.2f
            val corners = listOf(95f to 149f, 255f to 149f, 95f to 171f, 255f to 171f)
            val eye = view.camera.eye()
            val nearest = corners.minBy { (cx, cy) -> hypot(cx - eye[0], cy - eye[1]) }
            val at = view.camera.pixel(nearest.first, nearest.second, level, view.width, view.height)
            val onTheLayer = picture.countAround(at[0], at[1], 6, JobPictures.layerLight)
            // What is to come stands above it, and it is no body. Half way up to the top of the part, at the corner that is
            // furthest from the viewer, the plate behind the part is seen through it, where the finished part hides the
            // plate. (At the nearest corner the layer in work is seen through it, and that one is a body.)
            val furthest = corners.maxBy { (cx, cy) -> hypot(cx - eye[0], cy - eye[1]) }
            val above = view.camera.pixel(furthest.first, furthest.second, (level + 2.6f) / 2f, view.width, view.height)
            val bodyAbove = picture.around(above[0], above[1], 3, 1).count(condition = greenBody)
            val bodyWhenDone = done.around(above[0], above[1], 3, 1).count(condition = greenBody)
            report.add(
                "layer $number: $light pixels of its light, $onTheLayer of them at the nearest corner (${at[0].toInt()}, ${at[1].toInt()}), " +
                    "$bodyAbove pixels of a body above it at the furthest corner (${above[0].toInt()}, ${above[1].toInt()}), $bodyWhenDone when all is printed",
            )
            assertTrue("$report", light > 300)
            assertTrue("$report", onTheLayer > 3)
            assertEquals("$report", 0, bodyAbove)
            // the top of layer 12 is so near to the top of the part that the place is at its very edge
            if (number < 12) assertTrue("$report", bodyWhenDone > 10)
        }
        // below the light of the layer the wall of the part has the colour of its filament
        val wall = view.camera.pixel(109f, 149f, 0.5f, view.width, view.height)
        val wallColour = JobPictures.median(pictures.getValue(12).around(wall[0], wall[1], 6, 1))
        report.add("the wall below layer 12: ${wallColour.toList()}")
        assertTrue("$report", wallColour[1] > wallColour[0] + 60 && wallColour[1] > wallColour[2] + 25)
        // no such light before the print and after it
        assertEquals(0, nothing.count(condition = JobPictures.layerLight))
        assertEquals(0, done.count(condition = JobPictures.layerLight))

        // What is printed is a body in the colour of its filament, from the first layer on; before, nothing is. (The wires
        // of what is to come and the light of the layer lie over a part of it while it is printed.)
        val bodies = listOf(nothing, pictures.getValue(2), pictures.getValue(7), pictures.getValue(12), done).map { it.count(condition = greenBody) }
        report.add("pixels of a green body with nothing, 2, 7, 12 layers and all printed: $bodies")
        assertEquals("$report", 0, bodies[0])
        for (i in 1..3) assertTrue("$report", bodies[i] > 4000 && bodies[i] < bodies[4])
        val differences = listOf(pictures.getValue(2).difference(pictures.getValue(7), 20), pictures.getValue(7).difference(pictures.getValue(12), 20))
        report.add("shares of the picture that differ between layers 2 and 7, 7 and 12: $differences")
        assertTrue("$report", differences.all { it > 0.002f })
        println("the flat part as the dashboard frames it: $report")
    }

    @Test
    fun wiresAndTheLayerInWorkAreSeenOnEveryFilament() {
        // Light that is added to what is behind it cannot be seen on white: the wires lie over the part instead, and the
        // layer in work takes the place of the colour.
        val view = view("dash-framed")
        val report = ArrayList<String>()
        for ((name, color) in listOf("white" to 0xFFFFFFFF.toInt(), "black" to 0xFF101010.toInt(), "app" to 0)) {
            val other = JobGeometry(sceneIn(color))
            val picture = GlRig.keep(draw(other, layer(7), view), "flat-$name-07")
            val done = draw(other, JobProgress.DONE, view)
            val light = picture.count(condition = JobPictures.layerLight) - done.count(condition = JobPictures.layerLight)
            // the wide end of the bar: the layer in work under the wires of what is to come
            val surface = patch(picture, view, 109f, 160f, 1.4f, 40, 10)
            val solid = patch(done, view, 109f, 160f, 2.6f, 40, 10)
            val crossed = JobPictures.apart(surface)
            report.add("$name: $light pixels of the light of the layer, wires cross $crossed of its top (${JobPictures.median(surface).toList()}, finished ${JobPictures.median(solid).toList()})")
            assertTrue("$report", light > 300)
            assertTrue("$report", crossed in 0.03f..0.6f)
        }
        println("the flat part in other filaments: $report")
    }

    @Test
    fun theWiresKeepTheirDistanceHoweverFarTheViewerIs() {
        val tanHalf = tan(Math.toRadians(Camera.FOV_Y.toDouble()) / 2).toFloat()
        var distance = 20f
        var steps = 0
        while (distance < 5000f) {
            for ((pictureHeight, density) in listOf(480 to 3f, 2340 to 3f, 1100 to 2.75f, 240 to 1f)) {
                val (spacing, between) = JobRenderer.wireSpacing(pictureHeight, distance, density).let { it[0] to it[1] }
                val dp = spacing * pictureHeight / (2f * distance * tanHalf) / density
                // a power of two (mm), the wires between every second one at least half the least distance apart, and so much dimmer the closer they are
                assertEquals("$spacing mm at $distance mm", 2.0.pow((ln(spacing.toDouble()) / ln(2.0)).roundToInt()).toFloat(), spacing, 0f)
                if (spacing > 0.25f && spacing < 256f) {
                    assertTrue("$dp dp at $distance mm", dp > 5.4f && dp < 11.1f)
                    assertEquals("$between at $dp dp", 2f - 11f / dp, between, 0.02f)
                }
                assertTrue(between in 0f..1f)
                // a little further away the wires are the same ones, or the dim ones have just gone
                val (next, nextBetween) = JobRenderer.wireSpacing(pictureHeight, distance * 1.002f, density).let { it[0] to it[1] }
                if (next == spacing) {
                    assertTrue(nextBetween <= between && between - nextBetween < 0.01f)
                } else {
                    assertEquals(spacing * 2f, next, 0f)
                    assertTrue("$between then $nextBetween", between < 0.01f && nextBetween > 0.99f)
                    steps++
                }
            }
            distance *= 1.002f
        }
        assertTrue("$steps steps", steps > 10)
        // numbers that are none do not stop the view
        for (odd in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val (spacing, between) = JobRenderer.wireSpacing(480, odd, 3f).let { it[0] to it[1] }
            assertTrue("$spacing, $between", spacing > 0f && spacing.isFinite() && between in 0f..1f)
        }
    }
}
