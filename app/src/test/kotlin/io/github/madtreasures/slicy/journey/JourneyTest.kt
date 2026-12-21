package io.github.madtreasures.slicy.journey

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.BuildConfig
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Documents
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SettingType
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.ui.INFO_BOX_TAG
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile
import kotlin.math.floor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // the app starts its engine and opens the file it was started with: that leads to the plate
        launchWith(model)
        waitFor("the model on the plate", 60) { engine.scene.objects.size == 1 && engine.busy == null }
        assertTab(R.string.tab_files)
        assertEquals("Würfel 20 mm", engine.projectName)
        assertTrue(engine.scene.allInside)
        assertEquals("O1D", engine.catalog.printerModelId)
        assertShown("Würfel 20 mm")
        shot("files-plate")

        // a tap on the object selects it; the way back of the phone lets go of it and stays on the plate
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected") { engine.selectedObject == 0 }
        systemBack()
        waitFor("the selection to end") { engine.selectedObject == -1 }
        assertTab(R.string.tab_files)

        // selected again: two copies, one turn
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected again") { engine.selectedObject == 0 }
        assertShown(text(R.string.object_copies))
        press("+")
        waitFor("the second copy", 60) { engine.busy == null && engine.scene.objects[0].instances.size == 2 }
        press(text(R.string.object_rotate, "Z", 90))
        waitFor("the turn", 60) { engine.busy == null }
        assertTrue(engine.scene.allInside)
        shot("files-object")
        // the number can be typed as well; what happens to the copies is told by the ⓘ of the question
        press("2")
        readInfo(text(R.string.object_copies), text(R.string.object_copies_info))
        pressInDialog(R.string.action_cancel)
        press(R.string.object_scale)
        readInfo(text(R.string.object_scale), text(R.string.object_scale_info))
        pressInDialog(R.string.action_cancel)
        // the cross of the object's panel lets go of it as well
        press(R.string.action_deselect)
        waitFor("the selection to end") { engine.selectedObject == -1 }
        assertTab(R.string.tab_files)

        // the pages with the settings, from the summary below the plate
        press(R.string.machine_title)
        assertShown(text(R.string.machine_nozzle_diameter))
        shot("machine")
        readInfo(text(R.string.machine_nozzle_diameter), text(R.string.machine_nozzle_info))
        readInfo(text(R.string.machine_plate), text(R.string.machine_plate_info))
        press(R.string.action_back)
        press(R.string.filaments_title)
        assertShown(text(R.string.filament_add))
        shot("filaments")
        readInfo(text(R.string.filaments_title), text(R.string.filaments_info))
        // a filament: its material, its colour and the nozzle that prints it
        press("1 · " + engine.catalog.projectFilaments[0].label)
        assertShown(text(R.string.filament_material))
        shot("filament")
        readInfo(text(R.string.filament_nozzle), text(R.string.filament_nozzle_info))
        pressInDialog(R.string.action_cancel)
        press(R.string.filament_settings)
        waitFor("the filament's settings") { !exists(hasText(text(R.string.filament_add))) }
        shot("filament-settings")
        aChangeTakenBack(EngineSession.filamentScope(0), SettingsLayout.filament.first().groups.flatMap { it.keys }, "filament")
        press(R.string.action_back)
        press(R.string.action_back)
        press(R.string.process_title)
        shot("process")
        anExplanationOfTheEngine()
        aValueOutOfRange()
        aChangeTakenBack(EngineSession.SCOPE_PROCESS, SettingsLayout.essentials.flatMap { it.keys }, "process")
        // an option of the engine: the dialog asks for the value, the ⓘ of its title explains the option
        press(R.string.process_profile)
        assertShown(text(R.string.process_layer_height, "0.2"))
        shot("process-profiles")
        pressInDialog(R.string.action_cancel)
        press(R.string.action_back)
        assertTab(R.string.tab_files)

        // the same pages are reached from the fourth part of the app, and lead back to it
        openTab(R.string.tab_profile)
        shot("profile")
        press(R.string.machine_title)
        assertShown(text(R.string.machine_nozzle_diameter))
        press(R.string.action_back)
        press(R.string.filaments_title)
        assertShown(text(R.string.filament_add))
        systemBack()
        press(R.string.process_title)
        assertShown(text(R.string.process_profile))
        press(R.string.action_back)
        assertTab(R.string.tab_profile)

        // nothing records print jobs yet, and the third part says so
        openTab(R.string.tab_history)
        assertShown(text(R.string.history_empty))
        shot("history")

        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (lan != null) addThePrinter(Properties().apply { lan.inputStream().use { load(it) } })

        // slicing
        openTab(R.string.tab_files)
        press(R.string.action_slice)
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        val outcome = engine.slice!!
        assertTrue(outcome.result.errors.toString(), outcome.result.printable)
        assertTrue(outcome.result.layers > 50)
        assertTrue(outcome.result.weightGrams > 1.0)
        assertNotNull("tool paths for the preview", outcome.toolpaths)
        assertShown(text(R.string.preview_title))
        assertTrue("the preview has the screen to itself", !exists(tab(R.string.tab_files)))
        shot("preview")
        println("sliced: ${outcome.result.layers} layers, ${outcome.result.timeSeconds} s, ${outcome.result.weightGrams} g, ${outcome.file.length()} bytes")

        // the print file can be saved to a place of the user's choice, also over a longer file that is there already
        assertTrue(exists(clickable(text(R.string.action_save_file))))
        val saved = File(folder.root, "saved.gcode.3mf").apply { writeBytes(ByteArray(outcome.file.length().toInt() + 4096) { 0x55 }) }
        assertTrue(runBlocking { app.engine.exportTo(Uri.fromFile(saved)) })
        assertArrayEquals(outcome.file.readBytes(), saved.readBytes())
        ZipFile(saved).use { zip ->
            val gcode = zip.getEntry("Metadata/plate_1.gcode")
            assertNotNull("the print file contains the G-code", gcode)
            val head = zip.getInputStream(gcode).bufferedReader().use { reader -> generateSequence { reader.readLine() }.take(400).toList() }
            assertTrue(head.any { it.contains("BambuStudio") })
        }

        press(R.string.action_send)
        assertShown(text(R.string.send_title))
        shot("send")
        val fake = printer
        if (fake != null) {
            sendToThePrinter(fake, outcome.file)
        } else {
            // without a printer the page says so and leads to the form
            assertShown(text(R.string.printer_none))
            assertTrue(exists(clickable(text(R.string.printer_add))))
        }

        // what the app is, from the fourth part
        openTab(R.string.tab_profile)
        press(R.string.about_title)
        assertShown(text(R.string.about_version, BuildConfig.VERSION_NAME))
        assertShown(text(R.string.about_privacy_title))
        shot("about")
        readInfo(text(R.string.app_name), text(R.string.about_summary_info))
        readInfo(text(R.string.about_privacy_title), text(R.string.about_privacy_info))
        readInfo(text(R.string.about_engine_title), text(R.string.about_engine_info, engine.catalog.engineVersion))
        readInfo(text(R.string.about_license_title), text(R.string.about_license_info))
        readInfo(text(R.string.about_disclaimer_title), text(R.string.about_disclaimer_info))
        press(R.string.about_license_show)
        assertShown("GNU AFFERO GENERAL PUBLIC LICENSE")
        shot("licence")
        press(R.string.action_back)
        press(R.string.about_notices_show)
        assertShown("libslic3r")
        val notices = activity.assets.open("legal/NOTICES.txt").bufferedReader().use { Documents.layout(it.readText()) }
        for (component in listOf("Open CASCADE Technology 7.6.0", "Montserrat SemiBold and Bold, Version", "SIL OPEN FONT LICENSE")) {
            val index = notices.indexOfFirst { it.text.contains(component) }
            assertTrue("Missing packaged notice for $component", index >= 0)
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
            rule.onNode(hasText(notices[index].text)).assertIsDisplayed()
        }
        shot("font-licence")
        press(R.string.action_back)
        press(R.string.action_back)
        assertTab(R.string.tab_profile)

        // Android builds the screen anew (another font size, another language …): the user stays where they are
        press(R.string.process_title)
        rebuild()
        assertShown(text(R.string.process_profile))
        assertTrue("the way back is kept", exists(clickable(text(R.string.action_back))))
        press(R.string.action_back)
        assertTab(R.string.tab_profile)
        rebuild()
        assertTab(R.string.tab_profile)

        // the plate is as it was left: with the preview open, which has the screen to itself again
        rule.onNode(tab(R.string.tab_files)).performClick()
        idle()
        assertShown(text(R.string.preview_title))
        assertTrue("the preview has the screen to itself", !exists(tab(R.string.tab_files)))
        press(R.string.action_back)
        assertTab(R.string.tab_files)
        rebuild()
        assertEquals(1, engine.scene.objects.size)
        assertShown(text(R.string.action_show_result))
        assertTrue("a preview that was closed stays closed", !exists(hasText(text(R.string.preview_title))))
        shot("rebuilt")
        press(R.string.action_show_result)
        assertShown(text(R.string.preview_title))
    }

    /** What the engine has to say about an option is not written below it: the ⓘ of the option tells it. */
    private fun anExplanationOfTheEngine() {
        val symbols = hasContentDescription(text(R.string.info_description, ""), substring = true) and hasClickAction()
        waitFor("options with an explanation") { exists(symbols) }
        val node = rule.onAllNodes(symbols).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        idle()
        val box = hasTestTag(INFO_BOX_TAG) and hasAnyAncestor(isDialog())
        waitFor("the explanation of the option") { exists(box) }
        val explanation = rule.onAllNodes(box).fetchSemanticsNodes().single()
            .config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue("the engine explains the option", explanation.length > 20)
        shot("setting-info")
        closeInfo()
    }

    /**
     * A value beyond the limits of an option is not taken: the dialog says so, and what is allowed
     * stays next to it, so that the user can put it right.
     */
    private fun aValueOutOfRange() {
        val keys = SettingsLayout.essentials.flatMap { it.keys }
        val option = runBlocking { app.engine.describeSettings(EngineSession.SCOPE_PROCESS, keys) }
            .first { it.type in numbers && it.min != null && it.max != null }
        press(option.label)
        val field = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).onFirst()
        field.performTextReplacement((floor(option.max!!) + 1).toLong().toString())
        idle()
        pressInDialog(R.string.action_ok)
        assertShown(text(R.string.settings_out_of_range))
        assertShown(text(R.string.settings_range, Format.plain(option.min!!), Format.plain(option.max!!)))
        shot("setting-out-of-range")
        pressInDialog(R.string.action_cancel)
        assertFalse("nothing was changed", runBlocking { app.engine.describeSettings(EngineSession.SCOPE_PROCESS, listOf(option.key)) }.single().modified)
    }

    /**
     * A value within the limits is taken, and the page offers to go back to the values of the
     * profile: that happens only after a question, whose ⓘ tells what goes.
     */
    private fun aChangeTakenBack(scope: String, keys: List<String>, name: String) {
        fun describe(key: String) = runBlocking { app.engine.describeSettings(scope, listOf(key)) }.single()
        val option = runBlocking { app.engine.describeSettings(scope, keys) }.first { it.type in numbers && it.min != null && it.max != null && !it.modified }
        val now = option.value.removeSuffix("%").toDouble()
        val other = (if (now + 1 <= option.max!!) now + 1 else now - 1).toLong().toString()
        press(option.label)
        rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).onFirst().performTextReplacement(other)
        idle()
        pressInDialog(R.string.action_ok)
        waitFor("the new value of \"${option.label}\"") { describe(option.key).modified }
        press(R.string.action_reset)
        assertShown(text(R.string.reset_title))
        shot("$name-reset-question")
        pressInDialog(R.string.action_reset)
        waitFor("the values of the profile") { !describe(option.key).modified }
        assertFalse("nothing is left to go back from", exists(clickable(text(R.string.action_reset))))
    }

    /** The kinds of options that are typed as a number. */
    private val numbers = setOf(SettingType.INT, SettingType.FLOAT, SettingType.PERCENT)

    /** Sets up the printer by its address, as a person does who reads it from the printer's screen. */
    private fun addThePrinter(config: Properties) {
        val fake = FakePrinter(config).also { printer = it }
        // without a printer, its page invites to set one up
        openTab(R.string.tab_printer)
        assertShown(text(R.string.printer_none))
        shot("dashboard-no-printer")
        readInfo(text(R.string.printer_none), text(R.string.printer_none_info))
        press(R.string.printer_add)
        // the form searches the network by itself and takes an address typed by hand
        assertShown(text(R.string.discovery_title))
        assertShown(text(R.string.form_title))
        // what the printer needs before that is told by the ⓘ in the bar at the top
        readInfo(text(R.string.printer_help_title), text(R.string.printer_help_privacy_info))
        readInfo(text(R.string.form_code), text(R.string.form_code_info))
        type(R.string.form_ip, fake.host)
        type(R.string.form_code, fake.accessCode)
        // The access code is not shown unasked; the eye shows it for comparing with the printer's screen.
        // What a field draws is its editable text; the typed text itself is there for input services.
        val drawn = SemanticsMatcher("draws the access code") { it.config.getOrNull(SemanticsProperties.EditableText)?.text == fake.accessCode }
        assertFalse("the access code is hidden", exists(drawn))
        press(R.string.form_code_show)
        assertTrue("the eye shows the access code", exists(drawn))
        press(R.string.form_code_show)
        assertFalse("the access code is hidden again", exists(drawn))
        shot("printer-form")
        press(R.string.form_save)
        // the stand-in has no certificate of Bambu Lab: the app shows what it got and asks
        waitFor("the question about the certificate", 40) { exists(clickable(text(R.string.certificate_accept))) }
        assertShown(fake.serial)
        assertShown(text(R.string.link_certificate_unknown))
        assertShown(text(R.string.certificate_device, fake.host))
        shot("certificate")
        readInfo(text(R.string.certificate_title), text(R.string.certificate_info, fake.host))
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
        // the form has closed, and the printer's page shows the printer and what it does
        assertTab(R.string.tab_printer)
        assertShown("Bambu Lab H2D")
        assertShown(text(R.string.state_idle))
        assertShown(text(R.string.printer_filaments))
        assertTrue("the connection is shown", exists(hasContentDescription(text(R.string.link_online))))
        shot("dashboard-idle")

        // the gear leads to the printers that are set up
        press(R.string.printer_settings)
        assertShown(text(R.string.printer_saved))
        assertShown(text(R.string.link_online))
        shot("printer-settings")
        readInfo(text(R.string.printer_help_title), text(R.string.printer_help_privacy_info))
        press(R.string.printer_edit)
        assertShown(text(R.string.printer_remove))
        // The saved access code is not put on the screen, not even into the field, and the eye
        // cannot bring it there: the field starts empty, and says that the saved code stays in use.
        val code = hasText(fake.accessCode, substring = true)
        assertShown(text(R.string.form_code_saved))
        assertFalse("the saved access code is nowhere on the screen", exists(code))
        press(R.string.form_code_show)
        assertFalse("the eye does not show the saved access code", exists(code))
        press(R.string.form_code_show)
        shot("printer-edit")
        press(R.string.printer_remove)
        readInfo(text(R.string.printer_remove), text(R.string.printer_remove_info, "Bambu Lab H2D"))
        pressInDialog(R.string.action_cancel)
        // saved with the field empty, the printer keeps its access code and connects with it
        press(R.string.form_save)
        assertShown(text(R.string.printer_saved))
        assertEquals(fake.accessCode, printers.printers.single().accessCode)
        waitFor("the printer's status after saving", 40) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        press(R.string.action_back)
        assertTab(R.string.tab_printer)
        assertEquals(1, printers.printers.size)

        // the name of the printer opens the list of printers, with the way to another one
        press("Bambu Lab H2D")
        assertTrue(exists(clickable(text(R.string.printer_add))))
        shot("dashboard-printers")
        press(R.string.printer_add)
        assertShown(text(R.string.form_title))
        press(R.string.action_back)
        assertTab(R.string.tab_printer)

        // the filaments that are in the printer become the filaments of the slicer
        openTab(R.string.tab_files)
        // away from the printer's page, a dot at its icon in the bar tells that the printer is connected
        assertTrue("the bar shows the connection", exists(tab(R.string.tab_printer) and hasContentDescription(text(R.string.link_online))))
        press(R.string.filaments_title)
        press(R.string.action_take_over)
        readInfo(text(R.string.filament_sync_title), text(R.string.filament_sync_info))
        pressInDialog(R.string.action_take_over)
        waitFor("the printer's filaments", 60) { engine.busy == null && engine.catalog.projectFilaments.size > 1 }
        println("filaments: " + engine.catalog.projectFilaments.joinToString { "${it.preset} ${it.color} nozzle ${it.extruder}" })
        shot("filaments-of-the-printer")
        press(R.string.action_back)
    }

    private fun sendToThePrinter(fake: FakePrinter, file: File) {
        // what the printer does before the print, and what sending means: behind the ⓘ of each
        assertShown(text(R.string.send_options))
        readInfo(text(R.string.send_bed_leveling), text(R.string.send_bed_leveling_info))
        readInfo(text(R.string.send_start), text(R.string.send_info))
        // which spool each filament is taken from: the printer's spools, with the best match chosen
        assertShown(text(R.string.send_filaments))
        readInfo(text(R.string.send_filaments), text(R.string.send_filaments_info))
        val used = engine.slice!!.result.filaments.first { it.usedGrams > 0.0 }
        val row = hasText("${used.index + 1} · ", substring = true) and hasClickAction()
        waitFor("the filament of the job") { exists(row) }
        rule.onAllNodes(row).onFirst().also { runCatching { it.performScrollTo() } }.performClick()
        idle()
        assertShown(text(R.string.send_choose_spool, used.index + 1, used.type))
        shot("send-spools")
        pressInDialog(R.string.action_cancel)

        fake.storage.listFiles()?.forEach { it.delete() }
        press(R.string.send_start)
        waitFor("the job to be sent", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        val send = printers.send!!
        assertEquals("${send.problem} ${send.detail}", SendPhase.DONE, send.phase)
        shot("sent")
        readInfo(text(R.string.send_done), text(R.string.send_done_info))

        // the file is on the printer's storage, unchanged, and the printer was told to print it
        val uploaded = fake.storage.listFiles().orEmpty().single()
        assertTrue(uploaded.name, uploaded.name.endsWith(".gcode.3mf"))
        assertTrue(uploaded.readBytes().contentEquals(file.readBytes()))
        val command = fake.commands("print", "project_file").single()
        println("start command: $command")
        assertTrue(command.toString(), command["url"].toString().contains(uploaded.name))
        assertEquals("\"Metadata/plate_1.gcode\"", command["param"].toString())

        // "show printer" leads to the printer's page
        pressInDialog(R.string.send_show_printer)
        assertTab(R.string.tab_printer)
        fake.gcodeState = "RUNNING"
        fake.publishStatus()
        waitFor("the running print", 30) { printers.status.gcodeState == "RUNNING" }
        assertShown(text(R.string.print_pause))
        assertShown(text(R.string.state_printing))
        assertShown("${printers.status.percent}\u2009%")
        assertShown(text(R.string.print_bed))
        if (printers.status.totalLayers > 0) assertShown(text(R.string.print_layer, printers.status.layer, printers.status.totalLayers))
        shot("dashboard-printing")
        press(R.string.print_pause)
        waitFor("the pause", 30) { printers.status.gcodeState == "PAUSE" }
        assertShown(text(R.string.state_paused))
        shot("dashboard-paused")
        press(R.string.print_resume)
        waitFor("the print to go on", 30) { printers.status.gcodeState == "RUNNING" }

        // the picture above: the plate, or the camera – which has nothing to show yet and says so
        press(R.string.hero_live)
        assertShown(text(R.string.hero_no_camera))
        shot("dashboard-live")
        press(R.string.hero_fullscreen)
        assertTrue("the picture has the screen to itself", !exists(tab(R.string.tab_printer)))
        assertShown(text(R.string.hero_no_camera))
        shot("hero-full-screen")
        systemBack()
        assertTab(R.string.tab_printer)
        press(R.string.hero_3d)

        // stopping asks first; what it means waits behind the ⓘ of the question
        press(R.string.print_stop_short)
        readInfo(text(R.string.print_stop_title), text(R.string.print_stop_info))
        shot("stop-question")
        pressInDialog(R.string.print_stop)
        waitFor("the print to stop", 30) { fake.commands("print", "stop").size == 1 && printers.status.gcodeState == "FAILED" }
        // FAILED is also the wire state after a stop. Wait for the matching history entry,
        // which distinguishes our own cancellation from an unexplained printer failure.
        waitFor("the confirmed stop in history") {
            app.history.state.value.jobs.singleOrNull()?.record?.outcome == JobOutcome.CANCELLED
        }
        assertShown(text(R.string.job_outcome_cancelled))
        assertFalse(exists(hasText(text(R.string.state_failed))))
        shot("dashboard-stopped")

        // A different job without a known cause still needs the general failure message.
        fake.publishForeign("Other job", "987654321", 8, 20, state = "FAILED")
        assertShown("Other job")
        assertShown(text(R.string.state_failed))
        assertFalse(exists(hasText(text(R.string.job_outcome_cancelled))))
        assertEquals(JobOutcome.CANCELLED, app.history.state.value.jobs.single().record.outcome)
    }
}
