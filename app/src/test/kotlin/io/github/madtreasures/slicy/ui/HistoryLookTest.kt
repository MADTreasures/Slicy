package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.history.HistoryState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobFilamentUse
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.journey.ScreenChecks
import io.github.madtreasures.slicy.journey.Screens
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
class HistoryLookTest : HistoryLook()

/** Every ⓘ of the history opens a box with English text as well. */
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h891dp-xhdpi")
class EnglishHistoryLookTest : HistoryLook() {
    override val size = "en-"
}

/** The largest font that Android offers, on a small phone. */
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 2.0f)
class SmallHugeFontHistoryLookTest : HistoryLook() {
    override val size = "small-font20-"
}

/** The same phone held sideways: the least height there is. */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 2.0f)
class SmallSidewaysHugeFontHistoryLookTest : HistoryLook() {
    override val size = "sideways-font20-"
}

/** Half of the screen, next to another app, with large fonts. */
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h420dp-xhdpi", fontScale = 1.3f)
class SplitScreenLargeFontHistoryLookTest : HistoryLook() {
    override val size = "split-font13-"
}

/**
 * The history and the page of a job in the states that a job can be in, drawn from made-up jobs: one
 * with all its files, one without 3D data, one whose files were dropped, one that was sliced for
 * another printer model. On every picture the page is checked: no explanation stands on it unasked,
 * no text is cut off, and every ⓘ opens its box.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class HistoryLook {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    /** put before the names of the pictures of this size */
    protected open val size: String = ""

    private lateinit var activity: ComponentActivity
    private var page by mutableStateOf<@Composable () -> Unit>({})

    private val names = listOf("Polarwolf", "Halter rechts", "Deckel", "Griff", "Zahnrad", "Ständer", "Werkstatt", SERIAL)
    private val checks by lazy {
        ScreenChecks(rule, { activity }).apply { this.names += this@HistoryLook.names + this@HistoryLook.names.map { PrintJob.remoteFileName(it) } }
    }

    private var sentAgain = 0
    private var deleted = 0
    private var opened = ""

    private fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)

    private fun exists(text: String): Boolean = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun assertShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertTrue("\"$text\" is on the page", exists(text))
    }

    private fun assertNotShown(vararg texts: String) {
        rule.waitForIdle()
        for (text in texts) assertFalse("\"$text\" is not on the page", exists(text))
    }

    private fun press(label: String) {
        val node = rule.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    private fun pressInDialog(label: String) {
        rule.onAllNodes(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())).onFirst().performClick()
        rule.waitForIdle()
    }

    /** Whether the button that sends the job again can be pressed. */
    private fun canSendAgain(): Boolean {
        rule.waitForIdle()
        val button = hasText(text(R.string.job_send_again)) and hasClickAction()
        val enabled = rule.onAllNodes(button and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        val disabled = rule.onAllNodes(button and isNotEnabled()).fetchSemanticsNodes().isNotEmpty()
        assertTrue("the button that sends again is there", enabled || disabled)
        return enabled
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val root = activity.window.decorView
        Screens.capture("look-$size$name", root.width, root.height)
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut(size + name)
        checks.assertEveryInfoOpens()
    }

    private fun start() {
        Screens.prepareToReadPictures()
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            SlicyTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(SlicyColors.Background),
                ) { page() }
            }
        }
    }

    /** The history as the app shows it: above the bar with the four parts. */
    private fun showList(name: String, history: HistoryState) {
        page = {
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    HistoryScreen(history, onOpen = { opened = (it as? Screen.Job)?.id.orEmpty() }, onClear = {})
                }
                BottomBar(Tab.HISTORY, onSelect = {})
            }
        }
        rule.waitForIdle()
        if (history.jobs.any { it.thumbnail != null }) waitForPicture()
        shot(name)
    }

    /** Scrolls the list of the history to the job or day of this name: only what is in view of it is there. */
    private fun scrollToJob(name: String) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
        rule.waitForIdle()
    }

    /** The page of a job, in place of the four parts, as the app shows it. */
    private fun showJob(name: String, entry: JobEntry, printers: PrintersState = online) {
        page = { JobScreen(entry, printers, onBack = {}, onSendAgain = { sentAgain++ }, onDelete = { deleted++ }) }
        rule.waitForIdle()
        if (entry.thumbnail != null) waitForPicture()
        shot(name)
    }

    /** The send screen for a job of the history; [entry] null: the job was removed meanwhile. */
    private fun showSendAgain(name: String, entry: JobEntry?) {
        val app = activity.application as SlicyApp
        page = { SendAgainScreen(entry, online, app.printers, app.prefs, onBack = {}, onOpen = {}, onShowPrinter = {}) }
        shot(name)
    }

    /** The pictures of the plates are read on another thread: the page is looked at once one is there. */
    private fun waitForPicture() {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (rule.onAllNodes(hasContentDescription(text(R.string.job_picture))).fetchSemanticsNodes().isEmpty()) {
            if (System.nanoTime() > deadline) fail("the picture of the plate does not show")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        rule.waitForIdle()
    }

    // --- made-up jobs -----------------------------------------------------------------------------

    // the list sorts by the days of the clock that it reads itself: the jobs are put on days of it
    private val now = System.currentTimeMillis()
    private val minute = 60_000L
    private val startOfToday = Calendar.getInstance().run {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** A time of today, before now: the given share of the day so far. */
    private fun today(share: Double): Long = startOfToday + ((now - startOfToday) * share).toLong()

    /** Noon of the day that lies the given number of days before today. */
    private fun daysAgo(days: Int): Long = Calendar.getInstance().run {
        timeInMillis = startOfToday
        add(Calendar.DAY_OF_YEAR, -days)
        set(Calendar.HOUR_OF_DAY, 12)
        timeInMillis
    }

    private val printer = SavedPrinter(id = "a", name = "Werkstatt", ip = "192.168.1.50", serial = SERIAL, accessCode = "", model = "O1D", product = "Bambu Lab H2D")
    private val online = PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = LinkState.Online, status = PrinterStatus(gcodeState = "IDLE"))

    /** A picture of a plate as the slicer puts it into the print file. */
    private val picture: File by lazy {
        val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(0xFF20242B.toInt())
            drawCircle(128f, 128f, 70f, Paint().apply { color = 0xFF8E6BFF.toInt() })
        }
        folder.newFile("plate_1.png").also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    private val printFile: File by lazy { folder.newFile("print.gcode.3mf").also { it.writeBytes(ByteArray(2048)) } }
    private val snapshot: File by lazy { folder.newFile("scene.bin").also { it.writeBytes(ByteArray(128)) } }

    private fun job(
        id: String,
        name: String,
        outcome: JobOutcome,
        sentAt: Long,
        model: String = "O1D",
        files: Boolean = true,
        scene: Boolean = files,
    ): JobEntry {
        val record = JobRecord(
            id = id,
            name = name,
            sentAt = sentAt,
            printer = JobPrinter("a", "Werkstatt", "O1D", SERIAL),
            plate = 1,
            estimate = JobEstimate(
                timeSeconds = 2520,
                weightGrams = 31.5,
                lengthMeters = 10.4,
                layers = 500,
                height = 100.0,
                filaments = listOf(
                    JobFilamentUse(0, "Bambu PLA Silk @BBL H2D", "PLA", "GFA05", "#8E6BFF", 2, 25.0, 8.2),
                    JobFilamentUse(1, "Bambu PETG HF @BBL H2D", "PETG", "GFG02", "#FFFFFF", 1, 6.5, 2.2),
                ),
                filamentCount = 2,
                printerModelId = model,
                nozzleDiameter = 0.4,
                fileSize = printFile.length(),
            ),
            fileName = PrintJob.remoteFileName(name),
            jobId = "17500000$id",
            outcome = outcome,
            outcomeAt = minOf(sentAt + 45 * minute, now),
        )
        return JobEntry(record, thumbnail = picture.takeIf { files }, printFile = printFile.takeIf { files }, snapshot = snapshot.takeIf { scene })
    }

    private val whole by lazy { job("1", "Polarwolf", JobOutcome.FINISHED, today(0.6)) }
    private val noScene by lazy { job("2", "Halter rechts", JobOutcome.CANCELLED, today(0.5), scene = false) }
    private val dropped by lazy { job("3", "Deckel", JobOutcome.FAILED, daysAgo(1), files = false) }
    private val otherModel by lazy { job("4", "Griff", JobOutcome.UNKNOWN, daysAgo(3), model = "N1") }
    private val printing by lazy { job("5", "Zahnrad", JobOutcome.PRINTING, today(0.9)) }
    private val sent by lazy { job("6", "Ständer", JobOutcome.SENT, today(0.99)) }

    /** The title of a day that is neither today nor yesterday, as the list writes it. */
    private fun dayTitle(time: Long): String =
        DateFormat.getDateInstance(DateFormat.FULL, activity.resources.configuration.locales[0]).format(Date(time))

    @Test
    fun theHistoryAndThePageOfAJobInEveryState() {
        start()
        val all = listOf(sent, printing, whole, noScene, dropped, otherModel)
        showList("history", HistoryState(loaded = true, jobs = all))
        assertShown(text(R.string.history_today), "Ständer", text(R.string.job_outcome_sent))
        // each job with its outcome under the title of its day; the list is looked at once more at its end
        val days = listOf(
            text(R.string.history_today) to listOf(
                "Ständer" to R.string.job_outcome_sent,
                "Zahnrad" to R.string.job_outcome_printing,
                "Polarwolf" to R.string.job_outcome_finished,
                "Halter rechts" to R.string.job_outcome_cancelled,
            ),
            text(R.string.history_yesterday) to listOf("Deckel" to R.string.job_outcome_failed),
            dayTitle(otherModel.record.sentAt) to listOf("Griff" to R.string.job_outcome_unknown),
        )
        for ((title, jobs) in days) {
            scrollToJob(title)
            assertShown(title)
            for ((job, outcome) in jobs) {
                scrollToJob(job)
                assertShown(job, text(outcome))
            }
        }
        shot("history-end")
        press("Griff")
        assertEquals("a job leads to its page", "4", opened)
        press(text(R.string.action_more))
        press(text(R.string.history_clear))
        shot("history-clear-question")
        pressInDialog(text(R.string.action_cancel))

        // a job with all its files: no line about what is missing, and it can be sent again
        showJob("job", whole)
        assertShown(text(R.string.job_kept), PrintJob.remoteFileName("Polarwolf"))
        assertNotShown(text(R.string.job_no_scene), text(R.string.job_dropped), text(R.string.job_no_print_file))
        assertTrue(canSendAgain())

        // without 3D data: the picture of the plate, and one short line whose ⓘ says why
        showJob("job-no-scene", noScene)
        assertShown(text(R.string.job_no_scene), text(R.string.job_kept), text(R.string.job_dropped))
        assertNotShown(text(R.string.job_no_scene_info))
        assertTrue("the box of the missing 3D data was opened", checks.boxes.any { it.first == text(R.string.info_description, text(R.string.job_no_scene)) })
        assertTrue(canSendAgain())

        // the files were dropped beyond the limits: the record stays, and says so
        showJob("job-dropped", dropped)
        assertShown(text(R.string.job_no_scene), text(R.string.job_dropped), text(R.string.job_no_print_file))
        assertNotShown(text(R.string.job_kept))
        assertFalse("without its print file, a job cannot be sent again", canSendAgain())

        // sliced for another printer model than that of the printer that is set up
        showJob("job-other-model", otherModel)
        assertShown(text(R.string.send_other_model, modelName("N1"), modelName("O1D")))
        assertFalse("a print file for another model is not sent", canSendAgain())

        // without a printer, the send screen tells what is missing
        showJob("job-no-printer", whole, PrintersState(loaded = true))
        assertTrue(canSendAgain())
        press(text(R.string.job_send_again))
        assertEquals(1, sentAgain)

        press(text(R.string.job_delete))
        shot("job-delete-question")
        pressInDialog(text(R.string.job_delete))
        assertEquals(1, deleted)

        // sent again: the file that was kept, under the name it had; nothing once it or the job is gone
        showSendAgain("send-again", whole)
        assertShown(PrintJob.remoteFileName("Polarwolf"), text(R.string.send_start))
        assertNotShown(text(R.string.job_no_print_file))
        showSendAgain("send-again-dropped", dropped)
        assertShown(text(R.string.job_no_print_file))
        assertNotShown(text(R.string.send_start))
        showSendAgain("send-again-gone", null)
        assertShown(text(R.string.job_no_print_file))

        showList("history-empty", HistoryState(loaded = true))
        assertShown(text(R.string.history_empty))
        assertNotShown(text(R.string.history_empty_info))
    }

    private companion object {
        const val SERIAL = "0948AB000000001"
    }
}
