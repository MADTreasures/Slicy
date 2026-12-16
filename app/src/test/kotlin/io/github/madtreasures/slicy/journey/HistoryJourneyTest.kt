package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.core.history.JobTracker
import java.io.File
import java.util.Properties
import org.junit.Assert.assertArrayEquals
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

/**
 * A job that is sent to the stand-in printer: the printer's page shows it while it runs, the
 * history keeps it with the picture of its plate, and from there it is sent once more, cancelled at
 * the printer and removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryJourneyTest : Journey() {
    private val jobs: List<JobEntry> get() = app.history.state.value.jobs

    private val historyRoot: File get() = File(app.filesDir, "history")

    @Test
    fun aJobSentToThePrinterIsKeptInTheHistory() {
        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        assumeTrue("needs -PslicyLan=<it.properties> (the stand-in printer)", lan != null)
        val fake = FakePrinter(Properties().apply { lan!!.inputStream().use { load(it) } }).also { printer = it }
        val model = File(folder.root, "Halter.stl").also { TestModels.cube(it, 20f) }
        launchWith(model)
        waitFor("the model on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        // the printer was set up before (the form and its questions are the main journey's)
        app.printers.save(SavedPrinter(app.printers.newPrinterId(), "Werkstatt", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate))
        waitFor("the printer's status", 40) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        checks.names += listOf("Halter", "Werkstatt", "Halter.gcode.3mf")

        // nothing was sent yet
        openTab(R.string.tab_history)
        assertShown(text(R.string.history_empty))
        assertFalse("without jobs there is nothing to clear", exists(clickable(text(R.string.action_more))))
        shot("empty")

        // sliced and sent as always
        openTab(R.string.tab_files)
        press(R.string.action_slice)
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        val sliced = engine.slice!!
        val printFile = sliced.file.readBytes()
        val layers = sliced.toolpaths?.layerZ
        val mesh = engine.meshes.single().data
        press(R.string.action_send)
        assertShown(text(R.string.send_title))
        fake.storage.listFiles()?.forEach { it.delete() }
        press(R.string.send_start)
        waitFor("the job to be sent", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals("${printers.send?.problem} ${printers.send?.detail}", SendPhase.DONE, printers.send?.phase)
        waitFor("the job in the history", 30) { jobs.size == 1 }
        val first = jobs.single()
        val uploaded = fake.storage.listFiles().orEmpty().single()
        assertEquals("Halter", first.record.name)
        assertEquals(uploaded.name, first.record.fileName)
        assertEquals(fake.serial, first.record.printer.serial)
        assertEquals("Werkstatt", first.record.printer.name)
        assertEquals(1, first.record.plate)
        assertEquals(sliced.result.timeSeconds, first.record.estimate.timeSeconds)
        assertEquals(sliced.result.layers, first.record.estimate.layers)
        assertEquals(sliced.result.filaments.size, first.record.estimate.filaments.size)
        // what was started is kept: the print file as it was sent, and the picture of its plate
        assertArrayEquals(printFile, first.printFile!!.readBytes())
        assertTrue("the picture of the plate is kept", first.thumbnail!!.length() > 100)

        // the snapshot holds the plate as it was sliced, for a 3D view of the job later
        waitFor("the snapshot of the plate", 30) { jobs.single().snapshot != null }
        val snapshot = JobSnapshot.read(jobs.single().snapshot!!)
        assertNotNull("the snapshot reads back", snapshot)
        snapshot!!
        assertEquals(1, snapshot.header.plate)
        assertEquals(1, snapshot.meshes.size)
        assertEquals(engine.scene.objects.single().instances.size, snapshot.copies.size)
        assertArrayEquals(mesh.positions, snapshot.meshes.single().positions, 0f)
        assertArrayEquals(mesh.indices, snapshot.meshes.single().indices)
        assertArrayEquals(engine.scene.objects.single().instances.single().matrix, snapshot.copies.single().matrix, 0f)
        if (layers != null) assertArrayEquals(layers, snapshot.header.layerHeights, 0f)
        assertEquals(sliced.result.height.toFloat(), snapshot.header.totalHeight, 0.001f)
        assertEquals(engine.scene.bed.max.x.toFloat(), snapshot.header.bed.maxX, 0f)

        // the printer's page shows the job that runs
        pressInDialog(R.string.send_show_printer)
        assertTab(R.string.tab_printer)
        fake.gcodeState = "RUNNING"
        fake.publishStatus()
        waitFor("the running print", 30) { printers.status.gcodeState == "RUNNING" }
        waitFor("the picture of the job on the printer's page", 30) { exists(hasContentDescription(text(R.string.job_picture))) }
        waitFor("the job to be printing", 30) { jobs.single().record.outcome == JobOutcome.PRINTING }
        shot("dashboard")

        // the history lists it, today, with its picture and what it does
        openTab(R.string.tab_history)
        assertShown(text(R.string.history_today))
        assertShown("Halter")
        assertShown("Werkstatt")
        assertShown(text(R.string.job_outcome_printing))
        waitFor("the picture of the job in the list", 30) { exists(hasContentDescription(text(R.string.job_picture))) }
        shot("list-printing")
        fake.finishJob()
        waitFor("the end of the job", 30) { jobs.single().record.outcome == JobOutcome.FINISHED }
        assertShown(text(R.string.job_outcome_finished))

        // its page: all that is known of it, and that its file and its 3D data are still there
        press("Halter")
        assertShown(text(R.string.job_send_again))
        assertShown(uploaded.name)
        assertShown(text(R.string.job_outcome_finished))
        assertEquals("the print file and the 3D data are kept", 2, rule.onAllNodes(hasText(text(R.string.job_kept))).fetchSemanticsNodes().size)
        assertFalse("with a snapshot, there is no line that says it is missing", exists(hasText(text(R.string.job_no_scene))))
        waitFor("the picture of the job on its page", 30) { exists(hasContentDescription(text(R.string.job_picture))) }
        shot("job")

        // sent once more: the file that was kept, started again on the printer
        fake.gcodeState = "IDLE"
        fake.publishStatus()
        press(R.string.job_send_again)
        assertShown(text(R.string.send_title))
        assertShown(Format.duration(sliced.result.timeSeconds))
        shot("send-again")
        fake.storage.listFiles()?.forEach { it.delete() }
        press(R.string.send_start)
        waitFor("the job to be sent again", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals("${printers.send?.problem} ${printers.send?.detail}", SendPhase.DONE, printers.send?.phase)
        val again = fake.storage.listFiles().orEmpty().single()
        assertArrayEquals(printFile, again.readBytes())
        val starts = fake.commands("print", "project_file")
        assertEquals(2, starts.size)
        assertEquals("\"Metadata/plate_1.gcode\"", starts.last()["param"].toString())
        waitFor("the second job in the history", 30) { jobs.size == 2 }
        val second = jobs.first()
        assertTrue(second.record.id != first.record.id)
        assertEquals(JobOutcome.FINISHED, jobs.last().record.outcome)
        // the stand-in prepares the new job at once
        waitFor("the second job to be printing", 30) { jobs.first().record.outcome == JobOutcome.PRINTING }
        // it is cancelled on the printer's screen: the printer names the cancel for a moment only
        fake.cancelAtPrinter(JobTracker.PRINT_CANCELLED)
        waitFor("the second job to be cancelled", 30) { jobs.first().record.outcome == JobOutcome.CANCELLED }
        waitFor("the printer's report after the cancel", 30) { printers.status.gcodeState == "FAILED" && printers.status.printError == 0L }
        assertEquals("what was seen stays", JobOutcome.CANCELLED, jobs.first().record.outcome)
        // the job sent again takes over the picture and the snapshot of the first
        assertNotNull(second.thumbnail)
        assertNotNull(second.snapshot)
        // closed after the start, the send screen leads back to the job's page
        pressInDialog(R.string.action_close)
        assertShown(text(R.string.job_send_again))
        press(R.string.action_back)
        waitFor("both jobs in the list", 30) { rule.onAllNodes(hasText("Halter")).fetchSemanticsNodes().size == 2 }
        assertShown(text(R.string.job_outcome_cancelled))
        assertShown(text(R.string.job_outcome_finished))
        shot("list-two")

        // the newer job is removed after a question
        press("Halter")
        press(R.string.job_delete)
        waitFor("the question", 15) { exists(hasText(text(R.string.job_delete_title)) and hasAnyAncestor(isDialog())) }
        shot("delete-question")
        pressInDialog(R.string.job_delete)
        waitFor("one job less", 30) { jobs.size == 1 }
        assertEquals(first.record.id, jobs.single().record.id)
        assertFalse("its folder is gone", File(historyRoot, second.record.id).exists())
        waitFor("the list with one job", 30) { exists(hasText(text(R.string.history_today))) && rule.onAllNodes(hasText("Halter")).fetchSemanticsNodes().size == 1 }

        // and all of them through the menu of the history
        press(R.string.action_more)
        press(R.string.history_clear)
        waitFor("the question", 15) { exists(hasText(text(R.string.history_clear_title)) and hasAnyAncestor(isDialog())) }
        shot("clear-question")
        pressInDialog(R.string.history_clear)
        waitFor("an empty history", 30) { jobs.isEmpty() }
        assertShown(text(R.string.history_empty))
        assertEquals(emptyList<String>(), historyRoot.list().orEmpty().toList())
    }
}
