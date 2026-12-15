package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.isDialog
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A project file of Bambu Studio, with all that it brings along. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProjectJourneyTest : Journey() {
    /** A project of Bambu Studio brings filaments and settings along; the app asks what to do with them. */
    @Test
    fun aProjectOfBambuStudio() {
        val sample = System.getProperty("slicy.sampleProject")?.takeIf { it.isNotBlank() }?.let { File(it) }
        assumeTrue("needs -PslicySampleProject=<a project file of Bambu Studio>", sample != null && sample.isFile)
        val project = File(folder.root, "Projekt.3mf").also { sample!!.copyTo(it) }
        launchWith(project)
        waitFor("the project to be read", 120) { engine.pendingImport != null || (engine.busy == null && engine.scene.objects.isNotEmpty()) }
        // a project with settings or filaments of its own, or with several plates, asks before it changes anything
        engine.pendingImport?.let { pending ->
            val info = pending.info
            println("project: ${info.objects} objects, ${info.plates.size} plates, filaments ${info.filaments.size}, settings ${info.settings.size}, for ${info.printer}")
            assertTrue(info.isProject)
            assertTrue(info.objects > 0)
            assertShown("Projekt.3mf")
            assertShown(text(R.string.import_summary, info.objects, Format.number(info.triangles)))
            shot("project-question")
            pressInDialog(R.string.action_add)
        }
        waitFor("the objects of the project", 120) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.isNotEmpty() }
        assertEquals("Projekt", engine.projectName)
        assertEquals("the printer stays the H2D, whatever the project was made for", "O1D", engine.catalog.printerModelId)
        println("on the plate: ${engine.scene.objects.size} objects, all inside: ${engine.scene.allInside}, filaments ${engine.catalog.projectFilaments.map { it.preset }}")
        shot("project")
        if (!engine.scene.allInside) {
            press(R.string.action_arrange)
            waitFor("the plate to be arranged", 120) { engine.busy == null }
        }
        assertTrue("everything fits onto the plate", engine.scene.allInside)

        press(R.string.action_slice)
        // slicing ends with a result or with a message that says why there is none
        waitFor("slicing to end", 900) { engine.busy == null && (engine.slice != null || exists(isDialog())) }
        shot("project-sliced")
        val outcome = engine.slice
        assertNotNull("the project can be sliced for the H2D", outcome)
        assertTrue(outcome!!.result.errors.toString(), outcome.result.printable)
        assertFalse(outcome.result.layers == 0)
    }
}
