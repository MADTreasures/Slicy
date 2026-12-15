package io.github.madtreasures.slicy.journey

import android.net.Uri
import androidx.compose.ui.test.hasText
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.SendPhase
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** From a model file to the running print. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JourneyTest : Journey() {
    @Test
    fun fromAModelFileToTheRunningPrint() {
        val model = File(folder.root, "Würfel 20 mm.stl").also { TestModels.cube(it, 20f) }
        // the app starts its engine and opens the file it was started with
        launchWith(model)
        waitFor("the model on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        assertEquals("Würfel 20 mm", engine.projectName)
        assertTrue(engine.scene.allInside)
        assertEquals("O1D", engine.catalog.printerModelId)
        shot("plate")

        // a tap on the object selects it; two copies, one turn
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected") { engine.selectedObject == 0 }
        assertShown(text(R.string.object_copies))
        press("+")
        waitFor("the second copy", 60) { engine.busy == null && engine.scene.objects[0].instances.size == 2 }
        press(text(R.string.object_rotate, "Z", 90))
        waitFor("the turn", 60) { engine.busy == null }
        assertTrue(engine.scene.allInside)
        shot("object")
        press(R.string.action_deselect)
        waitFor("the selection to end") { engine.selectedObject == -1 }

        // the pages with the settings
        press(R.string.machine_title)
        assertShown(text(R.string.machine_nozzle_diameter))
        shot("machine")
        press(R.string.action_back)
        press(R.string.filaments_title)
        assertShown(text(R.string.filament_add))
        shot("filaments")
        press(R.string.filament_settings)
        waitFor("the filament's settings") { !exists(hasText(text(R.string.filament_add))) }
        shot("filament-settings")
        press(R.string.action_back)
        press(R.string.action_back)
        press(R.string.process_title)
        shot("process")
        press(R.string.action_back)

        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (lan != null) addThePrinter(Properties().apply { lan.inputStream().use { load(it) } })

        // slicing
        press(R.string.action_slice)
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        val outcome = engine.slice!!
        assertTrue(outcome.result.errors.toString(), outcome.result.printable)
        assertTrue(outcome.result.layers > 50)
        assertTrue(outcome.result.weightGrams > 1.0)
        assertNotNull("tool paths for the preview", outcome.toolpaths)
        assertShown(text(R.string.preview_title))
        shot("preview")
        println("sliced: ${outcome.result.layers} layers, ${outcome.result.timeSeconds} s, ${outcome.result.weightGrams} g, ${outcome.file.length()} bytes")

        // the print file can be saved to a place of the user's choice
        val saved = File(folder.root, "saved.gcode.3mf")
        assertTrue(runBlocking { app.engine.exportTo(Uri.fromFile(saved)) })
        ZipFile(saved).use { zip ->
            val gcode = zip.getEntry("Metadata/plate_1.gcode")
            assertNotNull("the print file contains the G-code", gcode)
            val head = zip.getInputStream(gcode).bufferedReader().use { reader -> generateSequence { reader.readLine() }.take(400).toList() }
            assertTrue(head.any { it.contains("BambuStudio") })
        }

        press(R.string.action_send)
        assertShown(text(R.string.send_options))
        shot("send")
        val fake = printer
        if (fake != null) sendToThePrinter(fake, outcome.file)

        backToThePlate()
        press(R.string.action_more)
        press(R.string.about_title)
        assertShown(text(R.string.about_privacy_title))
        shot("about")
        press(R.string.about_license_show)
        assertShown("GNU AFFERO GENERAL PUBLIC LICENSE")
        shot("licence")
        press(R.string.action_back)
        press(R.string.about_notices_show)
        assertShown("libslic3r")
        press(R.string.action_back)
        backToThePlate()

        // Android builds the screen anew (another font size, another language …): the user stays where they are
        press(R.string.process_title)
        rebuild()
        assertShown(text(R.string.process_title))
        assertTrue("the way back is kept", exists(clickable(text(R.string.action_back))))
        press(R.string.action_back)
        rebuild()
        assertEquals(1, engine.scene.objects.size)
        assertShown(text(R.string.action_show_result))
        assertTrue("a preview that was closed stays closed", !exists(hasText(text(R.string.preview_title))))
        shot("rebuilt")
        press(R.string.action_show_result)
        assertShown(text(R.string.preview_title))
    }

    /** Sets up the printer by its address, as a person does who reads it from the printer's screen. */
    private fun addThePrinter(config: Properties) {
        val fake = FakePrinter(config).also { printer = it }
        press(R.string.printer_title)
        assertShown(text(R.string.printer_add))
        shot("printers-none")
        press(R.string.printer_add)
        assertShown(text(R.string.form_title))
        type(R.string.form_ip, fake.host)
        type(R.string.form_code, fake.accessCode)
        shot("printer-form")
        press(R.string.form_save)
        // the stand-in has no certificate of Bambu Lab: the app shows what it got and asks
        waitFor("the question about the certificate", 40) { exists(clickable(text(R.string.certificate_accept))) }
        assertShown(fake.serial)
        shot("certificate")
        pressInDialog(R.string.certificate_accept)
        waitFor("the printer to be saved", 60) { printers.printers.size == 1 }
        val saved = printers.printers.single()
        assertEquals(fake.serial, saved.serial)
        assertEquals(fake.certificate, saved.pinnedCertificate?.lowercase())
        waitFor("the printer's status", 40) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        assertTrue(printers.status.isDualNozzle)
        assertEquals("Bambu Lab H2D", printers.status.productName)
        // nobody gave the printer a name: it is called what it says it is
        waitFor("the printer's name") { printers.printers.single().title == "Bambu Lab H2D" }
        assertShown("Bambu Lab H2D")
        shot("printer")
        press(R.string.action_back)

        // the filaments that are in the printer become the filaments of the slicer
        press(R.string.filaments_title)
        press(R.string.action_take_over)
        pressInDialog(R.string.action_take_over)
        waitFor("the printer's filaments", 60) { engine.busy == null && engine.catalog.projectFilaments.size > 1 }
        println("filaments: " + engine.catalog.projectFilaments.joinToString { "${it.preset} ${it.color} nozzle ${it.extruder}" })
        shot("filaments-of-the-printer")
        press(R.string.action_back)
    }

    private fun sendToThePrinter(fake: FakePrinter, file: File) {
        fake.storage.listFiles()?.forEach { it.delete() }
        press(R.string.send_start)
        waitFor("the job to be sent", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        val send = printers.send!!
        assertEquals("${send.problem} ${send.detail}", SendPhase.DONE, send.phase)
        shot("sent")

        // the file is on the printer's storage, unchanged, and the printer was told to print it
        val uploaded = fake.storage.listFiles().orEmpty().single()
        assertTrue(uploaded.name, uploaded.name.endsWith(".gcode.3mf"))
        assertTrue(uploaded.readBytes().contentEquals(file.readBytes()))
        val command = fake.commands("print", "project_file").single()
        println("start command: $command")
        assertTrue(command.toString(), command["url"].toString().contains(uploaded.name))
        assertEquals("\"Metadata/plate_1.gcode\"", command["param"].toString())

        pressInDialog(R.string.send_show_printer)
        fake.gcodeState = "RUNNING"
        fake.publishStatus()
        waitFor("the running print", 30) { printers.status.gcodeState == "RUNNING" }
        assertShown(text(R.string.print_pause))
        shot("printing")
        press(R.string.print_pause)
        waitFor("the pause", 30) { printers.status.gcodeState == "PAUSE" }
        press(R.string.print_resume)
        waitFor("the print to go on", 30) { printers.status.gcodeState == "RUNNING" }
        press(R.string.print_stop)
        pressInDialog(R.string.print_stop)
        waitFor("the print to stop", 30) { fake.commands("print", "stop").size == 1 && printers.status.gcodeState == "FAILED" }
        shot("stopped")
    }
}
