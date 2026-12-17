package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.ScenePlate

/** The scene contains objects on *all* plates, even while looking at an empty plate. */
internal val Scene.currentIsEmpty: Boolean
    get() = plates.getOrNull(currentPlate)?.isEmpty ?: objects.none { obj -> obj.instances.any { it.plate == currentPlate } }

internal enum class PlateMark(val label: Int) {
    EMPTY(R.string.plate_empty),
    LOADED(R.string.plate_loaded),
    SLICED(R.string.plate_sliced),
    OUTSIDE(R.string.plate_outside),
    FAILED(R.string.plate_problem),
}

internal val ScenePlate.mark: PlateMark
    get() = when {
        isEmpty -> PlateMark.EMPTY
        !allInside -> PlateMark.OUTSIDE
        sliceError != null || summary?.printable == false -> PlateMark.FAILED
        sliced -> PlateMark.SLICED
        else -> PlateMark.LOADED
    }

@Composable
internal fun plateLabel(plate: ScenePlate): String {
    val number = stringResource(R.string.plate_number, plate.index + 1)
    return if (plate.name.isBlank()) number else "$number · ${plate.name}"
}

@Composable
internal fun plateTotal(state: EngineState): String {
    if (state.scene.plates.size < 2 || state.slices.isEmpty()) return ""
    return stringResource(
        R.string.plate_total,
        state.slices.size,
        state.scene.plates.size,
        Format.duration(state.slices.values.sumOf { it.result.timeSeconds }),
        Format.grams(state.slices.values.sumOf { it.result.weightGrams }),
    )
}

private enum class PlateDialog { CLEAR, RENAME, DELETE, ARRANGE_ALL, OVERVIEW }

/** One unnamed plate keeps the familiar bar. Named or multiple plates have their own row. */
@Composable
internal fun WorkspaceBar(
    state: EngineState,
    engine: EngineRepository,
    preview: Boolean,
    onClosePreview: () -> Unit,
    onAddFiles: () -> Unit,
) {
    val scene = state.scene
    val current = scene.plates.getOrNull(scene.currentPlate)
    val multiple = scene.plates.size > 1
    val strip = multiple || !current?.name.isNullOrBlank()
    val enabled = state.busy == null
    var menu by remember(scene.currentPlate) { mutableStateOf(false) }
    var dialog by remember(scene.currentPlate) { mutableStateOf<PlateDialog?>(null) }
    val actions = @Composable {
        val add = stringResource(R.string.plate_add)
        val canAdd = enabled && scene.plates.size < EngineSession.MAX_PLATES
        if (strip) {
            IconAction(SlicyIcons.Add, add, { engine.addPlate() }, enabled = canAdd, tint = SlicyColors.Cyan)
        } else {
            // Next to "add file", give this plus a stack of plates of its own.
            IconButton(onClick = { engine.addPlate() }, enabled = canAdd) {
                Box(Modifier.size(30.dp)) {
                    Icon(
                        SlicyIcons.Layers, add, Modifier.size(24.dp).align(Alignment.CenterStart),
                        tint = if (canAdd) SlicyColors.Text else SlicyColors.TextDisabled,
                    )
                    Icon(
                        SlicyIcons.Add, null,
                        Modifier.size(16.dp).align(Alignment.BottomEnd).background(SlicyColors.Background, CircleShape),
                        tint = if (canAdd) SlicyColors.Cyan else SlicyColors.TextDisabled,
                    )
                }
            }
        }
        Box {
            IconAction(
                SlicyIcons.More,
                stringResource(if (strip) R.string.plate_menu else R.string.action_more),
                { menu = true },
                enabled = enabled,
            )
            SlicyMenu(expanded = menu, onDismiss = { menu = false }) {
                if (multiple) PlateAction(R.string.plate_overview) { menu = false; dialog = PlateDialog.OVERVIEW }
                PlateAction(R.string.plate_rename) { menu = false; dialog = PlateDialog.RENAME }
                PlateAction(R.string.plate_arrange, !scene.currentIsEmpty) { menu = false; engine.arrange() }
                PlateAction(R.string.plate_slice, !scene.currentIsEmpty) { menu = false; engine.slice() }
                PlateAction(R.string.plate_arrange_all, !scene.isEmpty) { menu = false; dialog = PlateDialog.ARRANGE_ALL }
                if (multiple) PlateAction(R.string.plate_slice_all, !scene.isEmpty) { menu = false; engine.sliceAll() }
                PlateAction(R.string.action_clear_plate, !scene.currentIsEmpty) { menu = false; dialog = PlateDialog.CLEAR }
                if (multiple) PlateAction(R.string.plate_delete) { menu = false; dialog = PlateDialog.DELETE }
            }
        }
    }

    TopBar(
        title = if (preview) stringResource(R.string.preview_title) else state.projectName.ifBlank { stringResource(R.string.tab_files) },
        onBack = if (preview) onClosePreview else null,
    ) {
        if (!preview) IconAction(SlicyIcons.Add, stringResource(R.string.action_open_file), onAddFiles)
        if (!strip) actions()
    }
    if (strip) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            PlateStrip(scene, enabled, Modifier.weight(1f)) { index ->
                if (index == scene.currentPlate) menu = true else engine.selectPlate(index)
            }
            actions()
        }
    }

    val dismiss = { dialog = null }
    when (dialog) {
        PlateDialog.CLEAR -> ConfirmDialog(
            title = stringResource(R.string.clear_plate_title),
            info = stringResource(R.string.clear_plate_info),
            confirmLabel = stringResource(R.string.action_clear_plate),
            onDismiss = dismiss,
            onConfirm = { engine.clearPlate() },
        )
        PlateDialog.RENAME -> TextInputDialog(
            title = stringResource(R.string.plate_rename),
            label = stringResource(R.string.plate_number, scene.currentPlate + 1),
            initial = current?.name.orEmpty(),
            onDismiss = dismiss,
            onConfirm = { name ->
                dismiss()
                engine.renamePlate(scene.currentPlate, name)
            },
        )
        PlateDialog.DELETE -> if (multiple && current != null) {
            ConfirmDialog(
                title = stringResource(R.string.plate_delete_title),
                info = stringResource(R.string.plate_delete_info),
                subject = plateLabel(current),
                confirmLabel = stringResource(R.string.plate_delete),
                onDismiss = dismiss,
                onConfirm = { engine.removePlate(current.index) },
            )
        }
        PlateDialog.ARRANGE_ALL -> ConfirmDialog(
            title = stringResource(R.string.plate_arrange_all_title),
            info = stringResource(R.string.plate_arrange_all_info),
            confirmLabel = stringResource(R.string.plate_arrange_all),
            onDismiss = dismiss,
            onConfirm = { engine.arrangeAll() },
        )
        PlateDialog.OVERVIEW -> ChoiceDialog(
            title = stringResource(R.string.plate_overview),
            choices = scene.plates.map { plate ->
                val estimate = state.slices[plate.index]?.result
                val detail = stringResource(plate.mark.label) + if (estimate == null) "" else {
                    " · ${Format.duration(estimate.timeSeconds)} · ${Format.grams(estimate.weightGrams)}"
                }
                Choice(plate.index.toString(), plateLabel(plate), detail)
            },
            selected = scene.currentPlate.toString(),
            note = plateTotal(state),
            onDismiss = dismiss,
            onSelect = { key ->
                dismiss()
                if (key.toInt() != scene.currentPlate) engine.selectPlate(key.toInt())
            },
        )
        null -> Unit
    }
}

@Composable
private fun PlateAction(label: Int, enabled: Boolean = true, run: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, enabled = enabled, onClick = run)
}

@Composable
private fun PlateStrip(scene: Scene, enabled: Boolean, modifier: Modifier, onSelect: (Int) -> Unit) {
    BoxWithConstraints(modifier) {
        val requester = remember { BringIntoViewRequester() }
        val limit = minOf(maxWidth, 236.dp)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (plate in scene.plates) {
                val current = plate.index == scene.currentPlate
                val state = stringResource(plate.mark.label)
                val shape = RoundedCornerShape(50)
                Box(
                    Modifier
                        .widthIn(max = limit)
                        .heightIn(min = 48.dp)
                        .clip(shape)
                        .then(if (current) Modifier.bringIntoViewRequester(requester) else Modifier)
                        .selectable(current, enabled = enabled, role = Role.Tab, onClick = { onSelect(plate.index) })
                        .semantics { stateDescription = state },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .heightIn(min = 36.dp)
                            .background(if (current) SlicyColors.Cyan.copy(alpha = 0.16f) else SlicyColors.SurfaceHigh, shape)
                            .border(1.dp, if (current) SlicyColors.Cyan else SlicyColors.Outline, shape)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlateIcon(plate.mark)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            plateLabel(plate),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (current) SlicyColors.Cyan else SlicyColors.Text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // Recheck after renaming or resizing, even if the selected plate has not changed.
        LaunchedEffect(scene.currentPlate, scene.plates.map { it.name }, maxWidth) { requester.bringIntoView() }
    }
}

@Composable
private fun PlateIcon(mark: PlateMark) {
    val (icon, color) = when (mark) {
        PlateMark.EMPTY -> SlicyIcons.Bed to SlicyColors.TextSecondary
        PlateMark.LOADED -> SlicyIcons.Cube to SlicyColors.Text
        PlateMark.SLICED -> SlicyIcons.Check to SlicyColors.Green
        PlateMark.OUTSIDE -> SlicyIcons.Warning to SlicyColors.Amber
        PlateMark.FAILED -> SlicyIcons.Warning to SlicyColors.Red
    }
    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
}

/** For "all copies" the current plate can also be a target if some copies are elsewhere. */
internal fun SceneObject.canMoveTo(target: Int, instance: Int): Boolean =
    instances.any { (instance == EngineSession.ALL_COPIES || it.index == instance) && it.plate != target }

@Composable
internal fun MoveToPlateDialog(obj: SceneObject, state: EngineState, onDismiss: () -> Unit, onMove: (Int, Int) -> Unit) {
    var all by remember { mutableStateOf(false) }
    val instance = if (all) EngineSession.ALL_COPIES else state.selectedInstance
    SlicyDialog(
        title = stringResource(R.string.plate_move),
        onDismiss = onDismiss,
        buttons = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        if (obj.instances.size > 1) {
            RadioRow(!all, stringResource(R.string.plate_this_copy)) { all = false }
            RadioRow(all, stringResource(R.string.plate_all_copies)) { all = true }
            Gap(8.dp)
        }
        for (plate in state.scene.plates) {
            if (obj.canMoveTo(plate.index, instance)) {
                ValueRow(
                    label = plateLabel(plate),
                    value = stringResource(plate.mark.label),
                    chevron = true,
                    onClick = { onMove(instance, plate.index) },
                )
            }
        }
        if (state.scene.plates.size < EngineSession.MAX_PLATES) {
            PillButton(
                stringResource(R.string.plate_new),
                onClick = { onMove(instance, EngineSession.NEW_PLATE) },
                modifier = Modifier.fillMaxWidth(),
                icon = SlicyIcons.Add,
            )
        }
    }
}

@Composable
internal fun OverflowAction(state: EngineState, engine: EngineRepository, room: PanelRoom) {
    if (state.scene.allInside && state.pendingCopies == 0) return
    if (state.pendingCopies > 0) {
        StatusLine(
            stringResource(R.string.plate_pending_copies, state.pendingCopies),
            Modifier.wholeIn(room).padding(horizontal = 16.dp, vertical = 4.dp),
            StatusKind.WARNING,
        )
    }
    if (state.scene.plates.size < EngineSession.MAX_PLATES) {
        val title = stringResource(R.string.plate_move_outside)
        Row(
            Modifier.wholeIn(room).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { engine.moveOutsideToNewPlates() },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                enabled = state.busy == null,
            ) {
                Text(title, textAlign = TextAlign.Center)
            }
            InfoButton(title, stringResource(R.string.plate_move_outside_info))
        }
    }
}
