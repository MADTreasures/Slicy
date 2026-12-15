package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.ProjectFilament
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.gl.Palette
import io.github.madtreasures.slicy.gl.PlateView
import io.github.madtreasures.slicy.gl.RenderInput
import kotlin.math.roundToInt

/** Lets the screen around the 3D view talk to it. */
private class PlateHandle {
    var view: PlateView? = null
}

@Composable
private fun PlateCanvas(
    input: RenderInput,
    memory: CameraMemory,
    handle: PlateHandle,
    onSelect: (Int, Int) -> Unit,
    onMove: (Int, Int, Double, Double) -> Unit,
    onFailure: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    AndroidView(
        modifier = modifier,
        factory = { context -> PlateView(context, memory).also { handle.view = it } },
        update = { view ->
            view.onSelect = onSelect
            view.onMove = onMove
            view.onFailure = onFailure
            view.setInput(input)
        },
        onRelease = { view -> if (handle.view === view) handle.view = null },
    )
    DisposableEffect(lifecycle, handle) {
        // the view's drawing thread rests while the app is not on screen
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> handle.view?.onResume()
                Lifecycle.Event.ON_PAUSE -> handle.view?.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: EngineState,
    printerState: PrintersState,
    engine: EngineRepository,
    showPreview: Boolean,
    onShowPreview: () -> Unit,
    onClosePreview: () -> Unit,
    onAddFiles: () -> Unit,
    onSave: () -> Unit,
    onOpen: (Screen) -> Unit,
) {
    val outcome = state.slice.takeIf { showPreview }
    val dark = isSystemInDarkTheme()
    val memory = remember { CameraMemory() }
    val handle = remember { PlateHandle() }
    var glFailure by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val layerCount = outcome?.toolpaths?.layerCount ?: 0
    var layers by remember(outcome?.serial) { mutableIntStateOf(layerCount) }
    var colorByFilament by remember(outcome?.serial) { mutableStateOf(false) }
    var hiddenRoles by remember(outcome?.serial) { mutableStateOf(setOf(SliceResult.ROLE_CUSTOM)) }

    val colors = remember(state.catalog.projectFilaments) {
        state.catalog.projectFilaments.map { Format.parseColor(it.color) }.toIntArray()
    }
    val input = remember(state.scene, state.meshes, colors, state.selectedObject, state.selectedInstance, outcome, layers, colorByFilament, hiddenRoles, dark) {
        RenderInput(
            scene = state.scene,
            meshes = state.meshes,
            filamentColors = colors,
            selectedObject = if (outcome == null) state.selectedObject else -1,
            selectedInstance = state.selectedInstance,
            preview = outcome != null,
            toolpaths = outcome?.toolpaths,
            toolpathSerial = outcome?.serial ?: 0,
            visibleLayers = layers,
            colorByFilament = colorByFilament,
            hiddenRoles = hiddenRoles,
            dark = dark,
        )
    }

    Scaffold(
        topBar = {
            if (outcome != null) {
                TopAppBar(
                    title = { Text(stringResource(R.string.preview_title)) },
                    navigationIcon = {
                        IconButton(onClick = onClosePreview) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Text(state.projectName.ifBlank { stringResource(R.string.app_name) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    actions = {
                        IconButton(onClick = { onOpen(Screen.Printer) }) {
                            Icon(
                                painterResource(R.drawable.ic_printer),
                                contentDescription = stringResource(R.string.printer_title),
                                tint = if (printerState.isOnline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onAddFiles) {
                            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_open_file))
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.action_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_clear_plate)) },
                                    enabled = !state.scene.isEmpty,
                                    onClick = {
                                        menuOpen = false
                                        confirmClear = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.about_title)) },
                                    onClick = {
                                        menuOpen = false
                                        onOpen(Screen.About)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                PlateCanvas(
                    input = input,
                    memory = memory,
                    handle = handle,
                    onSelect = { objectIndex, instanceIndex -> engine.select(objectIndex, instanceIndex) },
                    onMove = { objectIndex, instanceIndex, dx, dy -> engine.moveInstance(objectIndex, instanceIndex, dx, dy) },
                    onFailure = { glFailure = it },
                    modifier = Modifier.fillMaxSize(),
                )
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilledTonalIconButton(onClick = { handle.view?.resetView() }) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.action_reset_view))
                    }
                    if (outcome == null && !state.scene.isEmpty) {
                        FilledTonalIconButton(onClick = { engine.arrange() }) {
                            Icon(painterResource(R.drawable.ic_arrange), contentDescription = stringResource(R.string.action_arrange))
                        }
                    }
                }
                if (outcome == null && state.scene.bed.extruderAreas.size >= 2) {
                    NozzleLegend(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                    )
                }
                if (outcome == null && state.scene.isEmpty) {
                    EmptyPlate(onAddFiles, Modifier.align(Alignment.Center))
                }
                glFailure?.let { message ->
                    Hint(
                        stringResource(R.string.view_failed, message),
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(12.dp),
                        HintKind.WARNING,
                    )
                }
            }
            HorizontalDivider()
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                val selected = state.scene.objects.getOrNull(state.selectedObject)
                when {
                    outcome != null -> PreviewPanel(
                        outcome = outcome,
                        catalog = state.catalog,
                        layers = layers,
                        onLayers = { layers = it },
                        colorByFilament = colorByFilament,
                        onColorByFilament = { colorByFilament = it },
                        hiddenRoles = hiddenRoles,
                        onToggleRole = { role -> hiddenRoles = if (role in hiddenRoles) hiddenRoles - role else hiddenRoles + role },
                        onSend = { onOpen(Screen.Send) },
                        onSave = onSave,
                    )
                    selected != null -> ObjectPanel(selected, state, engine)
                    else -> SetupPanel(state, engine, onShowPreview, onOpen)
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.clear_plate_title),
            text = stringResource(R.string.clear_plate_text),
            confirmLabel = stringResource(R.string.action_clear_plate),
            onDismiss = { confirmClear = false },
            onConfirm = { engine.clearPlate() },
        )
    }
}

@Composable
private fun EmptyPlate(onAddFiles: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .padding(32.dp)
            .widthIn(max = 360.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        tonalElevation = 2.dp,
    ) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.empty_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAddFiles) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_open_file))
            }
        }
    }
}

/** Explains the two coloured lines on the plate of a printer with two nozzles. */
@Composable
private fun NozzleLegend(modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            for ((color, text) in listOf(Palette.LEFT_NOZZLE to R.string.legend_left_limit, Palette.RIGHT_NOZZLE to R.string.legend_right_limit)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(width = 14.dp, height = 3.dp)
                            .background(Color(color)),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(text), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

// --- nothing selected: what is printed with, and the way to the result --------------------------

@Composable
private fun SetupPanel(state: EngineState, engine: EngineRepository, onShowPreview: () -> Unit, onOpen: (Screen) -> Unit) {
    val catalog = state.catalog
    Column(Modifier.navigationBarsPadding()) {
        if (!state.scene.allInside) {
            Hint(stringResource(R.string.notice_not_all_inside), Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp), HintKind.WARNING)
        }
        val arrow: @Composable () -> Unit = {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ValueRow(
            label = stringResource(R.string.machine_title),
            value = machineSummary(catalog),
            trailing = arrow,
            onClick = { onOpen(Screen.Machine) },
        )
        ValueRow(
            label = stringResource(R.string.filaments_title),
            value = filamentSummary(catalog.projectFilaments),
            leading = {
                Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                    for (filament in catalog.projectFilaments.take(MAX_DOTS)) ColorDot(Format.parseColor(filament.color), size = 22.dp)
                }
            },
            trailing = arrow,
            onClick = { onOpen(Screen.Filaments) },
        )
        ValueRow(
            label = stringResource(R.string.process_title),
            value = (catalog.currentProcess?.label ?: catalog.process) +
                if (catalog.processModified) " · " + stringResource(R.string.settings_modified) else "",
            trailing = arrow,
            onClick = { onOpen(Screen.Process) },
        )
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)) {
            if (state.slice != null) {
                Button(onClick = onShowPreview, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_show_result)) }
            } else {
                Button(
                    onClick = { engine.slice() },
                    enabled = !state.scene.isEmpty && state.busy == null,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.action_slice)) }
            }
        }
    }
}

/** One or two filaments by name; of more only how many there are and of which kinds. */
@Composable
private fun filamentSummary(filaments: List<ProjectFilament>): String = when {
    filaments.isEmpty() -> "–"
    filaments.size <= 2 -> filaments.joinToString(", ") { it.label }
    else -> stringResource(
        R.string.filaments_summary,
        filaments.size,
        filaments.map { it.type.ifBlank { it.label } }.distinct().joinToString(", "),
    )
}

private const val MAX_DOTS = 8

@Composable
fun machineSummary(catalog: Catalog): String {
    val nozzle = catalog.currentPrinter?.nozzle?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.machine_nozzle_size, it) }
    val plate = catalog.bedTypes.firstOrNull { it.key == catalog.bedType }?.let { bedTypeLabel(it.key, it.label) }
    return listOfNotNull(nozzle, plate).joinToString(" · ")
}

/** The engine's catalogue has no German names for the plates. */
@Composable
fun bedTypeLabel(key: String, fallback: String): String = when (key) {
    "Cool Plate" -> stringResource(R.string.plate_cool)
    "Engineering Plate" -> stringResource(R.string.plate_engineering)
    "High Temp Plate" -> stringResource(R.string.plate_high_temp)
    "Textured PEI Plate" -> stringResource(R.string.plate_textured)
    "Supertack Plate" -> stringResource(R.string.plate_supertack)
    else -> fallback
}

// --- an object is selected ----------------------------------------------------------------------

@Composable
private fun ObjectPanel(obj: SceneObject, state: EngineState, engine: EngineRepository) {
    var askCopies by remember { mutableStateOf(false) }
    var askScale by remember { mutableStateOf(false) }
    val index = obj.index
    val copies = obj.instances.size
    val enabled = state.busy == null

    Column(
        Modifier
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(obj.name.ifBlank { stringResource(R.string.object_unnamed) }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.object_size, Format.mm(obj.size.x), Format.mm(obj.size.y), Format.mm(obj.size.z)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { engine.removeObject(index) }, enabled = enabled) {
                Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete))
            }
            IconButton(onClick = { engine.select(-1) }) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_deselect))
            }
        }
        if (obj.instances.any { !it.inside }) {
            Hint(stringResource(R.string.object_outside), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.WARNING)
        }

        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.object_copies), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = { engine.setCopies(index, copies - 1) }, enabled = enabled && copies > 1) { Text("−") }
            Text(
                copies.toString(),
                modifier = Modifier
                    .widthIn(min = 56.dp)
                    .clickable(enabled = enabled) { askCopies = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            OutlinedButton(onClick = { engine.setCopies(index, copies + 1) }, enabled = enabled && copies < EngineRepository.MAX_COPIES) { Text("+") }
        }

        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AssistChip(onClick = { engine.autoOrient(index) }, enabled = enabled, label = { Text(stringResource(R.string.object_lay_flat)) })
            for ((axis, name) in listOf(0 to "X", 1 to "Y", 2 to "Z")) {
                AssistChip(onClick = { engine.rotate(index, axis, 90.0) }, enabled = enabled, label = { Text(stringResource(R.string.object_rotate, name, 90)) })
            }
            AssistChip(onClick = { engine.rotate(index, 2, 45.0) }, enabled = enabled, label = { Text(stringResource(R.string.object_rotate, "Z", 45)) })
            AssistChip(onClick = { askScale = true }, enabled = enabled, label = { Text(stringResource(R.string.object_scale)) })
        }

        val filaments = state.catalog.projectFilaments
        if (filaments.size > 1) {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.object_filament), style = MaterialTheme.typography.bodyLarge)
                filaments.forEachIndexed { i, filament ->
                    val number = i + 1
                    val chosen = obj.filament == number && obj.filaments.size <= 1
                    Box(
                        Modifier
                            .clickable(enabled = enabled) { engine.setObjectFilament(index, number) }
                            .padding(4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ColorDot(Format.parseColor(filament.color), size = 32.dp, selected = chosen)
                    }
                }
                if (obj.painted || obj.filaments.size > 1) {
                    Text(stringResource(R.string.object_multicolor), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (askCopies) {
        TextInputDialog(
            title = stringResource(R.string.object_copies),
            initial = copies.toString(),
            keyboard = KeyboardType.Number,
            explanation = stringResource(R.string.object_copies_hint),
            check = { text -> if ((text.toIntOrNull() ?: 0) in 1..EngineRepository.MAX_COPIES) null else "1 – ${EngineRepository.MAX_COPIES}" },
            onDismiss = { askCopies = false },
            onConfirm = { text ->
                askCopies = false
                engine.setCopies(index, text.toInt())
            },
        )
    }
    if (askScale) {
        val current = (obj.instances.firstOrNull()?.scale?.x ?: 1.0) * 100
        TextInputDialog(
            title = stringResource(R.string.object_scale),
            initial = Format.mm(current),
            suffix = "%",
            keyboard = KeyboardType.Decimal,
            explanation = stringResource(R.string.object_scale_hint),
            check = { text ->
                val value = text.replace(',', '.').toDoubleOrNull()
                if (value != null && value >= 1.0 && value <= 10000.0) null else "1 – 10000 %"
            },
            onDismiss = { askScale = false },
            onConfirm = { text ->
                askScale = false
                engine.setScale(index, text.replace(',', '.').toDouble() / 100.0)
            },
        )
    }
}

// --- the sliced plate ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewPanel(
    outcome: SliceOutcome,
    catalog: Catalog,
    layers: Int,
    onLayers: (Int) -> Unit,
    colorByFilament: Boolean,
    onColorByFilament: (Boolean) -> Unit,
    hiddenRoles: Set<Int>,
    onToggleRole: (Int) -> Unit,
    onSend: () -> Unit,
    onSave: () -> Unit,
) {
    val result = outcome.result
    val paths = outcome.toolpaths
    // a third of the window, which is not the whole screen in split-screen mode
    val maxHeight = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.34f).toDp() }
    Column(Modifier.navigationBarsPadding()) {
        if (paths != null && paths.layerCount > 1) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val shown = layers.coerceIn(1, paths.layerCount)
                Text(
                    stringResource(R.string.preview_layer, shown, paths.layerCount, Format.mm(paths.layerZ[shown - 1].toDouble())),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.widthIn(min = 132.dp),
                )
                Slider(
                    value = shown.toFloat(),
                    onValueChange = { onLayers(it.roundToInt().coerceIn(1, paths.layerCount)) },
                    valueRange = 1f..paths.layerCount.toFloat(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Column(
            Modifier
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Stat(stringResource(R.string.preview_time), Format.duration(result.timeSeconds))
                Stat(stringResource(R.string.preview_filament), Format.grams(result.weightGrams))
                Stat(stringResource(R.string.preview_layers), result.layers.toString())
            }
            for (error in result.errors) Hint(error, Modifier.padding(bottom = 6.dp), HintKind.ERROR)
            if (!result.printable && result.errors.isEmpty()) Hint(stringResource(R.string.preview_not_printable), Modifier.padding(bottom = 6.dp), HintKind.ERROR)
            for (warning in result.warnings) Hint(warning, Modifier.padding(bottom = 6.dp), HintKind.WARNING)
            if (paths == null) Hint(stringResource(R.string.preview_no_paths), Modifier.padding(bottom = 6.dp))

            for (filament in result.filaments.filter { it.usedGrams > 0.0 || it.usedMeters > 0.0 }) {
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorDot(Format.parseColor(filament.color), size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    val nozzle = if (catalog.extruders.size > 1) " · " + nozzleName(filament.extruder) else ""
                    Text(
                        "${filament.type} · ${Format.grams(filament.usedGrams)} · ${Format.meters(filament.usedMeters)}$nozzle",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (result.filamentChanges > 0) {
                Text(
                    stringResource(R.string.preview_filament_changes, result.filamentChanges),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (paths != null) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (result.filaments.count { it.usedGrams > 0.0 } > 1) {
                        FilterChip(
                            selected = colorByFilament,
                            onClick = { onColorByFilament(!colorByFilament) },
                            label = { Text(stringResource(R.string.preview_color_by_filament)) },
                        )
                    }
                    for (role in result.roles) {
                        FilterChip(
                            selected = role.id !in hiddenRoles,
                            onClick = { onToggleRole(role.id) },
                            label = { Text(role.name) },
                            leadingIcon = {
                                Box(
                                    Modifier
                                        .size(12.dp)
                                        .background(Color(Palette.role(role.id)), RoundedCornerShape(3.dp)),
                                )
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onSave, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_save_file)) }
            Button(onClick = onSend, enabled = result.printable, modifier = Modifier.weight(1.4f)) { Text(stringResource(R.string.action_send)) }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** @param extruder the slicer's number of the nozzle: 1 is the left one, 2 the right one */
@Composable
fun nozzleName(extruder: Int): String = stringResource(if (extruder == 1) R.string.nozzle_left else R.string.nozzle_right)
