package io.github.madtreasures.slicy.journey

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.gl.PlateView
import io.github.madtreasures.slicy.ui.INFO_BOX_TAG
import java.io.File
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.robolectric.Shadows.shadowOf

/**
 * What the tests of this package share: they use the app as a person would, on this PC, with the
 * real slicing engine (built for the PC) and, if it is running, the stand-in for a printer.
 * Nothing here replaces a try on a real phone and printer, but it finds what does not work at all.
 */
abstract class Journey {
    companion object {
        @BeforeClass
        @JvmStatic
        fun needsTheEngine() {
            assumeTrue(
                "needs -PslicyHostLib=<directory with libslicy.so> (native/scripts/build-host.sh)",
                !System.getProperty("slicy.hostLib").isNullOrBlank(),
            )
        }
    }

    @get:Rule
    val folder = TemporaryFolder()

    /**
     * The clock that the screen's coroutines and frames run by. The rule moves it on the main thread;
     * a test can move it on another thread, to run a frame there.
     */
    protected val testScheduler = TestCoroutineScheduler()

    @get:Rule
    val rule = createEmptyComposeRule(testScheduler)

    protected var scenario: ActivityScenario<MainActivity>? = null
    protected lateinit var activity: MainActivity
    protected var printer: FakePrinter? = null
    private var shots = 0

    // the pictures of one journey stand together: "main" for JourneyTest, "files" for FilesJourneyTest, …
    private val album = javaClass.simpleName.removeSuffix("Test").removeSuffix("Journey").ifEmpty { "main" }.lowercase()

    protected val app: SlicyApp get() = activity.application as SlicyApp
    protected val engine: EngineState get() = app.engine.state.value
    protected val printers: PrintersState get() = app.printers.state.value

    @After
    fun tearDown() {
        printer?.close()
        scenario?.close()
    }

    // --- helpers --------------------------------------------------------------------------------

    protected fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    protected fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun capture(name: String) {
        idle()
        val root = activity.window.decorView
        Screens.capture("%s-%02d-%s".format(album, ++shots, name), root.width, root.height)
    }

    /** What is checked on every screen that a journey takes a picture of. */
    protected val checks by lazy { ScreenChecks(rule, { activity }, ::idle) }

    /**
     * Keeps a picture of the screen, and checks it on the way: no explanation stands on it unasked,
     * no text is cut off, and every ⓘ on it opens its box.
     */
    protected fun shot(name: String) {
        capture(name)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(name)
        checks.assertEveryInfoOpens()
    }

    /** Everything that can be read on the screen, to explain a failure. */
    protected fun screenTexts(): String = runCatching {
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { root ->
            val texts = ArrayList<String>()
            fun collect(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.forEach { texts.add(it.text) }
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { texts.add("[$it]") }
                node.children.forEach { collect(it) }
            }
            collect(root)
            texts
        }.joinToString(" | ")
    }.getOrElse { "?" }

    protected fun waitFor(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        while (true) {
            idle()
            if (condition()) return
            if (System.nanoTime() > deadline) {
                capture("timeout")
                fail(
                    "Timed out waiting for $what.\nEngine: ${engine.status} busy=${engine.busy} objects=${engine.scene.objects.size}\n" +
                        "Printer: ${printers.link} ${printers.status.gcodeState} send=${printers.send}\nScreen: ${screenTexts()}",
                )
            }
            Thread.sleep(20)
        }
    }

    protected fun clickable(label: String): SemanticsMatcher = (hasText(label) or hasContentDescription(label)) and hasClickAction()

    protected fun exists(matcher: SemanticsMatcher): Boolean = rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Presses the first button, row or icon with this label. */
    protected fun press(label: String) {
        waitFor("\"$label\" to appear", 15) { exists(clickable(label)) }
        val node = rule.onAllNodes(clickable(label)).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        idle()
    }

    protected fun press(id: Int) = press(text(id))

    /** Presses a button of the dialog that is open. */
    protected fun pressInDialog(id: Int) {
        val matcher = clickable(text(id)) and hasAnyAncestor(isDialog())
        waitFor("\"${text(id)}\" in a dialog", 15) { exists(matcher) }
        rule.onAllNodes(matcher).onFirst().performClick()
        idle()
    }

    /** One of the four parts of the app in the bar at the bottom. */
    protected fun tab(id: Int): SemanticsMatcher = hasText(text(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    /** Leaves whatever is open above the four parts of the app, and shows the part with this name. */
    protected fun openTab(id: Int) {
        repeat(6) {
            if (exists(tab(id))) {
                rule.onNode(tab(id)).performClick()
                idle()
                assertTab(id)
                return
            }
            press(R.string.action_back)
        }
        fail("The bar with \"${text(id)}\" does not show up. Screen: ${screenTexts()}")
    }

    /** The part of the app with this name is the one that is shown, and the bar says so. */
    protected fun assertTab(id: Int) {
        waitFor("the part \"${text(id)}\" of the app", 15) { exists(tab(id) and isSelected()) }
    }

    /** The system's way back: the gesture or the button of the phone. */
    protected fun systemBack() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    /**
     * Taps the ⓘ next to [title], reads the box that opens and closes it again.
     * @param expected a part of the explanation
     */
    protected fun readInfo(title: String, expected: String) {
        val box = hasTestTag(INFO_BOX_TAG)
        assertTrue("no info box is open before its ⓘ is tapped", !exists(box))
        press(text(R.string.info_description, title))
        waitFor("the info box \"$title\" with \"$expected\"", 15) { exists(box and hasText(expected, substring = true)) }
        closeInfo()
    }

    /** Closes the info box that is open – with its own button, not with one of a dialog below it. */
    protected fun closeInfo() {
        val box = hasTestTag(INFO_BOX_TAG)
        val close = clickable(text(R.string.action_close)) and hasAnyAncestor(isDialog() and hasAnyDescendant(box))
        waitFor("the button that closes the info box", 15) { exists(close) }
        rule.onNode(close).performClick()
        idle()
        waitFor("the info box to close", 15) { !exists(box) }
    }

    protected fun type(labelId: Int, value: String) {
        val node = rule.onAllNodes(hasText(text(labelId))).onFirst()
        runCatching { node.performScrollTo() }
        node.performTextInput(value)
        idle()
    }

    protected fun assertShown(label: String) {
        waitFor("\"$label\" on the screen", 15) { exists(hasText(label, substring = true)) }
    }

    protected fun find(view: View): PlateView? {
        if (view is PlateView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
        return null
    }

    /** The window in dp; a phone held sideways makes it wider than high. */
    private fun windowDp(): Pair<Float, Float> {
        val root = activity.window.decorView
        val density = activity.resources.displayMetrics.density
        return root.width / density to root.height / density
    }

    /** The phone is held sideways, with room for the plate and its panel side by side (at least 560 dp across). */
    protected val sideways: Boolean get() = windowDp().let { (wide, high) -> wide > high && wide >= 560f }

    /**
     * The plate keeps room to be looked at and tapped into, whatever is open below or beside it:
     * at least 140 dp high, and on a phone held sideways the panel stands beside the plate rather
     * than taking the height below it, which leaves the plate at least 160 dp.
     */
    protected fun assertThePlateHasRoom() {
        idle()
        val plate = find(activity.window.decorView) ?: error("no plate view")
        val density = activity.resources.displayMetrics.density
        val (wide, high) = windowDp()
        val plateWide = plate.width / density
        val plateHigh = plate.height / density
        val least = if (sideways) 160f else 140f
        assertTrue("the plate is $plateWide × $plateHigh dp of a window of $wide × $high dp; at least $least dp high was expected", plateHigh >= least)
        if (sideways) assertTrue("held sideways, the panel stands beside the plate: the plate is $plateWide of $wide dp wide", plateWide <= wide * 0.7f)
    }

    /** The button or row with this label is on the screen whole: nothing of it is cut off. */
    protected fun assertWhole(label: String) {
        waitFor("\"$label\" to appear", 15) { exists(clickable(label)) }
        val node = rule.onAllNodes(clickable(label)).onFirst()
        node.assertIsDisplayed()
        val shown = node.fetchSemanticsNode()
        val seen = shown.boundsInRoot
        assertTrue("\"$label\" is there whole: $seen of ${shown.size}", seen.width >= shown.size.width - 1f && seen.height >= shown.size.height - 1f)
    }

    /** Scrolls the button or row with this label into view if it lies in a part that scrolls. */
    protected fun scrollTo(label: String) {
        waitFor("\"$label\" to appear", 15) { exists(clickable(label)) }
        runCatching { rule.onAllNodes(clickable(label)).onFirst().performScrollTo() }
        idle()
    }

    /** Taps into the picture of the plate, at a position given in parts of its width and height. */
    protected fun tapPlate(x: Float, y: Float) {
        val plate = find(activity.window.decorView) ?: error("no plate view")
        val location = IntArray(2)
        plate.getLocationOnScreen(location)
        val position = Offset(location[0] + plate.width * x, location[1] + plate.height * y)
        rule.onRoot().performTouchInput { click(position) }
        idle()
    }

    private lateinit var startIntent: Intent

    protected fun launch(intent: Intent) {
        startIntent = intent
        Screens.prepareToReadPictures()
        scenario = ActivityScenario.launch<MainActivity>(intent).also { it.onActivity { created -> activity = created } }
    }

    /** Another app hands something over while this one is open ("Share", "Open with"). */
    protected fun deliver(intent: Intent) {
        scenario!!.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent)
            // ActivityScenario knows its activity by the intent that it was started with
            it.intent = startIntent
        }
        idle()
    }

    protected fun view(file: File): Intent =
        Intent(Intent.ACTION_VIEW, Uri.fromFile(file), ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java)

    /** Starts the app with the given file and waits until its engine runs. */
    protected fun launchWith(file: File) {
        launch(view(file))
        waitFor("the engine to start", 180) { engine.status != EngineStatus.STARTING }
        assertEquals(engine.startError, EngineStatus.READY, engine.status)
    }

    /** Android builds the screen anew, as it does when the language or the font size is changed. */
    protected fun rebuild() {
        scenario!!.recreate()
        scenario!!.onActivity { created -> activity = created }
        idle()
    }
}
