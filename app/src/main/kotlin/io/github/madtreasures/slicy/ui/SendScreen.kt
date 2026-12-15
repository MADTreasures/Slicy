package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.SendProblem
import io.github.madtreasures.slicy.core.SendState
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.printerlink.Calibration
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.JobFilament
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import io.github.madtreasures.slicy.printerlink.slicerExtruderToNozzle
import kotlin.math.abs

private const val OPTION_BED_LEVELING = "bed_leveling"
private const val OPTION_FLOW = "flow_calibration"
private const val OPTION_NOZZLE_OFFSET = "nozzle_offset"
private const val OPTION_TIMELAPSE = "timelapse"

private fun calibration(value: String): Calibration = when (value) {
    "on" -> Calibration.ON
    "off" -> Calibration.OFF
    else -> Calibration.AUTO
}

/** The spool that each used filament is taken from: the user's choice where there is one, else the best match. */
internal fun effectiveSources(
    filaments: List<JobFilament>,
    status: PrinterStatus,
    chosen: Map<Int, FilamentSource>,
): Map<Int, FilamentSource> {
    val suggested = PrintJob.suggestSources(filaments, status)
    val result = LinkedHashMap<Int, FilamentSource>()
    for (filament in filaments) {
        val available = status.traysForNozzle(filament.nozzleId)
        val own = chosen[filament.index]?.takeIf { source -> available.any { it.amsId == source.amsId && it.slotId == source.slotId } }
        val source = own ?: suggested[filament.index] ?: continue
        result[filament.index] = source
    }
    return result
}

/** The last step: which printer, which spools, and off it goes. */
@Composable
fun SendScreen(
    state: EngineState,
    printerState: PrintersState,
    printers: PrinterRepository,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
) {
    val outcome = state.slice
    val printer = printerState.active
    val status = printerState.status
    val dual = status.isDualNozzle

    var chosen by remember(outcome?.serial, printerState.activeId) { mutableStateOf<Map<Int, FilamentSource>>(emptyMap()) }
    var choosingFor by remember { mutableIntStateOf(-1) }
    var choosingOption by remember { mutableStateOf<String?>(null) }
    var bedLeveling by remember { mutableStateOf(prefs.sendOption(OPTION_BED_LEVELING, "auto")) }
    var flow by remember { mutableStateOf(prefs.sendOption(OPTION_FLOW, "auto")) }
    var nozzleOffset by remember { mutableStateOf(prefs.sendOption(OPTION_NOZZLE_OFFSET, "auto")) }
    var timelapse by remember { mutableStateOf(prefs.sendOption(OPTION_TIMELAPSE, "off") == "on") }

    SubScreen(title = stringResource(R.string.send_title), onBack = onBack) {
        if (outcome == null) {
            Hint(stringResource(R.string.send_nothing), Modifier.padding(12.dp))
            return@SubScreen
        }
        val result = outcome.result
        val fileName = remember(outcome.serial) { PrintJob.remoteFileName(outcome.jobName) }
        ValueRow(
            label = fileName,
            value = listOf(Format.duration(result.timeSeconds), Format.grams(result.weightGrams), Format.fileSize(result.size)).joinToString(" · "),
        )

        // --- the printer ---
        SectionTitle(stringResource(R.string.printer_title))
        if (printer == null) {
            Hint(stringResource(R.string.send_no_printer), Modifier.padding(horizontal = 12.dp)) {
                TextButton(onClick = { onOpen(Screen.Printer) }) { Text(stringResource(R.string.printer_add)) }
            }
            Spacer(Modifier.height(32.dp))
            return@SubScreen
        }
        val link = printerState.link
        ValueRow(
            label = printer.title,
            value = when (link) {
                LinkState.Online -> printStateText(status)
                LinkState.Connecting -> stringResource(R.string.link_connecting)
                else -> stringResource(R.string.link_closed)
            },
            leading = { Icon(painterResource(R.drawable.ic_printer), contentDescription = null, modifier = Modifier.size(28.dp)) },
            onClick = { onOpen(Screen.Printer) },
        )

        // only what the print really uses needs a spool
        val usedFilaments = remember(outcome.serial) {
            result.filaments.filter { it.usedGrams > 0.0 || it.usedMeters > 0.0 }.ifEmpty { result.filaments }
        }
        val jobFilaments = remember(outcome.serial) {
            usedFilaments.map { JobFilament(it.index, it.type, it.color, it.id, slicerExtruderToNozzle(it.extruder)) }
        }
        val sources = if (printerState.isOnline) effectiveSources(jobFilaments, status, chosen) else emptyMap()

        // --- what stands in the way ---
        val blockers = ArrayList<String>()
        val warnings = ArrayList<String>()
        if (!result.printable) blockers.add(stringResource(R.string.preview_not_printable))
        if (!printerState.isOnline) {
            blockers.add(stringResource(R.string.send_offline))
        } else {
            if (status.gcodeState.isEmpty()) blockers.add(stringResource(R.string.state_unknown))
            if (status.acceptsLanCommands == false) blockers.add(stringResource(R.string.printer_not_developer_mode))
            when (status.storage) {
                StorageState.NONE -> blockers.add(stringResource(R.string.printer_no_storage))
                StorageState.ABNORMAL, StorageState.READ_ONLY -> blockers.add(stringResource(R.string.printer_bad_storage))
                else -> {}
            }
            if (status.isPrinting) blockers.add(stringResource(R.string.send_printer_busy))
            if (printer.model.isNotEmpty() && result.printerModelId.isNotEmpty() && printer.model != result.printerModelId) {
                blockers.add(stringResource(R.string.send_other_model, modelName(result.printerModelId), modelName(printer.model)))
            } else if (printer.model.isEmpty() && result.printerModelId.isNotEmpty() && status.productName.isNotEmpty() &&
                !status.productName.contains(modelName(result.printerModelId), ignoreCase = true)
            ) {
                // a printer that was set up by its address: all that is known is what it calls itself
                warnings.add(stringResource(R.string.send_other_model, modelName(result.printerModelId), status.productName))
            }
            val wrongSize = usedFilaments.map { it.extruder }.distinct().mapNotNull { extruder ->
                val diameter = status.nozzle(slicerExtruderToNozzle(extruder))?.diameter ?: return@mapNotNull null
                if (result.nozzleDiameter > 0 && abs(diameter - result.nozzleDiameter) > 0.01) diameter else null
            }
            if (wrongSize.isNotEmpty()) {
                blockers.add(stringResource(R.string.send_nozzle_size, trimDiameter(result.nozzleDiameter), trimDiameter(wrongSize.first())))
            } else {
                val setup = PrinterSync.nozzles(status, state.catalog)
                if (setup != null && setup.differs) {
                    val text = setup.description.entries.map { (extruder, text) -> if (dual) "${nozzleName(extruder)}: $text" else text }.joinToString(", ")
                    warnings.add(stringResource(R.string.send_nozzle_differs, text))
                }
            }
            if (jobFilaments.any { it.index !in sources }) blockers.add(stringResource(R.string.send_filament_missing))
        }
        for (text in blockers) Hint(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.ERROR)
        for (text in warnings) Hint(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.WARNING)

        // --- which spool for which filament ---
        if (printerState.isOnline && usedFilaments.isNotEmpty()) {
            SectionTitle(stringResource(R.string.send_filaments))
            for (filament in usedFilaments) {
                FilamentRow(filament, sources[filament.index], status, dual, onClick = { choosingFor = filament.index })
            }
        }

        // --- before the print ---
        SectionTitle(stringResource(R.string.send_options))
        ValueRow(stringResource(R.string.send_bed_leveling), calibrationLabel(bedLeveling), onClick = { choosingOption = OPTION_BED_LEVELING })
        ValueRow(stringResource(R.string.send_flow_calibration), calibrationLabel(flow), onClick = { choosingOption = OPTION_FLOW })
        if (dual || !printerState.isOnline) {
            ValueRow(stringResource(R.string.send_nozzle_offset), calibrationLabel(nozzleOffset), onClick = { choosingOption = OPTION_NOZZLE_OFFSET })
        }
        ValueRow(
            label = stringResource(R.string.send_timelapse),
            value = "",
            trailing = { Switch(checked = timelapse, onCheckedChange = null) },
            onClick = {
                timelapse = !timelapse
                prefs.setSendOption(OPTION_TIMELAPSE, if (timelapse) "on" else "off")
            },
        )

        Button(
            enabled = blockers.isEmpty() && printerState.send?.inProgress != true,
            onClick = {
                printers.send(
                    file = outcome.file,
                    jobName = outcome.jobName,
                    filamentCount = state.catalog.projectFilaments.size,
                    sources = sources,
                    options = PrintOptions(
                        bedLeveling = calibration(bedLeveling),
                        flowCalibration = calibration(flow),
                        nozzleOffsetCalibration = calibration(nozzleOffset),
                        timelapse = timelapse,
                    ),
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) { Text(stringResource(R.string.send_start)) }
        Text(
            stringResource(R.string.send_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        )
    }

    // choosing a spool
    val filament = outcome?.result?.filaments?.firstOrNull { it.index == choosingFor }
    if (filament != null && printerState.isOnline) {
        val trays = status.traysForNozzle(slicerExtruderToNozzle(filament.extruder)).filter { it.loaded || it.isExternal }
        val current = effectiveSources(
            listOf(JobFilament(filament.index, filament.type, filament.color, filament.id, slicerExtruderToNozzle(filament.extruder))),
            status,
            chosen,
        )[filament.index]
        ChoiceDialog(
            title = stringResource(R.string.send_choose_spool, filament.index + 1, filament.type),
            choices = trays.map { tray ->
                Choice(
                    key = "${tray.amsId}:${tray.slotId}",
                    label = trayName(tray.amsId, tray.slotId, dual),
                    detail = trayContent(tray),
                    color = if (tray.loaded) Format.parseColor(tray.color) else null,
                )
            },
            selected = current?.let { "${it.amsId}:${it.slotId}" },
            explanation = if (trays.isEmpty()) stringResource(R.string.send_no_spools) else "",
            onDismiss = { choosingFor = -1 },
            onSelect = { key ->
                val ams = key.substringBefore(':').toIntOrNull()
                val slot = key.substringAfter(':').toIntOrNull()
                if (ams != null && slot != null) chosen = chosen + (filament.index to FilamentSource(ams, slot))
                choosingFor = -1
            },
        )
    }

    choosingOption?.let { option ->
        val current = when (option) {
            OPTION_BED_LEVELING -> bedLeveling
            OPTION_FLOW -> flow
            else -> nozzleOffset
        }
        ChoiceDialog(
            title = stringResource(
                when (option) {
                    OPTION_BED_LEVELING -> R.string.send_bed_leveling
                    OPTION_FLOW -> R.string.send_flow_calibration
                    else -> R.string.send_nozzle_offset
                },
            ),
            choices = listOf(
                Choice("auto", stringResource(R.string.option_auto), stringResource(R.string.option_auto_detail)),
                Choice("on", stringResource(R.string.option_on)),
                Choice("off", stringResource(R.string.option_off)),
            ),
            selected = current,
            explanation = stringResource(
                when (option) {
                    OPTION_BED_LEVELING -> R.string.send_bed_leveling_hint
                    OPTION_FLOW -> R.string.send_flow_calibration_hint
                    else -> R.string.send_nozzle_offset_hint
                },
            ),
            onDismiss = { choosingOption = null },
            onSelect = { value ->
                when (option) {
                    OPTION_BED_LEVELING -> bedLeveling = value
                    OPTION_FLOW -> flow = value
                    else -> nozzleOffset = value
                }
                prefs.setSendOption(option, value)
                choosingOption = null
            },
        )
    }

    printerState.send?.let { send ->
        SendDialog(
            send = send,
            onCancel = { printers.cancelSend() },
            onClose = {
                val done = send.phase == SendPhase.DONE
                printers.clearSend()
                if (done) onBack()
            },
            onShowPrinter = {
                printers.clearSend()
                onBack()
                onOpen(Screen.Printer)
            },
        )
    }
}

@Composable
private fun calibrationLabel(value: String): String = stringResource(
    when (value) {
        "on" -> R.string.option_on
        "off" -> R.string.option_off
        else -> R.string.option_auto
    },
)

/** "0.4" for 0.4: nozzle sizes as they are printed on the nozzles. */
private fun trimDiameter(value: Double): String = String.format(java.util.Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

@Composable
private fun FilamentRow(filament: SliceFilament, source: FilamentSource?, status: PrinterStatus, dual: Boolean, onClick: () -> Unit) {
    val tray = source?.let { status.tray(it.amsId, it.slotId) }
    val label = listOfNotNull(
        "${filament.index + 1}",
        filament.type.takeIf { it.isNotBlank() },
        Format.grams(filament.usedGrams),
        if (dual) nozzleName(filament.extruder) else null,
    ).joinToString(" · ")
    ValueRow(
        label = label,
        value = if (source == null || tray == null) {
            stringResource(R.string.send_spool_none)
        } else {
            stringResource(R.string.send_spool_from, trayName(source.amsId, source.slotId, dual), trayContent(tray))
        },
        leading = { ColorDot(Format.parseColor(filament.color), size = 32.dp) },
        trailing = { if (tray != null && tray.loaded) ColorDot(Format.parseColor(tray.color), size = 24.dp) },
        onClick = onClick,
    )
    if (tray != null) {
        val text = when {
            !tray.loaded -> stringResource(R.string.send_spool_unknown)
            !PrintJob.sameMaterial(tray.type, filament.type) -> stringResource(R.string.send_spool_other_material, tray.type, filament.type)
            else -> null
        }
        if (text != null) Hint(text, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.WARNING)
    }
}

@Composable
private fun SendDialog(send: SendState, onCancel: () -> Unit, onClose: () -> Unit, onShowPrinter: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!send.inProgress) onClose() },
        properties = DialogProperties(dismissOnBackPress = !send.inProgress, dismissOnClickOutside = false),
        title = {
            Text(
                stringResource(
                    when (send.phase) {
                        SendPhase.UPLOADING -> R.string.send_uploading
                        SendPhase.STARTING -> R.string.send_starting
                        SendPhase.DONE -> R.string.send_done
                        SendPhase.FAILED -> R.string.send_failed
                    },
                ),
            )
        },
        text = {
            Column {
                when (send.phase) {
                    SendPhase.UPLOADING -> {
                        val fraction = if (send.total > 0) (send.sent.toFloat() / send.total).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.send_progress, Format.fileSize(send.sent), Format.fileSize(send.total)),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(send.fileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SendPhase.STARTING -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.send_starting_text), style = MaterialTheme.typography.bodyMedium)
                    }
                    SendPhase.DONE -> Text(stringResource(R.string.send_done_text), style = MaterialTheme.typography.bodyMedium)
                    SendPhase.FAILED -> {
                        Text(
                            stringResource(
                                when (send.problem) {
                                    SendProblem.ACCESS_CODE -> R.string.send_failed_access_code
                                    SendProblem.STORAGE -> R.string.send_failed_storage
                                    SendProblem.NOT_SIGNED -> R.string.send_failed_not_signed
                                    SendProblem.REFUSED -> R.string.send_failed_refused
                                    SendProblem.NO_ANSWER -> R.string.send_failed_no_answer
                                    SendProblem.CONNECTION, null -> R.string.send_failed_connection
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (send.detail.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(send.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (send.phase) {
                SendPhase.UPLOADING -> TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                SendPhase.STARTING -> {}
                SendPhase.DONE -> TextButton(onClick = onShowPrinter) { Text(stringResource(R.string.send_show_printer)) }
                SendPhase.FAILED -> TextButton(onClick = onClose) { Text(stringResource(R.string.action_ok)) }
            }
        },
        dismissButton = {
            if (send.phase == SendPhase.DONE) TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
        },
    )
}
