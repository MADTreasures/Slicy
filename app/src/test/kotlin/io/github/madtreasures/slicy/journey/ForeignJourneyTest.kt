package io.github.madtreasures.slicy.journey

import android.graphics.Bitmap
import androidx.compose.ui.test.hasText
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.gl.GlPicture
import io.github.madtreasures.slicy.gl.GlRig
import io.github.madtreasures.slicy.gl.GlViews
import io.github.madtreasures.slicy.gl.JobRenderer
import io.github.madtreasures.slicy.gl.JobView
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import io.github.madtreasures.slicy.gl.pixel
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The project on the phone no longer contains the plate that is printing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForeignJourneyTest : ConnectedModelJourney() {
    private val root get() = activity.window.decorView

    @Test
    fun aJobStartedElsewhereGrowsOnTheDashboardWithoutChangingTheProject() {
        GlRig.assumeAvailable()
        openCube()
        waitFor("printer and history lists") { printers.loaded && app.history.state.value.loaded }
        app.printers.save(
            SavedPrinter(app.printers.newPrinterId(), "Bambu Lab H2D", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate),
        )
        waitFor("the H2D", 60) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        val archive = File(folder.root, "Probedruck.gcode.3mf")
        val expected = makePrintFile(archive)
        val project = engine
        val local = checkNotNull(project.slice)
        val bytes = local.file.readBytes()
        assertEquals(20f, local.toolpaths!!.layerZ.last(), 0.001f)
        assertEquals(28f, expected.layerZ.last(), 0.001f)
        val total = expected.layerCount
        openTab(R.string.tab_printer)
        fake.withPrintFile(archive, archive.name) {
            fun report(layer: Int): JobView {
                fake.publishForeign("Probedruck", "17283", layer, total, plate = 2)
                assertShown("Probedruck")
                assertShown(text(R.string.state_printing))
                val view = model(expected, layer)
                assertEquals(2, printers.status.plateIndex)
                return view
            }
            val job = report(total / 10)
            val paths = checkNotNull(job.shownGeometry.paths)
            compare(expected, paths)
            for (axis in 0..1) {
                val width = job.shownGeometry.high[axis] - job.shownGeometry.low[axis]
                assertEquals("the camera frames the cube, excluding the priming line", 28f, width, 0.6f)
            }
            val start = walls("010", job)
            assertSame(job, report(total / 2))
            assertSame(paths, job.shownGeometry.paths)
            val half = walls("050", job)
            assertSame(job, report(9 * total / 10))
            assertSame(paths, job.shownGeometry.paths)
            val last = walls("090", job)
            // The lower wall fills before the upper wall, which stays dim until the final update.
            val bottom = start.low.difference(half.low) to half.low.difference(last.low, tolerance = 20)
            val top = start.high.difference(half.high, tolerance = 20) to half.high.difference(last.high)
            println("Foreign tool paths at 10–50 and 50–90%, fraction of pixels changed: bottom $bottom, top $top")
            assertTrue("the base fills first: $bottom", bottom.first > 0.65f && bottom.second < 0.1f)
            assertTrue("the upper wall fills last: $top", top.first < 0.1f && top.second > 0.65f)
            noTemporaryFiles()

            // Another job with no file must not inherit the picture or the print progress.
            fake.publishForeign("Stellrad", "17284", 3, 50)
            assertShown("Stellrad")
            assertShown(text(R.string.job_3d_missing))
            assertFalse(exists(hasText(text(R.string.job_3d_missing_info))))
            assertTrue(view() == null)
            shot("missing")
            readInfo(text(R.string.job_3d_missing), text(R.string.job_3d_missing_info))
            noTemporaryFiles()

            // A new, already paused job names a plain G-code file. The archive with the same
            // name still exists and its first plate is a different size.
            val plain = File(folder.root, "Probedruck.gcode")
            ZipFile(archive).use { zip ->
                zip.getInputStream(checkNotNull(zip.getEntry("Metadata/plate_2.gcode"))).use { input ->
                    plain.outputStream().use { input.copyTo(it) }
                }
            }
            fake.withPrintFile(plain, plain.name) {
                fake.publishForeign("Probedruck", "17285", total / 2, total, state = "PAUSE", gcode = plain.name)
                assertShown(text(R.string.state_paused))
                val loaded = checkNotNull(model(expected, total / 2).shownGeometry.paths)
                assertNotSame(paths, loaded)
                compare(expected, loaded)
                press(R.string.hero_fullscreen)
                assertWhole(text(R.string.hero_fullscreen_close))
                assertSame(loaded, model(expected, total / 2).shownGeometry.paths)
                picture("paused")
                systemBack()
                assertTab(R.string.tab_printer)
                fake.finishJob()
                assertShown(text(R.string.state_finished))
                waitFor("the foreign print to leave the dashboard") { view() == null }
                noTemporaryFiles()
            }
        }
        assertTrue(fake.commands("print", "project_file").isEmpty())
        assertTrue(app.history.state.value.jobs.isEmpty())
        openTab(R.string.tab_files)
        assertEquals(project, engine)
        assertArrayEquals(bytes, local.file.readBytes())
        press(R.string.action_show_result)
        val layers = local.result.layers
        assertShown(text(R.string.preview_layer, layers, layers, Format.fineMm(20.0)))
    }

    /** Export two plates and remove the second from Files, leaving a usable first preview. */
    private fun makePrintFile(archive: File): ToolpathData {
        press(R.string.plate_add)
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        deliver(view(File(folder.root, "Einsatz.stl").also { TestModels.cube(it, 28f) }))
        waitFor("the second object") { engine.busy == null && engine.scene.objects.size == 2 }
        press(R.string.plate_slice_all)
        waitFor("both plates", 900) { engine.busy == null && engine.slices.size == 2 && engine.slice?.plateIndex == 1 }
        val second = checkNotNull(engine.slice)
        assertTrue(engine.slices.values.all { it.result.printable })
        second.file.copyTo(archive)
        press(R.string.action_back)
        press(R.string.plate_menu)
        press(R.string.plate_delete)
        pressInDialog(R.string.plate_delete)
        waitFor("only the first plate in Files") { engine.busy == null && engine.scene.plates.size == 1 }
        assertEquals(setOf(0), engine.slices.keys)
        return checkNotNull(second.toolpaths)
    }

    private fun noTemporaryFiles() {
        waitFor("download and extracted G-code to be removed") {
            File(app.cacheDir, "dashboard").walkTopDown().none { it.isFile }
        }
    }

    private fun view() = GlViews.find(root).filterIsInstance<JobView>().singleOrNull()

    private fun model(expected: ToolpathData, layer: Int): JobView {
        assertShown(text(R.string.print_layer, layer, expected.layerCount))
        waitFor("downloaded paths at layer $layer", 60) {
            val job = view() ?: return@waitFor false
            val geometry = job.shownGeometry
            if (geometry.paths == null || geometry.parts.isNotEmpty()) return@waitFor false
            val (height, glowing) = (job.snapshotRenderer() as JobRenderer).progress.resolve(geometry.scene)
            glowing && abs(height - expected.layerZ[layer - 1]) < 0.001f
        }
        return checkNotNull(view())
    }

    private fun compare(expected: ToolpathData, loaded: ToolpathData) {
        assertNotSame(expected, loaded)
        assertArrayEquals(expected.layerZ, loaded.layerZ, 0f)
        assertArrayEquals(expected.layerIndexEnd, loaded.layerIndexEnd)
        assertArrayEquals(expected.indices, loaded.indices)
        assertArrayEquals(expected.positions, loaded.positions, 0f)
        assertArrayEquals(expected.roles, loaded.roles)
        assertArrayEquals(expected.filaments, loaded.filaments)
    }

    private data class Walls(val low: GlPicture, val high: GlPicture)

    private fun walls(name: String, job: JobView): Walls {
        picture(name)
        val frame = GlViews.pictures(job).single().picture
        // Locate the front wall from the middle layer. The start sequence also extrudes
        // away from the object, so the bounds of all paths would include the priming line.
        val paths = checkNotNull(job.shownGeometry.paths)
        val middle = paths.layerCount / 2
        val vertices = (paths.layerIndexEnd[middle - 1] until paths.layerIndexEnd[middle])
            .map { paths.indices[it] }.filter { it != ToolpathData.RESTART_INDEX }
        val left = vertices.minOf { paths.positions[it * 3] }
        val right = vertices.maxOf { paths.positions[it * 3] }
        val front = vertices.minOf { paths.positions[it * 3 + 1] }
        assertEquals(28f, right - left, 0.6f)
        fun sample(z: Float): GlPicture {
            val p = job.shownCamera.pixel((left + right) / 2, front, z, frame.width, frame.height)
            return frame.around(p[0], p[1], 12, 8)
        }
        return Walls(sample(7f), sample(21f))
    }

    private fun picture(name: String) {
        idle()
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        Screens.directory?.let { directory ->
            directory.mkdirs()
            val bitmap = GlViews.screenshot(root)
            try {
                File(directory, "foreign-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
    }
}
