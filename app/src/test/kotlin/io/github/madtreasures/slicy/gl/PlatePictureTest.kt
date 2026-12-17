package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ScenePlate
import io.github.madtreasures.slicy.engine.WipeTower
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The workspace's view of the plate, drawn by the real renderer with the OpenGL of this PC. With
 * -PslicyShots=<directory> the pictures are kept for a person to look at.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RigGles20::class, RigGles30::class])
class PlatePictureTest {
    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    private val width = 1080
    private val height = 1240
    private val density = 2.75f

    /** almost white, blue, orange, almost black */
    private val colors = intArrayOf(0xFFE8E4DA.toInt(), 0xFF2F6BFF.toInt(), 0xFFFF7A1A.toInt(), 0xFF202428.toInt())

    private fun fit(bed: Bed, width: Int = this.width, height: Int = this.height): Camera =
        Camera.fit(bed.min.x.toFloat(), bed.min.y.toFloat(), bed.max.x.toFloat(), bed.max.y.toFloat(), width.toFloat() / height)

    private fun draw(
        input: RenderInput,
        camera: Camera = fit(input.scene.bed),
        drag: DragOffset? = null,
        width: Int = this.width,
        height: Int = this.height,
    ): GlPicture {
        var failure: String? = null
        val picture = GlRig.draw(width, height) {
            PlateRenderer().also { renderer ->
                renderer.onFailure = { failure = it }
                renderer.input = input
                renderer.camera = camera
                renderer.drag = drag
                renderer.density = density
                val mesh = input.meshes.getOrNull(input.selectedObject)
                if (mesh != null) renderer.outlines = mapOf(mesh.id to MeshEdges.outline(mesh.data.positions, mesh.data.indices))
            }
        }
        assertTrue("the renderer failed: $failure", failure == null)
        return picture
    }

    private fun empty(bed: Bed) = RenderInput(scene = TestModels.scene(bed, emptyList()).first, filamentColors = colors)

    /** The part of the picture in which a place (mm) of the scene appears. */
    private fun patch(picture: GlPicture, camera: Camera, x: Float, y: Float, z: Float, halfWidth: Int, halfHeight: Int = halfWidth): GlPicture {
        val p = camera.pixel(x, y, z, picture.width, picture.height)
        return picture.around(p[0], p[1], halfWidth, halfHeight)
    }

    private fun corners(bed: Bed) = listOf(
        bed.min.x.toFloat() to bed.min.y.toFloat(), bed.max.x.toFloat() to bed.min.y.toFloat(),
        bed.max.x.toFloat() to bed.max.y.toFloat(), bed.min.x.toFloat() to bed.max.y.toFloat(),
    )

    // --- the plate ------------------------------------------------------------------------------

    @Test
    fun theActivePlateAloneContributesObjectsShadowsAndOutlines() {
        val bed = TestModels.squareBed(180.0)
        val cube = TestModels.cube(36f)
        val positions = listOf(TestModels.placed(46f, 50f), TestModels.placed(120f, 125f))
        val copies = positions.mapIndexed { index, matrix -> TestModels.Copy(matrix, plate = index) }
        val (scene, meshes) = TestModels.scene(bed, listOf(cube to copies))
        val plates = positions.indices.map { ScenePlate(it, "", 1, 1, listOf(1), true, null, false) }
        for ((plate, matrix) in positions.withIndex()) {
            val current = Scene(bed, scene.objects, true, listOf(1), scene.triangles, null, plates, plate)
            val input = RenderInput(current, meshes, colors, selectedObject = 0, selectedInstance = plate)
            assertEquals(plate, input.visibleCopies.single().single().index)
            val actual = GlRig.keep(draw(input), "plate-current-${plate + 1}")
            val (single, oneMesh) = TestModels.scene(bed, listOf(cube to listOf(TestModels.Copy(matrix))))
            val expected = draw(RenderInput(single, oneMesh, colors, selectedObject = 0))
            assertTrue("another plate is visible", expected.difference(actual) < 0.0001f)
        }
    }

    @Test
    fun platesOfEverySizeHaveAGlowingEdge() {
        val beds = listOf(
            "180" to TestModels.squareBed(180.0),
            "256" to TestModels.squareBed(256.0),
            "h2d" to TestModels.h2dBed,
            // whatever a printer may say: wide and flat, narrow and deep, and neither beginning at zero
            "wide" to TestModels.plate(-40.0, 15.0, 380.0, 135.0),
            "deep" to TestModels.plate(100.0, -300.0, 190.0, 0.0),
        )
        for ((name, bed) in beds) {
            for ((w, h) in listOf(width to height, 1600 to 900)) {
                val camera = fit(bed, w, h)
                val picture = draw(empty(bed), camera, width = w, height = h)
                if (w == width) GlRig.keep(picture, "plate-empty-$name")
                val told = "$name in $w x $h"
                // all of the plate is in the picture, and its corners glow
                var highest = h.toFloat()
                for ((x, y) in corners(bed)) {
                    val p = camera.pixel(x, y, 0f, w, h)
                    highest = minOf(highest, p[1])
                    assertTrue("$told: corner $x, $y at ${p.toList()}", p[0] in 10f..w - 10f && p[1] in 10f..h - 10f)
                    assertTrue("$told: corner $x, $y", picture.countAround(p[0], p[1], 6) { r, g, b -> b > 150 && r + g + b > 330 } > 3)
                }
                // so does the edge between them: cyan on the left of the picture, purple on its right
                val edge = plateEdge(picture, camera, bed)
                println("$told: the edge glows at ${edge.glowing} places, is dark at ${edge.dark}")
                assertTrue("$told: ${edge.seen}", edge.glowing >= 10 && edge.dark == 0)
                // the plate itself is dark glass: darker than its edge by far, but not the dark of the screen
                val glass = patch(picture, camera, bed.center.x.toFloat() + 3f, bed.center.y.toFloat() + 3f, 0f, 2).mean()
                assertTrue("$told: glass ${glass.toList()}", glass.sum() < 200 && glass[2] > (Palette.BACKGROUND and 0xFF) + 3)
                // above the plate there is the soft light of the background only, and at its corners the picture has the colour of the screen
                assertEquals(told, 0, picture.count(0f, 0f, 1f, (highest - 40f) / h) { r, g, b -> r + g + b > 330 })
                for ((x, y) in listOf(0 to 0, w - 1 to 0, 0 to h - 1, w - 1 to h - 1)) assertEquals(told, Palette.BACKGROUND, picture[x, y])
            }
        }
    }

    @Test
    fun theGridLiesOnRoundNumbers() {
        // a plate that does not begin at zero, seen from above: to the right is x, up is y
        val bed = TestModels.plate(13.0, 7.0, 193.0, 187.0)
        val camera = fit(bed).copy(yaw = 0f, pitch = Camera.MAX_PITCH)
        val picture = GlRig.keep(draw(empty(bed), camera), "plate-grid")

        // The light of a line that runs up the picture at x (mm): the brightest of the pixels across it, in the
        // mean of a stretch that no other line crosses. All places are far from the edge of the plate and its glow.
        fun upwards(x: Float): Float {
            var sum = 0f
            for (step in 0..10) {
                val p = camera.pixel(x, 62f + step * 0.6f, 0f, width, height)
                sum += (-2..2).maxOf { picture.blue(p[0].toInt() + it, p[1].toInt()) }
            }
            return sum / 11
        }
        fun sideways(y: Float): Float {
            var sum = 0f
            for (step in 0..10) {
                val p = camera.pixel(62f + step * 0.6f, y, 0f, width, height)
                sum += (-2..2).maxOf { picture.blue(p[0].toInt(), p[1].toInt() + it) }
            }
            return sum / 11
        }
        for ((name, light) in listOf<Pair<String, (Float) -> Float>>("lines up the picture" to ::upwards, "lines across it" to ::sideways)) {
            val strong = listOf(50f, 100f, 150f).map(light)
            val fine = listOf(60f, 70f, 110f, 140f).map(light)
            // 83 and 77 would be lines if the grid began at the edge of the plate
            val none = listOf(55f, 65f, 83f, 77f, 105f, 145f).map(light)
            println("$name: every 50 mm $strong, every 10 mm $fine, between $none")
            assertTrue("$name: $strong $fine $none", strong.min() > fine.max() + 15f && fine.min() > none.max() + 6f)
        }
    }

    @Test
    fun aPlateWithTwoNozzlesShowsHowFarEachReachesAndWhatThePrinterKeeps() {
        val bed = TestModels.h2dBed
        val camera = fit(bed)
        val picture = draw(empty(bed), camera)
        val blue = { r: Int, g: Int, b: Int -> b > 200 && g > 130 && r < 150 }
        val orange = { r: Int, g: Int, b: Int -> r > 200 && g in 110..215 && b < 150 }
        val red = { r: Int, g: Int, b: Int -> r > 60 && r > g + 30 && r > b + 20 }
        // the left nozzle does not come beyond x = 325, the right one not below x = 25: a line in the colour of each
        val leftEnds = patch(picture, camera, 325f, 200f, 0f, 5)
        val rightEnds = patch(picture, camera, 25f, 200f, 0f, 5)
        assertTrue("${leftEnds.mean().toList()}", leftEnds.count(condition = blue) >= 3 && leftEnds.count(condition = orange) == 0)
        assertTrue("${rightEnds.mean().toList()}", rightEnds.count(condition = orange) >= 3)
        // the corner that the printer keeps for itself (26 x 18 mm) is striped in red
        val kept = patch(picture, camera, 13f, 9f, 0f, 12, 5)
        assertTrue("${kept.share(red)}", kept.share(red) in 0.15f..0.95f)

        // a plate with one nozzle has neither
        val simple = draw(empty(TestModels.squareBed(256.0)))
        assertEquals(0, simple.count(condition = orange))
        assertEquals(0, simple.count(condition = red))
    }

    // --- objects --------------------------------------------------------------------------------

    @Test
    fun objectsStandOnThePlateInTheColoursOfTheirFilaments() {
        val bed = TestModels.squareBed(180.0)
        val objects = listOf(
            TestModels.fox(3, faceted = true) to listOf(TestModels.Copy(TestModels.placed(62f, 80f, turn = -35f, scale = 0.75f))),
            TestModels.cube(30f) to listOf(TestModels.Copy(TestModels.placed(118f, 40f, turn = 20f))),
            TestModels.fox(6, faceted = false) to listOf(TestModels.Copy(TestModels.placed(128f, 122f, turn = 30f, scale = 0.55f))),
        )
        val (scene, meshes) = TestModels.scene(bed, objects)
        val camera = fit(bed)
        val picture = GlRig.keep(draw(RenderInput(scene = scene, meshes = meshes, filamentColors = colors)), "plate-small")
        val plate = draw(empty(bed))

        // each object where it stands: the first almost white, the second blue, the third orange
        val cube = Mat4.transform(objects[1].second[0].matrix, 15f, 15f, 0f)
        val white = patch(picture, camera, 62f, 80f, 20f, 8).mean()
        val blue = patch(picture, camera, cube[0], cube[1], 15f, 8).mean()
        val orange = patch(picture, camera, 128f, 122f, 15f, 8).mean()
        println("objects: ${white.toList()} ${blue.toList()} ${orange.toList()}")
        assertTrue("${white.toList()}", white.min() > 100 && white.max() - white.min() < 70)
        assertTrue("${blue.toList()}", blue[2] > 120 && blue[2] > blue[0] + 60)
        assertTrue("${orange.toList()}", orange[0] > 150 && orange[0] > orange[2] + 80)
        // nothing is selected: no line of light around them (the bright cyan that there is belongs to the edge of the plate,
        // which none of them stands in front of)
        val cyan = { r: Int, g: Int, b: Int -> g > 225 && b > 225 && r < 120 }
        assertEquals(plate.count(0.1f, 0.1f, 0.9f, 0.9f, cyan), picture.count(0.1f, 0.1f, 0.9f, 0.9f, cyan))

        // a soft shadow lies on the plate around the foot of an object: just in front of the cube the plate is darker than without it
        val eye = camera.eye()
        val toViewer = Mat4.normalize(floatArrayOf(eye[0] - cube[0], eye[1] - cube[1], 0f))
        val shaded = patch(picture, camera, cube[0] + toViewer[0] * 24f, cube[1] + toViewer[1] * 24f, 0f, 3).mean().sum()
        val open = patch(plate, camera, cube[0] + toViewer[0] * 24f, cube[1] + toViewer[1] * 24f, 0f, 3).mean().sum()
        println("the plate in front of the cube: $shaded with the cube, $open without")
        assertTrue("$shaded of $open", open > 20 && shaded < open * 0.85f)
    }

    @Test
    fun theSelectedObjectGlowsAndWhatDoesNotFitIsRed() {
        val fox = TestModels.fox(3, faceted = true)
        val objects = listOf(
            fox to listOf(
                TestModels.Copy(TestModels.placed(120f, 150f, turn = -35f)),
                TestModels.Copy(TestModels.placed(230f, 215f, turn = 40f)),
            ),
            TestModels.cube(45f) to listOf(TestModels.Copy(TestModels.placed(325f, 40f), inside = false)),
            TestModels.fox(6, faceted = false) to listOf(TestModels.Copy(TestModels.placed(250f, 90f, turn = 10f, scale = 0.8f))),
        )
        val tower = WipeTower(40.0, 250.0, 35.0, 35.0, 60.0, 3.0)
        val bed = TestModels.h2dBed
        val (scene, meshes) = TestModels.scene(bed, objects, tower)
        val camera = fit(bed)
        val plain = draw(RenderInput(scene = scene, meshes = meshes, filamentColors = colors))
        val first = GlRig.keep(draw(RenderInput(scene = scene, meshes = meshes, filamentColors = colors, selectedObject = 0, selectedInstance = 0)), "plate-h2d-selected")
        val second = draw(RenderInput(scene = scene, meshes = meshes, filamentColors = colors, selectedObject = 0, selectedInstance = 1))

        // The light of the selection: cyan pixels where a copy stands, more than without a selection. Around the chosen
        // copy it is strong, around the other copy of the same object weak.
        fun glow(picture: GlPicture, x: Float, y: Float): Int {
            val cyan = { r: Int, g: Int, b: Int -> g > 170 && b > 170 && r < 150 && g > r + 50 }
            return patch(picture, camera, x, y, 50f, 120, 190).count(condition = cyan) - patch(plain, camera, x, y, 50f, 120, 190).count(condition = cyan)
        }
        val glows = listOf(glow(first, 120f, 150f), glow(first, 230f, 215f), glow(second, 120f, 150f), glow(second, 230f, 215f))
        println("light of the selection (pixels): first copy chosen ${glows[0]} and ${glows[1]}, second copy chosen ${glows[2]} and ${glows[3]}")
        assertTrue("$glows", glows[0] > 800 && glows[3] > 800)
        assertTrue("$glows", glows[1] in 60..glows[0] * 2 / 3 && glows[2] in 60..glows[3] * 2 / 3)
        // the line runs around the body, not across it: the middle of the chosen copy keeps the colour of its filament
        val body = patch(first, camera, 120f, 150f, 30f, 10).mean()
        assertTrue("${body.toList()}", body.min() > 90 && body.max() - body.min() < 80)

        // the cube that reaches beyond the plate is red, whatever its filament
        val outside = Mat4.transform(objects[1].second[0].matrix, 22.5f, 22.5f, 0f)
        val cube = patch(plain, camera, outside[0], outside[1], 22f, 8).mean()
        println("the cube outside: ${cube.toList()}")
        assertTrue("${cube.toList()}", cube[0] > 120 && cube[0] > cube[1] + 40 && cube[0] > cube[2] + 30)

        // the tower that the printer will build is shown: a box one can see through
        val without = draw(RenderInput(scene = TestModels.scene(bed, objects).first, meshes = meshes, filamentColors = colors))
        val shown = patch(plain, camera, 57.5f, 267.5f, 30f, 25, 40)
        val hidden = patch(without, camera, 57.5f, 267.5f, 30f, 25, 40)
        assertTrue(shown.difference(hidden) > 0.5f)
        assertTrue("${shown.mean().toList()} over ${hidden.mean().toList()}", shown.mean().sum() < hidden.mean().sum() + 200)
    }

    @Test
    fun theEdgesOfTheTowerStayBehindWhatStandsInFrontOfIt() {
        // A thin wall stands just in front of the prime tower, wider and taller than the tower. The edges of a body
        // are moved a little towards the viewer, so that the faces they lie on do not hide them: by a fraction of
        // a millimetre, however large the body is. They must not shine through the wall in front of the tower.
        val bed = TestModels.h2dBed
        val wall = listOf(TestModels.cube(1f) to listOf(TestModels.Copy(Mat4.box(30f, 244f, 0f, 55f, 4f, 72f))))
        val tower = WipeTower(40.0, 250.0, 35.0, 35.0, 60.0, 3.0)
        val (scene, meshes) = TestModels.scene(bed, wall, tower)
        val camera = fit(bed)
        val with = GlRig.keep(draw(RenderInput(scene = scene, meshes = meshes, filamentColors = colors)), "plate-tower-behind-a-wall")
        val without = draw(RenderInput(scene = TestModels.scene(bed, wall).first, meshes = meshes, filamentColors = colors))
        // where the front edges of the tower lie behind the wall, from its foot to its top
        val differences = listOf(40f, 75f).flatMap { x ->
            listOf(8f, 30f, 52f).map { z -> patch(with, camera, x, 250f, z, 8).difference(patch(without, camera, x, 250f, z, 8)) }
        }
        println("shares of pixels that the tower behind the wall changes: $differences")
        assertTrue("$differences", differences.all { it < 0.02f })
        // (the tower is drawn: above the wall its top shows)
        assertTrue(with.difference(without) > 0.001f)
    }

    @Test
    fun aCopyThatFollowsTheFingerIsDrawnAtItsNewPlace() {
        val bed = TestModels.squareBed(256.0)
        val cube = TestModels.cube(40f)
        val fox = TestModels.fox(3, faceted = true)
        fun input(x: Float, y: Float): RenderInput {
            val (scene, meshes) = TestModels.scene(
                bed,
                listOf(
                    fox to listOf(TestModels.Copy(TestModels.placed(180f, 170f))),
                    cube to listOf(TestModels.Copy(TestModels.placed(30f, 30f)), TestModels.Copy(TestModels.placed(x, y, turn = 25f))),
                ),
            )
            return RenderInput(scene = scene, meshes = meshes, filamentColors = colors, selectedObject = 1, selectedInstance = 1)
        }
        val before = draw(input(60f, 60f))
        val dragged = draw(input(60f, 60f), drag = DragOffset(1, 1, 45f, 70f))
        val moved = draw(input(105f, 130f))
        // the body, its shadow and the light of the selection are where they will be once the engine has moved the copy
        val difference = dragged.difference(moved, 2)
        println("dragged and moved differ in $difference of the picture; before and dragged in ${before.difference(dragged)}")
        assertTrue("$difference", difference < 0.0005f)
        assertTrue(before.difference(dragged) > 0.02f)
        // a drag that belongs to another copy moves nothing
        assertEquals(0f, draw(input(60f, 60f), drag = DragOffset(1, 5, 45f, 70f)).difference(before, 0), 0f)
        assertEquals(0f, draw(input(60f, 60f), drag = DragOffset(7, 1, 45f, 70f)).difference(before, 0), 0f)
    }

    // --- tool paths -----------------------------------------------------------------------------

    @Test
    fun theToolPathsOfASlicedPlate() {
        val paths = TestModels.vasePaths(128f, 128f)
        val bed = TestModels.squareBed(256.0)
        val camera = fit(bed)
        fun input(
            visibleLayers: Int = Int.MAX_VALUE,
            colorByFilament: Boolean = false,
            hiddenRoles: Set<Int> = emptySet(),
            objects: List<Pair<Shape, List<TestModels.Copy>>> = emptyList(),
            preview: Boolean = true,
        ): RenderInput {
            val (scene, meshes) = TestModels.scene(bed, objects)
            return RenderInput(
                scene = scene, meshes = meshes, filamentColors = colors, preview = preview, toolpaths = paths, toolpathSerial = 1,
                visibleLayers = visibleLayers, colorByFilament = colorByFilament, hiddenRoles = hiddenRoles,
            )
        }
        val plate = draw(empty(bed))
        val all = GlRig.keep(draw(input()), "plate-preview")
        // The outer wall of the vase where it faces the viewer, at a quarter and at three quarters of its height.
        // (What is seen where the axis of the vase is in the picture is the front of the wall higher up.)
        val eye = camera.eye()
        val towardsViewer = atan2(eye[1] - 128.0, eye[0] - 128.0)
        fun front(picture: GlPicture, z: Float): GlPicture {
            val r = TestModels.vaseRadius(towardsViewer, z).toFloat()
            return patch(picture, camera, 128f + cos(towardsViewer).toFloat() * r, 128f + sin(towardsViewer).toFloat() * r, z, 20, 8)
        }
        val wall = { picture: GlPicture -> front(picture, 15f) }
        val upperWall = { picture: GlPicture -> front(picture, 45f) }
        // and its closed top
        val top = { picture: GlPicture -> patch(picture, camera, 128f, 128f, 60f, 12, 4) }

        // by kind of line: the outer wall orange, the top surface red
        val outer = wall(all).mean()
        val surface = top(all).mean()
        println("tool paths by kind: wall ${outer.toList()}, top ${surface.toList()}")
        assertTrue("${outer.toList()}", outer[0] > 170 && outer[1] in 70..175 && outer[2] < 120 && outer[0] > outer[1] + 50)
        assertTrue("${surface.toList()}", surface[0] > 150 && surface[0] > surface[1] + 70 && surface[0] > surface[2] + 70)

        // by filament: the walls in the first colour of the project (almost white), the top in the second (blue)
        val byFilament = GlRig.keep(draw(input(colorByFilament = true)), "plate-preview-by-filament")
        val light = wall(byFilament).mean()
        val second = top(byFilament).mean()
        println("tool paths by filament: wall ${light.toList()}, top ${second.toList()}")
        assertTrue("${light.toList()}", light.min() > 110 && light.max() - light.min() < 70)
        assertTrue("${second.toList()}", second[2] > 120 && second[2] > second[0] + 60)

        // without the outer wall the inner one is seen: yellow
        val inner = wall(draw(input(hiddenRoles = setOf(2)))).mean()
        println("tool paths without the outer wall: ${inner.toList()}")
        assertTrue("${inner.toList()}", inner[0] > 170 && inner[1] > 150 && inner[2] < 140 && inner[1] > outer[1] + 30)
        // without any of the five kinds of line that the vase is made of, the plate is empty
        assertEquals(0f, draw(input(hiddenRoles = setOf(1, 2, 4, 7, 12))).difference(plate, 0), 0f)

        // the layers up to the one that the user has chosen: half of them, the first one, none
        val half = GlRig.keep(draw(input(visibleLayers = paths.layerCount / 2)), "plate-preview-half")
        val shares = listOf(wall(half).difference(wall(all)), upperWall(half).difference(upperWall(all)))
        println("half of the layers: the lower wall differs in ${shares[0]} of its pixels from all layers, the upper wall in ${shares[1]}")
        assertTrue("$shares", shares[0] < 0.02f && shares[1] > 0.9f)
        assertEquals(0f, top(half).difference(top(plate), 0), 0f)
        // (the first layer is a ring on the plate, wider than the vase above it: in the picture its far side shows
        // behind the wall, so the plate is compared where the top of the vase would be)
        val one = draw(input(visibleLayers = 1))
        assertTrue(one.difference(plate) in 0.0005f..0.05f)
        assertEquals(0f, top(one).difference(top(plate), 0), 0f)
        assertEquals(0f, draw(input(visibleLayers = 0)).difference(plate, 0), 0f)
        assertEquals(0f, draw(input(visibleLayers = -3)).difference(plate, 0), 0f)
        assertEquals(0f, draw(input(visibleLayers = paths.layerCount + 10)).difference(all, 0), 0f)

        // the preview shows the tool paths instead of the objects, the workspace the objects and no tool paths
        val cube = listOf(TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(40f, 40f))))
        assertEquals(0f, draw(input(objects = cube)).difference(all, 0), 0f)
        val workspace = draw(input(objects = cube, preview = false))
        assertEquals(0f, wall(workspace).difference(wall(plate), 0), 0f)
        assertTrue(patch(workspace, camera, 60f, 60f, 20f, 8).difference(patch(plate, camera, 60f, 60f, 20f, 8)) > 0.9f)
    }
}
