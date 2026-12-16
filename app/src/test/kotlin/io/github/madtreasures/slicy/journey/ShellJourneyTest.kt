package io.github.madtreasures.slicy.journey

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The four parts of the app, the ways between them and the way back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class ShellJourneyTest : Journey() {
    /** Whether the card on the empty plate has room for its line above the button. */
    protected open val roomForTheLineOfTheEmptyPlate = true

    /**
     * The card on the empty plate: its button stands there whole, also on a small phone with a
     * large font, and its line is above it where there is room, else in its ⓘ.
     */
    private fun assertTheEmptyPlate() {
        waitFor("the button to open a file", 15) { exists(clickable(text(R.string.action_open_file))) }
        val open = rule.onNode(hasText(text(R.string.action_open_file)) and hasClickAction())
        open.assertIsDisplayed()
        val button = open.fetchSemanticsNode()
        val seen = button.boundsInRoot
        assertTrue(
            "the button to open a file stands there whole: $seen of ${button.size}",
            button.size.width > 0 && button.size.height > 0 &&
                seen.width >= button.size.width - 1f && seen.height >= button.size.height - 1f,
        )
        if (roomForTheLineOfTheEmptyPlate) {
            assertShown(text(R.string.empty_title))
        } else {
            assertFalse(exists(hasText(text(R.string.empty_title))))
            assertTrue(exists(clickable(text(R.string.info_description, text(R.string.empty_title)))))
        }
        assertThePlateHasRoom()
    }

    /** Whether the app answers the system's way back itself. If not, Android leaves the app. */
    private fun holdsTheWayBack(): Boolean = activity.onBackPressedDispatcher.hasEnabledCallbacks()

    @Test
    fun thePartsOfTheAppAndTheWayBack() {
        // started by its icon, the app shows the printer's page; it does not wait for the engine with that
        val context = ApplicationProvider.getApplicationContext<Context>()
        launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java))
        assertTab(R.string.tab_printer)
        for (part in listOf(R.string.tab_printer, R.string.tab_files, R.string.tab_history, R.string.tab_profile)) {
            assertTrue(text(part), exists(tab(part)))
        }
        waitFor("the list of printers") { printers.loaded }
        assertTrue(printers.printers.isEmpty())
        // nothing is set up yet: the page says so and leads to the form
        assertShown(text(R.string.printer_none))
        assertTrue(exists(clickable(text(R.string.printer_add))))
        assertFalse("on its first page the app leaves the way back to Android", holdsTheWayBack())
        shot("start")
        readInfo(text(R.string.printer_none), text(R.string.printer_none_info))
        press(R.string.printer_add)
        assertShown(text(R.string.form_title))
        assertFalse("a screen that is open has the bar of the four parts below it", exists(tab(R.string.tab_printer)))
        assertTrue(holdsTheWayBack())
        systemBack()
        assertTab(R.string.tab_printer)

        // the gear leads to the printers, also while there is none
        press(R.string.printer_settings)
        assertShown(text(R.string.printer_settings))
        assertShown(text(R.string.printer_none))
        shot("printer-settings-empty")
        readInfo(text(R.string.printer_help_title), text(R.string.printer_help_info).lines().first())
        press(R.string.action_back)
        assertTab(R.string.tab_printer)

        // the plate needs the engine; once it runs, the empty plate offers to open a file
        openTab(R.string.tab_files)
        waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
        assertEquals(engine.startError, EngineStatus.READY, engine.status)
        assertTheEmptyPlate()
        assertFalse("no printer is connected, and the bar does not claim one", exists(hasContentDescription(text(R.string.link_online))))
        shot("files-empty")
        readInfo(text(R.string.empty_title), text(R.string.empty_info))
        // from another part, the way back leads to the printer's page first
        assertTrue(holdsTheWayBack())
        systemBack()
        assertTab(R.string.tab_printer)
        assertFalse(holdsTheWayBack())

        openTab(R.string.tab_history)
        assertShown(text(R.string.history_empty))
        // Android builds the screen anew: the part that was chosen stays
        rebuild()
        assertTab(R.string.tab_history)
        systemBack()
        assertTab(R.string.tab_printer)

        // the fourth part: the settings of the slicer and what the app is
        openTab(R.string.tab_profile)
        for (row in listOf(R.string.machine_title, R.string.filaments_title, R.string.process_title, R.string.about_title)) {
            assertTrue(text(row), exists(clickable(text(row))))
        }
        shot("profile-empty-plate")
        press(R.string.about_title)
        assertShown(text(R.string.about_privacy_title))

        // A file arrives from another app while something else is open: the plate comes to the front,
        // with the question that belongs to the file.
        val tiny = File(folder.root, "in Metern.stl").also { TestModels.cube(it, 0.04f) }
        deliver(view(tiny))
        waitFor("the question about the unit", 60) { engine.pendingImport != null }
        assertShown(text(R.string.import_unit_meters))
        pressInDialog(R.string.action_add)
        waitFor("the model on the plate", 60) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == 1 }
        assertTab(R.string.tab_files)
        assertFalse("the page that was open is closed", exists(hasText(text(R.string.about_privacy_title))))
        assertShown("in Metern")
        assertThePlateHasRoom()
        shot("files-delivered")

        // the menu of the plate
        press(R.string.action_more)
        press(R.string.action_clear_plate)
        readInfo(text(R.string.clear_plate_title), text(R.string.clear_plate_info))
        shot("clear-plate")
        pressInDialog(R.string.action_clear_plate)
        waitFor("the empty plate", 60) { engine.busy == null && engine.scene.objects.isEmpty() }
        assertTheEmptyPlate()
        assertTab(R.string.tab_files)

        // a model made larger than the plate: the panel of the object says so, and the ⓘ tells what
        // that means
        val large = File(folder.root, "Groß.stl").also { TestModels.cube(it, 200f) }
        deliver(view(large))
        waitFor("the large model on the plate", 60) { engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == 1 }
        assertTrue(engine.scene.allInside)
        tapPlate(0.5f, 0.5f)
        waitFor("the object to be selected") { engine.selectedObject == 0 }
        press(R.string.object_scale)
        rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog())).onFirst().performTextReplacement("200")
        idle()
        pressInDialog(R.string.action_ok)
        waitFor("the object to reach beyond the plate", 60) { engine.busy == null && !engine.scene.allInside }
        assertShown(text(R.string.object_outside))
        // the panel of the object takes no more room from the plate than the set-up did
        assertThePlateHasRoom()
        shot("files-object-outside")
        readInfo(text(R.string.object_outside), text(R.string.object_outside_info))
    }
}
