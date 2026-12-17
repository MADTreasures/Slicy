package io.github.madtreasures.slicy.journey

import android.util.Base64
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.PrinterStore
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.StatusFormat
import java.io.File
import java.util.Properties
import javax.crypto.Cipher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Each journey has its own process and an engine initialized from the APK's profile bundle. */
abstract class ModelJourney : Journey() {
    protected fun openCube() {
        launchWith(File(folder.root, "Block.stl").also { TestModels.cube(it, 20f) })
        waitFor("the cube on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        assertEquals(16, engine.catalog.printerModels.size)
        assertEquals("O1D", engine.catalog.printerModelId)
        checks.names += listOf("Block", "Block.gcode.3mf")
    }

    protected fun sliceCube(model: String, nozzle: Double) {
        openTab(R.string.tab_files)
        assertTrue(engine.scene.allInside)
        assertEquals(1, engine.scene.objects.size)
        press(R.string.action_slice)
        waitFor("the sliced cube", 900) { engine.slice != null && engine.busy == null }
        val result = engine.slice!!.result
        assertTrue(result.errors.toString(), result.printable)
        assertEquals(model, result.printerModel)
        assertEquals(nozzle, result.nozzleDiameter, 0.001)
        assertTrue(result.layers > 0)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrinterModelsJourneyTest : ModelJourney() {
    @Test
    fun chooseAnA1MiniInTheProfileWithACubeOnThePlate() {
        openCube()
        openTab(R.string.tab_profile)
        press(R.string.machine_title)
        press(R.string.machine_model)
        assertShown(text(R.string.machine_models))
        for (model in engine.catalog.printerModels) assertShown(model.shortName)
        scrollTo("A1 mini")
        shot("models")
        press("A1 mini")
        waitFor("the A1 mini profile", 60) { engine.busy == null && engine.catalog.printerModelId == "N1" }
        assertEquals("0.4", engine.catalog.currentPrinter?.nozzle)
        assertEquals(1, engine.catalog.extruders.size)
        assertEquals(180.0, engine.scene.bed.width, 0.001)
        assertEquals(180.0, engine.scene.bed.depth, 0.001)
        assertEquals(180.0, engine.scene.bed.height, 0.001)
        assertTrue(engine.catalog.projectFilaments.all { it.extruder == 1 })
        sliceCube("Bambu Lab A1 mini", 0.4)
        assertEquals("N1", engine.slice!!.result.printerModelId)
    }
}

abstract class ConnectedModelJourney : ModelJourney() {
    @Before
    fun preparePrinter() {
        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        assumeTrue("needs -PslicyLan=<it.properties> (the stand-in printer)", lan != null)
        PrinterTestKeys.install()
        printer = FakePrinter(Properties().apply { lan!!.inputStream().use { load(it) } })
    }

    @After
    fun removeKeys() = PrinterTestKeys.uninstall()

    protected val fake: FakePrinter get() = checkNotNull(printer)

    protected fun sendCube(): JsonObject {
        val file = engine.slice!!.file
        press(R.string.action_send)
        assertShown(text(R.string.send_title))
        rule.onNode(clickable(text(R.string.send_start))).assertIsEnabled()
        if (fake.a1Mini) {
            assertShown(text(R.string.send_bed_leveling))
            assertShown(text(R.string.send_flow_calibration))
            assertFalse(exists(hasText(text(R.string.send_nozzle_offset))))
            assertFalse(exists(hasText(text(R.string.option_auto))))
            shot("send-one-nozzle")
        }
        press(R.string.send_start)
        waitFor("the upload and start", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals(printers.send?.problem.toString(), SendPhase.DONE, printers.send?.phase)
        val start = fake.commands("print", "project_file").single()
        val name = start.getValue("file").jsonPrimitive.content
        assertEquals("Block.gcode.3mf", name)
        assertArrayEquals(file.readBytes(), File(fake.storage, name).readBytes())
        assertEquals(JsonPrimitive("Metadata/plate_1.gcode"), start["param"])
        assertEquals(JsonPrimitive("ftp://$name"), start["url"])
        return start
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwitchPrinterJourneyTest : ConnectedModelJourney() {
    @Test
    fun aPrinterReportsItsModelAndSizeAndAcceptsOnlyItsOwnJob() {
        fake.a1Mini = true
        openCube()
        openTab(R.string.tab_printer)
        press(R.string.printer_add)
        type(R.string.form_ip, fake.host)
        type(R.string.form_code, fake.accessCode)
        press(R.string.form_save)
        waitFor("the certificate", 40) { exists(clickable(text(R.string.certificate_accept))) }
        pressInDialog(R.string.certificate_accept)
        waitFor("the A1 mini's version and status", 60) {
            printers.isOnline && printers.status.productName == "Bambu Lab A1 mini" && printers.status.gcodeState == "IDLE"
        }
        assertEquals("N1", printers.status.model.code)
        assertEquals(StatusFormat.FLAT, printers.status.statusFormat)
        assertEquals(AmsUnit.KIND_AMS_LITE, printers.status.amsUnits.single().kind)
        assertEquals(1, printers.status.nozzles.size)
        assertEquals("the app waits for the user to switch", "O1D", engine.catalog.printerModelId)

        openTab(R.string.tab_files)
        val action = text(R.string.profile_switch_action, "A1 mini")
        scrollTo(action)
        shot("switch-profile")
        press(action)
        waitFor("the A1 mini profile with the reported nozzle", 60) {
            engine.busy == null && engine.catalog.printerModelId == "N1" && engine.catalog.currentPrinter?.nozzle == "0.6"
        }
        assertFalse(exists(clickable(action)))
        sliceCube("Bambu Lab A1 mini", 0.6)
        val start = sendCube()
        assertEquals(Json.parseToJsonElement("[2]"), start["ams_mapping"])
        assertEquals(Json.parseToJsonElement("""[{"ams_id":0,"slot_id":2}]"""), start["ams_mapping2"])
        assertEquals(JsonPrimitive(true), start["use_ams"])
        assertEquals(JsonPrimitive(true), start["bed_leveling"])
        assertEquals(JsonPrimitive(true), start["flow_cali"])
        assertEquals(JsonPrimitive(1), start["auto_bed_leveling"])
        assertEquals(JsonPrimitive(1), start["extrude_cali_flag"])
        assertEquals(JsonPrimitive(0), start["nozzle_offset_cali"])
        assertEquals(JsonPrimitive(false), start["timelapse"])
        assertFalse("no rack", "nozzle_mapping" in start)

        pressInDialog(R.string.send_show_printer)
        waitFor("the job in the history") { app.history.state.value.jobs.singleOrNull()?.record?.outcome == JobOutcome.PRINTING }
        fake.finishJob()
        waitFor("the completed job") { app.history.state.value.jobs.single().record.outcome == JobOutcome.FINISHED }
        assertEquals("N1", app.history.state.value.jobs.single().record.estimate.printerModelId)

        // Change to a manually added printer with no discovery model hint. Only its version
        // announcement tells the send screen that this job was made for a different family.
        fake.gcodeState = "IDLE"
        fake.a1Mini = false
        app.printers.save(SavedPrinter(app.printers.newPrinterId(), "Werkstatt", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate))
        waitFor("the other printer to report itself", 60) {
            printers.isOnline && printers.status.productName == "Bambu Lab H2D" && printers.status.gcodeState == "IDLE"
        }
        openTab(R.string.tab_history)
        press("Block")
        press(R.string.job_send_again)
        assertShown(text(R.string.send_other_model, "A1 mini", "Bambu Lab H2D"))
        rule.onNode(clickable(text(R.string.send_start))).assertIsNotEnabled()
        val toH2d = text(R.string.profile_switch_action, "H2D")
        scrollTo(toH2d)
        shot("resend-different-model")
        press(toH2d)
        assertTab(R.string.tab_files)
        waitFor("the new profile to invalidate only the current slice", 60) {
            engine.busy == null && engine.catalog.printerModelId == "O1D" && engine.slice == null
        }
        assertEquals("N1", app.history.state.value.jobs.single().record.estimate.printerModelId)
        assertEquals(1, fake.commands("print", "project_file").size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LegacyPrinterJourneyTest : ConnectedModelJourney() {
    @Test
    fun printerSavedByVersionOneKeepsItsCredentialsAndStartCommand() {
        openCube()
        waitFor("initial printer list") { printers.loaded }
        // Produce the original on-disk record independently of today's PrinterStore.save.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, PrinterTestKeys.key) }
        val sealed = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(fake.accessCode.toByteArray())
        val original = buildJsonObject {
            put("id", "old")
            put("name", "Werkstatt")
            put("ip", fake.host)
            put("serial", fake.serial)
            put("code", "k:" + Base64.encodeToString(sealed, Base64.NO_WRAP))
            put("model", "O1D")
            put("pin", fake.certificate)
            put("product", "Bambu Lab H2D")
        }
        val file = File(app.filesDir, "printers.json")
        file.writeText(buildJsonObject { putJsonArray("printers") { add(original) } }.toString())
        val restored = PrinterStore(app).load().single()
        assertEquals("Werkstatt", restored.title)
        assertTrue("the original key still decrypts the code", fake.accessCode == restored.accessCode)
        assertEquals(fake.certificate, restored.pinnedCertificate)
        app.printers.save(restored.copy(name = "Arbeitsplatz"))
        waitFor("the H2D", 60) { printers.isOnline && printers.status.isDualNozzle && printers.status.gcodeState == "IDLE" }
        waitFor("the updated name on disk") { file.readText().contains("Arbeitsplatz") }
        val saved = Json.parseToJsonElement(file.readText()).jsonObject.getValue("printers").jsonArray.single().jsonObject
        assertTrue("the re-saved code remains encrypted", saved.getValue("code").jsonPrimitive.content.startsWith("k:"))
        assertTrue("the re-saved code decrypts", fake.accessCode == PrinterStore(app).load().single().accessCode)
        sliceCube("Bambu Lab H2D", 0.4)
        val actual = sendCube()
        // Compare every field with the old dual-nozzle overload, including both calibration
        // formats, the green PLA in slot 2 of AMS 1 on the right, and the task identifiers.
        val previous = PrintJob.startCommand(
            sequenceId = actual.getValue("sequence_id").jsonPrimitive.content,
            fileName = "Block.gcode.3mf",
            plateIndex = 1,
            filamentCount = 1,
            sources = mapOf(0 to FilamentSource(1, 2)),
            options = PrintOptions(),
            dualNozzle = true,
            jobId = actual.getValue("subtask_id").jsonPrimitive.content,
        )
        assertEquals(previous["print"], actual)
    }
}
