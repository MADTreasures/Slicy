package io.github.madtreasures.slicy.journey

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import io.github.madtreasures.slicy.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Several files that fail in one go: each says so in a dialog of its own, and none is lost when the screen is built anew. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FailuresJourneyTest : Journey() {
    private fun inDialog(label: String): Boolean = exists(hasText(label) and hasAnyAncestor(isDialog()))

    @Test
    fun everyFileThatFailsIsToldInTurn() {
        val cube = File(folder.root, "Würfel.stl").also { TestModels.cube(it, 20f) }
        launchWith(cube)
        waitFor("the cube", 60) { engine.busy == null && engine.scene.objects.size == 1 }

        // three files shared at once from a file manager: two that the app does not open, then a model
        val picture = File(folder.root, "bild.png").also { it.writeBytes(ByteArray(64) { 7 }) }
        val notes = File(folder.root, "notizen.txt").also { it.writeText("Einkaufsliste\n") }
        val second = File(folder.root, "zweites.stl").also { TestModels.cube(it, 10f) }
        val shared = Intent(Intent.ACTION_SEND_MULTIPLE).setClass(activity, activity.javaClass).setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(Uri.fromFile(picture), Uri.fromFile(notes), Uri.fromFile(second)))
        deliver(shared)
        // the engine went through all three before anyone could read the first failure
        waitFor("all three files", 60) { engine.busy == null && engine.scene.objects.size == 2 }
        assertTrue(screenTexts(), inDialog(text(R.string.error_file_type)))
        assertTrue("the first failure comes first: ${screenTexts()}", inDialog("bild.png"))
        assertFalse(inDialog("notizen.txt"))
        shot("first-failure")

        // Android builds the screen anew, as when the phone is turned: the failure that was open stays
        rebuild()
        assertTrue("the open failure survives: ${screenTexts()}", inDialog("bild.png"))

        // read, the next one follows
        pressInDialog(R.string.action_ok)
        waitFor("the second failure") { inDialog("notizen.txt") }
        assertFalse(inDialog("bild.png"))

        // read too, nothing is left
        pressInDialog(R.string.action_ok)
        waitFor("no failure left") { !inDialog(text(R.string.error_file_type)) }
        assertEquals(2, engine.scene.objects.size)
    }
}
