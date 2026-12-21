package io.github.madtreasures.slicy.journey

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SliceResult
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Controls of version 1.0.0 that the main journey opens but leaves at their defaults. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LegacyJourneyTest : ModelJourney() {
    private fun changeAndResetOptions() {
        fun setting(key: String) = runBlocking {
            app.engine.describeSettings(EngineSession.SCOPE_PROCESS, listOf(key)).single()
        }

        // The switch operates without a dialog. The support type has its own list of choices.
        val support = setting("enable_support")
        val toggle = SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState) and hasAnyAncestor(clickable(support.label))
        waitFor("the support switch") { exists(toggle) }
        rule.onNode(toggle).performClick()
        waitFor("support enabled") { setting(support.key).isOn }
        val type = setting("support_type")
        val other = type.enumValues.first { it != type.value }
        press(type.label)
        press(type.displayValue(other))
        waitFor("the selected support type") { setting(type.key).value == other }

        // Resetting one numeric option must leave the others intact.
        val walls = setting("wall_loops")
        press(walls.label)
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("5")
        pressInDialog(R.string.action_ok)
        waitFor("five wall loops") {
            setting(walls.key).value == "5" && exists(clickable(walls.label) and hasText("5", substring = true))
        }
        press(walls.label)
        val default = listOf(walls.default, walls.unit).filter { it.isNotEmpty() }.joinToString(" ")
        press(text(R.string.settings_reset_one, default))
        waitFor("the original wall count") { setting(walls.key).value == walls.default }
        assertTrue(setting(support.key).isOn)
        assertEquals(other, setting(type.key).value)
        press(R.string.action_reset)
        pressInDialog(R.string.action_reset)
        waitFor("the original preset") { !engine.catalog.processModified }
    }

    @Test
    fun changeTheProfileAssignMaterialAndEditCopies() {
        openCube()
        press(R.string.machine_title)
        press(text(R.string.machine_nozzle_size, "0.6"))
        waitFor("the larger nozzles") { engine.busy == null && engine.catalog.currentPrinter?.nozzle == "0.6" }
        press(text(R.string.machine_nozzle_size, "0.4"))
        waitFor("the original nozzles") { engine.busy == null && engine.catalog.currentPrinter?.nozzle == "0.4" }
        press(R.string.nozzle_right)
        rule.onNode(clickable("High Flow") and hasAnyAncestor(isDialog())).performClick()
        waitFor("the right nozzle") { engine.busy == null && engine.catalog.extruders.last().nozzleType == "High Flow" }
        assertEquals("Standard", engine.catalog.extruders.first().nozzleType)
        press(R.string.plate_engineering)
        waitFor("the engineering plate") { engine.busy == null && engine.catalog.bedType == "Engineering Plate" }
        press(R.string.action_back)

        press(R.string.process_title)
        changeAndResetOptions()
        val process = engine.catalog.processes.first { it.name != engine.catalog.process }
        press(R.string.process_profile)
        press(process.label)
        waitFor("the selected process") { engine.busy == null && engine.catalog.process == process.name }
        press(R.string.action_back)

        press(R.string.filaments_title)
        press(R.string.filament_add)
        waitFor("the second filament") { engine.busy == null && engine.catalog.projectFilaments.size == 2 }
        val second = engine.catalog.projectFilaments.last()
        press("2 · ${second.label}")
        press(second.label)
        type(R.string.filament_search, "PETG HF")
        press("Bambu PETG HF")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("1c3eb7")
        press(R.string.nozzle_left)
        pressInDialog(R.string.action_ok)
        waitFor("the new filament") { engine.busy == null && engine.catalog.projectFilaments.last().type == "PETG" }
        val chosen = engine.catalog.projectFilaments.last()
        assertEquals("Bambu PETG HF", chosen.label)
        assertEquals("#1C3EB7", chosen.color)
        assertEquals(1, chosen.extruder)
        press(R.string.action_back)

        press(R.string.action_reset_view)
        tapPlate(0.5f, 0.5f)
        waitFor("the object") { engine.selectedObject == 0 }
        press(text(R.string.filament_number, 2))
        waitFor("the object in PETG") { engine.busy == null && engine.scene.objects.single().filament == 2 }
        press("1")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("3")
        pressInDialog(R.string.action_ok)
        waitFor("three copies") { engine.busy == null && engine.scene.objects.single().instances.size == 3 }
        press("−")
        waitFor("two copies") { engine.busy == null && engine.scene.objects.single().instances.size == 2 }
        for (axis in listOf("X", "Y", "Z")) {
            val before = engine.scene.objects.single().instances.first().matrix
            press(text(R.string.object_rotate, axis, if (axis == "Z") 45 else 90))
            waitFor("rotation around $axis") {
                engine.busy == null && !before.contentEquals(engine.scene.objects.single().instances.first().matrix)
            }
        }
        val before = engine.scene
        press(R.string.object_lay_flat)
        waitFor("both copies lying flat") { engine.busy == null && engine.scene !== before }
        assertTrue(engine.scene.objects.single().instances.all { kotlin.math.abs(it.min.z) < 0.001 })
        press(R.string.action_arrange)
        waitFor("the arranged copies") { engine.busy == null && engine.scene.allInside }
        assertEquals(2, engine.scene.objects.single().instances.size)
        press(R.string.action_delete)
        // two copies go at once: only after the question
        pressInDialog(R.string.action_remove)
        waitFor("an empty plate") { engine.busy == null && engine.scene.isEmpty && engine.selectedObject == -1 }
        assertShown(text(R.string.empty_title))

        // OBJ uses its own loader. This small tetrahedron was exported in inches.
        val part = File(folder.root, "Keil.obj")
        part.writeText(
            """
            v 0 0 0
            v 2.5 0 0
            v 0 2.5 0
            v 0 0 2.5
            f 1 3 2
            f 1 2 4
            f 1 4 3
            f 2 3 4
            """.trimIndent() + "\n",
        )
        deliver(view(part))
        assertShown(text(R.string.import_unit_inches))
        pressInDialog(R.string.action_add)
        waitFor("the converted tetrahedron") { engine.busy == null && engine.scene.objects.size == 1 }
        assertEquals(63.5, engine.scene.objects.single().size.z, 0.001)
        assertTrue(engine.scene.allInside)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LegacySendJourneyTest : ConnectedModelJourney() {
    @Test
    fun filterThePreviewChooseCalibrationsAndRemoveThePrinter() {
        openCube()
        app.printers.save(SavedPrinter(app.printers.newPrinterId(), "Werkstatt", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate))
        waitFor("the H2D") { printers.isOnline && printers.status.gcodeState == "IDLE" }
        sliceCube("Bambu Lab H2D", 0.4)
        assertShown(text(R.string.preview_title))
        val paths = checkNotNull(engine.slice!!.toolpaths)
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        assertShown(text(R.string.preview_layer, 3, paths.layerCount, Format.fineMm(paths.layerZ[2].toDouble())))
        val role = engine.slice!!.result.roles.first { it.id != SliceResult.ROLE_CUSTOM }.name
        press(role)
        rule.onNode(clickable(role)).assertIsOff()
        press(role)
        rule.onNode(clickable(role)).assertIsOn()

        press(R.string.action_send)
        press(R.string.send_bed_leveling)
        pressInDialog(R.string.option_on)
        press(R.string.send_flow_calibration)
        pressInDialog(R.string.option_off)
        press(R.string.send_nozzle_offset)
        pressInDialog(R.string.option_on)
        press(R.string.send_timelapse)
        press(R.string.send_start)
        waitFor("the upload and start", 180) { printers.send?.phase == SendPhase.DONE || printers.send?.phase == SendPhase.FAILED }
        assertEquals(printers.send?.problem.toString(), SendPhase.DONE, printers.send?.phase)
        val start = fake.commands("print", "project_file").single()
        assertEquals(JsonPrimitive(1), start["auto_bed_leveling"])
        assertEquals(JsonPrimitive(0), start["extrude_cali_flag"])
        assertEquals(JsonPrimitive(1), start["nozzle_offset_cali"])
        assertEquals(JsonPrimitive(true), start["timelapse"])

        pressInDialog(R.string.send_show_printer)
        fake.finishJob()
        waitFor("the completed print") { printers.status.gcodeState == "FINISH" }
        press(R.string.printer_settings)
        press(R.string.printer_edit)
        press(R.string.printer_remove)
        pressInDialog(R.string.printer_remove)
        waitFor("the connection to close") { printers.printers.isEmpty() && printers.active == null && printers.link == null }
        openTab(R.string.tab_printer)
        assertShown(text(R.string.printer_none))
    }
}
