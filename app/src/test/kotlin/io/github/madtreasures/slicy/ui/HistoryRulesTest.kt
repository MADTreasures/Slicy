package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.printerlink.PrintJob
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small rules behind the history's screens: the days of the list, which printer can take a job, and names. */
class HistoryRulesTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, zone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, day, hour, minute)
        }.timeInMillis

    private fun record(id: String, sentAt: Long, model: String = "O1D", name: String = "Teil $id") = JobRecord(
        id = id,
        name = name,
        sentAt = sentAt,
        printer = JobPrinter("a", "Werkstatt", "O1D", "0948AB000000001"),
        plate = 1,
        estimate = JobEstimate(timeSeconds = 600, printerModelId = model),
        fileName = PrintJob.remoteFileName(name),
        jobId = id,
    )

    @Test
    fun theDaysOfTheHistory() {
        val now = at(2026, 12, 16, 9, 30)
        assertEquals(TODAY, dayOf(at(2026, 12, 16, 0, 0), now))
        assertEquals(TODAY, dayOf(at(2026, 12, 16, 23, 59), now))
        assertEquals(YESTERDAY, dayOf(at(2026, 12, 15, 23, 59), now))
        assertEquals(YESTERDAY, dayOf(at(2026, 12, 15, 0, 0), now))
        assertEquals(OTHER_DAY, dayOf(at(2026, 12, 14, 23, 59), now))
        // the same day of another year is another day
        assertEquals(OTHER_DAY, dayOf(at(2025, 12, 16, 9, 30), now))
        assertEquals(OTHER_DAY, dayOf(at(2025, 12, 15, 9, 30), now))
        // over the change of the year, and after the last day of a leap year
        val newYear = at(2027, 1, 1, 0, 30)
        assertEquals(TODAY, dayOf(at(2027, 1, 1, 0, 1), newYear))
        assertEquals(YESTERDAY, dayOf(at(2026, 12, 31, 23, 0), newYear))
        assertEquals(OTHER_DAY, dayOf(at(2026, 12, 30, 23, 0), newYear))
        assertEquals(YESTERDAY, dayOf(at(2028, 12, 31, 8, 0), at(2029, 1, 1, 8, 0)))
        // a day of 23 hours, when the clocks go forward
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        val calendar = Calendar.getInstance(berlin)
        assertEquals(YESTERDAY, dayOf(at(2027, 3, 28, 0, 30, berlin), at(2027, 3, 29, 0, 30, berlin), calendar))
        assertEquals(TODAY, dayOf(at(2027, 3, 28, 0, 30, berlin), at(2027, 3, 28, 23, 30, berlin), calendar))
    }

    @Test
    fun theJobsAreListedByDayNewestFirst() {
        val now = at(2027, 1, 1, 10, 0)
        val jobs = listOf(
            record("a", at(2027, 1, 1, 9, 0)),
            record("b", at(2027, 1, 1, 0, 10)),
            record("c", at(2026, 12, 31, 23, 0)),
            record("d", at(2026, 12, 30, 12, 0)),
            record("e", at(2026, 12, 30, 8, 0)),
            record("f", at(2025, 12, 30, 8, 0)),
        ).map { JobEntry(it, thumbnail = null, printFile = null, snapshot = null) }
        val date = SimpleDateFormat("d.M.yyyy", Locale.GERMANY)
        val days = byDay(jobs, now) { time, day ->
            when (day) {
                TODAY -> "Heute"
                YESTERDAY -> "Gestern"
                else -> date.format(Date(time))
            }
        }
        assertEquals(
            listOf("Heute" to listOf("a", "b"), "Gestern" to listOf("c"), "30.12.2026" to listOf("d", "e"), "30.12.2025" to listOf("f")),
            days.map { (title, list) -> title to list.map { it.record.id } },
        )
    }

    @Test
    fun aPrintFileGoesToThePrinterModelThatItWasMadeFor() {
        val record = record("a", 0, model = "O1D")
        assertTrue(modelFits(record, "O1D"))
        assertFalse(modelFits(record, "N1"))
        // a printer whose model is not known yet, or a file that does not say: the printer decides
        assertTrue(modelFits(record, null))
        assertTrue(modelFits(record, ""))
        assertTrue(modelFits(record("b", 0, model = ""), "N1"))
    }

    @Test
    fun aMessageIsShownWholeIfItIsOneShortLine() {
        assertTrue(isShortMessage("Das Objekt liegt außerhalb der Druckfläche."))
        assertTrue(isShortMessage("  eine Zeile mit Rand  \n"))
        assertTrue(isShortMessage("x".repeat(90)))
        assertFalse(isShortMessage("x".repeat(91)))
        assertFalse(isShortMessage("Erste Zeile\nzweite Zeile"))
        assertFalse(isShortMessage("Erste Zeile\r\nzweite Zeile"))
    }

    private val result = SliceResult(
        output = "plate.gcode.3mf",
        size = 2_400_000,
        printable = true,
        errors = emptyList(),
        warnings = emptyList(),
        timeSeconds = 2520,
        prepareTimeSeconds = 300,
        firstLayerTimeSeconds = 120,
        weightGrams = 31.5,
        lengthMeters = 10.4,
        cost = 0.8,
        layers = 500,
        height = 100.0,
        filaments = listOf(SliceFilament(0, "Bambu PLA Silk @BBL H2D", "PLA", "GFA05", "#8E6BFF", 2, 31.5, 10.4, true, false)),
        filamentChanges = 0,
        roles = emptyList(),
        bedType = "textured_plate",
        nozzleDiameter = 0.4,
        printerModelId = "O1D",
        supportUsed = false,
        wipeTower = false,
    )

    @Test
    fun theFileOnThePrinterIsNamedOnceAndAlikeWhenTheJobIsSentAgain() {
        // 61 characters that may stand in a file name: cut to 60, the name ends in "_"
        val name = "A".repeat(59) + "_B"
        val state = EngineState(status = EngineStatus.READY, busy = null, slice = SliceOutcome(result, null, File("plate.gcode.3mf"), name, 1L))
        val job = SendJob.of(state)!!
        assertEquals(name, job.jobName)
        assertEquals("A".repeat(59) + "_.gcode.3mf", job.fileName)
        // the send screen shows job.fileName; the sending makes the name from job.jobName: the same
        assertEquals(job.fileName, PrintJob.remoteFileName(job.jobName))
        // made again from the name of the file, it would lose its last character
        assertNotEquals(job.fileName, PrintJob.remoteFileName(job.fileName))

        // the history keeps the name the job was sent under: sent again, its file has the same name
        val record = record("a", 0, name = job.details.name).copy(fileName = job.fileName)
        val again = SendJob.again(JobEntry(record, thumbnail = null, printFile = File("print.gcode.3mf"), snapshot = null))!!
        assertEquals(record.fileName, again.fileName)
        assertEquals(record.fileName, PrintJob.remoteFileName(again.jobName))
    }
}
