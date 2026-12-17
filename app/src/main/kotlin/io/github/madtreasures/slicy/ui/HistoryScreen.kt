package io.github.madtreasures.slicy.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SendRules
import io.github.madtreasures.slicy.core.history.HistoryState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.core.modelName
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The days of the history: today, yesterday, or the date. */
internal fun dayOf(time: Long, now: Long, calendar: Calendar = Calendar.getInstance()): Int {
    fun day(at: Long): Long {
        calendar.timeInMillis = at
        return calendar.get(Calendar.YEAR) * 1000L + calendar.get(Calendar.DAY_OF_YEAR)
    }
    val today = day(now)
    calendar.timeInMillis = now
    calendar.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = day(calendar.timeInMillis)
    val then = day(time)
    return when (then) {
        today -> TODAY
        yesterday -> YESTERDAY
        else -> OTHER_DAY
    }
}

internal const val TODAY = 0
internal const val YESTERDAY = 1
internal const val OTHER_DAY = 2

/** The jobs of the history by day, newest first: the title of each day and its jobs. */
internal fun byDay(jobs: List<JobEntry>, now: Long, title: (Long, Int) -> String): List<Pair<String, List<JobEntry>>> {
    val calendar = Calendar.getInstance()
    val days = LinkedHashMap<String, MutableList<JobEntry>>()
    for (job in jobs) {
        val time = job.record.sentAt
        days.getOrPut(title(time, dayOf(time, now, calendar))) { ArrayList() }.add(job)
    }
    return days.map { (day, list) -> day to list }
}

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales.let { if (it.isEmpty) Locale.getDefault() else it[0] }

@Composable
fun outcomeLabel(outcome: JobOutcome): String = stringResource(
    when (outcome) {
        JobOutcome.SENT -> R.string.job_outcome_sent
        JobOutcome.PRINTING -> R.string.job_outcome_printing
        JobOutcome.FINISHED -> R.string.job_outcome_finished
        JobOutcome.FAILED -> R.string.job_outcome_failed
        JobOutcome.CANCELLED -> R.string.job_outcome_cancelled
        JobOutcome.UNKNOWN -> R.string.job_outcome_unknown
    },
)

private fun outcomeColor(outcome: JobOutcome): Color = when (outcome) {
    JobOutcome.SENT -> SlicyColors.Blue
    JobOutcome.PRINTING -> SlicyColors.Cyan
    JobOutcome.FINISHED -> SlicyColors.Green
    JobOutcome.FAILED -> SlicyColors.Red
    JobOutcome.CANCELLED -> SlicyColors.Amber
    JobOutcome.UNKNOWN -> SlicyColors.TextSecondary
}

/** How a job went, as a small coloured label. */
@Composable
fun OutcomeChip(outcome: JobOutcome, modifier: Modifier = Modifier) {
    val color = outcomeColor(outcome)
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .background(color.copy(alpha = 0.12f), shape)
            .border(1.dp, color.copy(alpha = 0.45f), shape)
            .padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color, size = 8.dp)
        Spacer(Modifier.width(6.dp))
        Text(outcomeLabel(outcome), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** The picture of a plate, made smaller where it is shown small; null until it is read, or if it cannot be. */
@Composable
fun rememberThumbnail(file: File?, sizePx: Int): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, file, sizePx) {
        if (file == null) return@produceState
        // read on another thread, taken over on the main thread
        onMain { value = withContext(Dispatchers.IO) { decodeThumbnail(file, sizePx) } }
    }
    return image
}

internal fun decodeThumbnail(file: File, sizePx: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/** The picture of a job's plate in a frame; where there is none, a sign for a model. */
@Composable
fun JobThumbnail(file: File?, size: Dp, modifier: Modifier = Modifier) {
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val image = rememberThumbnail(file, pixels)
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(SlicyColors.Surface)
            .border(1.dp, SlicyColors.Outline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription = stringResource(R.string.job_picture), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Icon(SlicyIcons.Cube, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(size * 0.4f))
        }
    }
}

/** The large picture of a job: for now the picture of its plate from the print file. */
@Composable
fun JobPicture(entry: JobEntry, modifier: Modifier = Modifier) {
    JobThumbnail(entry.thumbnail, 320.dp, modifier)
}

/** The model of the job the printer works on, in the large picture of the printer's page; the empty plate if there is none. */
@Composable
fun JobHero(entry: JobEntry?, modifier: Modifier = Modifier) {
    val file = entry?.thumbnail
    if (file == null) {
        EmptyPlateHero(modifier)
        return
    }
    val pixels = with(LocalDensity.current) { 320.dp.roundToPx() }
    val image = rememberThumbnail(file, pixels)
    Box(modifier, contentAlignment = Alignment.Center) {
        if (image == null) {
            EmptyPlateHero(Modifier.fillMaxSize())
        } else {
            Image(
                image,
                contentDescription = stringResource(R.string.job_picture),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
            )
        }
    }
}

/**
 * The third part of the app: the print jobs that were sent from this phone, newest first and by
 * day. A job leads to its page.
 */
@Composable
fun HistoryScreen(history: HistoryState, onOpen: (Screen) -> Unit, onClear: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val locale = locale()
    val today = stringResource(R.string.history_today)
    val yesterday = stringResource(R.string.history_yesterday)
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        TopBar(stringResource(R.string.tab_history), info = stringResource(R.string.history_info)) {
            if (history.jobs.isNotEmpty()) {
                Box {
                    IconAction(SlicyIcons.More, stringResource(R.string.action_more), onClick = { menuOpen = true })
                    SlicyMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.history_clear)) },
                            onClick = {
                                menuOpen = false
                                confirmClear = true
                            },
                        )
                    }
                }
            }
        }
        if (history.jobs.isEmpty()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (history.loaded) EmptyState(SlicyIcons.Clock, stringResource(R.string.history_empty), info = stringResource(R.string.history_empty_info))
            }
        } else {
            val now = remember(history) { System.currentTimeMillis() }
            val dateFormat = remember(locale) { DateFormat.getDateInstance(DateFormat.FULL, locale) }
            val timeFormat = remember(locale) { DateFormat.getTimeInstance(DateFormat.SHORT, locale) }
            val days = remember(history, locale, today, yesterday) {
                byDay(history.jobs, now) { time, day ->
                    when (day) {
                        TODAY -> today
                        YESTERDAY -> yesterday
                        else -> dateFormat.format(Date(time))
                    }
                }
            }
            LazyColumn(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                for ((day, jobs) in days) {
                    item(key = "day-$day") { SectionTitle(day) }
                    items(jobs, key = { it.record.id }) { job ->
                        JobRow(job, timeFormat.format(Date(job.record.sentAt)), onClick = { onOpen(Screen.Job(job.record.id)) })
                    }
                }
                item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.history_clear_title),
            confirmLabel = stringResource(R.string.history_clear),
            info = stringResource(R.string.history_clear_info),
            onDismiss = { confirmClear = false },
            onConfirm = onClear,
        )
    }
}

@Composable
private fun jobName(record: JobRecord): String = record.name.ifBlank { stringResource(R.string.job_unnamed) }

private val JobRecord.showPlateNumber: Boolean get() = plate > 1 || otherSnapshotBytes.isNotEmpty()

/** What a job used, in one line: time, weight. */
private fun estimateLine(record: JobRecord): String =
    listOf(Format.duration(record.estimate.timeSeconds), Format.grams(record.estimate.weightGrams)).joinToString(" · ")

@Composable
private fun JobRow(entry: JobEntry, time: String, onClick: () -> Unit) {
    val record = entry.record
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        JobThumbnail(entry.thumbnail, 64.dp, Modifier.size(64.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(jobName(record), style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
            if (record.showPlateNumber) {
                Text(stringResource(R.string.job_plate_number, record.plate), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            }
            Text(listOf(record.printer.name, time).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            Text(estimateLine(record), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            OutcomeChip(record.outcome, Modifier.padding(top = 4.dp))
        }
        Icon(SlicyIcons.ChevronRight, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(22.dp))
    }
}

/** "0.4" for 0.4: nozzle sizes as they are printed on the nozzles. */
private fun nozzleText(value: Double): String = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

/** The printer model of [record] can take its print file: the same model, or one that is not known. */
internal fun modelFits(record: JobRecord, printerModel: String?): Boolean = SendRules.modelFits(record.estimate, printerModel)

/**
 * The page of one job: its picture, all that is known of it, and the ways to send it again or
 * remove it.
 *
 * @param picture draws the job into the large picture area; the picture of its plate until there is a 3D view
 */
@Composable
fun JobScreen(
    entry: JobEntry,
    printerState: PrintersState,
    onBack: () -> Unit,
    onSendAgain: () -> Unit,
    onDelete: () -> Unit,
    picture: @Composable (JobEntry, Modifier) -> Unit = { job, modifier -> JobPicture(job, modifier) },
) {
    val record = entry.record
    val estimate = record.estimate
    val locale = locale()
    var confirmDelete by remember { mutableStateOf(false) }
    val lineModifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    SubScreen(title = jobName(record), onBack = onBack) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            picture(
                entry,
                Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .aspectRatio(1.25f),
            )
        }
        if (entry.snapshot == null) {
            StatusLine(stringResource(R.string.job_no_scene), lineModifier, info = stringResource(R.string.job_no_scene_info))
        }
        if (record.showPlateNumber) ValueRow(stringResource(R.string.job_plate_number, record.plate), "")

        val dateTime = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, locale) }
        ValueRow(
            label = stringResource(R.string.job_outcome),
            value = outcomeLabel(record.outcome) + " · " + dateTime.format(Date(record.outcomeAt)),
            info = stringResource(R.string.job_outcome_info),
        )
        ValueRow(stringResource(R.string.job_sent_at), dateTime.format(Date(record.sentAt)))
        ValueRow(
            stringResource(R.string.printer_title),
            listOf(record.printer.name, record.printer.serial).filter { it.isNotBlank() }.distinct().joinToString(" · "),
        )
        if (!record.showPlateNumber) ValueRow(stringResource(R.string.job_plate), record.plate.toString())
        ValueRow(
            stringResource(R.string.job_estimate),
            listOf(Format.duration(estimate.timeSeconds), Format.grams(estimate.weightGrams), Format.meters(estimate.lengthMeters)).joinToString(" · "),
        )
        ValueRow(
            stringResource(R.string.preview_layers),
            listOf(estimate.layers.toString(), stringResource(R.string.job_height) + " " + Format.mm(estimate.height) + " mm").joinToString(" · "),
        )
        for (filament in estimate.filaments.filter { it.usedGrams > 0.0 || it.usedMeters > 0.0 }) {
            ValueRow(
                label = listOf("${filament.index + 1}", filament.type).filter { it.isNotBlank() }.joinToString(" · "),
                value = listOf(Format.grams(filament.usedGrams), Format.meters(filament.usedMeters)).joinToString(" · "),
                leading = { ColorDot(Format.parseColor(filament.color), size = 24.dp) },
            )
        }
        val model = estimate.printerModelName.ifBlank { modelName(estimate.printerModelId) }
        if (model.isNotBlank() || estimate.nozzleDiameter > 0) {
            ValueRow(
                stringResource(R.string.job_sliced_for),
                listOfNotNull(model.ifBlank { null }, if (estimate.nozzleDiameter > 0) nozzleText(estimate.nozzleDiameter) + " mm" else null).joinToString(" · "),
            )
        }
        ValueRow(stringResource(R.string.job_file_on_printer), record.fileName)
        ValueRow(
            stringResource(R.string.job_print_file),
            stringResource(if (entry.printFile != null) R.string.job_kept else R.string.job_dropped),
            info = stringResource(R.string.job_print_file_info),
        )
        ValueRow(
            stringResource(R.string.job_scene),
            stringResource(if (entry.snapshot != null) R.string.job_kept else R.string.job_dropped),
            info = stringResource(R.string.job_scene_info),
        )

        // sending again needs the print file, and a printer that can print it
        val printer = printerState.active
        // A manually entered address has no discovery id. The send screen verifies
        // the live printer in all cases, including jobs opened while offline.
        val code = printer?.model?.takeIf { it.isNotBlank() }?.let { PrinterSync.modelCode(printerState) }
        val fits = modelFits(record, code)
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                entry.printFile == null -> StatusLine(stringResource(R.string.job_no_print_file))
                !fits && code != null -> StatusLine(
                    stringResource(R.string.send_other_model, model.removePrefix("Bambu Lab "), modelName(code)),
                    kind = StatusKind.WARNING,
                )
            }
            PillButton(
                stringResource(R.string.job_send_again),
                onClick = onSendAgain,
                enabled = entry.printFile != null && fits,
                modifier = Modifier.fillMaxWidth(),
            )
            PillButton(
                stringResource(R.string.job_delete),
                onClick = { confirmDelete = true },
                style = PillStyle.DANGER,
                icon = SlicyIcons.Delete,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.job_delete_title),
            confirmLabel = stringResource(R.string.job_delete),
            info = stringResource(R.string.job_delete_info),
            subject = jobName(record),
            onDismiss = { confirmDelete = false },
            onConfirm = onDelete,
        )
    }
}
