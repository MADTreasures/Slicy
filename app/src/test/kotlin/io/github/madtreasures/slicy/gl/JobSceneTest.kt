package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.ToolpathData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JobSceneTest {
    private fun layers(count: Int, step: Float = 0.2f) = FloatArray(count) { (it + 1) * step }

    private fun paths(vararg heights: Float) = ToolpathData(
        FloatArray(heights.size * 6) { if (it % 3 == 2) heights[it / 6] else (it % 7).toFloat() },
        ByteArray(heights.size * 2), ByteArray(heights.size * 2),
        IntArray(heights.size * 3) { if (it % 3 == 2) ToolpathData.RESTART_INDEX else it / 3 * 2 + it % 3 },
        IntArray(heights.size) { (it + 1) * 3 }, heights,
    )

    @Test
    fun theLayerThePrinterWorksOnHasItsHeight() {
        val scene = JobScene(layerHeights = layers(10))
        assertEquals(0.2f, scene.heightOfLayer(1, 10), 0.0001f)
        assertEquals(1.0f, scene.heightOfLayer(5, 10), 0.0001f)
        assertEquals(2.0f, scene.heightOfLayer(10, 10), 0.0001f)
        // before the first layer nothing is printed
        assertEquals(0f, scene.heightOfLayer(0, 10), 0f)
        assertEquals(0f, scene.heightOfLayer(-3, 10), 0f)
        // a printer that counts further than the job has layers
        assertEquals(2.0f, scene.heightOfLayer(11, 10), 0.0001f)
        assertEquals(2.0f, scene.heightOfLayer(5000, 10), 0.0001f)
        // a printer that does not say how many layers there are
        assertEquals(0.6f, scene.heightOfLayer(3, 0), 0.0001f)
    }

    @Test
    fun layersOfDifferentThicknessAreLookedUp() {
        val scene = JobScene(layerHeights = floatArrayOf(0.3f, 0.5f, 0.62f, 0.74f, 1.2f))
        assertEquals(0.3f, scene.heightOfLayer(1, 5), 0f)
        assertEquals(0.62f, scene.heightOfLayer(3, 5), 0f)
        assertEquals(1.2f, scene.heightOfLayer(5, 5), 0f)
        assertEquals(1.2f, scene.height, 0f)
    }

    @Test
    fun aPrinterThatCountsOtherLayersIsFollowedByTheShareOfTheWay() {
        val scene = JobScene(layerHeights = layers(10))
        // 100 layers at the printer, 10 in the list: ten of the printer's make one of the list
        assertEquals(0.2f, scene.heightOfLayer(1, 100), 0.0001f)
        assertEquals(0.2f, scene.heightOfLayer(10, 100), 0.0001f)
        assertEquals(0.4f, scene.heightOfLayer(11, 100), 0.0001f)
        assertEquals(1.0f, scene.heightOfLayer(50, 100), 0.0001f)
        assertEquals(2.0f, scene.heightOfLayer(100, 100), 0.0001f)
        assertEquals(2.0f, scene.heightOfLayer(140, 100), 0.0001f)
        // 5 at the printer, 10 in the list
        assertEquals(0.4f, scene.heightOfLayer(1, 5), 0.0001f)
        assertEquals(2.0f, scene.heightOfLayer(5, 5), 0.0001f)
        // the height never goes down while the printer counts up
        var last = 0f
        for (layer in 0..120) {
            val height = scene.heightOfLayer(layer, 97)
            assertTrue(height >= last)
            last = height
        }
    }

    @Test
    fun withoutAListOfLayersTheyAreTakenToBeEquallyThick() {
        val scene = JobScene(totalHeight = 30f)
        assertEquals(0.2f, scene.heightOfLayer(1, 150), 0.0001f)
        assertEquals(15f, scene.heightOfLayer(75, 150), 0.0001f)
        assertEquals(30f, scene.heightOfLayer(150, 150), 0.0001f)
        assertEquals(30f, scene.heightOfLayer(200, 150), 0.0001f)
        assertEquals(0f, scene.heightOfLayer(0, 150), 0f)
        // nothing is known about the layers at all
        assertEquals(0f, scene.heightOfLayer(7, 0), 0f)
        assertEquals(0f, JobScene().heightOfLayer(7, 100), 0f)
        // an empty list is no list
        assertEquals(15f, JobScene(totalHeight = 30f, layerHeights = FloatArray(0)).heightOfLayer(75, 150), 0.0001f)
    }

    @Test
    fun theLayersOfTheToolPathsAreTheLayersOfTheJob() {
        // a thick first layer, then fine ones, known only from the tool paths
        val z = FloatArray(200) { 0.2f + it * 0.12f }
        val scene = JobScene(toolpaths = paths(*z))
        assertEquals(0.2f, scene.heightOfLayer(1, 200), 0f)
        assertEquals(z[99], scene.heightOfLayer(100, 200), 0f)
        assertEquals(z[199], scene.heightOfLayer(200, 200), 0f)
        // the layer in work counts as printed from its first line on, the first one as well: the height is its own, not below it
        for (layer in 1..200) assertTrue("layer $layer", JobProgress.layer(layer, 200).resolve(scene).first >= z[layer - 1])
        // a printer that counts the same layers in other numbers, or does not say how many there are
        assertEquals(z[99], scene.heightOfLayer(50, 100), 0f)
        assertEquals(z[6], scene.heightOfLayer(7, 0), 0f)
        // layers of every thickness
        val variable = floatArrayOf(0.2f, 0.28f, 0.36f, 0.4f, 0.44f, 0.6f, 0.8f)
        val other = JobScene(toolpaths = paths(*variable))
        for (layer in 1..variable.size) assertEquals(variable[layer - 1], other.heightOfLayer(layer, variable.size), 0f)
        // a list of layers that is given counts first
        assertEquals(2f, JobScene(toolpaths = paths(*variable), layerHeights = floatArrayOf(1f, 2f, 3f)).heightOfLayer(2, 3), 0f)
    }

    @Test
    fun numbersThatAreNoneOrBeyondAnyPrintDoNotBecomeHeights() {
        // a height beyond any print is not chased; one that is none counts as nothing printed
        assertEquals(JobProgress.height(JobProgress.TALLEST), JobProgress.height(Float.POSITIVE_INFINITY))
        assertEquals(JobProgress.height(JobProgress.TALLEST), JobProgress.height(1e7f))
        assertEquals(JobProgress.height(0f), JobProgress.height(Float.NEGATIVE_INFINITY))
        assertEquals(Pair(JobProgress.TALLEST, true), JobProgress.height(Float.POSITIVE_INFINITY).resolve(JobScene()))
        // layers and heights with such numbers in them
        val broken = JobScene(layerHeights = floatArrayOf(0.2f, Float.NaN, Float.POSITIVE_INFINITY))
        assertEquals(0f, broken.height, 0f)
        assertEquals(Pair(0f, true), JobProgress.layer(2, 3).resolve(broken))
        assertEquals(0f, JobScene(totalHeight = Float.POSITIVE_INFINITY).height, 0f)
        assertEquals(2f, JobScene(totalHeight = Float.NaN, layerHeights = layers(10)).height, 0.0001f)
        assertEquals(0f, JobScene(layerHeights = floatArrayOf(0.2f, Float.NaN, 0.6f)).layerStep, 0f)
    }

    @Test
    fun theHeightOfAJobIsTakenFromWhatIsKnownOfIt() {
        val cube = TestModels.cube(10f)
        // twice as large and lifted by 5 mm: its top is at 25 mm
        val matrix = floatArrayOf(2f, 0f, 0f, 0f, 0f, 2f, 0f, 0f, 0f, 0f, 2f, 0f, 40f, 40f, 5f, 1f)
        val mesh = JobMesh(cube.positions, cube.indices, matrix)
        assertEquals(0f, JobScene().height, 0f)
        assertEquals(7.5f, JobScene(toolpaths = paths(2.5f, 5f, 7.5f)).height, 0f)
        assertEquals(25f, JobScene(meshes = listOf(mesh), toolpaths = paths(2.5f, 5f, 7.5f)).height, 0.0001f)
        assertEquals(2f, JobScene(meshes = listOf(mesh), layerHeights = layers(10)).height, 0.0001f)
        assertEquals(33f, JobScene(meshes = listOf(mesh), layerHeights = layers(10), totalHeight = 33f).height, 0f)
        // a body under the plate does not make a job of negative height
        val sunk = JobMesh(cube.positions, cube.indices, Mat4.translation(0f, 0f, -50f))
        assertEquals(0f, JobScene(meshes = listOf(sunk)).height, 0f)
    }

    @Test
    fun theUsualDistanceOfLayersIgnoresTheThickFirstOne() {
        assertEquals(0.2f, JobScene(layerHeights = floatArrayOf(0.3f, 0.5f, 0.7f, 0.9f, 1.1f)).layerStep, 0.0001f)
        assertEquals(0.12f, JobScene(layerHeights = floatArrayOf(0.2f, 0.32f, 0.44f, 0.56f, 0.8f)).layerStep, 0.0001f)
        assertEquals(2.5f, JobScene(toolpaths = paths(2.5f, 5f, 7.5f)).layerStep, 0.0001f)
        assertEquals(0f, JobScene().layerStep, 0f)
        assertEquals(0f, JobScene(layerHeights = floatArrayOf(0.2f)).layerStep, 0f)
    }

    @Test
    fun theLayerInWorkBeginsWhereTheOneBelowItEnds() {
        val scene = JobScene(layerHeights = layers(10))
        // the first layer stands on the plate
        assertEquals(0f, scene.layerStart(0.2f, 0.2f), 0f)
        assertEquals(0.2f, scene.layerStart(0.4f, 0.2f), 0.0001f)
        assertEquals(1.8f, scene.layerStart(2.0f, 0.2f), 0.0001f)
        // on the way from one layer to the next, the layer that the height is in
        assertEquals(0.2f, scene.layerStart(0.3f, 0.2f), 0.0001f)
        assertEquals(0f, scene.layerStart(0.1f, 0.2f), 0f)
        assertEquals(0f, scene.layerStart(0f, 0.2f), 0f)
        // above the last layer, and a first layer that is thicker than the others
        assertEquals(2.0f, scene.layerStart(5f, 0.2f), 0.0001f)
        val thick = JobScene(layerHeights = floatArrayOf(0.3f, 0.5f, 0.7f))
        assertEquals(0f, thick.layerStart(0.3f, 0.2f), 0f)
        assertEquals(0.3f, thick.layerStart(0.5f, 0.2f), 0.0001f)
        // the layers of the tool paths count as well
        assertEquals(0.6f, JobScene(toolpaths = paths(0.3f, 0.6f, 0.9f)).layerStart(0.9f, 0.2f), 0.0001f)
        // without layers a usual one is taken; numbers that are none or out of order do not mislead
        assertEquals(4.8f, JobScene().layerStart(5f, 0.2f), 0.0001f)
        assertEquals(0f, JobScene().layerStart(0.1f, 0.2f), 0f)
        assertEquals(0f, JobScene().layerStart(5f, 0f), 0f)
        assertEquals(0.2f, JobScene(layerHeights = floatArrayOf(0.2f, Float.NaN, 0.6f)).layerStart(0.6f, 0.2f), 0.0001f)
        assertEquals(0.4f, JobScene(layerHeights = floatArrayOf(0.4f, 0.2f, 0.6f, Float.POSITIVE_INFINITY, -1f)).layerStart(0.6f, 0.2f), 0.0001f)
    }

    @Test
    fun theProgressOfAJobBecomesAHeight() {
        val scene = JobScene(layerHeights = layers(100))
        assertEquals(Pair(0f, false), JobProgress.NONE.resolve(scene))
        assertEquals(Pair(20f, false), JobProgress.DONE.resolve(scene))
        assertEquals(Pair(12f, true), JobProgress.height(12f).resolve(scene))
        // never above the job, never below the plate
        assertEquals(Pair(20f, true), JobProgress.height(999f).resolve(scene))
        assertEquals(Pair(0f, true), JobProgress.height(-4f).resolve(scene))
        assertEquals(Pair(0f, true), JobProgress.height(Float.NaN).resolve(scene))
        assertEquals(6.8f, JobProgress.layer(34, 100).resolve(scene).first, 0.0001f)
        assertTrue(JobProgress.layer(34, 100).resolve(scene).second)
        // the printer has not started its first layer: nothing glows
        assertEquals(Pair(0f, false), JobProgress.layer(0, 100).resolve(scene))
        // a job of which nothing is known has no height to stop at
        assertEquals(Pair(12f, true), JobProgress.height(12f).resolve(JobScene()))
        assertEquals(Pair(0f, false), JobProgress.DONE.resolve(JobScene()))
    }

    /** Two objects printed one after the other: 10 layers up to 2 mm, then 15 up to 3 mm, as the printer counts them. */
    private val byObject = FloatArray(25) { if (it < 10) (it + 1) * 0.2f else (it - 9) * 0.2f }

    @Test
    fun aJobPrintedObjectAfterObjectHasARunOfLayersPerObject() {
        val scene = JobScene(layerHeights = byObject)
        assertEquals(listOf(0, 10), scene.runs.toList())
        // the printer counts on from the first object: layer 11 is the first of the second one
        assertEquals(2.0f, scene.heightOfLayer(10, 25), 0.0001f)
        assertEquals(0.2f, scene.heightOfLayer(11, 25), 0.0001f)
        assertEquals(listOf(-1, 0, 0, 1, 1, 1), listOf(0, 1, 10, 11, 25, 99).map { scene.runOfLayer(it, 25) })
        assertEquals(0, JobProgress.layer(10, 25).run(scene))
        assertEquals(1, JobProgress.layer(11, 25).run(scene))
        assertEquals(0.2f, JobProgress.layer(11, 25).resolve(scene).first, 0.0001f)
        // nothing begun and all finished hold for every object alike
        assertEquals(-1, JobProgress.NONE.run(scene))
        assertEquals(-1, JobProgress.DONE.run(scene))
        assertEquals(-1, JobProgress.height(1f).run(scene))
        // the job is as tall as its tallest object, wherever that is in the list
        assertEquals(3.0f, scene.height, 0.0001f)
        val lowLast = JobScene(layerHeights = FloatArray(25) { if (it < 15) (it + 1) * 0.2f else (it - 14) * 0.2f })
        assertEquals(3.0f, lowLast.height, 0.0001f)
        assertEquals(3.0f, JobProgress.layer(15, 25).resolve(lowLast).first, 0.0001f)
        assertEquals(3.0f, JobScene(toolpaths = paths(*lowLast.layerHeights!!)).height, 0.0001f)
        // a printer that counts other layers is followed by the share of the way, into the right object
        assertEquals(1, scene.runOfLayer(50, 100))
        assertEquals(0, scene.runOfLayer(40, 100))
        // the layer in work begins on the layer below it in its own object
        assertEquals(0f, scene.layerStart(0.2f, 0.2f, 1), 0f)
        assertEquals(0.2f, scene.layerStart(0.4f, 0.2f, 1), 0.0001f)
        assertEquals(1.8f, scene.layerStart(2.0f, 0.2f, 0), 0.0001f)
    }

    @Test
    fun aJobPrintedLayerByLayerHasOneRunAndNoObjectInWork() {
        val scene = JobScene(layerHeights = layers(10))
        assertEquals(listOf(0), scene.runs.toList())
        for (layer in 0..12) assertEquals(-1, JobProgress.layer(layer, 10).run(scene))
        assertEquals(0, JobScene().runs.size)
        assertEquals(-1, JobProgress.layer(3, 10).run(JobScene(totalHeight = 30f)))
        // layers of objects with other heights that are printed together still rise
        assertEquals(listOf(0), JobScene(layerHeights = floatArrayOf(0.2f, 0.32f, 0.4f, 0.44f, 0.6f)).runs.toList())
    }

    @Test
    fun equalProgressIsEqual() {
        assertEquals(JobProgress.height(3f), JobProgress.height(3f))
        assertEquals(JobProgress.height(3f).hashCode(), JobProgress.height(3f).hashCode())
        assertNotEquals(JobProgress.height(3f), JobProgress.height(3.1f))
        assertEquals(JobProgress.layer(5, 90), JobProgress.layer(5, 90))
        assertNotEquals(JobProgress.layer(5, 90), JobProgress.layer(5, 91))
        assertNotEquals(JobProgress.NONE, JobProgress.DONE)
        assertNotEquals(JobProgress.NONE, JobProgress.height(0f))
        assertFalse(JobProgress.NONE.equals("nothing"))
        assertEquals("JobProgress(layer 5 of 90)", JobProgress.layer(5, 90).toString())
        assertEquals("JobProgress(3.0 mm)", JobProgress.height(3f).toString())
        assertEquals("JobProgress(nothing)", JobProgress.NONE.toString())
        assertEquals("JobProgress(finished)", JobProgress.DONE.toString())
    }
}
