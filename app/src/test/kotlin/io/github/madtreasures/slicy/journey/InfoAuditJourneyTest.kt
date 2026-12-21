package io.github.madtreasures.slicy.journey

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.history.JobDetails
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.SettingType
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.engine.TestProjects
import io.github.madtreasures.slicy.gl.PAINT_OFFSET_DP
import io.github.madtreasures.slicy.printerlink.PrintJob
import java.io.File
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A screen or dialog that the audit of the explanations looks at, and how a person gets there
 * from the one before it.
 *
 * @param needsPrinter only with the stand-in printer (-PslicyLan); without it the screen is left out
 */
class AuditScreen(val name: String, val needsPrinter: Boolean = false, val reach: InfoAudit.() -> Unit)

/**
 * The audit of the explanations. It walks through [screens] in turn, as a person would, and on each
 * one checks that no explanation stands on it unasked (the app's own, see [Explanations], and the
 * engine's tooltips of its settings), that every ⓘ on it opens one box with text in it, and that
 * nothing is cut off; it keeps a picture of each. The walk runs in German and in English. A step
 * that adds a screen adds it to [screens]; one that adds an explanation adds it to [Explanations].
 */
abstract class InfoAudit : Journey() {
    private var fake: FakePrinter? = null

    /** A model that is given in metres: opening it asks for the unit. */
    private val model: File by lazy { File(folder.root, "Halter in Metern.stl").also { TestModels.cube(it, 0.04f) } }

    private fun firstNumericSetting() = runBlocking {
        app.engine.describeSettings(EngineSession.SCOPE_PROCESS, SettingsLayout.essentials.flatMap { it.keys })
    }.first { it.type in setOf(SettingType.INT, SettingType.FLOAT, SettingType.PERCENT) && it.tooltip.isNotBlank() }

    /** A whole number among the print settings that can be raised by one: changed, it can be reset. */
    private val changeable by lazy {
        runBlocking {
            app.engine.describeSettings(EngineSession.SCOPE_PROCESS, SettingsLayout.essentials.flatMap { it.keys })
        }.first { option ->
            val now = option.value.toDoubleOrNull()
            option.type == SettingType.INT && !option.modified && now != null && option.max != null && now + 1 <= option.max!!
        }
    }

    private fun describe(key: String) = runBlocking { app.engine.describeSettings(EngineSession.SCOPE_PROCESS, listOf(key)) }.single()

    /**
     * Jobs of the history in the states that one sent today is not in: without 3D data, without its
     * files, sliced for another printer model. They were sent to another printer.
     */
    private fun addJobsOfTheHistory() {
        val first = app.history.state.value.jobs.single()
        val other = JobPrinter("keller", "Keller", "N1", "01P00A000000002")
        fun details(name: String, model: String = first.record.estimate.printerModelId) =
            JobDetails(name, plate = 1, estimate = first.record.estimate.copy(printerModelId = model, printerModelName = ""))
        val names = listOf("Ohne 3D-Daten", "Ohne Druckdatei", "Anderes Modell")
        app.history.recordSent(details(names[0]), other, first.printFile!!, PrintJob.remoteFileName(names[0]), "2")
        app.history.recordSent(details(names[1]), other, File(folder.root, "removed.gcode.3mf"), PrintJob.remoteFileName(names[1]), "3")
        app.history.recordSent(details(names[2], model = "N1"), other, first.printFile!!, PrintJob.remoteFileName(names[2]), "4")
        waitFor("the jobs in the history", 30) { app.history.state.value.jobs.size == 4 }
        checks.names += names + names.map { PrintJob.remoteFileName(it) } + "Keller"
    }

    private fun dialogWith(id: Int) = hasText(text(id)) and hasAnyAncestor(isDialog())

    private fun enterPaintMode(label: Int, kind: PaintKind) {
        press(R.string.paint_entry)
        pressInDialog(label)
        waitFor("the $kind tools", 30) { engine.paint?.session?.kind == kind && engine.busy == null }
        assertThePlateHasRoom()
        assertWhole(text(R.string.paint_done))
    }

    private fun paintDot() {
        val plate = checkNotNull(find(activity.window.decorView))
        tapPlate(0.5f, 0.5f + PAINT_OFFSET_DP * activity.resources.displayMetrics.density / plate.height)
        waitFor("a dot on the cube") { engine.paint?.let { it.session.canUndo && !it.pending } == true }
    }

    private fun finishPaintMode() {
        press(R.string.paint_done)
        waitFor("the end of painting") { engine.paint == null && engine.busy == null }
    }

    private fun removeDot(label: Int, kind: PaintKind) {
        enterPaintMode(label, kind)
        press(R.string.paint_clear)
        pressInDialog(R.string.paint_clear)
        waitFor("the dot to be removed") { engine.paint?.let { it.surface.triangleCount == 0 && !it.pending } == true }
        finishPaintMode()
    }

    /** The screens of the walk, in order. */
    protected open fun screens(): List<AuditScreen> = listOf(
        // before anything is set up
        AuditScreen("printer-none") {
            assertTab(R.string.tab_printer)
            assertShown(text(R.string.printer_none))
        },
        AuditScreen("printer-settings-empty") { press(R.string.printer_settings) },
        AuditScreen("printer-form") {
            press(R.string.action_back)
            press(R.string.printer_add)
            assertShown(text(R.string.form_title))
        },
        AuditScreen("files-empty") {
            press(R.string.action_back)
            openTab(R.string.tab_files)
            waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
            assertEquals(engine.startError, EngineStatus.READY, engine.status)
            waitFor("the empty plate", 30) { exists(clickable(text(R.string.action_open_file))) }
        },
        AuditScreen("history-empty") {
            openTab(R.string.tab_history)
            assertShown(text(R.string.history_empty))
        },
        AuditScreen("profile") { openTab(R.string.tab_profile) },
        AuditScreen("about") {
            press(R.string.about_title)
            assertShown(text(R.string.about_privacy_title))
        },
        AuditScreen("step-options") {
            // The options precede all native work, even for files delivered by another app.
            val part = File(folder.root, "CAD.StP").apply { writeText("ISO-10303-21;\nHEADER;\n") }
            checks.names += part.name
            deliver(view(part))
            waitFor("the STEP options") { engine.pendingStep != null && engine.busy == null }
            assertShown(text(R.string.step_normal))
            assertShown(text(R.string.step_split))
        },
        AuditScreen("step-invalid") {
            pressInDialog(R.string.action_cancel)
            waitFor("the STEP source to be discarded") { engine.pendingStep == null && engine.busy == null }
            val broken = File(folder.root, "Unreadable.step").apply { writeText("No CAD model") }
            deliver(view(broken))
            assertShown(text(R.string.step_failed))
            assertTrue(engine.scene.isEmpty)
        },
        AuditScreen("import-plates") {
            pressInDialog(R.string.action_ok)
            val project = File(folder.root, "Trio.3mf").also { TestProjects.threePlates(it) }
            checks.names += project.name
            deliver(view(project))
            waitFor("a three-plate project", 60) { engine.pendingImport?.info?.plates?.size == 3 }
            assertShown(text(R.string.import_all_plates))
            assertShown(text(R.string.import_one_plate))
            assertShown(text(R.string.import_plate_settings_warning))
        },
        // a model arrives; it was drawn in metres
        AuditScreen("import-question") {
            pressInDialog(R.string.action_cancel)
            waitFor("the discarded project") { engine.pendingImport == null }
            deliver(view(model))
            waitFor("the question about the unit", 60) { engine.pendingImport != null }
            assertShown(text(R.string.import_unit_meters))
        },
        AuditScreen("plate") {
            pressInDialog(R.string.action_add)
            waitFor("the model on the plate", 60) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == 1 }
            assertTab(R.string.tab_files)
            checks.names += "Halter in Metern"
        },
        AuditScreen("clear-plate-question") {
            press(R.string.action_more)
            press(R.string.action_clear_plate)
            waitFor("the question", 15) { exists(dialogWith(R.string.clear_plate_title)) }
        },
        AuditScreen("object") {
            pressInDialog(R.string.action_cancel)
            assertEquals("the plate is kept", 1, engine.scene.objects.size)
            tapPlate(0.5f, 0.5f)
            waitFor("the object to be selected") { engine.selectedObject == 0 }
            assertShown(text(R.string.object_copies))
        },
        AuditScreen("paint-choose-kind") {
            press(R.string.paint_entry)
            assertShown(text(R.string.filament_add))
        },
        AuditScreen("paint-color") {
            pressInDialog(R.string.paint_color)
            press(R.string.filament_add)
            waitFor("a second filament", 30) { engine.busy == null && engine.catalog.projectFilaments.size == 2 }
            press(R.string.action_back)
            enterPaintMode(R.string.paint_color, PaintKind.COLOR)
        },
        AuditScreen("paint-bucket") {
            press(R.string.paint_more)
            pressInDialog(R.string.paint_bucket)
            assertShown(text(R.string.paint_same_color))
        },
        AuditScreen("paint-height") {
            pressInDialog(R.string.paint_height_range)
            waitFor("the bottom of the height range") { exists(hasSetTextAction() and hasAnyAncestor(isDialog())) }
        },
        AuditScreen("paint-clear") {
            pressInDialog(R.string.action_cancel)
            paintDot()
            press(R.string.paint_clear)
            waitFor("the clear question") { exists(dialogWith(R.string.paint_clear_title)) }
        },
        AuditScreen("paint-discard") {
            pressInDialog(R.string.action_cancel)
            systemBack()
            waitFor("the discard question") { exists(dialogWith(R.string.paint_discard_title)) }
        },
        AuditScreen("paint-support") {
            pressInDialog(R.string.paint_discard)
            waitFor("the unpainted cube") { engine.paint == null && engine.busy == null }
            assertTrue(!engine.scene.objects.single().paint.color)
            enterPaintMode(R.string.paint_support, PaintKind.SUPPORT)
        },
        AuditScreen("paint-smart-fill") {
            press(R.string.paint_more)
            pressInDialog(R.string.paint_smart)
            pressInDialog(R.string.paint_overhangs)
            assertShown(text(R.string.paint_fill_gaps))
        },
        AuditScreen("paint-support-off") {
            pressInDialog(R.string.action_cancel)
            paintDot()
            finishPaintMode()
            assertWhole(text(R.string.paint_enable_support))
        },
        AuditScreen("paint-support-on-plate") {
            press(R.string.action_deselect)
            assertWhole(text(R.string.paint_enable_support))
        },
        AuditScreen("paint-seam") {
            tapPlate(0.5f, 0.5f)
            waitFor("the marked cube") { engine.selectedObject == 0 }
            removeDot(R.string.paint_support, PaintKind.SUPPORT)
            assertTrue(!exists(clickable(text(R.string.paint_enable_support))))
            enterPaintMode(R.string.paint_seam, PaintKind.SEAM)
        },
        AuditScreen("paint-seam-position") {
            paintDot()
            finishPaintMode()
            val position = describe("seam_position").displayValue()
            assertShown(text(R.string.paint_seam_setting, position))
        },
        AuditScreen("filament-remove-question") {
            removeDot(R.string.paint_seam, PaintKind.SEAM)
            // the cube is printed with the second filament: removing that one asks first
            press(text(R.string.filament_number, 2))
            waitFor("the cube in the second filament") { engine.busy == null && engine.scene.objects.single().filament == 2 }
            press(R.string.action_deselect)
            press(R.string.filaments_title)
            press(R.string.filament_remove_last)
            waitFor("the question", 15) { exists(hasText(text(R.string.filament_remove_title, 2)) and hasAnyAncestor(isDialog())) }
        },
        AuditScreen("copies") {
            pressInDialog(R.string.action_remove)
            waitFor("the original filament") { engine.busy == null && engine.catalog.projectFilaments.size == 1 }
            press(R.string.action_back)
            tapPlate(0.5f, 0.5f)
            waitFor("the cube to be selected again") { engine.selectedObject == 0 }
            press("1")
            waitFor("the question for the copies", 15) { exists(dialogWith(R.string.object_copies)) }
        },
        AuditScreen("scale") {
            pressInDialog(R.string.action_cancel)
            press(R.string.object_scale)
            waitFor("the question for the size", 15) { exists(dialogWith(R.string.object_scale)) }
        },
        AuditScreen("machine") {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_deselect)
            waitFor("the selection to end") { engine.selectedObject == -1 }
            press(R.string.machine_title)
            assertShown(text(R.string.machine_nozzle_diameter))
        },
        AuditScreen("printer-models") {
            assertEquals(16, engine.catalog.printerModels.size)
            press(R.string.machine_model)
            waitFor("model picker") { exists(dialogWith(R.string.machine_models)) }
            assertShown("A1 mini")
        },
        AuditScreen("hotend-rack") {
            press("H2C")
            waitFor("rack profile", 60) { engine.busy == null && engine.catalog.currentModel?.shortName == "H2C" }
            scrollTo(text(R.string.machine_hotends))
        },
        AuditScreen("hotend-count") {
            press(R.string.machine_hotends)
            waitFor("number of hotends") { exists(dialogWith(R.string.machine_hotends)) }
        },
        AuditScreen("filaments") {
            pressInDialog(R.string.action_cancel)
            press(R.string.machine_model)
            press("H2D")
            waitFor("H2D profile", 60) { engine.busy == null && engine.catalog.printerModelId == "O1D" }
            press(R.string.action_back)
            press(R.string.filaments_title)
            assertShown(text(R.string.filament_add))
        },
        AuditScreen("filament") {
            press("1 · " + engine.catalog.projectFilaments[0].label)
            assertShown(text(R.string.filament_material))
        },
        AuditScreen("filament-settings") {
            pressInDialog(R.string.action_cancel)
            press(R.string.filament_settings)
            waitFor("the filament's settings") { !exists(hasText(text(R.string.filament_add))) }
        },
        AuditScreen("process") {
            press(R.string.action_back)
            press(R.string.action_back)
            press(R.string.process_title)
            assertShown(text(R.string.process_profile))
        },
        AuditScreen("setting") {
            val option = firstNumericSetting()
            press(option.label)
            waitFor("the dialog of \"${option.label}\"", 15) { exists(hasText(option.label) and hasAnyAncestor(isDialog())) }
        },
        AuditScreen("reset-question") {
            pressInDialog(R.string.action_cancel)
            val option = changeable
            press(option.label)
            waitFor("the dialog of \"${option.label}\"", 15) { exists(hasSetTextAction() and hasAnyAncestor(isDialog())) }
            val other = (option.value.toDouble() + 1).toLong().toString()
            rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).onFirst().performTextReplacement(other)
            idle()
            pressInDialog(R.string.action_ok)
            waitFor("the new value of \"${option.label}\"") { describe(option.key).modified }
            press(R.string.action_reset)
            waitFor("the question", 15) { exists(dialogWith(R.string.reset_title)) }
        },
        AuditScreen("process-profiles") {
            pressInDialog(R.string.action_reset)
            waitFor("the values of the profile") { !describe(changeable.key).modified }
            press(R.string.process_profile)
            waitFor("the profiles", 15) { exists(dialogWith(R.string.process_profile)) }
        },
        AuditScreen("plate-strip") {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_back)
            assertTab(R.string.tab_files)
            press(R.string.plate_add)
            waitFor("empty plate two") { engine.scene.currentPlate == 1 && engine.busy == null }
            assertShown(text(R.string.plate_number, 2))
        },
        AuditScreen("plate-actions") {
            press(R.string.plate_menu)
            assertShown(text(R.string.plate_rename))
        },
        AuditScreen("plate-overview") {
            press(R.string.plate_overview)
            waitFor("the plate list") { exists(dialogWith(R.string.plate_overview)) }
            assertShown(text(R.string.plate_empty))
        },
        AuditScreen("plate-rename") {
            pressInDialog(R.string.action_cancel)
            press(R.string.plate_menu)
            press(R.string.plate_rename)
            waitFor("the plate name field") { exists(hasSetTextAction() and hasAnyAncestor(isDialog())) }
        },
        AuditScreen("plate-arrange-all") {
            pressInDialog(R.string.action_cancel)
            press(R.string.plate_menu)
            press(R.string.plate_arrange_all)
            waitFor("the rearrangement question") { exists(dialogWith(R.string.plate_arrange_all_title)) }
        },
        AuditScreen("plate-delete") {
            pressInDialog(R.string.action_cancel)
            press(R.string.plate_menu)
            press(R.string.plate_delete)
            waitFor("the deletion question") { exists(dialogWith(R.string.plate_delete_title)) }
        },
        AuditScreen("plate-move") {
            pressInDialog(R.string.action_cancel)
            press(text(R.string.plate_number, 1))
            waitFor("the first plate") { engine.scene.currentPlate == 0 && engine.busy == null }
            tapPlate(0.5f, 0.5f)
            waitFor("the original object") { engine.selectedObject == 0 }
            press(R.string.plate_move)
            assertShown(text(R.string.plate_new))
        },
        AuditScreen("preview") {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_deselect)
            waitFor("no selection") { engine.selectedObject == -1 }
            press(R.string.action_slice)
            waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
            assertShown(text(R.string.preview_title))
            // long messages of the engine show their first line; the rest is an explanation
            for ((i, message) in (engine.slice!!.result.errors + engine.slice!!.result.warnings).withIndex()) {
                val rest = message.trim().substringAfter('\n', "").trim()
                if (rest.length >= Explanations.SHORTEST_ENGINE_TEXT) checks.engineTexts["engine message $i"] = rest
                checks.names += message.trim().lineSequence().first()
            }
        },
        AuditScreen("send-without-printer") {
            press(R.string.action_send)
            assertShown(text(R.string.send_title))
            assertShown(text(R.string.printer_none))
        },
        // with the printer
        AuditScreen("printer-form-filled", needsPrinter = true) {
            openTab(R.string.tab_printer)
            press(R.string.printer_add)
            type(R.string.form_ip, fake!!.host)
            type(R.string.form_code, fake!!.accessCode)
        },
        AuditScreen("certificate", needsPrinter = true) {
            press(R.string.form_save)
            waitFor("the question about the certificate", 40) { exists(clickable(text(R.string.certificate_accept))) }
            checks.names += fake!!.serial
        },
        AuditScreen("dashboard-idle", needsPrinter = true) {
            pressInDialog(R.string.certificate_accept)
            waitFor("the printer's status", 60) { printers.isOnline && printers.status.gcodeState == "IDLE" }
            assertTab(R.string.tab_printer)
            checks.names += listOf("Bambu Lab H2D")
        },
        AuditScreen("camera-disabled", needsPrinter = true) {
            fake!!.cameraUrl = "disable"
            fake!!.publishStatus()
            waitFor("the printer to switch off LAN live view") { printers.status.camera.liveViewDisabled }
            press(R.string.hero_live)
            assertShown(text(R.string.camera_disabled))
        },
        AuditScreen("camera-disabled-full", needsPrinter = true) {
            press(R.string.hero_fullscreen)
            assertShown(text(R.string.camera_disabled))
        },
        AuditScreen("printer-settings", needsPrinter = true) {
            systemBack()
            press(R.string.hero_3d)
            fake!!.cameraUrl = null
            fake!!.publishStatus()
            press(R.string.printer_settings)
            assertShown(text(R.string.printer_saved))
        },
        AuditScreen("printer-edit", needsPrinter = true) {
            press(R.string.printer_edit)
            assertShown(text(R.string.printer_remove))
        },
        AuditScreen("printer-remove-question", needsPrinter = true) {
            press(R.string.printer_remove)
            waitFor("the question", 15) { exists(dialogWith(R.string.printer_remove)) }
        },
        AuditScreen("filament-sync-question", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_back)
            press(R.string.action_back)
            openTab(R.string.tab_files)
            press(R.string.filaments_title)
            press(R.string.action_take_over)
            waitFor("the question", 15) { exists(dialogWith(R.string.filament_sync_title)) }
        },
        AuditScreen("send", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_back)
            assertTab(R.string.tab_files)
            press(R.string.action_show_result)
            assertShown(text(R.string.preview_title))
            press(R.string.action_send)
            assertShown(text(R.string.send_filaments))
            assertShown(text(R.string.send_plates))
        },
        AuditScreen("spools", needsPrinter = true) {
            val used = engine.slice!!.result.filaments.first { it.usedGrams > 0.0 }
            val row = hasText("${used.index + 1} · ", substring = true) and hasClickAction()
            waitFor("the filament of the job") { exists(row) }
            rule.onAllNodes(row).onFirst().also { runCatching { it.performScrollTo() } }.performClick()
            idle()
            assertShown(text(R.string.send_choose_spool, used.index + 1, used.type))
        },
        AuditScreen("calibration-choice", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            press(R.string.send_bed_leveling)
            waitFor("the choice", 15) { exists(dialogWith(R.string.send_bed_leveling)) }
            assertShown(text(R.string.option_auto))
        },
        AuditScreen("sent", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            fake!!.storage.listFiles()?.forEach { it.delete() }
            press(R.string.send_start)
            waitFor("the job to be sent", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
            assertEquals("${printers.send?.problem} ${printers.send?.detail}", SendPhase.DONE, printers.send?.phase)
        },
        AuditScreen("dashboard-printing", needsPrinter = true) {
            pressInDialog(R.string.send_show_printer)
            assertTab(R.string.tab_printer)
            fake!!.gcodeState = "RUNNING"
            fake!!.publishStatus()
            waitFor("the running print", 30) { printers.status.gcodeState == "RUNNING" }
            waitFor("the local snapshot") { app.history.state.value.jobs.singleOrNull()?.snapshot?.isFile == true }
        },
        AuditScreen("dashboard-3d-full", needsPrinter = true) {
            press(R.string.hero_fullscreen)
            assertShown(text(R.string.print_layer, printers.status.layer, printers.status.totalLayers))
        },
        AuditScreen("dashboard-3d-missing", needsPrinter = true) {
            systemBack()
            assertTab(R.string.tab_printer)
            fake!!.jobName = "Extern"
            fake!!.publishStatus()
            assertShown(text(R.string.job_3d_missing))
        },
        AuditScreen("dashboard-3d-missing-full", needsPrinter = true) {
            press(R.string.hero_fullscreen)
            assertShown(text(R.string.job_3d_missing))
        },
        AuditScreen("dashboard-3d-error", needsPrinter = true) {
            press(R.string.hero_fullscreen_close)
            // Read a damaged snapshot once, then restore the fixture for the history walk.
            val job = app.history.state.value.jobs.single()
            val snapshot = checkNotNull(job.snapshot)
            val bytes = snapshot.readBytes()
            try {
                snapshot.writeBytes(bytes.copyOf(bytes.size - 1))
                fake!!.jobName = job.record.printerJobName
                fake!!.publishStatus()
                assertShown(text(R.string.job_3d_error))
            } finally {
                snapshot.writeBytes(bytes)
            }
        },
        AuditScreen("stop-question", needsPrinter = true) {
            press(R.string.print_stop_short)
            waitFor("the question", 15) { exists(dialogWith(R.string.print_stop_title)) }
        },
        AuditScreen("history", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            openTab(R.string.tab_history)
            waitFor("the job in the history", 30) { app.history.state.value.jobs.size == 1 }
            assertShown(text(R.string.history_today))
        },
        AuditScreen("job", needsPrinter = true) {
            press("Halter in Metern")
            assertShown(text(R.string.job_send_again))
            checks.names += app.history.state.value.jobs.single().record.fileName
        },
        // jobs whose 3D data or print file is gone, and one for another printer model
        AuditScreen("job-without-3d", needsPrinter = true) {
            press(R.string.action_back)
            addJobsOfTheHistory()
            press("Ohne 3D-Daten")
            assertShown(text(R.string.job_no_scene))
        },
        AuditScreen("job-without-print-file", needsPrinter = true) {
            press(R.string.action_back)
            press("Ohne Druckdatei")
            assertShown(text(R.string.job_no_print_file))
        },
        AuditScreen("job-other-model", needsPrinter = true) {
            press(R.string.action_back)
            press("Anderes Modell")
            // the model of a printer that was set up by its address is not known: the page lets the
            // job go on, and the send screen compares it with what the printer calls itself
            waitFor("the button that sends again", 15) { exists(hasText(text(R.string.job_send_again)) and hasClickAction() and isEnabled()) }
        },
        AuditScreen("send-again-other-model", needsPrinter = true) {
            press(R.string.job_send_again)
            assertShown(text(R.string.send_other_model, modelName("N1"), printers.status.productName))
        },
        AuditScreen("job-delete-question", needsPrinter = true) {
            press(R.string.action_back)
            assertShown("Anderes Modell")
            press(R.string.job_delete)
            waitFor("the question", 15) { exists(dialogWith(R.string.job_delete_title)) }
        },
        AuditScreen("history-clear-question", needsPrinter = true) {
            pressInDialog(R.string.action_cancel)
            press(R.string.action_back)
            press(R.string.action_more)
            press(R.string.history_clear)
            waitFor("the question", 15) { exists(dialogWith(R.string.history_clear_title)) }
        },
    )

    @Test
    fun noExplanationStandsOnAScreenUnaskedAndEveryInfoOpens() {
        val lan = System.getProperty("slicy.lan")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (lan != null) fake = FakePrinter(Properties().apply { lan.inputStream().use { load(it) } }).also { printer = it }
        val context = ApplicationProvider.getApplicationContext<Context>()
        launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java))
        waitFor("the list of printers") { printers.loaded }
        val walk = screens().filter { fake != null || !it.needsPrinter }
        for (screen in walk) {
            screen.reach(this)
            // the engine's explanations of its settings, in the language it runs in, once it runs
            if (checks.engineTexts.none { it.key.contains('/') } && engine.status == EngineStatus.READY) {
                val tooltips = runBlocking { Explanations.engineTooltips(app.engine) }
                assertTrue("the engine explains its settings", tooltips.size > 20)
                checks.engineTexts += tooltips
            }
            shot(screen.name)
        }
        // what was opened, for the record of which explanations the walk reached
        val reached = checks.boxes.size
        println("audit: ${walk.size} screens, $reached info boxes opened, ${checks.engineTexts.size} engine texts checked")
        assertTrue("the walk opened the info boxes of its screens", reached > 20)
    }
}

/** The walk in German. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InfoAuditJourneyTest : InfoAudit()

/** The walk in English: every ⓘ opens a box with English text as well. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnglishInfoAuditJourneyTest : InfoAudit()
