package io.github.madtreasures.slicy.journey

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.isDialog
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

/**
 * Up to Android 11, Back on the first page closes the screen, while the app's process lives on and
 * the plate with it. Fetched from the recent apps, the screen is then started with the intent of
 * last time, which Android marks as coming from there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecentsJourneyTest : Journey() {
    private fun fromTheRecentApps(file: File): Intent = view(file).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

    /** Back on the first page, as Android 9 to 11 answer it: the screen is closed for good. */
    private fun close() {
        scenario!!.close()
        scenario = null
    }

    /** Whatever the start has asked of the engine is done. */
    private fun rest() {
        repeat(5) {
            waitFor("the engine to rest", 60) { engine.busy == null }
            Thread.sleep(50)
        }
        idle()
    }

    @Test
    fun theFileOfTheStartIsOpenedOnceHoweverOftenTheAppIsFetchedFromTheRecentApps() {
        val cube = File(folder.root, "Würfel.stl").also { TestModels.cube(it, 20f) }

        // This process is new, as it is after Android has ended the app: nothing of the file is left,
        // and it is opened, also when the app is fetched from the recent apps.
        launch(fromTheRecentApps(cube))
        assertTrue("the start is marked", activity.intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
        waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
        assertEquals(engine.startError, EngineStatus.READY, engine.status)
        waitFor("the model on the plate", 60) { engine.busy == null && engine.scene.objects.size == 1 }
        assertTab(R.string.tab_files)

        // The screen was closed and is fetched from the recent apps: the plate has the cube still,
        // and the intent of last time does not put a second one beside it.
        close()
        launch(fromTheRecentApps(cube))
        assertTrue("the start is marked", activity.intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
        rest()
        assertEquals("the cube is on the plate once", 1, engine.scene.objects.size)
        assertEquals(null, engine.pendingImport)
        assertFalse("nothing is asked or reported: ${screenTexts()}", exists(isDialog()))
        // the app shows its first page, as when it is started by its icon
        assertTab(R.string.tab_printer)

        // The same file handed over anew is opened as ever.
        close()
        launch(view(cube))
        waitFor("the second cube on the plate", 60) { engine.busy == null && engine.scene.objects.size == 2 }
        assertTab(R.string.tab_files)

        // A file can also arrive while the screen is open, and Android then keeps that intent as the
        // one of last time. Here it arrives in a process that has taken nothing at its start, as one
        // has that Android began anew for a screen which it had kept in mind.
        close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java))
        app.startTaken = false
        rebuild()
        assertFalse("a screen that is rebuilt takes nothing", app.startTaken)
        val other = File(folder.root, "Zweiter.stl").also { TestModels.cube(it, 10f) }
        deliver(view(other))
        waitFor("the cube that was handed over", 60) { engine.busy == null && engine.scene.objects.size == 3 }
        close()
        launch(fromTheRecentApps(other))
        rest()
        assertEquals("what was handed over is on the plate once", 3, engine.scene.objects.size)
        assertFalse("nothing is asked or reported: ${screenTexts()}", exists(isDialog()))
    }
}
