package io.github.madtreasures.slicy.journey

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineStatus
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Android can take the screen away and build it anew later from what the screen saved: in the same
 * run of the app, where the plate and the jobs are still there, or after it has ended the app, where
 * nothing of them is left.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedStateJourneyTest : Journey() {
    private var controller: ActivityController<MainActivity>? = null

    @After
    fun close() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
    }

    /** Builds the screen, from what an earlier one saved if there is that. */
    private fun build(saved: Bundle?) {
        Screens.prepareToReadPictures()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).also {
            if (saved == null) it.setup() else it.setup(saved)
            activity = it.get()
        }
        idle()
    }

    /**
     * Android takes the screen away and keeps what it saved. That has been through Android's own
     * memory when it comes back, so nothing in it is the object that was put there.
     */
    private fun takeAway(): Bundle {
        idle()
        val saved = Bundle()
        controller!!.pause().stop().saveInstanceState(saved).destroy()
        controller = null
        val parcel = Parcel.obtain()
        try {
            saved.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Bundle.CREATOR.createFromParcel(parcel).also { it.classLoader = MainActivity::class.java.classLoader }
        } finally {
            parcel.recycle()
        }
    }

    /** Android has ended the app meanwhile: the next screen is built in a new run of it. */
    private fun endTheApp() {
        app.runId += 1
    }

    private fun deliverNow(file: File) {
        controller!!.newIntent(view(file))
        idle()
    }

    private fun convertBox(): SemanticsMatcher =
        hasText(text(R.string.import_convert_meters)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState) and hasAnyAncestor(isDialog())

    private fun convertTicked(): Boolean {
        waitFor("the question about the unit", 60) { engine.pendingImport != null && exists(convertBox()) }
        return rule.onNode(convertBox()).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On
    }

    @Test
    fun whatTheScreenSavedIsHandedBackInTheSameRunOfTheAppOnly() {
        build(null)
        waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
        assertEquals(engine.startError, EngineStatus.READY, engine.status)

        // A choice in a dialog: the tiny cube is not to be converted.
        val tiny = File(folder.root, "in Metern.stl").also { TestModels.cube(it, 0.04f) }
        deliverNow(tiny)
        assertTrue("the box is ticked at first", convertTicked())
        rule.onNode(convertBox()).performClick()
        idle()
        assertFalse(convertTicked())

        // Android builds the screen anew for another font size: the dialog and the choice are as they were.
        controller!!.recreate()
        activity = controller!!.get()
        idle()
        assertFalse("the choice stays when the screen is rebuilt", convertTicked())

        // Android takes the screen away to save memory, while the app runs on, and builds it when the
        // user comes back: the file still waits for its answer, and the choice is as it was.
        build(takeAway())
        assertFalse("the choice stays when the screen was taken away and the app ran on", convertTicked())

        // Android ends the app while the dialog is open. In the new run nothing waits for an answer,
        // and the choice of then is not the answer for another file.
        val saved = takeAway()
        app.engine.cancelImport()
        waitFor("the file to be given up", 60) { engine.busy == null && engine.pendingImport == null }
        endTheApp()
        build(saved)
        assertFalse("no dialog is open: ${screenTexts()}", exists(isDialog()))
        assertTab(R.string.tab_printer)
        val other = File(folder.root, "auch in Metern.stl").also { TestModels.cube(it, 0.05f) }
        deliverNow(other)
        assertTrue("a dialog for another file starts with its own choice", convertTicked())
        pressInDialog(R.string.action_cancel)
        waitFor("the file to be given up", 60) { engine.busy == null && engine.pendingImport == null }

        // Android ends the app while its file picker is open, which is another app. The file that
        // the user picks there is still opened: Android gives the answer to the new run.
        openTab(R.string.tab_files)
        press(R.string.action_open_file)
        val asked = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("the file picker was asked for", asked)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        val before = engine.scene.objects.size
        val picked = File(folder.root, "Gewählt.stl").also { TestModels.cube(it, 20f) }
        val kept = takeAway()
        endTheApp()
        build(kept)
        shadowOf(activity).callOnActivityResult(asked.requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(picked)))
        waitFor("the picked file on the plate", 60) { engine.busy == null && engine.scene.objects.size == before + 1 }
    }
}
