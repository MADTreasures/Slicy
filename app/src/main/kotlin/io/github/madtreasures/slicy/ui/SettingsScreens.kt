package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
    val coroutines = rememberCoroutineScope()
    LaunchedEffect(pages) {
        titles = engine.localize((pages.map { it.title } + pages.flatMap { page -> page.groups.map { it.title } }).filter { it.isNotEmpty() }.distinct())
    }
    val selected = tab.coerceIn(0, pages.size - 1)
    Column(modifier) {
        PrimaryScrollableTabRow(selectedTabIndex = selected, edgePadding = 8.dp) {
            pages.forEachIndexed { index, page ->
                Tab(
                    selected = index == selected,
                    onClick = { tab = index },
                    text = { Text(titles[page.title] ?: page.title, maxLines = 1) },
                )
            }
        }
        key(selected) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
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
            value = (catalog.currentProcess?.label ?: catalog.process) +
                if (catalog.processModified) " · " + stringResource(R.string.settings_modified) else "",
            onClick = { choosing = true },
        )
        HorizontalDivider()
        SettingsTabs(engine, EngineSession.SCOPE_PROCESS, pages, state.settingsVersion, snackbar, Modifier.weight(1f))
    }

    if (choosing) {
        ChoiceDialog(
            title = stringResource(R.string.process_profile),
            choices = catalog.processes.map { Choice(it.name, it.label, stringResource(R.string.process_layer_height, trimNumber(it.layerHeight))) },
            selected = catalog.process,
            explanation = if (catalog.processModified) stringResource(R.string.process_change_warning) else "",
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
            text = stringResource(R.string.reset_process_text),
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

// --- nozzles and plate --------------------------------------------------------------------------

@Composable
fun MachineScreen(state: EngineState, printerState: PrintersState, engine: EngineRepository, onBack: () -> Unit) {
    val catalog = state.catalog
    var choosingNozzle by remember { mutableIntStateOf(0) }

    SubScreen(title = stringResource(R.string.machine_title), onBack = onBack) {
        val setup = if (printerState.isOnline) PrinterSync.nozzles(printerState.status, catalog) else null
        if (setup != null && setup.differs) {
            val text = setup.description.entries.map { (extruder, text) ->
                if (catalog.extruders.size > 1) "${nozzleName(extruder)}: $text" else text
            }.joinToString("\n")
            Hint(
                stringResource(R.string.machine_printer_differs, text),
                Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                HintKind.WARNING,
            ) {
                TextButton(onClick = { engine.applyPrinterSetup(setup.printerPreset, setup.nozzleTypes, null) }) {
                    Text(stringResource(R.string.action_take_over))
                }
            }
        }

        SectionTitle(stringResource(R.string.machine_nozzle_diameter))
        for (printer in catalog.printers) {
            RadioRow(
                selected = printer.name == catalog.printer,
                label = stringResource(R.string.machine_nozzle_size, printer.nozzle),
                onClick = { if (printer.name != catalog.printer) engine.selectPrinter(printer.name) },
            )
        }
        Text(
            stringResource(R.string.machine_nozzle_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (catalog.extruders.any { it.nozzleTypes.size > 1 }) {
            SectionTitle(stringResource(R.string.machine_nozzle_kind))
            for (extruder in catalog.extruders) {
                ValueRow(
                    label = if (catalog.extruders.size > 1) nozzleName(extruder.index) else stringResource(R.string.machine_nozzle),
                    value = extruder.nozzleType,
                    onClick = if (extruder.nozzleTypes.size > 1) ({ choosingNozzle = extruder.index }) else null,
                )
            }
        }

        SectionTitle(stringResource(R.string.machine_plate))
        for (bed in catalog.bedTypes) {
            RadioRow(
                selected = bed.key == catalog.bedType,
                label = bedTypeLabel(bed.key, bed.label),
                onClick = { if (bed.key != catalog.bedType) engine.setBedType(bed.key) },
            )
        }
        Text(
            stringResource(R.string.machine_plate_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .navigationBarsPadding(),
        )
        Spacer(Modifier.height(24.dp))
    }

    catalog.extruders.firstOrNull { it.index == choosingNozzle }?.let { extruder ->
        ChoiceDialog(
            title = if (catalog.extruders.size > 1) nozzleName(extruder.index) else stringResource(R.string.machine_nozzle),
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

@Composable
fun RadioRow(selected: Boolean, label: String, modifier: Modifier = Modifier, detail: String = "", enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// --- filaments ----------------------------------------------------------------------------------

private val FILAMENT_COLORS = listOf(
    "#FFFFFF", "#F7E6DE", "#F4EE2A", "#FEC600", "#FF6A13", "#C12E1F", "#F55A74", "#EC008C",
    "#5E43B7", "#0A2989", "#0086D6", "#56B7E6", "#00B1B7", "#00AE42", "#164B35", "#BECF00",
    "#9D432C", "#E4BD68", "#A6A9AA", "#8E9089", "#545454", "#000000",
)

@Composable
fun FilamentsScreen(state: EngineState, printerState: PrintersState, engine: EngineRepository, onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val catalog = state.catalog
    val filaments = catalog.projectFilaments
    val choices = filaments.map { FilamentChoice(it.preset, it.color, it.extruder) }
    var editing by remember { mutableIntStateOf(-1) }
    var confirmSync by remember { mutableStateOf<List<FilamentChoice>?>(null) }
    val dual = catalog.extruders.size > 1

    SubScreen(title = stringResource(R.string.filaments_title), onBack = onBack) {
        Text(
            stringResource(R.string.filaments_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        filaments.forEachIndexed { index, filament ->
            ValueRow(
                label = "${index + 1} · ${filament.label}",
                value = listOfNotNull(
                    filament.type.takeIf { it.isNotEmpty() },
                    if (dual) nozzleName(filament.extruder) else null,
                    if (filament.modified) stringResource(R.string.settings_modified) else null,
                ).joinToString(" · "),
                leading = { ColorDot(Format.parseColor(filament.color), size = 32.dp) },
                trailing = {
                    IconButton(onClick = { onOpen(Screen.FilamentSettings(index)) }) {
                        Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.filament_settings))
                    }
                },
                onClick = { editing = index },
            )
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                enabled = filaments.size < EngineRepository.MAX_FILAMENTS && filaments.isNotEmpty(),
                onClick = {
                    val template = choices.last()
                    val used = choices.map { it.color.uppercase() }.toSet()
                    val color = FILAMENT_COLORS.firstOrNull { it !in used } ?: "#FFFFFF"
                    engine.setFilaments(choices + template.copy(color = color))
                },
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.filament_add))
            }
            if (filaments.size > 1) {
                TextButton(onClick = { engine.setFilaments(choices.dropLast(1)) }) { Text(stringResource(R.string.filament_remove_last)) }
            }
        }

        if (printerState.isOnline) {
            val fromPrinter = remember(printerState.status, catalog) { PrinterSync.filaments(printerState.status, catalog) }
            if (fromPrinter.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.filament_in_printer), style = MaterialTheme.typography.bodyLarge)
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (choice in fromPrinter.take(12)) ColorDot(Format.parseColor(choice.color), size = 18.dp)
                        }
                    }
                    OutlinedButton(onClick = { confirmSync = fromPrinter }) { Text(stringResource(R.string.action_take_over)) }
                }
            }
        }
        Spacer(
            Modifier
                .height(24.dp)
                .navigationBarsPadding(),
        )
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
            text = stringResource(R.string.filament_sync_text),
            confirmLabel = stringResource(R.string.action_take_over),
            onDismiss = { confirmSync = null },
            onConfirm = { engine.setFilaments(list) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilamentDialog(number: Int, current: FilamentChoice, catalog: Catalog, onDismiss: () -> Unit, onConfirm: (FilamentChoice) -> Unit) {
    var preset by remember { mutableStateOf(current.preset) }
    var color by remember { mutableStateOf(current.color.uppercase()) }
    var hex by remember { mutableStateOf(current.color.uppercase().removePrefix("#")) }
    var extruder by remember { mutableIntStateOf(current.extruder) }
    var picking by remember { mutableStateOf(false) }
    val dual = catalog.extruders.size > 1

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filament_number, number)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.filament_material), style = MaterialTheme.typography.labelLarge)
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(catalog.filamentPreset(preset)?.label ?: preset, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.filament_color), style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (candidate in FILAMENT_COLORS) {
                        Box(
                            Modifier.clickable {
                                color = candidate
                                hex = candidate.removePrefix("#")
                            },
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
                        modifier = Modifier.weight(1f),
                    )
                }
                if (dual) {
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.filament_nozzle), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (e in catalog.extruders) {
                            FilterChip(selected = extruder == e.index, onClick = { extruder = e.index }, label = { Text(nozzleName(e.index)) })
                        }
                    }
                    Text(
                        stringResource(R.string.filament_nozzle_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(FilamentChoice(preset, color, extruder)) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )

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
@OptIn(ExperimentalMaterial3Api::class)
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
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(top = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.filament_search)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    )
                }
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
            text = stringResource(R.string.reset_filament_text),
            confirmLabel = stringResource(R.string.action_reset),
            onDismiss = { confirmReset = false },
            onConfirm = { engine.resetSettings(EngineSession.filamentScope(index)) },
        )
    }
}
