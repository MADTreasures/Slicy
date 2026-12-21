package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.RackConfirmation
import io.github.madtreasures.slicy.core.RackRequest
import io.github.madtreasures.slicy.core.SendPhase
import io.github.madtreasures.slicy.core.SendProblem
import io.github.madtreasures.slicy.core.SendRules
import io.github.madtreasures.slicy.core.SendState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.printerlink.Calibration
import io.github.madtreasures.slicy.printerlink.CalibrationChoice
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.JobFilament
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NozzleMappingResult
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState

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
        val available = SendRules.trays(status, filament.nozzleId).filter { it.loaded || it.isExternal }
        val own = chosen[filament.index]?.takeIf { source -> available.any { it.amsId == source.amsId && it.slotId == source.slotId } }
        val source = own ?: suggested[filament.index] ?: available
            .filter { it.loaded && PrintJob.sameMaterial(it.type, filament.type) }
            .minByOrNull { PrintJob.colorDistance(it.color, filament.color) }
            ?.let { FilamentSource(it.amsId, it.slotId) } ?: continue
        result[filament.index] = source
    }
    return result
}

/** What a calibration before the print is for, and what leaving it to the printer means. */
@Composable
private fun calibrationInfo(option: String, choices: List<String>): String {
    val what = stringResource(
        when (option) {
            OPTION_BED_LEVELING -> R.string.send_bed_leveling_info
            OPTION_FLOW -> R.string.send_flow_calibration_info
            else -> R.string.send_nozzle_offset_info
        },
    )
    if ("auto" !in choices) return what
    return what + "\n\n" + stringResource(R.string.option_auto) + ": " + stringResource(R.string.option_auto_info)
}

private val sourceSaver = Saver<Map<Int, FilamentSource>, IntArray>(
    save = { sources -> sources.flatMap { (id, source) -> listOf(id, source.amsId, source.slotId) }.toIntArray() },
    restore = { values -> values.toList().chunked(3).associate { it[0] to FilamentSource(it[1], it[2]) } },
)

/** Keep the plate selection local. Sending another plate does not change the editor or preview. */
@Composable
private fun PlateChoices(state: EngineState, selected: Int?, onSelect: (Int) -> Unit) {
    SectionTitle(stringResource(R.string.send_plates), info = stringResource(R.string.send_plates_info))
    for (plate in state.scene.plates) {
        val enabled = SendJob.selectable(state, plate.index)
        val unsliced = state.slices[plate.index] == null && plate.sliceError == null
        val label = stringResource(R.string.plate_number, plate.index + 1)
        val reason = when {
            enabled -> ""
            unsliced -> stringResource(R.string.send_unsliced)
            else -> stringResource(R.string.send_unprintable)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                RadioRow(
                    selected = selected == plate.index,
                    label = label,
                    detail = listOf(plate.name, reason).filter { it.isNotBlank() }.joinToString(" · "),
                    enabled = enabled,
                ) { onSelect(plate.index) }
            }
            if (!enabled) {
                InfoButton(label, stringResource(if (unsliced) R.string.send_unsliced_info else R.string.send_unprintable_info))
            }
        }
    }
}

/** A changed request gets fresh state immediately, even before the old coroutine exits. */
@Composable
private fun confirmRack(request: RackRequest, printers: PrinterRepository, jobKey: Any): RackConfirmation? {
    var attempt by remember(request, jobKey) { mutableIntStateOf(0) }
    var answer by remember(request, jobKey, attempt) { mutableStateOf<RackConfirmation?>(null) }
    LaunchedEffect(request, jobKey, attempt) {
        answer = printers.requestNozzleMapping(request)
    }
    val confirmation = answer
    if (confirmation?.approved() == true) return confirmation
    val waiting = confirmation == null
    val problem = when (val result = confirmation?.result) {
        is NozzleMappingResult.Failed -> result.answer.reason.ifBlank { result.answer.errnoName?.name.orEmpty() }
        NozzleMappingResult.NotSigned -> stringResource(R.string.printer_not_developer_mode_info)
        else -> ""
    }
    val info = stringResource(if (waiting) R.string.send_mapping_wait_info else R.string.send_mapping_failed_info)
    StatusLine(
        stringResource(if (waiting) R.string.send_mapping_wait else R.string.send_mapping_failed),
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        if (waiting) StatusKind.NOTE else StatusKind.ERROR,
        info = if (problem.isBlank()) info else info + "\n\n" + problem,
    )
    TextButton(modifier = Modifier.padding(horizontal = 12.dp), onClick = { attempt++ }) {
        Text(stringResource(R.string.send_mapping_retry))
    }
    return null
}

/**
 * A job of the history sent once more, with the print file that was kept of it.
 *
 * @param entry the job; null if it was removed meanwhile
 */
@Composable
fun SendAgainScreen(
    entry: JobEntry?,
    printerState: PrintersState,
    printers: PrinterRepository,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
    onShowPrinter: () -> Unit,
    profileSwitch: @Composable () -> Unit = {},
) {
    SendScreen(
        job = remember(entry) { entry?.let { SendJob.again(it) } },
        // the settings of the plate on the screen are not those of the job
        catalog = null,
        printerState = printerState,
        printers = printers,
        prefs = prefs,
        onBack = onBack,
        onOpen = onOpen,
        onShowPrinter = onShowPrinter,
        nothing = stringResource(R.string.job_no_print_file),
        profileSwitch = profileSwitch,
    )
}

/**
 * The last step: which printer, which spools, and off it goes.
 *
 * @param job what is sent; null if there is nothing
 * @param catalog the settings of the plate on the screen, to compare them with the printer's
 * @param nothing what the page says when there is nothing to send
 * @param onShowPrinter leads to the printer's page after the print has started
 */
@Composable
fun SendScreen(
    job: SendJob?,
    catalog: Catalog?,
    printerState: PrintersState,
    printers: PrinterRepository,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
    onShowPrinter: () -> Unit,
    nothing: String = stringResource(R.string.send_nothing),
    profileSwitch: @Composable () -> Unit = {},
    engineState: EngineState? = null,
) {
    val multiple = engineState?.takeIf { it.scene.plates.size > 1 }
    var preferred by rememberSaveable(multiple?.scene?.currentPlate, multiple?.slices?.values?.firstOrNull()?.serial) {
        mutableIntStateOf(multiple?.scene?.currentPlate ?: 0)
    }
    val selected = multiple?.let { SendJob.selectedPlate(it, preferred) }
    val selectedJob = if (multiple == null) job else remember(multiple, selected) {
        selected?.let { SendJob.of(multiple, it) }
    }
    val printer = printerState.active
    val status = SendRules.forMapping(printerState.status)
    val capabilities = SendRules.capabilities(printerState)
    val dual = capabilities.isDualNozzle
    val storage = stringResource(R.string.send_storage_info, storageName(capabilities.storage))
    val jobFilaments = remember(selectedJob, dual) { selectedJob?.let { SendRules.filaments(it.details.estimate, dual) }.orEmpty() }
    val calibrations = buildMap {
        put(OPTION_BED_LEVELING, capabilities.bedLeveling)
        put(OPTION_FLOW, capabilities.flowCalibration)
        if (capabilities.nozzleOffsetCalibration) put(OPTION_NOZZLE_OFFSET, CalibrationChoice.ON_OFF_AUTO)
    }.mapValues { SendRules.calibrationChoices(it.value) }.filterValues { it.isNotEmpty() }

    var chosen by rememberSaveable(selectedJob?.key, printerState.activeId, stateSaver = sourceSaver) {
        mutableStateOf<Map<Int, FilamentSource>>(emptyMap())
    }
    var choosingFor by remember(selectedJob?.key, printerState.activeId) { mutableIntStateOf(-1) }
    var choosingOption by remember(printerState.activeId, calibrations) { mutableStateOf<String?>(null) }
    var bedLeveling by remember { mutableStateOf(prefs.sendOption(OPTION_BED_LEVELING, "auto")) }
    var flow by remember { mutableStateOf(prefs.sendOption(OPTION_FLOW, "auto")) }
    var nozzleOffset by remember { mutableStateOf(prefs.sendOption(OPTION_NOZZLE_OFFSET, "auto")) }
    var timelapse by remember { mutableStateOf(prefs.sendOption(OPTION_TIMELAPSE, "off") == "on") }

    SubScreen(title = stringResource(R.string.send_title), onBack = onBack) {
        val lineModifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        if (multiple != null) PlateChoices(multiple, selected) { preferred = it }
        if (selectedJob == null) {
            if (multiple == null) StatusLine(nothing, lineModifier)
            return@SubScreen
        }
        ValueRow(
            label = selectedJob.fileName,
            value = listOf(Format.duration(selectedJob.timeSeconds), Format.grams(selectedJob.weightGrams), Format.fileSize(selectedJob.size)).joinToString(" · "),
            leading = { Icon(SlicyIcons.Document, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(28.dp)) },
        )

        // --- the printer ---
        SectionTitle(stringResource(R.string.printer_title))
        if (printer == null) {
            StatusLine(stringResource(R.string.printer_none), lineModifier, info = stringResource(R.string.printer_none_info)) {
                TextButton(onClick = { onOpen(Screen.PrinterForm(null)) }) { Text(stringResource(R.string.printer_add)) }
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
            leading = { Icon(SlicyIcons.Printer, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(28.dp)) },
            chevron = true,
            onClick = { onOpen(Screen.PrinterSettings) },
        )

        profileSwitch()

        val sources = if (printerState.isOnline) effectiveSources(jobFilaments, status, chosen) else emptyMap()
        val options = PrintOptions(calibration(bedLeveling), calibration(flow), calibration(nozzleOffset), timelapse)
        val needsRack = SendRules.requiresMapping(capabilities)
        val request = if (printerState.isOnline && needsRack) {
            RackRequest.of(printerState.connectionId, status, selectedJob.plate, selectedJob.details.estimate, sources, options)
        } else null

        // --- what stands in the way ---
        val blockers = ArrayList<Issue>()
        val warnings = ArrayList<Issue>()
        if (!selectedJob.printable) blockers.add(Issue(stringResource(R.string.preview_not_printable)))
        if (!printerState.isOnline) {
            blockers.add(Issue(stringResource(R.string.send_offline), stringResource(R.string.send_offline_info)))
        } else {
            if (!status.isReadyForJob && !status.isPrinting) blockers.add(Issue(stringResource(R.string.state_unknown)))
            if (status.acceptsLanCommands == false) {
                blockers.add(Issue(stringResource(R.string.printer_not_developer_mode), stringResource(R.string.printer_not_developer_mode_info)))
            }
            when (status.storage) {
                StorageState.NONE -> blockers.add(Issue(stringResource(R.string.printer_no_storage), stringResource(R.string.printer_no_storage_info) + "\n\n" + storage))
                StorageState.ABNORMAL, StorageState.READ_ONLY ->
                    blockers.add(Issue(stringResource(R.string.printer_bad_storage), stringResource(R.string.printer_bad_storage_info) + "\n\n" + storage))
                else -> {}
            }
            if (status.isPrinting) blockers.add(Issue(stringResource(R.string.send_printer_busy), stringResource(R.string.send_printer_busy_info)))
            val estimate = selectedJob.details.estimate
            if (!capabilities.model.known) {
                blockers.add(Issue(stringResource(R.string.send_unknown_model), stringResource(R.string.send_unknown_model_info)))
            } else if (!SendRules.modelFits(estimate, capabilities.model.code)) {
                val target = estimate.printerModelName.removePrefix("Bambu Lab ").ifBlank { modelName(SendRules.modelCode(estimate)) }
                val actual = if (printer.model.isBlank()) status.productName.ifBlank { capabilities.model.name } else capabilities.model.shortName
                blockers.add(Issue(stringResource(R.string.send_other_model, target, actual)))
            }
            val missingSpool = jobFilaments.any { it.index !in sources }
            val missingRackData = !capabilities.needsNozzleMapping || estimate.nozzleGrouping == null
            if (needsRack && request == null && (!missingSpool || missingRackData)) {
                blockers.add(Issue(stringResource(R.string.send_rack_blocked), stringResource(R.string.send_rack_blocked_info)))
            }
            val wrongSize = SendRules.diameterMismatch(estimate, status)
            if (wrongSize != null) {
                blockers.add(
                    Issue(
                        stringResource(R.string.send_nozzle_size, trimDiameter(selectedJob.nozzleDiameter), trimDiameter(wrongSize)),
                        stringResource(R.string.send_nozzle_size_info),
                    ),
                )
            } else if (catalog != null && selectedJob.fromPlate) {
                // the settings of the plate on the screen; a job of the history was made with settings that are not known anymore
                val setup = PrinterSync.nozzles(status, catalog)
                if (setup != null && setup.differs) {
                    val text = setup.description.entries.map { (extruder, text) -> if (dual) "${nozzleName(extruder)}: $text" else text }.joinToString(", ")
                    warnings.add(Issue(stringResource(R.string.machine_printer_differs), stringResource(R.string.send_nozzle_differs_info), text))
                }
            }
            if (missingSpool) {
                blockers.add(Issue(stringResource(R.string.send_filament_missing), stringResource(R.string.send_filament_missing_info)))
            }
        }
        for (issue in blockers) StatusLine(issue.line, lineModifier, StatusKind.ERROR, info = issue.info, detail = issue.detail)
        for (issue in warnings) StatusLine(issue.line, lineModifier, StatusKind.WARNING, info = issue.info, detail = issue.detail)

        val rack = if (request != null && blockers.isEmpty()) confirmRack(request, printers, selectedJob.key) else null

        // --- which spool for which filament ---
        if (printerState.isOnline && jobFilaments.isNotEmpty()) {
            SectionTitle(stringResource(R.string.send_filaments), info = stringResource(R.string.send_filaments_info))
            for (filament in selectedJob.filaments) {
                if (jobFilaments.none { it.index == filament.index }) continue
                FilamentRow(filament, sources[filament.index], status, dual, onClick = { choosingFor = filament.index })
            }
        }

        // --- before the print ---
        SectionTitle(stringResource(R.string.send_options))
        for ((option, choices) in calibrations) {
            val saved = when (option) {
                OPTION_BED_LEVELING -> bedLeveling
                OPTION_FLOW -> flow
                else -> nozzleOffset
            }
            ValueRow(
                calibrationTitle(option),
                calibrationLabel(saved.takeIf { it in choices } ?: choices.first()),
                info = calibrationInfo(option, choices),
                onClick = { choosingOption = option },
            )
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
        // what the slicer says about a timelapse concerns only a print that is filmed: it stands here, not with the result
        if (timelapse && selectedJob.fromPlate) {
            for (warning in engineState?.timelapseWarnings(selectedJob.plate - 1).orEmpty()) {
                MessageLine(warning, StatusKind.WARNING, stringResource(R.string.message_warning), lineModifier)
            }
        }

        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 16.dp, bottom = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(
                stringResource(R.string.send_start),
                enabled = blockers.isEmpty() && (!needsRack || rack != null) && printerState.send?.inProgress != true,
                onClick = {
                    printers.send(
                        file = selectedJob.file,
                        jobName = selectedJob.jobName,
                        filamentCount = selectedJob.filamentCount,
                        sources = sources,
                        options = options,
                        rack = rack,
                        plate = selectedJob.plate,
                        details = selectedJob.details,
                        confirmedStatus = status,
                    )
                },
                modifier = Modifier.weight(1f),
                large = true,
            )
            // what sending does, and what to make sure of before
            InfoButton(stringResource(R.string.send_start), stringResource(R.string.send_info) + "\n\n" + storage)
        }
    }

    // choosing a spool
    val filament = jobFilaments.firstOrNull { it.index == choosingFor }
    if (filament != null && printerState.isOnline) {
        val trays = SendRules.trays(status, filament.nozzleId).filter { it.loaded || it.isExternal }
        val current = effectiveSources(jobFilaments, status, chosen)[filament.index]
        ChoiceDialog(
            title = stringResource(R.string.send_choose_spool, filament.index + 1, filament.type),
            choices = trays.map { tray ->
                Choice(
                    key = "${tray.amsId}:${tray.slotId}",
                    label = trayName(tray.amsId, tray.slotId, dual, status),
                    detail = trayContent(tray),
                    color = if (tray.loaded) Format.parseColor(tray.color) else null,
                )
            },
            selected = current?.let { "${it.amsId}:${it.slotId}" },
            warning = if (trays.isEmpty()) stringResource(R.string.send_no_spools) else "",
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
        val choices = calibrations.getValue(option)
        ChoiceDialog(
            title = calibrationTitle(option),
            choices = choices.map { Choice(it, calibrationLabel(it)) },
            selected = current.takeIf { it in choices } ?: choices.first(),
            info = calibrationInfo(option, choices),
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
            storage = storage,
            onCancel = { printers.cancelSend() },
            onClose = {
                val done = send.phase == SendPhase.DONE
                printers.clearSend()
                if (done) onBack()
            },
            onShowPrinter = {
                printers.clearSend()
                onShowPrinter()
            },
        )
    }
}

@Composable
private fun calibrationTitle(option: String): String = stringResource(
    when (option) {
        OPTION_BED_LEVELING -> R.string.send_bed_leveling
        OPTION_FLOW -> R.string.send_flow_calibration
        else -> R.string.send_nozzle_offset
    },
)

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
            stringResource(R.string.send_spool_from, trayName(source.amsId, source.slotId, dual, status), trayContent(tray))
        },
        leading = { ColorDot(Format.parseColor(filament.color), size = 32.dp) },
        trailing = { if (tray != null && tray.loaded) ColorDot(Format.parseColor(tray.color), size = 24.dp) },
        chevron = true,
        onClick = onClick,
    )
    if (tray != null) {
        val text = when {
            !tray.loaded -> stringResource(R.string.send_spool_unknown)
            !PrintJob.sameMaterial(tray.type, filament.type) -> stringResource(R.string.send_spool_other_material, tray.type, filament.type)
            else -> null
        }
        if (text != null) StatusLine(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), StatusKind.WARNING)
    }
}

/** Why sending did not work, in one line, and what to do about it. */
@Composable
private fun sendProblem(problem: SendProblem?, storage: String): Issue = when (problem) {
    SendProblem.ACCESS_CODE -> Issue(stringResource(R.string.send_failed_access_code), stringResource(R.string.send_failed_access_code_info))
    SendProblem.STORAGE -> Issue(stringResource(R.string.send_failed_storage), stringResource(R.string.send_failed_storage_info) + "\n\n" + storage)
    SendProblem.NOT_SIGNED -> Issue(stringResource(R.string.send_failed_not_signed), stringResource(R.string.send_failed_not_signed_info) + "\n\n" + storage)
    SendProblem.REFUSED -> Issue(stringResource(R.string.send_failed_refused))
    SendProblem.NO_ANSWER -> Issue(stringResource(R.string.send_failed_no_answer), stringResource(R.string.send_failed_no_answer_info) + "\n\n" + storage)
    SendProblem.SETUP_CHANGED -> Issue(stringResource(R.string.send_setup_changed), stringResource(R.string.send_setup_changed_info))
    SendProblem.CONNECTION, null -> Issue(stringResource(R.string.send_failed_connection), stringResource(R.string.send_failed_connection_info))
}

@Composable
private fun SendDialog(send: SendState, storage: String, onCancel: () -> Unit, onClose: () -> Unit, onShowPrinter: () -> Unit) {
    SlicyDialog(
        title = stringResource(
            when (send.phase) {
                SendPhase.UPLOADING -> R.string.send_uploading
                SendPhase.STARTING -> R.string.send_starting
                SendPhase.DONE -> R.string.send_done
                SendPhase.FAILED -> R.string.send_failed
            },
        ),
        // what the printer does next
        info = if (send.phase == SendPhase.DONE) stringResource(R.string.send_done_info) else "",
        onDismiss = { if (!send.inProgress) onClose() },
        backCloses = !send.inProgress,
        outsideCloses = false,
        buttons = {
            when (send.phase) {
                SendPhase.UPLOADING -> TextButton(onClick = onCancel, enabled = !send.cancelling) { Text(stringResource(R.string.action_cancel)) }
                SendPhase.STARTING -> {}
                SendPhase.DONE -> {
                    TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
                    TextButton(onClick = onShowPrinter) { Text(stringResource(R.string.send_show_printer)) }
                }
                SendPhase.FAILED -> TextButton(onClick = onClose) { Text(stringResource(R.string.action_ok)) }
            }
        },
    ) {
        when (send.phase) {
            SendPhase.UPLOADING -> {
                val fraction = if (send.total > 0) (send.sent.toFloat() / send.total).coerceIn(0f, 1f) else 0f
                SegmentedProgress(fraction)
                Spacer(Modifier.height(12.dp))
                Text(
                    // the printer may still be confirming what it received: the cancel waits for that
                    if (send.cancelling) {
                        stringResource(R.string.busy_cancelling)
                    } else {
                        stringResource(R.string.send_progress, Format.fileSize(send.sent), Format.fileSize(send.total))
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TABULAR_NUMBERS),
                    color = SlicyColors.Text,
                )
                FileName(send.fileName)
            }
            SendPhase.STARTING -> {
                SegmentedProgress(null)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.send_starting_text), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text)
            }
            SendPhase.DONE -> FileName(send.fileName)
            SendPhase.FAILED -> {
                val issue = sendProblem(send.problem, storage)
                // what the printer or the system said stays readable below the line, however long it is
                StatusLine(issue.line, kind = StatusKind.ERROR, info = issue.info, detail = send.detail.trim())
            }
        }
    }
}

@Composable
private fun FileName(name: String) {
    Text(name, style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
}
