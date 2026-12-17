package io.github.madtreasures.slicy.journey

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A device without an available document picker must still answer both file buttons. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickerFailureJourneyTest : ModelJourney() {
    @Test
    fun thePlateAndPreviewStayUsableWhenThePickerCannotOpen() {
        openCube()
        fun expectPickerFailure(button: Int, message: Int) {
            shadowOf(app).checkActivities(true)
            try {
                press(button)
                assertShown(text(message))
            } finally {
                shadowOf(app).checkActivities(false)
            }
        }
        expectPickerFailure(R.string.action_open_file, R.string.error_file)
        rule.mainClock.advanceTimeBy(6_000)
        sliceCube("Bambu Lab H2D", 0.4)
        expectPickerFailure(R.string.action_save_file, R.string.notice_file_not_saved)
        assertShown(text(R.string.action_send))
        assertTrue(engine.slice!!.result.printable)
    }
}

/** The kinds of files that reach the app, and the ways on which they do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class FilesJourneyTest : Journey() {
    /**
     * Whether the buttons below the result stay in view while the numbers between scroll. Where the
     * room is so short that a row of the result would not fit between them, the whole panel scrolls
     * instead, the buttons with it: then they are scrolled to.
     */
    protected open val buttonsStayInView = true

    private fun share(file: File): Intent =
        Intent(Intent.ACTION_SEND).setClass(activity, activity.javaClass).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))

    private fun settled(objects: Int): Boolean =
        engine.busy == null && engine.pendingImport == null && engine.scene.objects.size == objects

    @Test
    fun modelsIn3mfFilesAndFilesThatAreShared() {
        // a 3MF file of the plain kind: geometry, nothing else
        val part = File(folder.root, "Teil.3mf").also { TestModels.cube3mf(it, 30f) }
        launchWith(part)
        waitFor("the model of the 3MF file", 60) { settled(1) }
        // a file that the app is opened with leads to the part of the app with the plate
        assertTab(R.string.tab_files)
        assertEquals("Teil", engine.projectName)
        val size = engine.scene.objects[0].size
        assertTrue("$size", abs(size.x - 30.0) < 0.01 && abs(size.y - 30.0) < 0.01 && abs(size.z - 30.0) < 0.01)
        assertTrue(engine.scene.allInside)
        shot("3mf")

        // a second file, shared from another app: it joins the first one and does not sit on it
        val second = File(folder.root, "zweites.stl").also { TestModels.cube(it, 10f) }
        deliver(share(second))
        waitFor("the shared model", 60) { settled(2) }
        assertEquals("the name of the project stays", "Teil", engine.projectName)
        assertTrue(engine.scene.allInside)
        val (a, b) = engine.scene.objects.map { it.instances.single() }
        val apart = a.max.x <= b.min.x || b.max.x <= a.min.x || a.max.y <= b.min.y || b.max.y <= a.min.y
        assertTrue("the two objects stand next to each other", apart)

        // a model that was exported in metres: the app notices that it is tiny and offers to convert it
        val tiny = File(folder.root, "in Metern.stl").also { TestModels.cube(it, 0.04f) }
        deliver(view(tiny))
        waitFor("the question about the unit", 60) { engine.pendingImport != null }
        assertShown(text(R.string.import_unit_meters))
        shot("unit-question")
        readInfo(text(R.string.import_unit_meters), text(R.string.import_unit_meters_info))
        pressInDialog(R.string.action_add)
        waitFor("the converted model", 60) { settled(3) }
        val converted = engine.scene.objects[2].size
        assertTrue("$converted", abs(converted.x - 40.0) < 0.01 && abs(converted.z - 40.0) < 0.01)
        assertTrue(engine.scene.allInside)

        // one that was exported in inches – small, but not as tiny as one in metres: the same offer;
        // cancelled, the plate stays as it was
        val small = File(folder.root, "in Zoll.stl").also { TestModels.cube(it, 1.5f) }
        deliver(view(small))
        waitFor("the question about inches", 60) { engine.pendingImport != null }
        assertShown(text(R.string.import_unit_inches))
        assertShown(text(R.string.import_convert_inches))
        shot("unit-question-inches")
        readInfo(text(R.string.import_unit_inches), text(R.string.import_unit_inches_info))
        pressInDialog(R.string.action_cancel)
        waitFor("the plate as it was", 30) { settled(3) }

        // something that is no model, under the name of one
        val notes = File(folder.root, "notizen.stl").also { it.writeText("Das ist keine Geometrie.\n") }
        deliver(view(notes))
        assertShown(text(R.string.error_file))
        shot("no-model")
        pressInDialog(R.string.action_ok)
        waitFor("the plate as it was", 30) { settled(3) }

        // a file of a kind that the app does not open
        val picture = File(folder.root, "bild.png").also { it.writeBytes(ByteArray(64) { 7 }) }
        deliver(view(picture))
        assertShown(text(R.string.error_file_type))
        pressInDialog(R.string.action_ok)
        waitFor("the plate as it was", 30) { settled(3) }

        // a print file (sliced already) holds no models; the app says so instead of showing an empty plate
        press(R.string.action_slice)
        waitFor("the sliced plate", 900) { engine.slice != null && engine.busy == null }
        assertTrue(engine.slice!!.result.printable)
        // the result below the preview, or beside it on a phone held sideways: the preview keeps its
        // room, the slider of the layers is long enough to be moved, and both ways on are in view
        assertShown(text(R.string.preview_title))
        assertThePlateHasRoom()
        if (engine.slice!!.toolpaths != null) {
            val slider = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).fetchSemanticsNodes().single()
            val density = activity.resources.displayMetrics.density
            assertTrue("the slider of the layers is ${slider.size.width / density} dp long", slider.size.width / density >= 160f)
        }
        shot("preview")
        if (!buttonsStayInView) scrollTo(text(R.string.action_send))
        assertWhole(text(R.string.action_save_file))
        assertWhole(text(R.string.action_send))
        // every part of the result can be seen whole, the last of the kinds of lines as well
        val lastRole = engine.slice!!.takeIf { it.toolpaths != null }?.result?.roles?.lastOrNull()?.name
        if (lastRole != null) {
            scrollTo(lastRole)
            assertWhole(lastRole)
        }
        shot("preview-scrolled")
        val printFile = File(folder.root, "fertig.gcode.3mf")
        assertTrue(runBlocking { app.engine.exportTo(Uri.fromFile(printFile)) })
        deliver(view(printFile))
        assertShown(text(R.string.error_file))
        assertShown(text(R.string.error_file_sliced))
        shot("print-file")
        readInfo(text(R.string.error_file_sliced), text(R.string.error_file_sliced_info))
        pressInDialog(R.string.action_ok)
        waitFor("the plate as it was", 30) { settled(3) }
        assertNotNull("the result of slicing is still there", engine.slice)

        // back from the result, the set-up of the plate offers to show it again
        press(R.string.action_back)
        waitFor("the set-up of the plate") { exists(clickable(text(R.string.action_show_result))) }
        assertThePlateHasRoom()
        shot("after-preview")
        if (!buttonsStayInView) scrollTo(text(R.string.action_show_result))
        assertWhole(text(R.string.action_show_result))
    }
}

/** The same on a large phone held sideways (891 × 411 dp): the panel stands beside the plate and the preview. */
@Config(sdk = [36], qualifiers = "de-rDE-w891dp-h411dp-land-xhdpi")
class SidewaysFilesJourneyTest : FilesJourneyTest()

/** On a small phone held sideways (640 × 360 dp), with the font 1.3 times as large. */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
class SmallSidewaysLargeFontFilesJourneyTest : FilesJourneyTest()

/**
 * The same with the font twice as large, the most that Android offers: the rows of the panel are
 * taller than the room between its head and its buttons, so the whole panel scrolls.
 */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 2.0f)
class SmallSidewaysHugeFontFilesJourneyTest : FilesJourneyTest() {
    override val buttonsStayInView = false
}

/**
 * Half of the screen of a phone, beside another app (411 × 420 dp), with the font 1.3 times as
 * large: the result below the preview has little height, and the whole panel scrolls.
 */
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h420dp-xhdpi", fontScale = 1.3f)
class SplitScreenLargeFontFilesJourneyTest : FilesJourneyTest() {
    override val buttonsStayInView = false
}
