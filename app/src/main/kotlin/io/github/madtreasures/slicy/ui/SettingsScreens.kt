package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab as PageTab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.FilamentPreset
import io.github.madtreasures.slicy.engine.PrinterModel
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SettingsGroup
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.engine.SettingsPage
import kotlinx.coroutines.launch

/** Tabs of setting pages with their groups below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTabs(
    engine: EngineRepository,
    scope: String,
    pages: List<SettingsPage>,
    version: Int,
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable(scope) { mutableIntStateOf(0) }
    var titles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val coroutines = rememberMainScope()
    LaunchedEffect(pages) {
        onMain { titles = engine.localize((pages.map { it.title } + pages.flatMap { page -> page.groups.map { it.title } }).filter { it.isNotEmpty() }.distinct()) }
    }
    val selected = tab.coerceIn(0, pages.size - 1)
    Column(modifier) {
        PrimaryScrollableTabRow(
            selectedTabIndex = selected,
            edgePadding = 8.dp,
            containerColor = Color.Transparent,
            contentColor = SlicyColors.Cyan,
            divider = { Hairline() },
        ) {
            pages.forEachIndexed { index, page ->
                PageTab(
                    selected = index == selected,
                    onClick = { tab = index },
                    selectedContentColor = SlicyColors.Cyan,
                    unselectedContentColor = SlicyColors.TextSecondary,
                    text = { Text(titles[page.title] ?: page.title, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
                )
            }
        }
        key(selected) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                SettingsGroups(
                    engine = engine,
                    scope = scope,
                    groups = pages[selected].groups,
                    version = version,
                    titles = titles,
                    onRefused = { message -> coroutines.launch { snackbar.showSnackbar(message) } },
                )
            }
        }
    }
}

// --- process ------------------------------------------------------------------------------------

@Composable
fun ProcessScreen(state: EngineState, engine: EngineRepository, onBack: () -> Unit) {
    val catalog = state.catalog
    val snackbar = remember { SnackbarHostState() }
    var choosing by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val essentialsTitle = stringResource(R.string.process_essentials)
    val pages = remember(essentialsTitle) {
        listOf(SettingsPage(essentialsTitle, SettingsLayout.essentials)) + SettingsLayout.process
    }

    SubScreen(
        title = stringResource(R.string.process_title),
        onBack = onBack,
        snackbar = snackbar,
        scrollable = false,
        actions = {
            if (catalog.processModified) {
                TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.action_reset)) }
            }
        },
    ) {
        ValueRow(
            label = stringResource(R.string.process_profile),
            value = processSummary(catalog),
            chevron = true,
            onClick = { choosing = true },
        )
        Hairline()
        SettingsTabs(engine, EngineSession.SCOPE_PROCESS, pages, state.settingsVersion, snackbar, Modifier.weight(1f))
    }

    if (choosing) {
        ChoiceDialog(
            title = stringResource(R.string.process_profile),
            choices = catalog.processes.map { Choice(it.name, it.label, stringResource(R.string.process_layer_height, trimNumber(it.layerHeight))) },
            selected = catalog.process,
            // what choosing costs has to be seen before it is done
            warning = if (catalog.processModified) stringResource(R.string.process_change_warning) else "",
            onDismiss = { choosing = false },
            onSelect = { name ->
                choosing = false
                if (name != catalog.process) engine.selectProcess(name)
            },
        )
    }
    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_title),
            info = stringResource(R.string.reset_process_info),
            confirmLabel = stringResource(R.string.action_reset),
            onDismiss = { confirmReset = false },
            onConfirm = { engine.resetSettings(EngineSession.SCOPE_PROCESS) },
        )
    }
}

/** "0.2" for 0.2, "0.08" for 0.08: layer heights without rounding them away. */
private fun trimNumber(value: Double): String {
    val text = String.format(java.util.Locale.ROOT, "%.3f", value).trimEnd('0').trimEnd('.')
    return text.ifEmpty { "0" }
}

// --- printer, nozzles and plate -----------------------------------------------------------------

private fun PrintersState.matches(catalog: Catalog): Boolean =
    isOnline && (PrinterSync.profileModel(this, catalog)?.modelId ?: catalog.printerModelId) == catalog.printerModelId

@Composable
internal fun Catalog.nozzleLabel(index: Int): String = when {
    extruders.size == 1 -> stringResource(R.string.machine_nozzle)
    currentModel?.nozzleNames?.getOrNull(index - 1) == "main" -> stringResource(R.string.machine_main)
    currentModel?.nozzleNames?.getOrNull(index - 1) == "auxiliary" -> stringResource(R.string.machine_auxiliary)
    else -> nozzleName(index)
}

@Composable
private fun ModelPicker(catalog: Catalog, onDismiss: () -> Unit, onSelect: (PrinterModel) -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SubScreen(title = stringResource(R.string.machine_models), onBack = onDismiss, info = stringResource(R.string.machine_model_info)) {
            for ((series, models) in catalog.printerModels.groupBy { it.series }) {
                SectionTitle(stringResource(R.string.machine_series, series))
                Panel(Modifier.padding(horizontal = 16.dp)) {
                    models.forEachIndexed { index, model ->
                        if (index != 0) Hairline()
                        val bed = model.bed
                        val nozzles = when {
                            model.hasNozzleRack -> R.string.machine_rack
                            model.nozzleCount > 1 -> R.string.machine_dual
                            else -> R.string.machine_single
                        }
                        RadioRow(
                            selected = model.name == catalog.printerModel,
                            label = model.shortName,
                            detail = stringResource(
                                R.string.machine_volume, trimNumber(bed.width), trimNumber(bed.depth), trimNumber(bed.height),
                                stringResource(nozzles),
                            ),
                            onClick = { onSelect(model) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun MachineScreen(state: EngineState, printerState: PrintersState, engine: EngineRepository, onBack: () -> Unit) {
    val catalog = state.catalog
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    var choosingNozzle by remember(catalog.printer) { mutableIntStateOf(0) }
    var choosingCount by remember(catalog.printer) { mutableIntStateOf(0) }

    SubScreen(title = stringResource(R.string.machine_title), onBack = onBack) {
        val selected = catalog.currentModel
        if (selected != null) {
            ValueRow(
                label = stringResource(R.string.machine_model),
                value = selected.shortName,
                chevron = true,
                onClick = { choosingModel = true },
            )
            Hairline()
        }
        val setup = if (printerState.matches(catalog)) PrinterSync.nozzles(printerState.status, catalog) else null
        if (setup != null && setup.differs) {
            val text = setup.description.entries.map { (extruder, text) ->
                if (catalog.extruders.size > 1) "${catalog.nozzleLabel(extruder)}: $text" else text
            }.joinToString("\n")
            StatusLine(
                stringResource(R.string.machine_printer_differs),
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                StatusKind.WARNING,
                detail = text,
            ) {
                TextButton(onClick = { engine.applyPrinterSetup(setup.printerPreset, setup.nozzleTypes, null) }) {
                    Text(stringResource(R.string.action_take_over))
                }
            }
        }

        if (catalog.printers.size == 1) {
            ValueRow(
                label = stringResource(R.string.machine_nozzle_diameter),
                value = stringResource(R.string.machine_nozzle_size, catalog.printers.single().nozzle),
                info = stringResource(R.string.machine_nozzle_info),
            )
        } else {
            SectionTitle(stringResource(R.string.machine_nozzle_diameter), info = stringResource(R.string.machine_nozzle_info))
            for (printer in catalog.printers) {
                RadioRow(
                    selected = printer.name == catalog.printer,
                    label = stringResource(R.string.machine_nozzle_size, printer.nozzle),
                    onClick = {
                        if (printer.name != catalog.printer) {
                            if (selected == null) engine.selectPrinter(printer.name) else engine.selectPrinter(selected, printer.nozzle)
                        }
                    },
                )
            }
        }

        for (extruder in catalog.extruders.filter { it.nozzleSlots > 1 }) {
            ValueRow(
                label = stringResource(R.string.machine_hotends),
                value = stringResource(R.string.machine_hotends_count, extruder.nozzleCount, extruder.nozzleSlots),
                info = stringResource(R.string.machine_hotends_info),
                chevron = true,
                onClick = { choosingCount = extruder.index },
            )
        }

        if (catalog.extruders.any { it.nozzleTypes.size > 1 }) {
            SectionTitle(stringResource(R.string.machine_nozzle_kind))
            for (extruder in catalog.extruders) {
                ValueRow(
                    label = catalog.nozzleLabel(extruder.index),
                    value = extruder.nozzleType,
                    onClick = if (extruder.nozzleTypes.size > 1) ({ choosingNozzle = extruder.index }) else null,
                )
            }
        }

        SectionTitle(stringResource(R.string.machine_plate), info = stringResource(R.string.machine_plate_info))
        for (bed in catalog.bedTypes) {
            RadioRow(
                selected = bed.key == catalog.bedType,
                label = bedTypeLabel(bed.key, bed.label),
                onClick = { if (bed.key != catalog.bedType) engine.setBedType(bed.key) },
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    if (choosingModel) {
        ModelPicker(catalog, onDismiss = { choosingModel = false }) { model ->
            choosingModel = false
            if (model != catalog.currentModel) engine.selectPrinter(model)
        }
    }

    catalog.extruders.firstOrNull { it.index == choosingCount }?.let { extruder ->
        ChoiceDialog(
            title = stringResource(R.string.machine_hotends),
            choices = (1..extruder.nozzleSlots).map { Choice(it.toString(), it.toString()) },
            selected = extruder.nozzleCount.toString(),
            onDismiss = { choosingCount = 0 },
            onSelect = { count ->
                choosingCount = 0
                if (count.toInt() != extruder.nozzleCount) engine.setNozzleCount(extruder.index, count.toInt())
            },
        )
    }

    catalog.extruders.firstOrNull { it.index == choosingNozzle }?.let { extruder ->
        ChoiceDialog(
            title = catalog.nozzleLabel(extruder.index),
            choices = extruder.nozzleTypes.map { Choice(it, it) },
            selected = extruder.nozzleType,
            onDismiss = { choosingNozzle = 0 },
            onSelect = { type ->
                choosingNozzle = 0
                if (type != extruder.nozzleType) engine.setNozzleType(extruder.index, type)
            },
        )
    }
}

// --- filaments ----------------------------------------------------------------------------------

private val FILAMENT_COLORS = listOf(
    "#FFFFFF", "#F7E6DE", "#F4EE2A", "#FEC600", "#FF6A13", "#C12E1F", "#F55A74", "#EC008C",
    "#5E43B7", "#0A2989", "#0086D6", "#56B7E6", "#00B1B7", "#00AE42", "#164B35", "#BECF00",
    "#9D432C", "#E4BD68", "#A6A9AA", "#8E9089", "#545454", "#000000",
)

/**
 * Whether anything on the plates is printed with this filament (1-based): an object, one of its parts or height
 * ranges, or an area that is painted with it. Removing such a filament changes what is printed; one that nothing
 * uses takes nothing with it.
 */
internal fun Scene.usesFilament(filament: Int): Boolean =
    objects.any { obj -> obj.filament == filament || filament in obj.filaments || obj.parts.any { it.filament == filament } }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilamentsScreen(state: EngineState, printerState: PrintersState, engine: EngineRepository, onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val catalog = state.catalog
    val filaments = catalog.projectFilaments
    val choices = filaments.map { FilamentChoice(it.preset, it.color, it.extruder) }
    var editing by remember { mutableIntStateOf(-1) }
    var confirmSync by remember { mutableStateOf<List<FilamentChoice>?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    val dual = catalog.extruders.size > 1

    SubScreen(title = stringResource(R.string.filaments_title), onBack = onBack, info = stringResource(R.string.filaments_info)) {
        filaments.forEachIndexed { index, filament ->
            ValueRow(
                label = "${index + 1} · ${filament.label}",
                value = listOfNotNull(
                    filament.type.takeIf { it.isNotEmpty() },
                    if (dual) catalog.nozzleLabel(filament.extruder) else null,
                    if (filament.modified) stringResource(R.string.settings_modified) else null,
                ).joinToString(" · "),
                leading = { ColorDot(Format.parseColor(filament.color), size = 32.dp) },
                trailing = {
                    IconAction(SlicyIcons.Sliders, stringResource(R.string.filament_settings), onClick = { onOpen(Screen.FilamentSettings(index)) })
                },
                onClick = { editing = index },
            )
        }
        // on a narrow screen the second button goes below the first instead of breaking its label
        FlowRow(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PillButton(
                stringResource(R.string.filament_add),
                onClick = {
                    val template = choices.last()
                    val used = choices.map { it.color.uppercase() }.toSet()
                    val color = FILAMENT_COLORS.firstOrNull { it !in used } ?: "#FFFFFF"
                    engine.setFilaments(choices + template.copy(color = color))
                },
                style = PillStyle.SECONDARY,
                enabled = filaments.size < EngineRepository.MAX_FILAMENTS && filaments.isNotEmpty(),
                icon = SlicyIcons.Add,
            )
            if (filaments.size > 1) {
                TextButton(
                    onClick = {
                        // The engine takes the paint of the filament with it and moves its objects to filament 1,
                        // and nothing brings that back: ask first. An unused filament goes without a question.
                        if (state.scene.usesFilament(choices.size)) confirmRemove = true else engine.removeFilament(choices.size)
                    },
                ) { Text(stringResource(R.string.filament_remove_last), maxLines = 1) }
            }
        }

        if (printerState.matches(catalog)) {
            val fromPrinter = remember(printerState.status, catalog) { PrinterSync.filaments(printerState.status, catalog) }
            if (fromPrinter.isNotEmpty()) {
                Hairline(Modifier.padding(vertical = 8.dp))
                Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.filament_in_printer), style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (choice in fromPrinter.take(12)) ColorDot(Format.parseColor(choice.color), size = 18.dp)
                        }
                    }
                    PillButton(stringResource(R.string.action_take_over), onClick = { confirmSync = fromPrinter }, style = PillStyle.SECONDARY)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    choices.getOrNull(editing)?.let { current ->
        FilamentDialog(
            number = editing + 1,
            current = current,
            catalog = catalog,
            onDismiss = { editing = -1 },
            onConfirm = { changed ->
                val index = editing
                editing = -1
                if (changed != current) engine.setFilaments(choices.mapIndexed { i, choice -> if (i == index) changed else choice })
            },
        )
    }
    confirmSync?.let { list ->
        ConfirmDialog(
            title = stringResource(R.string.filament_sync_title),
            info = stringResource(R.string.filament_sync_info),
            confirmLabel = stringResource(R.string.action_take_over),
            onDismiss = { confirmSync = null },
            onConfirm = { engine.setFilaments(list) },
        )
    }
    if (confirmRemove && filaments.size > 1) {
        ConfirmDialog(
            title = stringResource(R.string.filament_remove_title, filaments.size),
            info = stringResource(R.string.filament_remove_info),
            subject = filaments.last().label,
            confirmLabel = stringResource(R.string.action_remove),
            onDismiss = { confirmRemove = false },
            onConfirm = { engine.removeFilament(choices.size) },
        )
    }
}

/** The name of a part of a dialog. */
@Composable
private fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = SlicyColors.TextSecondary, modifier = modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilamentDialog(number: Int, current: FilamentChoice, catalog: Catalog, onDismiss: () -> Unit, onConfirm: (FilamentChoice) -> Unit) {
    var preset by remember { mutableStateOf(current.preset) }
    var color by remember { mutableStateOf(current.color.uppercase()) }
    var hex by remember { mutableStateOf(current.color.uppercase().removePrefix("#")) }
    var extruder by remember { mutableIntStateOf(current.extruder) }
    var picking by remember { mutableStateOf(false) }
    val dual = catalog.extruders.size > 1

    SlicyDialog(
        title = stringResource(R.string.filament_number, number),
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = { onConfirm(FilamentChoice(preset, color, extruder)) }) { Text(stringResource(R.string.action_ok)) }
        },
    ) {
        Column {
            FieldLabel(stringResource(R.string.filament_material))
            Spacer(Modifier.height(6.dp))
            PillButton(
                catalog.filamentPreset(preset)?.label ?: preset,
                onClick = { picking = true },
                modifier = Modifier.fillMaxWidth(),
                style = PillStyle.SECONDARY,
            )
            Spacer(Modifier.height(14.dp))
            FieldLabel(stringResource(R.string.filament_color))
            FlowRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (candidate in FILAMENT_COLORS) {
                    // a screen reader names each colour by its code, as the field below it, and says which one is
                    // chosen. The dots keep their size and places: a touch beside one goes to the nearest.
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .selectable(selected = candidate == color, role = Role.RadioButton) {
                                color = candidate
                                hex = candidate.removePrefix("#")
                            }
                            .semantics { contentDescription = candidate },
                    ) {
                        ColorDot(Format.parseColor(candidate), size = 34.dp, selected = candidate == color)
                    }
                }
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                ColorDot(Format.parseColor(color), size = 34.dp)
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(
                    value = hex,
                    onValueChange = { input ->
                        val cleaned = input.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                        hex = cleaned
                        if (cleaned.length == 6) color = "#$cleaned"
                    },
                    label = { Text(stringResource(R.string.filament_color_code)) },
                    prefix = { Text("#") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
            }
            if (dual) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FieldLabel(stringResource(R.string.filament_nozzle))
                    InfoButton(stringResource(R.string.filament_nozzle), stringResource(R.string.filament_nozzle_info))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (e in catalog.extruders) {
                        Chip(catalog.nozzleLabel(e.index), onClick = { extruder = e.index }, selected = extruder == e.index)
                    }
                }
            }
        }
    }

    if (picking) {
        PresetPicker(
            presets = catalog.filaments,
            selected = preset,
            onDismiss = { picking = false },
            onSelect = {
                preset = it
                picking = false
            },
        )
    }
}

/** The filament profiles of the engine with a search field. */
@Composable
private fun PresetPicker(presets: List<FilamentPreset>, selected: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = remember(query, presets) {
        val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        presets.filter { preset ->
            val text = "${preset.label} ${preset.type} ${preset.vendor}".lowercase()
            words.all { it in text }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(SlicyColors.Background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(top = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                IconAction(SlicyIcons.Back, stringResource(R.string.action_back), onDismiss)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.filament_search)) },
                    leadingIcon = {
                        Icon(SlicyIcons.Search, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(20.dp))
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.name }) { preset ->
                    RadioRow(
                        selected = preset.name == selected,
                        label = preset.label,
                        detail = listOfNotNull(
                            preset.type.takeIf { it.isNotEmpty() },
                            preset.vendor.takeIf { it.isNotEmpty() },
                            if (preset.tempMax > 0) "${preset.tempMin}–${preset.tempMax} °C" else null,
                        ).joinToString(" · "),
                        onClick = { onSelect(preset.name) },
                    )
                }
            }
        }
    }
}

@Composable
fun FilamentSettingsScreen(state: EngineState, engine: EngineRepository, index: Int, onBack: () -> Unit) {
    val catalog = state.catalog
    val filament = catalog.projectFilaments.getOrNull(index)
    val snackbar = remember { SnackbarHostState() }
    var confirmReset by remember { mutableStateOf(false) }
    // the bed temperature of the plate in use belongs to the first page
    val pages = remember(catalog.bedType) {
        val bedKeys = SettingsLayout.bedTemperatureKeys(catalog.bedType)
        SettingsLayout.filament.mapIndexed { i, page ->
            if (i == 0 && bedKeys.isNotEmpty()) {
                SettingsPage(page.title, page.groups + SettingsGroup(SettingsLayout.BED_TEMPERATURE_TITLE, bedKeys))
            } else {
                page
            }
        }
    }

    SubScreen(
        title = filament?.let { "${index + 1} · ${it.label}" } ?: stringResource(R.string.filaments_title),
        onBack = onBack,
        snackbar = snackbar,
        scrollable = false,
        actions = {
            if (filament?.modified == true) {
                TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.action_reset)) }
            }
        },
    ) {
        if (filament == null) {
            // the filament was removed meanwhile
            LaunchedEffect(Unit) { onBack() }
        } else {
            SettingsTabs(engine, EngineSession.filamentScope(index), pages, state.settingsVersion, snackbar, Modifier.weight(1f))
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_title),
            info = stringResource(R.string.reset_filament_info),
            confirmLabel = stringResource(R.string.action_reset),
            onDismiss = { confirmReset = false },
            onConfirm = { engine.resetSettings(EngineSession.filamentScope(index)) },
        )
    }
}
