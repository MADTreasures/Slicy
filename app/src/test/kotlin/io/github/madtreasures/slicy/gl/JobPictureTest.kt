package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.ToolpathData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * The 3D view of a print job, drawn by the real renderer with the OpenGL of this PC. With
 * -PslicyShots=<directory> the pictures are kept for a person to look at.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RigGles20::class, RigGles30::class])
class JobPictureTest {
    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    private val density = 2.75f
    private val width = 1080
    private val height = 1100

    private fun cameraFor(geometry: JobGeometry, width: Int = this.width, height: Int = this.height) = JobView.framed(geometry, width, height)

    private fun draw(geometry: JobGeometry, progress: JobProgress, width: Int = this.width, height: Int = this.height, camera: Camera? = null): GlPicture {
        var failure: String? = null
        val picture = GlRig.draw(width, height) {
            JobRenderer().also { renderer ->
                renderer.onFailure = { failure = it }
                renderer.geometry = geometry
                renderer.camera = camera ?: cameraFor(geometry, width, height)
                renderer.progress = progress
                renderer.density = density
            }
        }
        assertTrue("the renderer failed: $failure", failure == null)
        return picture
    }

    private fun layers(height: Float, step: Float = 0.2f) = FloatArray((height / step).toInt()) { (it + 1) * step }

    private val foxMatrix = TestModels.placed(128f, 128f, turn = -70f, scale = 1.6f)

    private fun foxScene(shape: Shape, background: Int = Palette.BACKGROUND): JobScene {
        val top = shape.bounds(foxMatrix).second[2]
        return JobScene(
            bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(shape.positions, shape.indices, foxMatrix)), layerHeights = layers(top), background = background,
        )
    }

    private fun at(percent: Int, total: Int): JobProgress = when (percent) {
        0 -> JobProgress.NONE
        100 -> JobProgress.DONE
        else -> JobProgress.layer(total * percent / 100, total)
    }

    /** A pixel of a printed body, however dark its side: the gaps between the lines of light are darker. */
    private val solid = { r: Int, g: Int, b: Int -> maxOf(r, g, b) >= 100 }

    /** The part of the picture in which a place (mm) of the scene appears. */
    private fun patch(picture: GlPicture, camera: Camera, x: Float, y: Float, z: Float, halfWidth: Int = 28, halfHeight: Int = 12): GlPicture {
        val p = camera.pixel(x, y, z, picture.width, picture.height)
        return picture.around(p[0], p[1], halfWidth, halfHeight)
    }

    /**
     * How many pixels have the light of the layer in work, in the rows of the picture around a height (mm) above
     * a place on the plate: so many rows above and below as the cut through a body takes up in the picture.
     */
    private fun layerLight(picture: GlPicture, camera: Camera, x: Float, y: Float, z: Float, rows: Int = 60, columns: Int = picture.width): Int {
        val p = camera.pixel(x, y, z, picture.width, picture.height)
        return picture.around(p[0], p[1], columns, rows).count(condition = JobPictures.layerLight)
    }

    private fun plateAlone(scene: JobScene, camera: Camera, width: Int = this.width, height: Int = this.height) =
        draw(JobGeometry(JobScene(bed = scene.bed, background = scene.background)), JobProgress.NONE, width, height, camera)

    /**
     * How much the light changes from one block of 9 x 9 pixels to the next: on average and at the
     * 90th percentile. Little where a surface is smooth, much where light and dark beat against the pixels.
     */
    private fun ripple(picture: GlPicture): Pair<Float, Float> {
        val block = 9
        val columns = picture.width / block
        val rows = picture.height / block
        val means = Array(rows) { row ->
            FloatArray(columns) { column ->
                var sum = 0
                for (y in row * block until (row + 1) * block) for (x in column * block until (column + 1) * block) sum += picture.light(x, y)
                sum / (block * block).toFloat()
            }
        }
        val steps = ArrayList<Float>()
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                if (column + 1 < columns) steps.add(abs(means[row][column] - means[row][column + 1]))
                if (row + 1 < rows) steps.add(abs(means[row][column] - means[row + 1][column]))
            }
        }
        steps.sort()
        return steps.average().toFloat() to steps[steps.size * 9 / 10]
    }

    /**
     * Draws a figure that stands in the middle of the plate with nothing, 35 %, 68 % and all of it
     * printed, keeps the pictures and checks what they have to show whatever the figure is.
     */
    private fun checkFigure(scene: JobScene, name: String): Map<Int, GlPicture> {
        val geometry = JobGeometry(scene)
        val camera = cameraFor(geometry)
        val total = scene.layerHeights!!.size
        val top = geometry.top
        val pictures = HashMap<Int, GlPicture>()
        for (percent in intArrayOf(0, 35, 68, 100)) {
            pictures[percent] = GlRig.keep(draw(geometry, at(percent, total)), "$name-%03d".format(percent))
        }
        val nothing = pictures.getValue(0)
        val all = pictures.getValue(100)
        // two places on the axis of the figure: the neck at an eighth of its height, the head at 55 %
        val low = { picture: GlPicture -> patch(picture, camera, 128f, 128f, top * 0.125f) }
        val high = { picture: GlPicture -> patch(picture, camera, 128f, 128f, top * 0.55f) }

        // What is printed is a solid body. What is not is drawn with wires: a part of the pixels glows, and what is
        // behind shows between them.
        val bodies = listOf(low(all), high(all)).map { it.share(solid) }
        val lines = listOf(low(nothing), high(nothing)).map { it.share(JobPictures.wire) }
        println("$name, pixels as bright as a body where it is printed: $bodies; pixels of wires where it is not: $lines")
        assertEquals(listOf(1f, 1f), bodies)
        assertTrue("$lines", lines.all { it in 0.15f..0.8f })

        // The border between the two is where the printer works. A third: the neck as in the finished figure, the head as in the one not begun.
        val third = pictures.getValue(35)
        val twoThirds = pictures.getValue(68)
        // (the light of the layer in work falls some way down the body: a faint rest of it is allowed for)
        val differences = listOf(
            low(third).difference(low(all), 20), high(third).difference(high(nothing), 20),
            low(twoThirds).difference(low(all), 20), high(twoThirds).difference(high(all), 20),
            low(nothing).difference(low(all)), high(nothing).difference(high(all)),
        )
        println("$name, shares of differing pixels: $differences")
        for (i in 0..3) assertTrue("$differences", differences[i] < 0.01f)
        assertTrue("$differences", differences[4] > 0.9f && differences[5] > 0.9f)

        // The layer in work glows around the figure, at its height and nowhere else; not before the print and not after it.
        val lights = pictures.toSortedMap().map { (percent, picture) ->
            percent to listOf(35, 68).map { layerLight(picture, camera, 128f, 128f, scene.heightOfLayer(total * it / 100, total)) }
        }.toMap()
        println("$name, pixels in the light of the layer in work around the heights of 35 % and 68 %: $lights")
        assertTrue("$lights", lights.getValue(35)[0] > lights.getValue(100)[0] + 250 && lights.getValue(68)[1] > lights.getValue(100)[1] + 250)
        // (at 68 % there is no such light where it was at 35 %, and at 35 % none where it will be at 68 %)
        assertTrue("$lights", lights.getValue(68)[0] <= lights.getValue(100)[0] + 20 && lights.getValue(35)[1] <= 20)
        assertEquals("$lights", listOf(0, 0), lights.getValue(0))
        // It glows on the figure: no light lies across the picture beside it.
        val plate = plateAlone(scene, camera)
        val beside = pictures.toSortedMap().map { (percent, picture) -> percent to JobPictures.lightOffTheModel(picture, all, plate) }.toMap()
        println("$name, glaring pixels beside the figure: $beside")
        assertTrue("$beside", beside.values.all { it == 0 })
        return pictures
    }

    @Test
    fun aFacetedFigureWhilePrinting() {
        val scene = foxScene(TestModels.fox(3, faceted = true))
        val pictures = checkFigure(scene, "hero-lowpoly")
        val camera = cameraFor(JobGeometry(scene))
        val picture = pictures.getValue(68)

        // The plate under it: its edge glows where it is in the picture, cyan on the left and purple on the right.
        // (The figure stands in front of a part of the edge.)
        val edge = plateEdge(picture, camera, scene.bed) { it.share(solid) > 0.9f }
        println("the edge of the plate: ${edge.seen}")
        assertTrue("${edge.seen}", edge.glowing >= 12 && edge.dark == 0)

        // the light behind the figure: brighter and more blue than the corners, which have the colour of the screen
        val behind = picture[width / 2, (height * 0.2f).toInt()]
        assertTrue((behind and 0xFF) > (Palette.BACKGROUND and 0xFF) + 20)
        for ((x, y) in listOf(0 to 0, width - 1 to 0, 0 to height - 1, width - 1 to height - 1)) assertEquals(Palette.BACKGROUND, picture[x, y])

        // what is printed runs from cyan on the left over blue to purple on the right
        val neck = camera.pixel(128f, 128f, JobGeometry(scene).top * 0.2f, width, height)
        val leftSide = picture.around(neck[0] - 120f, neck[1], 12, 30).mean()
        val rightSide = picture.around(neck[0] + 120f, neck[1], 12, 30).mean()
        println("printed, left ${leftSide.toList()} right ${rightSide.toList()}")
        // cyan: green almost as strong as blue
        assertTrue("left ${leftSide.toList()}", leftSide[1] > leftSide[0] + 50 && leftSide[2] - leftSide[1] < 60)
        // towards purple: green falls behind blue, and red gains on green
        assertTrue("right ${rightSide.toList()}", rightSide[2] - rightSide[1] > 50 && rightSide[0] * leftSide[1] > leftSide[0] * rightSide[1])
        // the far right of the body is purple: more red than green
        val farRight = picture.around(neck[0] + 165f, neck[1], 8, 30).mean()
        println("printed, far right ${farRight.toList()}")
        assertTrue("far right ${farRight.toList()}", farRight[2] > 130 && farRight[0] > farRight[1])
    }

    @Test
    fun aSmoothFigureWhilePrinting() {
        val shape = TestModels.fox(6, faceted = false)
        assertEquals(81_920, shape.triangleCount)
        val scene = foxScene(shape)
        val picture = checkFigure(scene, "hero-dense").getValue(100)
        // the layers show as fine lines across the printed body: up a column of pixels the light goes down and up again and again
        val geometry = JobGeometry(scene)
        val camera = cameraFor(geometry)
        val from = camera.pixel(128f, 128f, geometry.top * 0.30f, width, height)
        val to = camera.pixel(128f, 128f, geometry.top * 0.12f, width, height)
        val column = (from[1].toInt()..to[1].toInt()).map { picture.light(from[0].toInt() - 60, it) }
        var dips = 0
        for (i in 2 until column.size - 2) {
            if (column[i] <= column[i - 1] && column[i] <= column[i + 1] && column[i] + 6 < maxOf(column[i - 2], column[i + 2])) dips++
        }
        println("layer lines: $dips dips in ${column.size} pixels, light ${column.min()}..${column.max()}")
        assertTrue("$dips dips in ${column.size} pixels", dips >= column.size / 12 && dips <= column.size / 3)
    }

    @Test
    fun aJobOfWhichOnlyTheToolPathsAreKnown() {
        val paths = TestModels.vasePaths(128f, 128f, height = 90f, radius = 42f)
        val scene = JobScene(bed = TestModels.squareBed(256.0), toolpaths = paths)
        val geometry = JobGeometry(scene)
        val camera = cameraFor(geometry)
        val pictures = HashMap<Int, GlPicture>()
        for (percent in intArrayOf(0, 35, 68, 100)) {
            pictures[percent] = GlRig.keep(draw(geometry, at(percent, paths.layerCount)), "hero-paths-%03d".format(percent))
        }
        val plate = draw(JobGeometry(JobScene(bed = scene.bed)), JobProgress.NONE, camera = camera)
        // where the axis of the vase is seen at a fifth and at 85 % of its height: the front of its wall, a little higher up
        val low = { picture: GlPicture -> patch(picture, camera, 128f, 128f, 90f * 0.2f, 25, 10) }
        val high = { picture: GlPicture -> patch(picture, camera, 128f, 128f, 90f * 0.85f, 25, 10) }
        val report = (pictures.toSortedMap().map { (percent, picture) -> "$percent %: low ${low(picture).mean().toList()} high ${high(picture).mean().toList()}" } +
            "plate alone: low ${low(plate).mean().toList()} high ${high(plate).mean().toList()}").toString()
        println("tool paths, mean colour of the wall: $report")
        fun strength(picture: GlPicture) = picture.mean().max()

        // What is printed: lines so close that they are a body, in the blue of the app.
        for (printed in listOf(low(pictures.getValue(35)), low(pictures.getValue(68)), low(pictures.getValue(100)), high(pictures.getValue(100)))) {
            val mean = printed.mean()
            assertTrue(report, mean[2] > 150 && mean[2] > mean[0] + 60)
        }
        // What is still to come: a dim mist. It is there, and it is much weaker than what is printed.
        for ((coming, empty) in listOf(high(pictures.getValue(0)) to high(plate), low(pictures.getValue(0)) to low(plate), high(pictures.getValue(35)) to high(plate), high(pictures.getValue(68)) to high(plate))) {
            assertTrue(report, strength(coming) > strength(empty) + 25)
            assertTrue(report, strength(coming) < 125 && strength(coming) < strength(high(pictures.getValue(100))) - 60)
        }
        // The border is where the printer works: at 35 % the foot is as in the finished job, the top as in the one not begun.
        assertTrue(low(pictures.getValue(35)).difference(low(pictures.getValue(100))) < 0.01f)
        assertTrue(high(pictures.getValue(35)).difference(high(pictures.getValue(0))) < 0.01f)
        assertTrue(low(pictures.getValue(0)).difference(low(pictures.getValue(100))) > 0.9f)

        // the wall has a shape: the light falls on it from the left, so its brightness changes around the vase
        val across = (-3..3).map { step ->
            val p = camera.pixel(128f, 128f, 45f, width, height)
            pictures.getValue(100).around(p[0] + step * 60f, p[1], 12).mean()
        }
        val brightness = across.map { it.max() }
        println("tool paths, the finished wall from left to right: ${across.map { it.toList() }}")
        assertTrue("$brightness", brightness.max() - brightness.min() > 40)
        // cyan and blue on the left, towards purple on the right: there the red comes up to the green
        assertTrue(across.first()[1] > across.first()[0] + 60)
        assertTrue(across.last()[0] - across.last()[1] > across.first()[0] - across.first()[1] + 40)

        // The layer in work is the brightest of the lines: on the vase itself, and neither before the print nor after it.
        val newest = { r: Int, g: Int, b: Int -> r > 165 && g > 210 && b > 225 }
        fun newestAt(percent: Int, z: Float): Int {
            val p = camera.pixel(128f, 128f, z, width, height)
            return pictures.getValue(percent).around(p[0], p[1], width, 50).count(condition = newest)
        }
        val lights = listOf(newestAt(35, 90f * 0.35f), newestAt(68, 90f * 0.68f), newestAt(68, 90f * 0.35f), newestAt(100, 45f), newestAt(0, 45f))
        val beside = listOf(0, 35, 68).map { JobPictures.lightOffTheModel(pictures.getValue(it), pictures.getValue(100), plate) }
        println("tool paths, pixels of the newest layer at 35 % and 68 %, at 68 % where it was at 35 %, when done and before: $lights; glaring pixels beside the vase: $beside")
        assertTrue("$lights", lights[0] > 150 && lights[1] > 150)
        assertTrue("$lights", lights[2] < 30 && lights[3] < 30 && lights[4] < 30)
        assertEquals(listOf(0, 0, 0), beside)
    }

    @Test
    fun objectsPrintedOneAfterTheOtherAreEachShownAsFarAsTheyArePrinted() {
        // Printed object after object: first the left box (20 mm, layers 1 to 100), then the right one (30 mm, layers
        // 101 to 250). The printer counts its layers on from one object to the next.
        val cube = TestModels.cube(20f)
        val orange = 0xFFFF7A1A.toInt()
        val left = Mat4.box(40f, 108f, 0f, 1f, 1f, 1f)
        val right = Mat4.box(160f, 108f, 0f, 1f, 1f, 1.5f)
        val heights = FloatArray(250) { if (it < 100) (it + 1) * 0.2f else (it - 99) * 0.2f }
        fun scene(known: Boolean) = JobScene(
            bed = TestModels.squareBed(256.0),
            meshes = listOf(
                JobMesh(cube.positions, cube.indices, left, orange, run = if (known) 0 else -1),
                JobMesh(cube.positions, cube.indices, right, orange, run = if (known) 1 else -1),
            ),
            layerHeights = heights,
            totalHeight = 30f,
        )
        val geometry = JobGeometry(scene(known = true))
        val camera = cameraFor(geometry)
        // the colour of the filament, also on the side of a box that turns away from the light
        val orangeBody = { r: Int, g: Int, b: Int -> r > 90 && r > b + 50 && r > g + 30 }
        // (looked at in the middle of the left side of the box whose middle is at x)
        fun printed(picture: GlPicture, x: Float, z: Float) = patch(picture, camera, x - 10f, 118f, z, 8, 4).share(orangeBody)
        val first = GlRig.keep(draw(geometry, JobProgress.layer(50, 250)), "hero-by-object-first")
        val second = GlRig.keep(draw(geometry, JobProgress.layer(175, 250)), "hero-by-object-second")
        val done = draw(geometry, JobProgress.DONE)
        val report = listOf(
            "first: left at 5 and 15 mm ${printed(first, 50f, 5f)} ${printed(first, 50f, 15f)}, right at 5 mm ${printed(first, 170f, 5f)}",
            "second: left at 18 mm ${printed(second, 50f, 18f)}, right at 5 and 25 mm ${printed(second, 170f, 5f)} ${printed(second, 170f, 25f)}",
        ).toString()
        println("printed object after object, shares of the printed colour: $report")
        // While the left box is printed, it is solid up to its layer, and of the right one nothing is printed yet.
        assertTrue(report, printed(first, 50f, 5f) > 0.9f && printed(first, 50f, 15f) < 0.1f)
        assertTrue(report, printed(first, 170f, 5f) < 0.1f)
        // While the right box is printed, the left one is finished: whole, and as it is when the job is done.
        assertTrue(report, printed(second, 50f, 18f) > 0.9f)
        assertTrue(report, printed(second, 170f, 5f) > 0.9f && printed(second, 170f, 25f) < 0.1f)
        val leftBox = { picture: GlPicture -> patch(picture, camera, 50f, 118f, 10f, 70, 90) }
        assertTrue("the finished box differs from the done job in ${leftBox(second).difference(leftBox(done), 12)}", leftBox(second).difference(leftBox(done), 12) < 0.01f)
        // the light of the layer in work is on the box in work alone
        assertTrue(layerLight(second, camera, 170f, 118f, 15f, rows = 40, columns = 60) - layerLight(done, camera, 170f, 118f, 15f, rows = 40, columns = 60) > 50)
        assertEquals(0, JobPictures.lightOffTheModel(second, done, plateAlone(scene(true), camera)))

        // A job of which it is not known which body is printed when (a snapshot of an older version) shows nothing as
        // printed before it is finished, rather than objects that are not.
        val unknown = draw(JobGeometry(scene(known = false)), JobProgress.layer(175, 250), camera = camera)
        assertTrue(printed(unknown, 50f, 5f) < 0.1f && printed(unknown, 170f, 5f) < 0.1f)
        assertTrue(printed(draw(JobGeometry(scene(known = false)), JobProgress.DONE, camera = camera), 170f, 25f) > 0.9f)
    }

    @Test
    fun toolPathsPrintedOneAfterTheOtherAreToldApartByTheirPlaceInTheJob() {
        // The taller vase first (60 mm, layers 1 to 300), then the lower one (40 mm, layers 301 to 500).
        val tall = TestModels.vasePaths(70f, 128f, height = 60f, radius = 25f)
        val low = TestModels.vasePaths(185f, 128f, height = 40f, radius = 25f)
        val shift = tall.vertexCount
        val paths = ToolpathData(
            tall.positions + low.positions, tall.roles + low.roles, tall.filaments + low.filaments,
            tall.indices + IntArray(low.indices.size) { if (low.indices[it] < 0) low.indices[it] else low.indices[it] + shift },
            tall.layerIndexEnd + IntArray(low.layerCount) { low.layerIndexEnd[it] + tall.indices.size },
            tall.layerZ + low.layerZ,
        )
        val scene = JobScene(bed = TestModels.squareBed(256.0), toolpaths = paths, layerHeights = paths.layerZ)
        assertEquals(60f, scene.height, 0.001f)
        val geometry = JobGeometry(scene)
        val camera = cameraFor(geometry)
        val first = GlRig.keep(draw(geometry, JobProgress.layer(300, 500)), "hero-paths-by-object-first")
        val second = GlRig.keep(draw(geometry, JobProgress.layer(400, 500)), "hero-paths-by-object-second")
        val done = draw(geometry, JobProgress.DONE)
        val none = draw(geometry, JobProgress.NONE)
        // how much a place on the wall of a vase differs from the same place in another picture
        fun apart(picture: GlPicture, other: GlPicture, x: Float, z: Float) =
            patch(picture, camera, x, 128f, z, 20, 8).difference(patch(other, camera, x, 128f, z, 20, 8), 12)
        val report = listOf(
            "first: tall at 50 mm from done ${apart(first, done, 70f, 50f)}, low at 20 mm from none ${apart(first, none, 185f, 20f)}",
            "second: tall at 50 mm from done ${apart(second, done, 70f, 50f)}, low at 10 mm from done ${apart(second, done, 185f, 10f)}",
            "none and done: ${apart(none, done, 70f, 50f)} ${apart(none, done, 185f, 10f)}",
        ).toString()
        println("tool paths printed object after object, shares of differing pixels: $report")
        // (the two pictures that are compared differ, else the comparisons below would prove nothing)
        assertTrue(report, apart(none, done, 70f, 50f) > 0.5f && apart(none, done, 185f, 10f) > 0.5f)
        // the tall vase is finished, the low one not begun, though its lines lie lower than the top of the tall one
        assertTrue(report, apart(first, done, 70f, 50f) < 0.02f && apart(first, none, 185f, 20f) < 0.02f)
        // the tall one stays finished while the low one is printed up to its layer
        assertTrue(report, apart(second, done, 70f, 50f) < 0.02f && apart(second, done, 185f, 10f) < 0.02f)
    }

    @Test
    fun kindsOfLineThatAreHiddenAreNotDrawn() {
        val paths = TestModels.vasePaths(128f, 128f, height = 90f, radius = 42f)
        val bed = TestModels.squareBed(256.0)
        val all = JobGeometry(JobScene(bed = bed, toolpaths = paths))
        val camera = cameraFor(all)
        val body = { r: Int, g: Int, b: Int -> b > 150 && r + g + b > 300 }
        // a pixel that a line covers, however the light falls on it: brighter than the dark and the light behind the job
        val covered = { r: Int, g: Int, b: Int -> maxOf(r, g, b) > 100 }
        val plate = draw(JobGeometry(JobScene(bed = bed)), JobProgress.NONE, camera = camera)
        for (progress in listOf(JobProgress.DONE, JobProgress.NONE)) {
            val whole = draw(all, progress, camera = camera)
            // without the two walls the infill is left: the body is narrower by the walls
            val inside = draw(JobGeometry(JobScene(bed = bed, toolpaths = paths, hiddenRoles = setOf(1, 2))), progress, camera = camera)
            // the vase is made of five kinds of line: without them all there is the plate and nothing on it
            val nothing = draw(JobGeometry(JobScene(bed = bed, toolpaths = paths, hiddenRoles = setOf(1, 2, 4, 7, 12))), progress, camera = camera)
            if (progress == JobProgress.DONE) GlRig.keep(inside, "hero-paths-without-walls")
            val counts = listOf(whole, inside, nothing, plate).map { it.count(0.2f, 0.1f, 0.8f, 0.8f, body) }
            val areas = listOf(whole, inside).map { it.count(0.2f, 0.1f, 0.8f, 0.8f, covered) }
            val differences = listOf(whole.difference(inside), whole.difference(nothing))
            println("$progress: pixels of a body with all kinds of line, without walls, without any, on the empty plate: $counts; covered with all kinds and without walls: $areas; shares of differing pixels: $differences")
            assertTrue("$differences", differences[0] > 0.01f && differences[1] > 0.15f)
            // (the light behind the job and its shadow on the plate stay: the picture is not that of the empty plate)
            assertTrue("$counts", counts[2] <= counts[3])
            // (looked at above the far edge of the plate, which glows behind the vase)
            val upper = camera.pixel(128f, 128f, 62f, width, height)
            assertEquals(0, nothing.around(upper[0], upper[1], 100, 80).count(condition = body))
            assertTrue(nothing.around(upper[0], upper[1], 100, 80).difference(whole.around(upper[0], upper[1], 100, 80)) > 0.9f)
            if (progress == JobProgress.DONE) {
                assertTrue("$counts", counts[0] > 60_000)
                // Without the walls the body is narrower by them. (Counted by the pixels that lines cover: the infill
                // gets an even light, the walls are darker where they turn away from it.)
                assertTrue("$areas", areas[1] in areas[0] / 2..areas[0] * 97 / 100)
                assertTrue("$counts", counts[1] >= counts[0] / 2)
                // Without the walls the infill shows: its lines cross those of the layer below, and the layers are less
                // than two pixels apart. No waves of light and dark may beat against the pixels: the infill is at least
                // as even as the finished wall, whose light changes smoothly around the vase.
                val middle = camera.pixel(128f, 128f, 45f, width, height)
                val infill = ripple(inside.around(middle[0], middle[1], 150, 200))
                val wall = ripple(whole.around(middle[0], middle[1], 150, 200))
                println("the light from one block of the picture to the next (mean, 90th percentile): infill $infill, wall $wall")
                assertTrue("$infill", infill.first < 3f && infill.second < 6f)
            }
        }
    }

    @Test
    fun anEmptyJobShowsThePlate() {
        for ((bed, name) in listOf(TestModels.h2dBed to "hero-empty-h2d", TestModels.squareBed(180.0) to "hero-empty-180")) {
            val geometry = JobGeometry(JobScene(bed = bed))
            assertTrue(geometry.isEmpty)
            val camera = cameraFor(geometry)
            // whatever the printer says about its progress: there is nothing to cut
            for (progress in listOf(JobProgress.NONE, JobProgress.layer(40, 100), JobProgress.height(25f), JobProgress.DONE)) {
                val picture = draw(geometry, progress)
                if (progress == JobProgress.NONE) GlRig.keep(picture, name)
                // the four corners of the plate glow
                var highest = height.toFloat()
                for ((x, y) in listOf(bed.min.x to bed.min.y, bed.max.x to bed.min.y, bed.max.x to bed.max.y, bed.min.x to bed.max.y)) {
                    val p = camera.pixel(x.toFloat(), y.toFloat(), 0f, width, height)
                    highest = minOf(highest, p[1])
                    assertTrue("corner $x, $y at ${p.toList()}", p[0] in 20f..width - 20f && p[1] in 20f..height - 20f)
                    assertTrue("corner $x, $y for $progress", picture.countAround(p[0], p[1], 6) { r, g, b -> b > 150 && r + g + b > 330 } > 3)
                }
                // and nothing stands on it: above the plate there is the soft light of the background only
                assertEquals(0, picture.count(0f, 0f, 1f, (highest - 40f) / height) { r, g, b -> r + g + b > 330 })
            }
        }
    }

    @Test
    fun severalObjectsAndTheirColours() {
        val fox = TestModels.fox(3, faceted = true)
        val cube = TestModels.cube(40f)
        val orange = 0xFFFF7A1A.toInt()
        // a copy that the user has mirrored: the engine hands over a matrix that turns it inside out
        val mirror = Mat4.multiply(TestModels.placed(200f, 150f, turn = 200f), Mat4.box(0f, 0f, 0f, -1f, 1f, 1f))
        val meshes = listOf(
            JobMesh(fox.positions, fox.indices, TestModels.placed(70f, 150f, turn = -70f)),
            JobMesh(fox.positions, fox.indices, mirror),
            JobMesh(cube.positions, cube.indices, TestModels.placed(110f, 50f, turn = 15f), orange),
        )
        val scene = JobScene(bed = TestModels.squareBed(256.0), meshes = meshes)
        val geometry = JobGeometry(scene)
        assertEquals(listOf(false, true, false), geometry.parts.map { it.inverted })
        assertEquals(117f, geometry.top, 3f)
        val camera = cameraFor(geometry)
        val half = GlRig.keep(draw(geometry, JobProgress.height(30f)), "hero-several")
        // the cube is 40 mm tall: printed up to 30 mm in its own colour, lines above
        val orangeBody = { r: Int, g: Int, b: Int -> r > 150 && r > b + 50 && r > g + 20 }
        val axis = Mat4.transform(meshes[2].matrix, 20f, 20f, 0f)
        val below = patch(half, camera, axis[0], axis[1], 10f, 10, 10)
        val above = patch(half, camera, axis[0], axis[1], 36f, 10, 4)
        assertTrue("the printed part of the cube: ${below.mean().toList()}", below.share(orangeBody) > 0.9f)
        assertTrue("the part of the cube to come: ${above.mean().toList()}", above.share(orangeBody) < 0.1f)
        // Through the cut one looks into the cube, onto the surface that is being printed: it has the colour of the
        // filament too, not the cyan of the app (seen from above, it is most of what shows of the cube). The light of
        // the layer in work lies over it: against the same cube in the colours of the app it is orange.
        val appColours = JobGeometry(JobScene(bed = scene.bed, meshes = meshes.mapIndexed { i, m -> if (i == 2) JobMesh(m.positions, m.indices, m.matrix) else m }))
        val cutPlace = Mat4.transform(meshes[2].matrix, 20f, 10f, 30f)
        val cutSurface = patch(half, camera, cutPlace[0], cutPlace[1], cutPlace[2], 12, 2).mean()
        val cutInAppColours = patch(draw(appColours, JobProgress.height(30f), camera = camera), camera, cutPlace[0], cutPlace[1], cutPlace[2], 12, 2).mean()
        println("the cut surface of the cube: ${cutSurface.toList()}, in the colours of the app: ${cutInAppColours.toList()}")
        // (warmer by far: red gains on blue)
        assertTrue("${cutSurface.toList()} against ${cutInAppColours.toList()}", (cutSurface[0] - cutSurface[2]) - (cutInAppColours[0] - cutInAppColours[2]) > 60)
        // all three are solid when the job is done
        val done = GlRig.keep(draw(geometry, JobProgress.DONE), "hero-several-done")
        // both figures are cut at the same height, each with the light of the layer in work around it and none beside it
        val lights = listOf(70f to 150f, 200f to 150f).map { (x, y) ->
            layerLight(half, camera, x, y, 30f, rows = 50, columns = 110) - layerLight(done, camera, x, y, 30f, rows = 50, columns = 110)
        }
        println("the light of the layer in work around the two figures: $lights")
        assertTrue("$lights", lights.all { it > 100 })
        assertEquals(0, JobPictures.lightOffTheModel(half, done, plateAlone(scene, camera)))
        for ((x, y) in listOf(70f to 150f, 200f to 150f)) assertEquals(1f, patch(done, camera, x, y, 60f, 14, 8).share(solid), 0f)

        // The mirrored copy must look like a body, not like the inside of one: the same body with its corners
        // mirrored beforehand and its triangles turned round gives the same picture.
        val mirrored = Shape(
            FloatArray(fox.positions.size) { if (it % 3 == 0) -fox.positions[it] else fox.positions[it] },
            IntArray(fox.indices.size) { fox.indices[it - it % 3 + (2 - it % 3)] },
        )
        val twin = JobGeometry(JobScene(bed = scene.bed, meshes = listOf(meshes[0], JobMesh(mirrored.positions, mirrored.indices, TestModels.placed(200f, 150f, turn = 200f)), meshes[2])))
        assertEquals(listOf(false, false, false), twin.parts.map { it.inverted })
        for (progress in listOf(JobProgress.height(30f), JobProgress.DONE)) {
            val a = draw(geometry, progress, camera = camera)
            val b = draw(twin, progress, camera = camera)
            assertTrue("mirrored and turned differ in ${a.difference(b, 12)} of the picture", a.difference(b, 12) < 0.002f)
        }
    }

    @Test
    fun viewsOfEveryShape() {
        val scene = foxScene(TestModels.fox(3, faceted = true))
        val geometry = JobGeometry(scene)
        val total = scene.layerHeights!!.size
        for ((w, h, name) in listOf(Triple(1600, 900, "hero-landscape"), Triple(700, 1300, "hero-narrow"), Triple(300, 240, "hero-small"))) {
            val picture = GlRig.keep(draw(geometry, at(68, total), w, h), name)
            // the figure is in the picture and not cut off: nothing of it at the borders, and the borders have the colour of the screen
            assertTrue(picture.count(0.2f, 0.1f, 0.8f, 0.9f, solid) > w * h / 40)
            assertEquals(0, picture.count(0f, 0f, 1f, 0.03f, solid))
            assertEquals(0, picture.count(0f, 0f, 0.03f, 1f, solid))
            assertEquals(0, picture.count(0.97f, 0f, 1f, 1f, solid))
            for ((x, y) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1)) assertEquals(Palette.BACKGROUND, picture[x, y])
            // the cut and the light of the layer in work are where the camera says the layer is, and no light lies beside the figure
            val camera = cameraFor(geometry, w, h)
            val done = draw(geometry, JobProgress.DONE, w, h)
            val level = scene.heightOfLayer(total * 68 / 100, total)
            val light = layerLight(picture, camera, 128f, 128f, level, rows = h / 14) - layerLight(done, camera, 128f, 128f, level, rows = h / 14)
            assertTrue("$name: $light", light > w / 12)
            assertEquals(name, 0, JobPictures.lightOffTheModel(picture, done, plateAlone(scene, camera, w, h)))
        }
    }

    @Test
    fun thePictureEndsInTheColourOfTheScreenAroundIt() {
        val screen = 0xFF1B2A3C.toInt()
        val scene = foxScene(TestModels.fox(3, faceted = true), background = screen)
        val picture = GlRig.keep(draw(JobGeometry(scene), JobProgress.height(90f)), "hero-other-background")
        for (x in 0 until width step 53) {
            assertEquals(screen, picture[x, 0])
            assertEquals(screen, picture[x, height - 1])
        }
        for (y in 0 until height step 53) {
            assertEquals(screen, picture[0, y])
            assertEquals(screen, picture[width - 1, y])
        }
    }

    @Test
    fun aMillionTriangles() {
        val shape = TestModels.fox(8, faceted = false)
        assertEquals(1_310_720, shape.triangleCount)
        val scene = foxScene(shape)
        var start = System.nanoTime()
        val geometry = JobGeometry(scene)
        val prepared = (System.nanoTime() - start) / 1e9
        val camera = cameraFor(geometry)
        val total = scene.layerHeights!!.size
        var first = 0.0
        var next = 0.0
        var failure: String? = null
        val picture = GlRig.session(width, height) {
            val renderer = JobRenderer()
            renderer.onFailure = { failure = it }
            renderer.geometry = geometry
            renderer.camera = camera
            renderer.progress = at(68, total)
            renderer.density = density
            start(renderer)
            start = System.nanoTime()
            frame()
            first = (System.nanoTime() - start) / 1e9
            start = System.nanoTime()
            val second = frame()
            next = (System.nanoTime() - start) / 1e9
            second
        }
        println("1.3 million triangles: prepared in %.2f s, first frame in %.2f s, next frame in %.2f s (software rendering)".format(prepared, first, next))
        assertFalse("the renderer failed: $failure", failure != null)
        GlRig.keep(picture, "hero-million-068")
        assertEquals(1f, patch(picture, camera, 128f, 128f, geometry.top * 0.2f).share(solid), 0f)
        assertEquals(1f, patch(picture, camera, 128f, 128f, geometry.top * 0.55f).share(solid), 0f)
        assertTrue(layerLight(picture, camera, 128f, 128f, scene.heightOfLayer(total * 68 / 100, total)) > 150)
        // the lines of light above are few, though the body has two million edges
        val wire = geometry.parts.single().wire.size / MeshEdges.STRIDE
        assertTrue("$wire lines", wire in 200..MeshEdges.WIRE_LINES)
    }

    @Test
    fun theProgressGlidesToItsNewPlaceAndThenTheViewRests() {
        val scene = foxScene(TestModels.fox(3, faceted = true))
        val geometry = JobGeometry(scene)
        val camera = cameraFor(geometry, 540, 550)
        var now = 5_000_000_000L
        var asked = 0
        val fresh = { mm: Float ->
            GlRig.draw(540, 550) {
                JobRenderer().also {
                    it.geometry = geometry
                    it.camera = camera
                    it.progress = JobProgress.height(mm)
                }
            }
        }
        val at20 = fresh(20f)
        val at150 = fresh(150f)
        val at60 = fresh(60f)
        GlRig.session(540, 550) {
            val renderer = JobRenderer()
            renderer.clock = { now }
            renderer.onMoving = { asked++ }
            renderer.geometry = geometry
            renderer.camera = camera
            renderer.progress = JobProgress.height(20f)
            start(renderer)
            // the first picture shows the progress where it is, and nothing asks for another frame
            assertEquals(0f, frame().difference(at20, 0), 0f)
            now += 16_000_000
            assertEquals(0f, frame().difference(at20, 0), 0f)
            assertEquals(0, asked)

            renderer.progress = JobProgress.height(150f)
            val distances = ArrayList<Float>()
            var frames = 0
            while (true) {
                val before = asked
                val picture = frame()
                frames++
                distances.add(picture.difference(at150, 0))
                if (asked == before) break
                check(frames < 600) { "the progress never arrives" }
                now += 16_000_000
            }
            println("a glide of 130 mm: $frames frames of 16 ms, share of the picture that differs from the end: ${distances.filterIndexed { i, _ -> i % 12 == 0 }}")
            // it takes its time, it comes closer with every frame, and it arrives exactly
            assertTrue("$frames frames", frames in 40..300)
            assertEquals(distances[0], at20.difference(at150, 0), 0f)
            for (i in 12 until distances.size step 12) assertTrue("frame $i: $distances", distances[i] <= distances[i - 12])
            assertTrue(distances[frames / 4] > 0.001f && distances[frames / 4] < distances[0])
            assertEquals(0f, distances.last(), 0f)
            // then it rests
            val restingAt = asked
            now += 16_000_000
            assertEquals(0f, frame().difference(at150, 0), 0f)
            assertEquals(restingAt, asked)

            // a frame that comes late (the app was busy) does not make the progress leap to its end
            renderer.progress = JobProgress.height(20f)
            frame()
            now += 10_000_000_000
            val late = frame()
            assertTrue(late.difference(at20, 0) > 0.001f && late.difference(at150, 0) > 0.001f)
            assertTrue(asked > restingAt + 1)

            // without gliding: there at the next frame
            renderer.progress = JobProgress.height(60f)
            renderer.settle()
            val settledAt = asked
            assertEquals(0f, frame().difference(at60, 0), 0f)
            assertEquals(settledAt, asked)

            // another job is shown as it is, without gliding from where the one before was
            val other = JobGeometry(scene)
            renderer.geometry = other
            renderer.progress = JobProgress.height(150f)
            assertEquals(0f, frame().difference(at150, 0), 0f)
            assertEquals(settledAt, asked)
        }
    }

    @Test
    fun aProgressBeyondAnyPrintComesToRestToo() {
        // Numbers that no print reaches, from a confused printer or for a job whose height is not known: the view
        // still arrives somewhere and stops asking for frames, instead of drawing on for ever.
        val fox = foxScene(TestModels.fox(3, faceted = true))
        // a job whose last layer lies far beyond what any printer could print
        val absurd = JobScene(bed = fox.bed, meshes = fox.meshes, layerHeights = floatArrayOf(0.2f, 3e5f))
        val empty = JobGeometry(JobScene())
        val cases = listOf(
            empty to JobProgress.height(Float.POSITIVE_INFINITY),
            empty to JobProgress.height(1e7f),
            empty to JobProgress.height(3e5f),
            JobGeometry(fox) to JobProgress.height(Float.POSITIVE_INFINITY),
            JobGeometry(absurd) to JobProgress.layer(2, 2),
            JobGeometry(absurd) to JobProgress.height(Float.POSITIVE_INFINITY),
        )
        for ((geometry, target) in cases) {
            var now = 1_000_000_000L
            var asked = 0
            var frames = 0
            GlRig.session(160, 160) {
                val renderer = JobRenderer()
                renderer.clock = { now }
                renderer.onMoving = { asked++ }
                renderer.geometry = geometry
                renderer.camera = JobView.framed(geometry, 160, 160)
                renderer.progress = JobProgress.height(25f)
                start(renderer)
                frame()
                renderer.progress = target
                while (frames < 1000) {
                    val before = asked
                    frame()
                    frames++
                    if (asked == before) break
                    now += 16_000_000
                }
            }
            println("from 25 mm to $target on a job ${geometry.top} mm tall: at rest after $frames frames")
            assertTrue("$target on a job ${geometry.top} mm tall: $frames frames", frames < 400)
        }
    }

    @Test
    fun anArrayOfManyBoxesHasLinesOnEveryBox() {
        // 900 boxes with 10800 edges at a right angle, where the wireframe takes 6000 lines: they must be spread over all boxes
        val n = 30
        val pitch = 4f
        val size = 2.4f
        val boxes = TestModels.boxes(n, pitch, size, height = 6f)
        val corner = 128f - ((n - 1) * pitch + size) / 2f
        val matrix = TestModels.placed(corner, corner)
        val scene = JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(boxes.positions, boxes.indices, matrix)), layerHeights = layers(6f))
        val geometry = JobGeometry(scene)
        assertEquals(MeshEdges.WIRE_LINES * MeshEdges.STRIDE, geometry.parts.single().wire.size)
        val total = scene.layerHeights!!.size
        // as the view shows it first, and from high above, where the boxes do not hide each other
        GlRig.keep(draw(geometry, at(33, total)), "hero-boxes-033")
        val above = Camera.frame(geometry.low, geometry.high, width.toFloat() / height, JobView.FILL, slope = 65f)
        val lines = GlRig.keep(draw(geometry, JobProgress.NONE, camera = above), "hero-boxes-above")
        // the same without the lines: the faint bodies alone (in arrays of their own: the edges are kept by the arrays)
        val alone = JobScene(bed = scene.bed, meshes = listOf(JobMesh(boxes.positions.copyOf(), boxes.indices.copyOf(), matrix)), layerHeights = scene.layerHeights)
        val bodies = draw(JobGeometry(alone, wires = false), JobProgress.NONE, camera = above)
        // What the lines add at every box: the share of the pixels where the box is in the picture that they make brighter.
        // (The lines of a box are on its outline, and their light reaches a few pixels to either side.)
        val added = Array(n) { row ->
            FloatArray(n) { column ->
                val x0 = corner + column * pitch
                val y0 = corner + row * pitch
                val corners = (0 until 8).map { k -> above.pixel(x0 + (k and 1) * size, y0 + (k shr 1 and 1) * size, (k shr 2) * 6f, width, height) }
                var brighter = 0
                var all = 0
                for (y in corners.minOf { it[1] }.toInt().coerceAtLeast(0)..corners.maxOf { it[1] }.toInt().coerceAtMost(height - 1)) {
                    for (x in corners.minOf { it[0] }.toInt().coerceAtLeast(0)..corners.maxOf { it[0] }.toInt().coerceAtMost(width - 1)) {
                        all++
                        if ((lines[x, y] and 0xFF) > (bodies[x, y] and 0xFF) + 30) brighter++
                    }
                }
                brighter.toFloat() / all
            }
        }
        val shares = added.flatMap { it.toList() }.sorted()
        println("what the lines add over each of the 900 boxes: least %.3f, tenth %.3f, middle %.3f, most %.3f".format(shares[0], shares[90], shares[450], shares[899]))
        println("the least of each row of boxes: " + added.joinToString(" ") { "%.2f".format(it.min()) })
        for (row in 0 until n) {
            for (column in 0 until n) assertTrue("the box in row $row, column $column: ${added[row][column]}", added[row][column] > 0.05f)
        }
    }

    /**
     * For each of the [places] (x, y, z in mm on the plate), how much brighter the lines of a job
     * make its picture [lines] than [bodies], the same picture without lines: at the pixel within 2
     * pixels of where the place appears where they add most.
     */
    private fun added(lines: GlPicture, bodies: GlPicture, camera: Camera, places: List<FloatArray>): List<Int> = places.map { place ->
        val p = camera.pixel(place[0], place[1], place[2], width, height)
        var most = Int.MIN_VALUE
        for (y in (p[1].toInt() - 2).coerceAtLeast(0)..(p[1].toInt() + 2).coerceAtMost(height - 1)) {
            for (x in (p[0].toInt() - 2).coerceAtLeast(0)..(p[0].toInt() + 2).coerceAtMost(width - 1)) most = maxOf(most, lines.light(x, y) - bodies.light(x, y))
        }
        most
    }

    @Test
    fun linesThinnedOutAreStillWholeLines() {
        // Bodies with more edges at one angle than the wireframe takes (6000): the rim of a cone of 40,000 pieces, the border
        // of a disc of 100,000, and a plate with 100 holes whose rims are 25,600 short pieces beside its long sides. What is
        // kept of them has to show the rims of the cone and the disc as lines all around, and the sides of the plate whole.
        // (The rims of the holes keep a share of their pieces, from all around each of them: see MeshEdgesTest.)
        val plate = TestModels.perforatedPlate(10, 10f, radius = 3f, thickness = 5f, segments = 128)
        val bodies = listOf(
            // (the cone and the disc 10 mm above the plate: the job view draws no lines at the height of the plate, which is
            // printed with the first layer)
            Triple("cone", TestModels.cone(40_000, radius = 40f, height = 30f), TestModels.placed(128f, 128f).also { it[14] = 10f }),
            Triple("disc", TestModels.disc(100_000, radius = 50f), TestModels.placed(128f, 128f).also { it[14] = 10f }),
            Triple("plate-holes", plate, TestModels.placed(78f, 78f)),
        )
        for ((name, shape, matrix) in bodies) {
            val scene = JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(shape.positions, shape.indices, matrix)))
            val geometry = JobGeometry(scene)
            assertEquals(name, MeshEdges.WIRE_LINES * MeshEdges.STRIDE, geometry.parts.single().wire.size)
            // as the view shows it first, and from high above, where nothing hides the rims
            GlRig.keep(draw(geometry, JobProgress.NONE), "hero-$name")
            val above = Camera.frame(geometry.low, geometry.high, width.toFloat() / height, JobView.FILL, slope = 65f)
            val lines = GlRig.keep(draw(geometry, JobProgress.NONE, camera = above), "hero-$name-above")
            val alone = JobScene(bed = scene.bed, meshes = listOf(JobMesh(shape.positions.copyOf(), shape.indices.copyOf(), matrix)))
            val without = draw(JobGeometry(alone, wires = false), JobProgress.NONE, camera = above)
            // every half degree of a rim, every millimetre of the sides of the plate
            val places = ArrayList<FloatArray>()
            fun rim(x: Float, y: Float, z: Float, radius: Float) {
                for (k in 0 until 720) places.add(floatArrayOf(x + radius * kotlin.math.cos(k * Math.PI / 360).toFloat(), y + radius * kotlin.math.sin(k * Math.PI / 360).toFloat(), z))
            }
            when (name) {
                "cone" -> rim(128f, 128f, 10f, 40f)
                "disc" -> rim(128f, 128f, 10f, 50f)
                else -> for (k in 0..100) {
                    val along = 78f + k
                    places.add(floatArrayOf(along, 78f, 5f))
                    places.add(floatArrayOf(along, 178f, 5f))
                    places.add(floatArrayOf(78f, along, 5f))
                    places.add(floatArrayOf(178f, along, 5f))
                }
            }
            val light = added(lines, without, above, places)
            val shown = light.count { it > 40 }
            println("$name: the lines are seen at $shown of ${places.size} places along the rim or the sides, adding light ${light.min()}..${light.max()}")
            assertEquals(name, places.size, shown)
        }
    }

    @Test
    fun smallFiguresAmongManyObjectsDoNotTurnIntoGlare() {
        // Eight objects on the large plate, among them figures 47 mm tall. Seen from far, the edges of such a small
        // figure lie close together: their halos must not merge into one white glare, the figure is still seen.
        val fox = TestModels.fox(3, faceted = true)
        val cube = TestModels.cube(30f)
        val colors = intArrayOf(0, 0xFFFF7A1A.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF20C020.toInt(), 0, 0xFFE02020.toInt(), 0xFF2040FF.toInt())
        val places = listOf(20f to 20f, 300f to 20f, 300f to 270f, 20f to 270f, 160f to 140f, 90f to 200f, 230f to 90f, 200f to 230f)
        val meshes = places.mapIndexed { i, (x, y) ->
            if (i % 2 == 0) {
                JobMesh(cube.positions, cube.indices, TestModels.placed(x, y, turn = i * 10f), colors[i])
            } else {
                JobMesh(fox.positions, fox.indices, TestModels.placed(x + 15f, y + 15f, turn = -70f + i * 30f, scale = 0.4f), colors[i])
            }
        }
        val geometry = JobGeometry(JobScene(bed = TestModels.h2dBed, meshes = meshes))
        val camera = cameraFor(geometry)
        val picture = GlRig.keep(draw(geometry, JobProgress.height(15f)), "hero-crowd")
        val plate = draw(JobGeometry(JobScene(bed = TestModels.h2dBed)), JobProgress.NONE, camera = camera)
        val white = { r: Int, g: Int, b: Int -> r > 240 && g > 240 && b > 240 }
        val lit = { r: Int, g: Int, b: Int -> g > 110 && b > 140 }
        val figures = geometry.parts.filter { it.mesh.positions === fox.positions }
        assertEquals(4, figures.size)
        val seen = figures.map { part ->
            val f = part.footprint
            // the middle of what is still to come: from the cut up to the tips of the ears
            val x = (f[0] + f[2]) / 2f
            val y = (f[1] + f[3]) / 2f
            val z = (15f + fox.bounds(part.mesh.matrix).second[2]) / 2f
            Triple(patch(picture, camera, x, y, z, 14, 14).share(white), patch(picture, camera, x, y, z, 14, 14).share(lit), patch(plate, camera, x, y, z, 14, 14).share(lit))
        }
        println("small figures above the cut, shares of white glare, of lit pixels, of lit pixels on the empty plate: $seen")
        for ((glare, lines, empty) in seen) {
            assertTrue("$seen", glare < 0.15f)
            // the edges are still there
            assertTrue("$seen", lines > empty + 0.05f)
        }
    }
}
