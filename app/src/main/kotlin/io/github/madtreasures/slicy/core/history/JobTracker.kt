package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.printerlink.PrinterStatus

/**
 * Which job a printer reports, and what that means for the jobs in the history. Only what the
 * printer says while the app is connected counts: nothing is asked for in the background.
 *
 * A report of the printer is taken to be about a job of the history if it comes from the printer
 * the job was sent to (same serial number), and
 * - the printer reports the number the job was started under (printers that echo it), or
 * - it reports the job's name or the name of its file, and the job could still be running: it was
 *   sent at most twice its estimated time plus [SLACK_MS] ago. Once the printer has reported the job
 *   by its number, a report with another number is about another job, whatever its name.
 *
 * Only the newest job of a printer is followed; when a new job is sent to a printer, its older open
 * jobs become [JobOutcome.UNKNOWN]: the printer finished them unseen.
 *
 * How a job ended: the printer keeps reporting the end of its last job ("FINISH" or "FAILED") until
 * it starts the next one, so an end is taken over also when the app connects only afterwards. A
 * cancelled job looks failed, though: the printer names the cancel ([isCancel]) only for a few
 * seconds. So a failed job counts as cancelled if the app saw that code while it followed the job,
 * or sent a stop itself shortly before; as failed if the printer reports another error code, or if
 * the app saw the job end on the connection it was printing on; otherwise its outcome is unknown.
 */
object JobTracker {
    /**
     * Right after the start the printer may still report the job before (even one of the same
     * name, finished): for so long, what does not fit the new job is not held against it.
     */
    const val GRACE_MS = 5 * 60_000L

    /** Beyond twice the estimate: pauses, a printer that waits for its user, a slow start. */
    const val SLACK_MS = 24 * 60 * 60_000L

    /** How far the clocks of phone and printer may be apart without notice. */
    private const val CLOCK_MS = 60_000L

    /**
     * How long after the end of a job the printer may still name its cancel: the code comes within
     * seconds of the end, before or after the report that the job failed.
     */
    const val ECHO_MS = 60_000L

    /** A stop that the app sent ends the job within this time, or it did not reach the printer. */
    const val STOP_MS = 10 * 60_000L

    /** The printer's error code for a task that was cancelled ("The task was canceled."). */
    const val TASK_CANCELLED = 0x0300400CL

    /** The same from the printing module ("Printing was cancelled."); printers report either. */
    const val PRINT_CANCELLED = 0x0500400EL

    private val BUSY = setOf("PREPARE", "SLICING", "RUNNING", "PAUSE")

    /**
     * Whether [code] says that a job was cancelled: by its module (the upper 16 bits) and its number
     * (the lower 16 bits), as the error codes of the printers are made.
     */
    fun isCancel(code: Long): Boolean {
        val short = (code ushr 16 and 0xFFFF) shl 16 or (code and 0xFFFF)
        return short == TASK_CANCELLED || short == PRINT_CANCELLED
    }

    /**
     * The report names the cancel of a job: as the job's error code, or in the printer's list of
     * messages. The list counts only in a report that the job failed: it may still hold the cancel
     * of the job before while the next one prints.
     */
    fun reportsCancel(status: PrinterStatus): Boolean =
        isCancel(status.printError) ||
            (status.gcodeState == "FAILED" && status.hms.any { isCancel((it.attr ushr 16 and 0xFFFF) shl 16 or (it.code and 0xFFFF)) })

    /** Until when the printer may still be working on [record]. */
    fun plausibleUntil(record: JobRecord): Long = record.sentAt + 2 * record.estimate.timeSeconds.coerceAtLeast(0) * 1000 + SLACK_MS

    private fun usableId(status: PrinterStatus): String? = status.jobId.trim().takeIf { it.isNotEmpty() && it != "0" }

    /** The printer reports the number [record] was started under. */
    fun sameId(record: JobRecord, status: PrinterStatus): Boolean {
        val id = usableId(status) ?: return false
        return id == record.jobId
    }

    /** The printer has reported [record] by its number before, and now reports another number: another job. */
    fun otherId(record: JobRecord, status: PrinterStatus): Boolean {
        val id = usableId(status) ?: return false
        return record.idSeen && id != record.jobId
    }

    /** The printer reports the name of [record] or that of its file. */
    fun sameName(record: JobRecord, status: PrinterStatus): Boolean {
        val wanted = record.printerJobName.trim()
        if (wanted.isEmpty()) return false
        val name = status.jobName.trim()
        if (name.equals(wanted, ignoreCase = true) || name.equals(record.fileName, ignoreCase = true)) return true
        val file = status.gcodeFile.trim().substringAfterLast('/')
        return file.equals(record.fileName, ignoreCase = true)
    }

    /** Whether [status], seen at [now], is about the job of [record]. */
    fun concerns(record: JobRecord, status: PrinterStatus, now: Long): Boolean =
        sameId(record, status) ||
            (!otherId(record, status) && sameName(record, status) && now >= record.sentAt - CLOCK_MS && now <= plausibleUntil(record))

    /** The app had told the printer to stop [record] shortly before [now]. */
    private fun stoppedByApp(record: JobRecord, now: Long): Boolean =
        record.stopRequestedAt > 0 && now >= record.stopRequestedAt - CLOCK_MS && now - record.stopRequestedAt <= STOP_MS

    private fun JobRecord.ended(outcome: JobOutcome, now: Long): JobRecord =
        if (outcome == this.outcome) this else copy(outcome = outcome, outcomeAt = now)

    /**
     * The record once [status] has been seen at [now]: the same as before if the report changes
     * nothing. Ended jobs stay as they are, but for a cancel that the printer names right after.
     *
     * @param live the app saw the printer work on this job on the connection that brought [status]:
     *   an end that it reports is one that the app saw happen
     */
    fun next(record: JobRecord, status: PrinterStatus, now: Long, live: Boolean): JobRecord {
        val state = status.gcodeState
        // the printer has not said what it does yet
        if (state.isEmpty()) return record
        if (!record.outcome.open) return reconsidered(record, status, now)
        val fresh = now - record.sentAt < GRACE_MS
        if (!concerns(record, status, now)) {
            // another job, or none: the printer has moved on, unseen
            return if (fresh) record else record.ended(JobOutcome.UNKNOWN, now)
        }
        val byId = sameId(record, status)
        // an end under the job's name may still be that of the one before, right after the start
        val sure = byId || record.outcome == JobOutcome.PRINTING || !fresh
        val seen = record.copy(idSeen = record.idSeen || byId, cancelSeen = record.cancelSeen || (sure && reportsCancel(status)))
        if (state in BUSY) return seen.ended(JobOutcome.PRINTING, now)
        if (!sure) return record
        return when (state) {
            "FINISH" -> seen.ended(JobOutcome.FINISHED, now)
            "FAILED" -> seen.ended(
                when {
                    seen.cancelSeen || stoppedByApp(seen, now) -> JobOutcome.CANCELLED
                    // a code of its own: it failed
                    status.printError != 0L -> JobOutcome.FAILED
                    live -> JobOutcome.FAILED
                    // ended while the app was away: a cancel and a failure look the same now
                    else -> JobOutcome.UNKNOWN
                },
                now,
            )
            // idle under the job's name: it ended, how was not seen
            else -> if (fresh) seen else seen.ended(JobOutcome.UNKNOWN, now)
        }
    }

    /**
     * A job that has just failed, or ended unseen, turns out to have been cancelled: the printer
     * names the cancel a moment after the report that the job failed.
     */
    private fun reconsidered(record: JobRecord, status: PrinterStatus, now: Long): JobRecord {
        val maybe = record.outcome == JobOutcome.FAILED || record.outcome == JobOutcome.UNKNOWN
        if (!maybe || now - record.outcomeAt > ECHO_MS || status.gcodeState != "FAILED") return record
        if (!reportsCancel(status) || !concerns(record, status, now)) return record
        return record.copy(outcome = JobOutcome.CANCELLED, outcomeAt = now, cancelSeen = true)
    }

    /** An open job that cannot be running anymore is [JobOutcome.UNKNOWN]; null if [record] stays as it is. */
    fun expired(record: JobRecord, now: Long): JobOutcome? =
        if (record.outcome.open && now > plausibleUntil(record)) JobOutcome.UNKNOWN else null

    /**
     * The job of the history that the printer with [serial] works on, or has just ended, as [status]
     * says; null if it is none of them, or if the printer is idle.
     */
    fun current(jobs: List<JobEntry>, serial: String, status: PrinterStatus, now: Long): JobEntry? {
        if (serial.isEmpty() || (status.gcodeState !in BUSY && status.gcodeState != "FINISH" && status.gcodeState != "FAILED")) return null
        return jobs.firstOrNull { it.record.printer.serial == serial && concerns(it.record, status, now) }
    }
}
