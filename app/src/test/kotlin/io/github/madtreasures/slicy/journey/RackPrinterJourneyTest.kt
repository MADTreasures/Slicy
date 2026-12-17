package io.github.madtreasures.slicy.journey

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.printerlink.NozzleMapping
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real engine groups nozzles per plate. The H2C chooses their physical positions over MQTT. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RackPrinterJourneyTest : ConnectedModelJourney() {
    private val requests get() = fake.commands("print", NozzleMapping.COMMAND)
    private val startButton get() = clickable(text(R.string.send_start))
    private val jobs get() = app.history.state.value.jobs

    @Test
    fun timeoutRetryAndChangesToPlateAndSpoolRequireFreshNozzleMappings() {
        fake.h2c = true
        fake.echoesJobId = true
        openCube()
        waitFor("initial printer list") { printers.loaded }
        app.printers.save(SavedPrinter("rack", "H2C", fake.host, fake.serial, fake.accessCode, model = "O1C2", pinnedCertificate = fake.certificate))
        waitFor("the H2C's version and status", 60) {
            printers.isOnline && printers.status.productName == "Bambu Lab H2C" && printers.status.gcodeState == "IDLE"
        }
        assertTrue(printers.status.capabilities.needsNozzleMapping)
        openTab(R.string.tab_files)
        press(text(R.string.profile_switch_action, "H2C"))
        waitFor("the rack profile", 60) { engine.busy == null && engine.catalog.printerModelId == "O1C2" }
        press(R.string.plate_add)
        waitFor("an empty second plate") { engine.scene.currentPlate == 1 && engine.busy == null }
        deliver(view(File(folder.root, "Deckel.stl").also { TestModels.cube(it, 12f) }))
        waitFor("one cube on each plate", 60) { engine.scene.objects.size == 2 && engine.busy == null }
        press(text(R.string.plate_number, 1))
        waitFor("plate one") { engine.scene.currentPlate == 0 && engine.busy == null }
        press(R.string.plate_slice_all)
        waitFor("both sliced plates", 900) { engine.slices.size == 2 && engine.busy == null }
        for (plate in engine.slices.values) {
            assertTrue(plate.result.errors.toString(), plate.result.printable)
            val grouping = checkNotNull(plate.result.nozzleGrouping)
            assertFalse(grouping.supportDynamicNozzleMap)
            assertEquals(1, grouping.nozzlesByFilament.getValue(0).single().extruderId)
        }

        // Stay silent through the session's automatic resend and the app's real timeout.
        press(R.string.action_send)
        val first = waitForRequest(0, plate = 0)
        checks.assertExplanationsAreHidden()
        readInfo(text(R.string.send_mapping_wait), text(R.string.send_mapping_wait_info))
        waitFor("mapping timeout", 40) { exists(hasText(text(R.string.send_mapping_failed))) }
        rule.onNode(startButton).assertIsNotEnabled()
        assertTrue(fake.commands("print", "project_file").isEmpty())
        scrollTo(text(R.string.send_mapping_retry))
        shot("rack-timeout")
        val beforeRetry = requests.size
        press(R.string.send_mapping_retry)
        val retry = waitForRequest(beforeRetry, plate = 0)
        assertNotEquals(first["sequence_id"], retry["sequence_id"])
        assertEquals(first - "sequence_id", retry - "sequence_id")
        accept(retry, 20)

        // Even two plates that call for the same filament need separate mappings.
        val beforePlate = requests.size
        press(text(R.string.plate_number, 2))
        val second = waitForRequest(beforePlate, plate = 1)
        accept(second, 17)
        val slot = second.getValue("ams_mapping").jsonArray[1].jsonPrimitive.int
        assertTrue(slot in 0..1)
        val other = 1 - slot
        val beforeSpool = requests.size
        val tray = checkNotNull(printers.status.tray(0, slot))
        press(text(R.string.send_spool_from, slotName(slot), tray.name))
        press(slotName(other))
        val changed = waitForRequest(beforeSpool, plate = 1)
        assertEquals(JsonPrimitive(other), changed.getValue("ams_mapping").jsonArray[1])
        assertNotEquals(second["fila_info"], changed["fila_info"])
        // A late reply with a different position must not replace the answer for this spool.
        fake.answerMapping(first, 20)
        accept(changed, 21)
        sendAndCheck(count = 1, slot = other, position = 21)

        // History keeps the grouping of plate 2. A position that used to hold a suitable
        // hotend may not do so any more, so even this exact file needs a new answer.
        pressInDialog(R.string.send_show_printer)
        waitFor("the job in history") { jobs.singleOrNull()?.record?.outcome == JobOutcome.PRINTING }
        fake.finishJob()
        waitFor("the completed print") { jobs.single().record.outcome == JobOutcome.FINISHED }
        val record = jobs.single().record
        assertEquals(2, record.plate)
        assertEquals(engine.slices.getValue(1).result.nozzleGrouping, record.estimate.nozzleGrouping)
        openTab(R.string.tab_history)
        press(record.name)
        val beforeReprint = requests.size
        press(R.string.job_send_again)
        val reprint = waitForRequest(beforeReprint, plate = 1, fromHistory = true)
        assertNotEquals(changed["sequence_id"], reprint["sequence_id"])
        accept(reprint, 20)
        sendAndCheck(count = 2, slot = reprint.getValue("ams_mapping").jsonArray[1].jsonPrimitive.int, position = 20)
    }

    private fun sendAndCheck(count: Int, slot: Int, position: Int) {
        press(R.string.send_start)
        waitFor("the upload and start", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals(printers.send?.problem.toString(), SendPhase.DONE, printers.send?.phase)
        val starts = fake.commands("print", "project_file")
        assertEquals(count, starts.size)
        val start = starts.last()
        assertEquals(JsonPrimitive("Metadata/plate_2.gcode"), start["param"])
        assertEquals(JsonArray(listOf(JsonPrimitive(slot))), start["ams_mapping"])
        assertEquals(JsonArray(listOf(JsonPrimitive(position))), start["nozzle_mapping"])
    }

    private fun slotName(slot: Int) = text(R.string.tray_slot, text(R.string.tray_ams_pro, "A"), slot + 1)

    private fun waitForRequest(previousCount: Int, plate: Int, fromHistory: Boolean = false): JsonObject {
        waitFor("a new mapping request for plate ${plate + 1}") { requests.size > previousCount }
        if (!fromHistory) rule.onNode(clickable(text(R.string.plate_number, plate + 1))).assertIsSelected()
        assertShown(text(R.string.send_mapping_wait))
        rule.onNode(startButton).assertIsNotEnabled()
        assertEquals(if (fromHistory) 1 else 0, fake.commands("print", "project_file").size)
        val request = requests.last()
        val nozzle = checkNotNull(engine.slices.getValue(plate).result.nozzleGrouping).nozzlesByFilament.getValue(0).single()
        val filament = request.getValue("fila_info").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(nozzle.groupId), filament["group"])
        assertEquals(JsonPrimitive(2), filament["direction"])
        assertEquals(JsonPrimitive("0.40"), filament["nozzle_d"])
        assertEquals(JsonPrimitive("GFA00"), filament["cate"])
        assertEquals(33, request.getValue("ams_mapping").jsonArray.size)
        return request
    }

    private fun accept(request: JsonObject, position: Int) {
        fake.answerMapping(request, position)
        waitFor("Send enabled after the H2C replies") { exists(startButton and isEnabled()) }
        assertFalse(exists(hasText(text(R.string.send_mapping_wait))))
    }
}
