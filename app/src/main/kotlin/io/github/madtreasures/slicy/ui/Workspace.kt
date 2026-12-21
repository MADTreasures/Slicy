package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.ProjectFilament
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.gl.Palette
import io.github.madtreasures.slicy.gl.PlateView
import io.github.madtreasures.slicy.gl.RenderInput
import kotlin.math.roundToInt

/** Lets the screen around the 3D view talk to it. */
internal class PlateHandle {
    var view: PlateView? = null
}

@Composable
internal fun PlateCanvas(
    input: RenderInput,
    memory: CameraMemory,
    handle: PlateHandle,
    onSelect: (Int, Int) -> Unit,
    onMove: (Int, Int, Double, Double) -> Unit,
    onFailure: (String) -> Unit,
    modifier: Modifier = Modifier,
    onPaint: ((List<Ray>, Boolean, Boolean) -> Unit)? = null,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    AndroidView(
        modifier = modifier,
        factory = { context -> PlateView(context, memory).also { handle.view = it } },
        update = { view ->
            view.onSelect = onSelect
            view.onMove = onMove
            view.onPaint = onPaint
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

/**
 * The part of the app that prepares a print: the plate with its objects, what is printed with,
 * and the sliced result.
 *
 * @param memory from where the plate is looked at; it outlives a visit to another part of the app
 */
@Composable
fun WorkspaceScreen(
    state: EngineState,
    engine: EngineRepository,
    memory: CameraMemory,
    showPreview: Boolean,
    onShowPreview: () -> Unit,
    onClosePreview: () -> Unit,
    onAddFiles: () -> Unit,
    onSave: () -> Unit,
    onOpen: (Screen) -> Unit,
    profileSwitch: @Composable () -> Unit = {},
) {
    val outcome = state.slice.takeIf { showPreview }
    val handle = remember { PlateHandle() }
    var glFailure by remember { mutableStateOf<String?>(null) }
    val empty = state.scene.currentIsEmpty
    val layerCount = outcome?.toolpaths?.layerCount ?: 0
    var layers by remember(outcome?.serial, outcome?.plateIndex, layerCount) { mutableIntStateOf(layerCount) }
    var colorByFilament by remember(outcome?.serial, outcome?.plateIndex) { mutableStateOf(false) }
    var hiddenRoles by remember(outcome?.serial, outcome?.plateIndex) { mutableStateOf(setOf(SliceResult.ROLE_CUSTOM)) }

    val colors = remember(state.catalog.projectFilaments) {
        state.catalog.projectFilaments.map { Format.parseColor(it.color) }.toIntArray()
    }
    val input = remember(state.scene, state.meshes, colors, state.selectedObject, state.selectedInstance, outcome, layers, colorByFilament, hiddenRoles) {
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
        )
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // A phone held sideways has no room for the plate above the panel: the panel stands beside it.
        val beside = sideBySide(maxWidth, maxHeight)
        PlateAndPanel(
            beside = beside,
            bar = {
                Column {
                    WorkspaceBar(state, engine, outcome != null, onClosePreview, onAddFiles)
                    profileSwitch()
                }
            },
            plate = {
                PlateCanvas(
                    input = input,
                    memory = memory,
                    handle = handle,
                    onSelect = { objectIndex, instanceIndex -> engine.select(objectIndex, instanceIndex) },
                    onMove = { objectIndex, instanceIndex, dx, dy -> engine.moveInstance(objectIndex, instanceIndex, dx, dy) },
                    onFailure = { glFailure = it },
                    modifier = Modifier.fillMaxSize(),
                )
                if (outcome == null && empty) {
                    EmptyPlate(onAddFiles, Modifier.fillMaxSize())
                }
                // above the card of the empty plate, which comes close to it where the plate is short
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                ) {
                    RoundIconButton(SlicyIcons.ResetView, stringResource(R.string.action_reset_view), onClick = { handle.view?.resetView() })
                    if (outcome == null && !empty) {
                        RoundIconButton(SlicyIcons.Arrange, stringResource(R.string.action_arrange), onClick = { engine.arrange() })
                    }
                }
                // the limits of the nozzles matter for objects; on the empty plate the card would cover their legend
                if (outcome == null && !empty && state.scene.bed.extruderAreas.size >= 2) {
                    NozzleLegend(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            // it keeps clear of the round buttons at the other end, on a narrow plate as well
                            .padding(end = ROUND_BUTTONS_WIDTH),
                    )
                }
                glFailure?.let { message ->
                    StatusLine(
                        stringResource(R.string.view_failed),
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(12.dp),
                        StatusKind.WARNING,
                        // what the system said is for those who want to know
                        info = message,
                    )
                }
            },
            panel = {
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
                        beside = beside,
                        total = plateTotal(state),
                        canSave = outcome.result.size > 0,
                        canSend = state.slices.values.any { it.result.size > 0 && it.result.printable },
                    )
                    selected != null -> ObjectPanel(selected, state, engine) { onOpen(Screen.Filaments) }
                    else -> SetupPanel(state, engine, onShowPreview, onOpen)
                }
            },
        )
    }
}

/** The plate keeps at least this height below its bar, where the window has it: the panel scrolls instead. */
private val LEAST_PLATE = 140.dp

/** Beside the plate, the panel takes this part of the width, but not less than [PANEL_MIN] and not more than [PANEL_MAX]. */
private const val PANEL_SHARE = 0.4f
private val PANEL_MIN = 300.dp
private val PANEL_MAX = 400.dp

/**
 * The bar at the top, the plate below it, and the panel with what belongs to the plate: below the
 * plate, or, where the screen is held sideways, [beside] it. The plate keeps its place in the
 * composition either way, so that turning the phone does not make its 3D view anew.
 *
 * Below the plate, the panel gets the room that the plate leaves above [LEAST_PLATE]; beside it,
 * a part of the width and all of the height. What does not fit, the panel scrolls.
 */
@Composable
internal fun PlateAndPanel(
    beside: Boolean,
    bar: @Composable () -> Unit,
    plate: @Composable BoxScope.() -> Unit,
    panel: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box { bar() }
            Box(content = plate)
            Box(Modifier.background(SlicyColors.Hairline))
            Box(Modifier.background(SlicyColors.BackgroundRaised)) { panel() }
        },
    ) { measurables, constraints ->
        val (barPart, platePart, linePart, panelPart) = measurables
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val top = barPart.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
        val below = (height - top.height).coerceAtLeast(0)
        val line = 1.dp.roundToPx().coerceAtLeast(1)
        if (beside) {
            val panelWidth = (width * PANEL_SHARE).roundToInt().coerceIn(PANEL_MIN.roundToPx(), PANEL_MAX.roundToPx()).coerceAtMost(width)
            val plateWidth = (width - line - panelWidth).coerceAtLeast(0)
            val plateArea = platePart.measure(Constraints.fixed(plateWidth, below))
            val rule = linePart.measure(Constraints.fixed(line, below))
            val side = panelPart.measure(Constraints.fixed(panelWidth, below))
            layout(width, height) {
                top.placeRelative(0, 0)
                plateArea.placeRelative(0, top.height)
                rule.placeRelative(plateWidth, top.height)
                side.placeRelative(plateWidth + line, top.height)
            }
        } else {
            // on a very short window the two share what there is
            val least = minOf(LEAST_PLATE.roundToPx(), below / 2)
            val bottom = panelPart.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = (below - line - least).coerceAtLeast(0)))
            val plateHeight = (below - line - bottom.height).coerceAtLeast(0)
            val plateArea = platePart.measure(Constraints.fixed(width, plateHeight))
            val rule = linePart.measure(Constraints.fixed(width, line))
            layout(width, height) {
                top.placeRelative(0, 0)
                plateArea.placeRelative(0, top.height)
                rule.placeRelative(0, top.height + plateHeight)
                bottom.placeRelative(0, top.height + plateHeight + line)
            }
        }
    }
}

/**
 * The card on the empty plate that leads to a file. The plate gets little room on a small phone
 * with a large font: then the card leaves out its picture. Where even its line would push the
 * button out of sight (the largest font), the line goes into the ⓘ beside the button.
 */
@Composable
private fun EmptyPlate(onAddFiles: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val compact = maxHeight < ROOM_FOR_THE_PICTURE
        val shape = RoundedCornerShape(if (compact) 20.dp else 28.dp)
        val scroll = rememberScrollState()
        // whether the card is taller than the plate is known once it was laid out
        val bare = remember(maxWidth, maxHeight, LocalDensity.current) { mutableStateOf(false) }
        val title = stringResource(R.string.empty_title)
        val info = stringResource(R.string.empty_info)
        val button = @Composable { sizing: Modifier ->
            PillButton(stringResource(R.string.action_open_file), onClick = onAddFiles, modifier = sizing, icon = SlicyIcons.Add)
        }
        Box(
            Modifier
                .padding(if (compact) 12.dp else 28.dp)
                .widthIn(max = 360.dp)
                .clip(shape)
                .background(SlicyColors.Surface.copy(alpha = 0.94f))
                .border(1.dp, SlicyColors.Hairline, shape)
                .onGloballyPositioned { if (scroll.maxValue > 0) bare.value = true }
                .verticalScroll(scroll),
        ) {
            if (bare.value) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    button(Modifier.weight(1f, fill = false))
                    InfoButton(title, info)
                }
            } else {
                EmptyState(SlicyIcons.Cube, title, info = info, compact = compact) { button(Modifier) }
            }
        }
    }
}

/** The height of the plate below which the card on the empty plate leaves out its picture. */
private val ROOM_FOR_THE_PICTURE = 340.dp

/** The width that the column of round buttons at the top end of the plate takes, with its margin. */
private val ROUND_BUTTONS_WIDTH = 56.dp

/** Says which of the two coloured lines on the plate of a printer with two nozzles is which. */
@Composable
private fun NozzleLegend(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .background(SlicyColors.Surface.copy(alpha = 0.85f), shape)
            .border(1.dp, SlicyColors.Hairline, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        for ((color, text) in listOf(Palette.LEFT_NOZZLE to R.string.legend_left_limit, Palette.RIGHT_NOZZLE to R.string.legend_right_limit)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(width = 14.dp, height = 3.dp)
                        .background(Color(color)),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(text), style = MaterialTheme.typography.labelSmall, color = SlicyColors.TextSecondary)
            }
        }
    }
}

// --- nothing selected: what is printed with, and the way to the result --------------------------

@Composable
private fun SetupPanel(state: EngineState, engine: EngineRepository, onShowPreview: () -> Unit, onOpen: (Screen) -> Unit) {
    val catalog = state.catalog
    val multiple = state.scene.plates.size > 1
    // where the room is short, the rows scroll and the button stays in view
    ScrollingPanel(
        Modifier.navigationBarsPadding(),
        buttons = {
            val current = @Composable {
                if (state.slice != null) {
                    PillButton(stringResource(R.string.action_show_result), onClick = onShowPreview)
                } else {
                    val slice = stringResource(R.string.action_slice)
                    PillButton(
                        if (multiple) stringResource(R.string.plate_slice) else slice,
                        onClick = { engine.slice() },
                        modifier = if (multiple) Modifier.semantics { contentDescription = slice } else Modifier,
                        enabled = !state.scene.currentIsEmpty && state.busy == null,
                    )
                }
            }
            val all = @Composable {
                PillButton(
                    stringResource(R.string.plate_slice_all),
                    onClick = { engine.sliceAll() },
                    style = PillStyle.SECONDARY,
                    enabled = !state.scene.isEmpty && state.busy == null,
                )
            }
            FitRow(
                if (multiple) listOf(current, all) else listOf(current),
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp),
                spacing = 12.dp,
                rowSpacing = 8.dp,
            )
        },
    ) { room ->
        if (!state.scene.allInside) {
            StatusLine(stringResource(R.string.notice_not_all_inside), Modifier.wholeIn(room).padding(start = 16.dp, end = 16.dp, top = 12.dp), StatusKind.WARNING)
        } else {
            state.scene.plates.getOrNull(state.scene.currentPlate)?.sliceError?.let { error ->
                MessageLine(error.message, StatusKind.ERROR, stringResource(R.string.message_error), Modifier.wholeIn(room).padding(horizontal = 16.dp))
            }
        }
        OverflowAction(state, engine, room)
        if (state.scene.objects.any { it.needsPaintSupports && state.scene.currentPlate in it.plates }) {
            EnablePaintSupports(engine, state.busy == null, room)
        }
        ValueRow(
            label = stringResource(R.string.machine_title),
            value = machineSummary(catalog),
            modifier = Modifier.wholeIn(room),
            chevron = true,
            onClick = { onOpen(Screen.Machine) },
        )
        ValueRow(
            label = stringResource(R.string.filaments_title),
            value = filamentSummary(catalog.projectFilaments),
            modifier = Modifier.wholeIn(room),
            leading = { FilamentDots(catalog.projectFilaments) },
            chevron = true,
            onClick = { onOpen(Screen.Filaments) },
        )
        ValueRow(
            label = stringResource(R.string.process_title),
            value = processSummary(catalog),
            modifier = Modifier.wholeIn(room),
            chevron = true,
            onClick = { onOpen(Screen.Process) },
        )
    }
}

private const val MAX_DOTS = 8

/** The colours of the filaments, overlapping like a row of coins. */
@Composable
fun FilamentDots(filaments: List<ProjectFilament>) {
    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        for (filament in filaments.take(MAX_DOTS)) ColorDot(Format.parseColor(filament.color), size = 22.dp)
    }
}

/** One or two filaments by name; of more only how many there are and of which kinds. */
@Composable
fun filamentSummary(filaments: List<ProjectFilament>): String = when {
    filaments.isEmpty() -> "–"
    filaments.size <= 2 -> filaments.joinToString(", ") { it.label }
    else -> stringResource(
        R.string.filaments_summary,
        filaments.size,
        filaments.map { it.type.ifBlank { it.label } }.distinct().joinToString(", "),
    )
}

@Composable
fun machineSummary(catalog: Catalog): String {
    val nozzle = catalog.currentPrinter?.nozzle?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.machine_nozzle_size, it) }
    val plate = catalog.bedTypes.firstOrNull { it.key == catalog.bedType }?.let { bedTypeLabel(it.key, it.label) }
    return listOfNotNull(catalog.currentModel?.shortName, nozzle, plate).joinToString(" · ")
}

/** The name of the process profile, and whether settings differ from it. */
@Composable
fun processSummary(catalog: Catalog): String =
    (catalog.currentProcess?.label ?: catalog.process) + if (catalog.processModified) " · " + stringResource(R.string.settings_modified) else ""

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

/** One step more or less. */
@Composable
private fun StepButton(label: String, onClick: () -> Unit, enabled: Boolean) {
    Box(
        Modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .background(SlicyColors.SurfaceHigh, CircleShape)
                .border(1.dp, SlicyColors.Outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // a sign like the icons around it: its size stays with the circle, whatever the font of the phone
            val size = with(LocalDensity.current) { 22.dp.toSp() }
            Text(label, style = MaterialTheme.typography.titleLarge.copy(fontSize = size, lineHeight = size), color = SlicyColors.Text)
        }
    }
}

/** The name and size of the selected object, with the ways to remove it and to let go of it. */
@Composable
private fun ObjectTitle(obj: SceneObject, enabled: Boolean, engine: EngineRepository, onRemove: () -> Unit) {
    Row(Modifier.padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                obj.name.ifBlank { stringResource(R.string.object_unnamed) },
                style = MaterialTheme.typography.titleMedium,
                color = SlicyColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.object_size, Format.mm(obj.size.x), Format.mm(obj.size.y), Format.mm(obj.size.z)),
                style = MaterialTheme.typography.bodyMedium,
                color = SlicyColors.TextSecondary,
            )
        }
        IconAction(SlicyIcons.Delete, stringResource(R.string.action_delete), onClick = onRemove, enabled = enabled)
        IconAction(SlicyIcons.Close, stringResource(R.string.action_deselect), onClick = { engine.select(-1) })
    }
}

/** The percent that was typed into the size dialog, with a comma or a point; null if it is no number. */
internal fun parsePercent(text: String): Double? = text.replace(',', '.').toDoubleOrNull()

/**
 * The sizes in percent that the size dialog takes for a copy that stands at [current] percent of the size in its
 * file: 1 to 10000, and as far beyond as a tenth and ten times of what the copy has. The factor of a file that was
 * converted from metres or inches stays with the copy (100000 % and 2540 %), and a project file can hold a smaller
 * copy: the dialog has to take the value that it opens with, and the sizes around it.
 */
internal fun scaleLimits(current: Double): ClosedFloatingPointRange<Double> {
    val has = current.takeIf { it.isFinite() && it > 0.0 } ?: 100.0
    return minOf(1.0, has / 10)..maxOf(10000.0, has * 10)
}

@Composable
private fun ObjectPanel(obj: SceneObject, state: EngineState, engine: EngineRepository, onFilaments: () -> Unit) {
    var askCopies by remember { mutableStateOf(false) }
    var askScale by remember { mutableStateOf(false) }
    var askMove by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }
    val index = obj.index
    val here = obj.instances.filter { it.plate == state.scene.currentPlate }
    val copies = here.size
    val enabled = state.busy == null
    // The engine removes all copies on the plate at once, and with the last copy of the object its paint, and
    // nothing brings them back: then the app asks first. A single copy without paint goes without a question.
    val losesMore = copies > 1 || (obj.paint.any && obj.instances.all { it.plate == state.scene.currentPlate })

    // where the room is short, the tools scroll below the name, which stays with its ways out
    ScrollingPanel(
        Modifier
            .navigationBarsPadding()
            .padding(bottom = 8.dp),
        head = { ObjectTitle(obj, enabled, engine, onRemove = { if (losesMore) askRemove = true else engine.removeObject(index) }) },
    ) { room ->
        if (here.any { !it.inside }) {
            StatusLine(
                stringResource(R.string.object_outside),
                Modifier
                    .wholeIn(room)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                StatusKind.WARNING,
                info = stringResource(R.string.object_outside_info),
            )
        }
        OverflowAction(state, engine, room)
        if (obj.needsPaintSupports) EnablePaintSupports(engine, enabled, room)
        if (obj.paint.seam) PaintedSeamPosition(engine, state.settingsVersion, room)

        Row(
            Modifier
                .wholeIn(room)
                .padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.object_copies), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
            StepButton("−", onClick = { engine.setCopies(index, copies - 1) }, enabled = enabled && copies > 1)
            Text(
                copies.toString(),
                modifier = Modifier
                    .widthIn(min = 56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    // a screen reader says what a tap on the number does
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.object_copies_type)) { askCopies = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TABULAR_NUMBERS),
                color = SlicyColors.Text,
                textAlign = TextAlign.Center,
            )
            StepButton("+", onClick = { engine.setCopies(index, copies + 1) }, enabled = enabled && copies < EngineRepository.MAX_COPIES)
        }

        Row(
            Modifier
                .wholeIn(room)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PaintEntry(state, engine, onFilaments)
            Chip(stringResource(R.string.plate_move), onClick = { askMove = true }, enabled = enabled)
            Chip(stringResource(R.string.object_lay_flat), onClick = { engine.autoOrient(index) }, enabled = enabled)
            for ((axis, name) in listOf(0 to "X", 1 to "Y", 2 to "Z")) {
                Chip(stringResource(R.string.object_rotate, name, 90), onClick = { engine.rotate(index, axis, 90.0) }, enabled = enabled)
            }
            Chip(stringResource(R.string.object_rotate, "Z", 45), onClick = { engine.rotate(index, 2, 45.0) }, enabled = enabled)
            Chip(stringResource(R.string.object_scale), onClick = { askScale = true }, enabled = enabled)
        }

        val filaments = state.catalog.projectFilaments
        if (filaments.size > 1) {
            Row(
                Modifier
                    .wholeIn(room)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.object_filament), style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
                Spacer(Modifier.width(4.dp))
                filaments.forEachIndexed { i, filament ->
                    val number = i + 1
                    val description = stringResource(R.string.filament_number, number)
                    val chosen = obj.filament == number && obj.filaments.size <= 1
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(enabled = enabled) { engine.setObjectFilament(index, number) }
                            .semantics {
                                contentDescription = description
                                selected = chosen
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        ColorDot(Format.parseColor(filament.color), size = 32.dp, selected = chosen)
                    }
                }
                if (obj.painted || obj.filaments.size > 1) {
                    Text(stringResource(R.string.object_multicolor), style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
                }
            }
        }
    }

    if (askRemove) {
        val name = obj.name.ifBlank { stringResource(R.string.object_unnamed) }
        ConfirmDialog(
            title = stringResource(R.string.object_remove_title),
            info = stringResource(R.string.object_remove_info),
            subject = if (copies > 1) name + " · " + stringResource(R.string.object_remove_copies, copies) else name,
            confirmLabel = stringResource(R.string.action_remove),
            onDismiss = { askRemove = false },
            onConfirm = { engine.removeObject(index) },
        )
    }
    if (askMove) {
        MoveToPlateDialog(obj, state, onDismiss = { askMove = false }) { instance, target ->
            askMove = false
            engine.moveToPlate(index, instance, target)
        }
    }
    if (askCopies) {
        TextInputDialog(
            title = stringResource(R.string.object_copies),
            initial = copies.toString(),
            keyboard = KeyboardType.Number,
            info = stringResource(R.string.object_copies_info),
            check = { text -> if ((text.toIntOrNull() ?: 0) in 1..EngineRepository.MAX_COPIES) null else "1 – ${EngineRepository.MAX_COPIES}" },
            onDismiss = { askCopies = false },
            onConfirm = { text ->
                askCopies = false
                engine.setCopies(index, text.toInt())
            },
        )
    }
    if (askScale) {
        val current = (here.firstOrNull { it.index == state.selectedInstance }?.scale?.x ?: 1.0) * 100
        val limits = scaleLimits(current)
        val shown = Format.mm(current)
        TextInputDialog(
            title = stringResource(R.string.object_scale),
            initial = shown,
            suffix = "%",
            keyboard = KeyboardType.Decimal,
            info = stringResource(R.string.object_scale_info),
            check = { text ->
                val value = parsePercent(text)
                if (value != null && value in limits) null else "${Format.mm(limits.start)} – ${Format.mm(limits.endInclusive)} %"
            },
            onDismiss = { askScale = false },
            onConfirm = { text ->
                askScale = false
                // the size as shown is rounded (33.3 for a third): "OK" on it leaves the copies and their slice as they are
                if (text != shown) parsePercent(text)?.let { engine.setScale(index, it / 100.0) }
            },
        )
    }
}

// --- the sliced plate ---------------------------------------------------------------------------

/**
 * The slicer's warnings about a timelapse. It gives the first to every plate of a printer with a moving bed that
 * has no prime tower, and the second where the smooth timelapse has no prime tower, whether the print is filmed or
 * not. As in Bambu Studio, they are shown where a print is started with a timelapse, not with the result.
 */
private val TIMELAPSE_WARNINGS = setOf("not_support_traditional_timelapse", "smooth_timelapse_without_prime_tower")

/** The warnings of the slice that concern only a print that is filmed. */
internal fun SliceResult.timelapseWarnings(): List<String> = warningDetails.filter { it.key in TIMELAPSE_WARNINGS }.map { it.text }

/** The warnings of the slice that concern the plate itself; a warning that the slicer gave without its key stays. */
internal fun SliceResult.plateWarnings(): List<String> {
    val later = timelapseWarnings().toSet()
    return warnings.filter { it !in later }
}

/** The warnings about a timelapse of the plate (counted from 0) as it was sliced last. */
internal fun EngineState.timelapseWarnings(plateIndex: Int): List<String> =
    (slices[plateIndex] ?: slice?.takeIf { it.plateIndex == plateIndex })?.result?.timelapseWarnings().orEmpty()

/**
 * What a sliced plate comes to, below the picture of its tool paths or [beside] it, with the ways on
 * to the printer. The layers and the buttons stay in view; what lies between them scrolls, or, where
 * the room is too short for that, the whole panel (see [ScrollingPanel]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PreviewPanel(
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
    beside: Boolean = false,
    total: String = "",
    canSave: Boolean = true,
    canSend: Boolean = outcome.result.printable,
) {
    val result = outcome.result
    val paths = outcome.toolpaths
    // below the picture a third of the window, which is not the whole screen in split-screen mode;
    // beside it, all the height that the panel has
    val maxHeight = if (beside) Dp.Unspecified else with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.34f).toDp() }
    val save = stringResource(R.string.action_save_file)
    val send = stringResource(R.string.action_send)
    ScrollingPanel(
        Modifier.navigationBarsPadding(),
        rowsModifier = Modifier.heightIn(max = maxHeight),
        head = {
            if (paths != null && paths.layerCount > 1) {
                val shown = layers.coerceIn(1, paths.layerCount)
                val label = @Composable { modifier: Modifier ->
                    Text(
                        stringResource(R.string.preview_layer, shown, paths.layerCount, Format.fineMm(paths.layerZ[shown - 1].toDouble())),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TABULAR_NUMBERS),
                        color = SlicyColors.Text,
                        modifier = modifier,
                    )
                }
                val slider = @Composable { modifier: Modifier ->
                    Slider(
                        value = shown.toFloat(),
                        onValueChange = { onLayers(it.roundToInt().coerceIn(1, paths.layerCount)) },
                        valueRange = 1f..paths.layerCount.toFloat(),
                        modifier = modifier,
                    )
                }
                if (beside) {
                    // the narrow panel gives the slider its whole width: the layer is named above it
                    Column(Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp)) {
                        label(Modifier)
                        slider(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        label(Modifier.widthIn(min = 132.dp))
                        slider(Modifier.weight(1f))
                    }
                }
            }
        },
        buttons = {
            FitRow(
                listOf(
                    { PillButton(save, onClick = onSave, style = PillStyle.SECONDARY, enabled = canSave) },
                    { PillButton(send, onClick = onSend, enabled = canSend) },
                ),
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp),
                weights = listOf(1f, 1.4f),
                spacing = 12.dp,
                rowSpacing = 10.dp,
            )
        },
    ) { room ->
        Column(Modifier.padding(horizontal = 20.dp)) {
            // the numbers go below each other where the panel is narrow
            FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Stat(stringResource(R.string.preview_time), Format.duration(result.timeSeconds), Modifier.wholeIn(room))
                Stat(stringResource(R.string.preview_filament), Format.grams(result.weightGrams), Modifier.wholeIn(room))
                Stat(stringResource(R.string.preview_layers), result.layers.toString(), Modifier.wholeIn(room))
            }
            if (total.isNotEmpty()) {
                Text(total, Modifier.wholeIn(room).padding(bottom = 6.dp), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Cyan)
            }
            // what the engine has to say comes in its own words; long messages wait behind their ⓘ
            val line = Modifier
                .wholeIn(room)
                .padding(bottom = 6.dp)
            for (error in result.errors) MessageLine(error, StatusKind.ERROR, stringResource(R.string.message_error), line)
            if (!result.printable && result.errors.isEmpty()) {
                StatusLine(stringResource(R.string.preview_not_printable), line, StatusKind.ERROR)
            }
            for (warning in result.plateWarnings()) MessageLine(warning, StatusKind.WARNING, stringResource(R.string.message_warning), line)
            if (paths == null) {
                StatusLine(stringResource(R.string.preview_no_paths), line, info = stringResource(R.string.preview_no_paths_info))
            }

            for (filament in result.filaments.filter { it.usedGrams > 0.0 || it.usedMeters > 0.0 }) {
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorDot(Format.parseColor(filament.color), size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    val nozzle = if (catalog.extruders.size > 1) " · " + catalog.nozzleLabel(filament.extruder) else ""
                    Text(
                        "${filament.type} · ${Format.grams(filament.usedGrams)} · ${Format.meters(filament.usedMeters)}$nozzle",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SlicyColors.Text,
                    )
                }
            }
            if (result.filamentChanges > 0) {
                Text(
                    stringResource(R.string.preview_filament_changes, result.filamentChanges),
                    style = MaterialTheme.typography.bodySmall,
                    color = SlicyColors.TextSecondary,
                )
            }
            if (result.pauses > 0) {
                Text(
                    stringResource(R.string.preview_pauses, result.pauses),
                    style = MaterialTheme.typography.bodySmall,
                    color = SlicyColors.TextSecondary,
                )
            }

            if (paths != null) {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (result.filaments.count { it.usedGrams > 0.0 } > 1) {
                        Chip(
                            stringResource(R.string.preview_color_by_filament),
                            onClick = { onColorByFilament(!colorByFilament) },
                            modifier = Modifier.wholeIn(room),
                            selected = colorByFilament,
                        )
                    }
                    for (role in result.roles) {
                        Chip(
                            role.name,
                            onClick = { onToggleRole(role.id) },
                            modifier = Modifier.wholeIn(room),
                            selected = role.id !in hiddenRoles,
                            leading = {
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
    }
}

/** @param extruder the slicer's number of the nozzle: 1 is the left one, 2 the right one */
@Composable
fun nozzleName(extruder: Int): String = stringResource(if (extruder == 1) R.string.nozzle_left else R.string.nozzle_right)
