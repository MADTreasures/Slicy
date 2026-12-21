package io.github.madtreasures.slicy.journey

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.ui.readJobScene
import java.io.File
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun File.checkedPlatePicture(number: Int): ByteArray = ZipFile(this).use { zip ->
    for (plate in 1..2) {
        val gcode = checkNotNull(zip.getEntry("Metadata/plate_$plate.gcode"))
        assertTrue("plate $plate contains G-code", gcode.size > 0)
    }
    assertNull(zip.getEntry("Metadata/plate_3.gcode"))
    zip.getInputStream(checkNotNull(zip.getEntry("Metadata/plate_$number.png"))).use { it.readBytes() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlateToolsJourneyTest : Journey() {
    @Test
    fun overflowMoveOneCopyRenameAndRemoveAnEmptyPlate() {
        // Both blocks fit the H2D by themselves, but never side by side.
        launchWith(File(folder.root, "Links.stl").also { TestModels.cube(it, 200f) })
        waitFor("the first block", 60) { engine.busy == null && engine.scene.objects.size == 1 }
        assertTrue(engine.scene.allInside)
        deliver(view(File(folder.root, "Rechts.stl").also { TestModels.cube(it, 200f) }))
        waitFor("both blocks", 60) { engine.busy == null && engine.scene.objects.size == 2 }
        assertFalse(engine.scene.allInside)
        assertEquals(1, engine.scene.plates.size)
        press(R.string.plate_move_outside)
        waitFor("the overflow on a new plate") { engine.busy == null && engine.scene.plates.size == 2 }
        assertEquals(listOf(1, 1), engine.scene.plates.map { it.instances })
        assertTrue(engine.scene.plates.all { it.allInside })

        // Make the first plate's block small enough that a second copy will fit on either plate.
        assertEquals(0, engine.scene.currentPlate)
        tapPlate(0.5f, 0.5f)
        waitFor("a selected block") { engine.selectedObject >= 0 }
        val block = engine.selectedObject
        press(R.string.object_scale)
        rule.onNode(hasSetTextAction()).performTextReplacement("10")
        pressInDialog(R.string.action_ok)
        waitFor("a 20 mm block") { engine.busy == null && engine.scene.objects[block].size.x < 21 }
        press("+")
        waitFor("a second copy") { engine.busy == null && engine.scene.plates[0].instances == 2 }
        press(R.string.plate_move)
        assertShown(text(R.string.plate_this_copy))
        assertShown(text(R.string.plate_all_copies))
        shot("move")
        rule.onNode(clickable(text(R.string.plate_number, 2)) and hasAnyAncestor(isDialog())).performClick()
        waitFor("one copy on each plate") { engine.busy == null && engine.scene.objects[block].plates == listOf(0, 1) }
        assertEquals(listOf(1, 2), engine.scene.plates.map { it.instances })
        assertTrue(engine.scene.plates.all { it.allInside })

        press(text(R.string.plate_number, 2))
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        press(R.string.plate_menu)
        assertShown(text(R.string.plate_rename))
        shot("menu")
        press(R.string.plate_rename)
        rule.onNode(hasSetTextAction()).performTextReplacement("Ersatz")
        pressInDialog(R.string.action_ok)
        waitFor("the new name") { engine.busy == null && engine.scene.plates[1].name == "Ersatz" }
        assertShown("Ersatz")
        press(R.string.plate_add)
        waitFor("the empty third plate") { engine.busy == null && engine.scene.currentPlate == 2 }
        assertTrue(engine.scene.plates[2].isEmpty)
        shot("strip")
        press(R.string.plate_menu)
        press(R.string.plate_delete)
        shot("confirm-delete")
        pressInDialog(R.string.plate_delete)
        waitFor("the two plates with objects") { engine.busy == null && engine.scene.plates.size == 2 }
        assertEquals(1, engine.scene.currentPlate)
        assertEquals("Ersatz", engine.scene.plates[1].name)
        assertEquals(listOf(1, 2), engine.scene.plates.map { it.instances })

        // The smaller blocks now fit beside the larger one. Consolidation drops the extra plate.
        press(R.string.plate_menu)
        press(R.string.plate_arrange_all)
        pressInDialog(R.string.plate_arrange_all)
        waitFor("all three copies together", 60) { engine.busy == null && engine.scene.plates.size == 1 }
        assertEquals(3, engine.scene.plates.single().instances)
        assertTrue(engine.scene.allInside)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlateProjectJourneyTest : ModelJourney() {
    @Test
    fun previewAndExportTwoPlatesThenOpenTheFileAllThreeWays() {
        openCube()
        press(R.string.plate_add)
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        deliver(view(File(folder.root, "Deckel.stl").also { TestModels.cube(it, 12f) }))
        waitFor("the lid") { engine.busy == null && engine.scene.objects.size == 2 }
        assertEquals(1, engine.scene.objects.last().instances.single().plate)
        press(R.string.plate_menu)
        press(R.string.plate_rename)
        rule.onNode(hasSetTextAction()).performTextReplacement("Deckel")
        pressInDialog(R.string.action_ok)
        waitFor("the plate name") { engine.busy == null && engine.scene.plates[1].name == "Deckel" }
        press(text(R.string.plate_number, 1))
        waitFor("plate 1") { engine.busy == null && engine.scene.currentPlate == 0 }
        press(R.string.plate_slice_all)
        waitFor("both slices", 900) { engine.busy == null && engine.slices.size == 2 }
        assertTrue(engine.slices.values.all { it.result.printable })
        checkPreview(0, 20f)
        press(text(R.string.plate_number, 2) + " · Deckel")
        checkPreview(1, 12f)
        rebuild()
        checkPreview(1, 12f)
        shot("preview")
        assertWhole(text(R.string.action_save_file))
        val project = File(folder.root, "Projekt.gcode.3mf")
        press(R.string.action_save_file)
        // Android's picker is outside the app. Return a destination to its real result callback.
        scenario!!.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
            assertEquals("Block.gcode.3mf", picker.getStringExtra(Intent.EXTRA_TITLE))
            shadowOf(it).receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.fromFile(project)))
        }
        waitFor("the saved print file") { project.length() > 0 && project.length() == engine.slice!!.file.length() }
        assertArrayEquals(engine.slice!!.file.readBytes(), project.readBytes())
        assertTrue(project.checkedPlatePicture(2).size > 100)
        press(R.string.action_back)

        // Remove the second plate from the workspace. Only its result goes away.
        removeSecondPlate()
        assertEquals(setOf(0), engine.slices.keys)
        openExport(project)
        shot("keep-plates")
        pressInDialog(R.string.action_add)
        waitFor("the plates as exported") { imported(2) }
        assertEquals(listOf("", "Deckel"), engine.scene.plates.map { it.name })
        assertEquals(0, engine.scene.currentPlate)
        assertEquals(listOf(1, 1), engine.scene.plates.map { it.instances })
        assertEquals(20.0, engine.scene.objects.single { it.plates == listOf(0) }.size.x, 0.001)
        assertEquals(12.0, engine.scene.objects.single { it.plates == listOf(1) }.size.x, 0.001)

        press(text(R.string.plate_number, 2) + " · Deckel")
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        removeSecondPlate()
        openExport(project)
        pressInDialog(R.string.import_one_plate)
        pressInDialog(R.string.action_add)
        waitFor("both objects on one plate") { imported(2) }
        assertEquals(2, engine.scene.plates.single().instances)
        assertTrue(engine.scene.objects.all { it.instances.single().plate == 0 })

        openExport(project)
        val plateTwo = hasText(text(R.string.import_plate, 2, 1), substring = true) and hasClickAction()
        rule.onNode(plateTwo).performClick()
        rule.onNode(plateTwo).assertIsSelected()
        pressInDialog(R.string.action_add)
        waitFor("only plate 2") { imported(1) }
        assertEquals(1, engine.scene.plates.single().instances)
        assertEquals(12.0, engine.scene.objects.single().size.x, 0.001)
    }

    private fun checkPreview(index: Int, height: Float) {
        waitFor("the preview of plate ${index + 1}", 60) {
            engine.busy == null && engine.scene.currentPlate == index && engine.slice?.plateIndex == index && engine.slice?.toolpaths != null
        }
        assertShown(text(R.string.preview_title))
        val outcome = engine.slice!!
        val paths = outcome.toolpaths!!
        assertEquals(height, paths.layerZ.last(), 0.001f)
        assertEquals(outcome.result.layers, paths.layerCount)
        assertShown(text(R.string.preview_layer, paths.layerCount, paths.layerCount, Format.fineMm(height.toDouble())))
    }

    private fun removeSecondPlate() {
        press(R.string.plate_menu)
        press(R.string.plate_delete)
        pressInDialog(R.string.plate_delete)
        waitFor("only plate 1") { engine.busy == null && engine.scene.plates.size == 1 }
        assertEquals(20.0, engine.scene.objects.single().size.x, 0.001)
    }

    private fun openExport(project: File) {
        press(R.string.action_more)
        press(R.string.action_clear_plate)
        pressInDialog(R.string.action_clear_plate)
        waitFor("a fresh workspace") { engine.busy == null && engine.scene.isEmpty }
        assertTrue(engine.slices.isEmpty())
        deliver(view(project))
        waitFor("a project with two plates", 60) { engine.busy == null && engine.pendingImport != null }
        assertEquals(2, engine.pendingImport!!.info.plates.size)
        rule.onNode(clickable(text(R.string.import_all_plates))).assertIsSelected()
        assertShown(text(R.string.import_one_plate))
        // each choice is large enough to be hit with a finger
        val density = activity.resources.displayMetrics.density
        for (choice in listOf(R.string.import_all_plates, R.string.import_one_plate, R.string.import_plate)) {
            val label = if (choice == R.string.import_plate) text(choice, 2, 1) else text(choice)
            val row = rule.onAllNodes(hasText(label, substring = true) and hasClickAction()).fetchSemanticsNodes().first()
            assertTrue("$label: ${row.size.height / density} dp", row.size.height / density >= 48f)
        }
    }

    private fun imported(objects: Int) = engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == objects
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlateSendJourneyTest : ConnectedModelJourney() {
    private val jobs get() = app.history.state.value.jobs

    @Test
    fun sendPlateTwoFromThePreviewOfPlateOneAndStartItAgainFromHistory() {
        openCube()
        waitFor("initial printer list") { printers.loaded }
        app.printers.save(SavedPrinter(app.printers.newPrinterId(), "Werkstatt", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate))
        waitFor("the printer", 60) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        press(R.string.plate_add)
        waitFor("plate 2") { engine.busy == null && engine.scene.currentPlate == 1 }
        deliver(view(File(folder.root, "Deckel.stl").also { TestModels.cube(it, 12f) }))
        waitFor("the lid") { engine.busy == null && engine.scene.plates[1].instances == 1 }
        // A single cube of any size fills the same thumbnail. Two copies distinguish this plate.
        tapPlate(0.5f, 0.5f)
        waitFor("the lid on the current plate") { engine.selectedObject == 1 }
        press("+")
        waitFor("two lids") { engine.busy == null && engine.scene.plates[1].instances == 2 }
        press(R.string.action_deselect)
        press(R.string.plate_add)
        waitFor("plate 3") { engine.busy == null && engine.scene.currentPlate == 2 }
        press(text(R.string.plate_number, 1))
        waitFor("plate 1") { engine.busy == null && engine.scene.currentPlate == 0 }
        press(R.string.plate_slice_all)
        waitFor("both non-empty plates", 900) { engine.busy == null && engine.slices.size == 2 }
        assertEquals(setOf(0, 1), engine.slices.keys)
        assertEquals(0, engine.slice!!.plateIndex)
        val first = engine.slices.getValue(0)
        val second = engine.slices.getValue(1)
        assertTrue(first.result.layers > second.result.layers)
        assertEquals(first.file, second.file)
        val archive = first.file.readBytes()
        val thumbnail = first.file.checkedPlatePicture(2)
        assertFalse(thumbnail.contentEquals(first.file.checkedPlatePicture(1)))

        press(R.string.action_send)
        assertShown(text(R.string.send_title))
        fun plate(number: Int) = rule.onNode(clickable(text(R.string.plate_number, number)))
        plate(1).assertIsSelected()
        plate(3).assertIsNotEnabled()
        plate(2).performClick()
        plate(2).assertIsSelected()
        assertShown(Format.duration(second.result.timeSeconds))
        assertEquals(0, engine.scene.currentPlate)
        shot("send-plate")
        sendAndCheck(1, archive)
        waitFor("both snapshots") {
            jobs.singleOrNull()?.let { it.snapshot != null && it.otherSnapshots.keys == setOf(1) } == true
        }
        val sent = jobs.single()
        assertEquals(2, sent.record.plate)
        assertEquals(second.result.timeSeconds, sent.record.estimate.timeSeconds)
        assertEquals(second.result.layers, sent.record.estimate.layers)
        assertEquals(second.result.weightGrams, sent.record.estimate.weightGrams, 0.001)
        assertArrayEquals(archive, sent.printFile!!.readBytes())
        assertArrayEquals(thumbnail, sent.thumbnail!!.readBytes())
        for (number in 1..2) {
            val snapshot = checkNotNull(JobSnapshot.read(sent.snapshotForPlate(number)!!))
            val obj = engine.scene.objects.single { it.plates == listOf(number - 1) }
            val result = engine.slices.getValue(number - 1).result
            assertEquals(number, snapshot.header.plate)
            assertEquals(result.layers, snapshot.header.layerHeights.size)
            assertArrayEquals(engine.slices.getValue(number - 1).layerHeights!!, snapshot.header.layerHeights, 0f)
            assertEquals(result.height.toFloat(), snapshot.header.layerHeights.last(), 0.001f)
            assertEquals(number, snapshot.copies.size)
            for ((instance, copy) in obj.instances.zip(snapshot.copies)) {
                assertArrayEquals(instance.matrix, copy.matrix, 0f)
            }
            assertArrayEquals(engine.meshes[obj.index].data.positions, snapshot.meshes.single().positions, 0f)
        }
        assertNull(sent.snapshotForPlate(3))
        // What the dashboard shows when the printer is told on its own screen to print the other plate.
        assertArrayEquals(engine.slices.getValue(0).layerHeights!!, checkNotNull(readJobScene(sent, 1)).layerHeights, 0f)
        assertNull(readJobScene(sent, 3))

        pressInDialog(R.string.send_show_printer)
        waitFor("the job to start") { jobs.single().record.outcome == JobOutcome.PRINTING }
        fake.finishJob()
        waitFor("the job to finish") { jobs.single().record.outcome == JobOutcome.FINISHED }
        openTab(R.string.tab_history)
        assertShown(text(R.string.job_plate_number, 2))
        press("Block")
        assertShown(text(R.string.job_plate_number, 2))
        assertShown(Format.duration(second.result.timeSeconds))
        waitFor("plate 2's thumbnail") { exists(hasContentDescription(text(R.string.job_picture))) }
        shot("plate-history")
        fake.gcodeState = "IDLE"
        fake.publishStatus()
        waitFor("the printer to be free") { printers.status.gcodeState == "IDLE" }
        press(R.string.job_send_again)
        assertShown(text(R.string.send_title))
        assertShown(Format.duration(second.result.timeSeconds))
        sendAndCheck(2, archive)
        waitFor("the second start in the history") { jobs.size == 2 }
        assertTrue(sent.record.id != jobs.first().record.id)
        assertEquals(2, jobs.first().record.plate)
        assertArrayEquals(thumbnail, jobs.first().thumbnail!!.readBytes())
    }

    private fun sendAndCheck(number: Int, archive: ByteArray) {
        rule.onNode(clickable(text(R.string.send_start))).assertIsEnabled()
        press(R.string.send_start)
        waitFor("upload and start $number", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals(printers.send?.problem.toString(), SendPhase.DONE, printers.send?.phase)
        val starts = fake.commands("print", "project_file")
        assertEquals(number, starts.size)
        assertEquals(JsonPrimitive("Metadata/plate_2.gcode"), starts.last()["param"])
        val uploaded = File(fake.storage, starts.last().getValue("file").jsonPrimitive.content)
        assertArrayEquals(archive, uploaded.readBytes())
        // The next send must upload a file of its own.
        assertTrue(uploaded.delete())
    }
}
