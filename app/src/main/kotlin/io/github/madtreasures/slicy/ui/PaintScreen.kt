package io.github.madtreasures.slicy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.gl.RenderInput
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val PaintKind.title: Int
    get() = when (this) {
        PaintKind.COLOR -> R.string.paint_color
        PaintKind.SUPPORT -> R.string.paint_support
        PaintKind.SEAM -> R.string.paint_seam
    }

@Composable
internal fun PaintEntry(state: EngineState, engine: EngineRepository, onFilaments: () -> Unit) {
    var choosing by rememberSaveable(state.selectedObject) { mutableStateOf(false) }
    val title = stringResource(R.string.paint_entry)
    Chip(
        title, onClick = { choosing = true }, enabled = state.busy == null,
        leading = { Icon(SlicyIcons.Edit, contentDescription = null, tint = SlicyColors.Cyan) },
    )
    if (choosing) {
        val close = { choosing = false }
        val needsFilament = state.catalog.projectFilaments.size < 2
        SlicyDialog(
            title = title,
            onDismiss = close,
            buttons = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            for (kind in PaintKind.entries) {
                val color = kind == PaintKind.COLOR
                val add = color && needsFilament
                ValueRow(
                    label = stringResource(kind.title),
                    value = if (add) stringResource(R.string.filament_add) else "",
                    info = if (color) stringResource(R.string.paint_color_info) else "",
                    chevron = true,
                    onClick = {
                        close()
                        if (add) onFilaments() else engine.beginPainting(kind)
                    },
                )
            }
        }
    }
}

/** An outstanding sample may change the surface, even before the first undo step appears. */
internal class PaintActions(paint: Painting) {
    private val settled = !paint.pending && !paint.session.stroke
    val undo = settled && paint.session.canUndo
    val redo = settled && paint.session.canRedo
    val clear = settled && paint.surface.triangleCount > 0
    val confirmDiscard = !settled || paint.session.modified
}

@Composable
internal fun PaintScreen(state: EngineState, engine: EngineRepository, memory: CameraMemory) {
    val paint = state.paint ?: return
    val kind = paint.session.kind
    val title = stringResource(kind.title)
    val actions = PaintActions(paint)
    val handle = remember { PlateHandle() }
    val enabled = state.busy == null
    var failure by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    val cancel: () -> Unit = {
        if (enabled) {
            if (actions.confirmDiscard) confirmDiscard = true else engine.endPainting(false)
        }
    }
    BackHandler(onBack = cancel)
    val colors = remember(state.catalog.projectFilaments) {
        state.catalog.projectFilaments.map { Format.parseColor(it.color) }.toIntArray()
    }
    val plateHeights = remember(state.scene, paint.session.objectIndex, paint.instanceIndex) {
        state.scene.objects.getOrNull(paint.session.objectIndex)?.instances
            ?.firstOrNull { it.index == paint.instanceIndex }?.let { it.min.z..it.max.z }
    }
    val input = remember(state.scene, state.meshes, colors, paint, state.selectedObject, state.selectedInstance) {
        RenderInput(
            scene = state.scene,
            meshes = state.meshes,
            filamentColors = colors,
            selectedObject = state.selectedObject,
            selectedInstance = state.selectedInstance,
            paint = paint,
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        PlateAndPanel(
            beside = sideBySide(maxWidth, maxHeight),
            bar = { PaintBar(kind, title, paint.brush.overhangAngle, enabled, cancel, onDone = { engine.endPainting(true) }) },
            plate = {
                PlateCanvas(
                    input, memory, handle,
                    onSelect = { _, _ -> },
                    onMove = { _, _, _, _ -> },
                    onFailure = { failure = it },
                    modifier = Modifier.fillMaxSize(),
                    onPaint = engine::paintSamples,
                )
                Row(Modifier.align(Alignment.TopStart).padding(6.dp)) {
                    RoundIconButton(UndoIcon, stringResource(R.string.paint_undo), { engine.paintUndo() }, enabled = enabled && actions.undo)
                    RoundIconButton(RedoIcon, stringResource(R.string.paint_redo), { engine.paintRedo() }, enabled = enabled && actions.redo)
                }
                RoundIconButton(
                    SlicyIcons.ResetView,
                    stringResource(R.string.action_reset_view),
                    { handle.view?.resetView() },
                    Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
                if (paint.pending) PaintProgress(Modifier.align(Alignment.BottomEnd).padding(16.dp))
                failure?.let {
                    StatusLine(
                        stringResource(R.string.view_failed),
                        Modifier.align(Alignment.BottomCenter).padding(12.dp),
                        StatusKind.WARNING,
                        info = it,
                    )
                }
            },
            panel = {
                PaintTools(
                    paint, colors, engine, enabled && actions.clear, plateHeights,
                    onClear = { confirmClear = true },
                )
            },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.paint_clear_title),
            info = stringResource(R.string.paint_clear_info),
            subject = title,
            confirmLabel = stringResource(R.string.paint_clear),
            onDismiss = { confirmClear = false },
            onConfirm = { engine.paintClear() },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.paint_discard_title),
            info = stringResource(R.string.paint_discard_info),
            confirmLabel = stringResource(R.string.paint_discard),
            onDismiss = { confirmDiscard = false },
            onConfirm = { engine.endPainting(false) },
        )
    }
}

/** Avoid flashing an indicator on every sample. The plate remains interactive during a long edit. */
@Composable
private fun PaintProgress(modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        visible = true
    }
    if (visible) {
        val label = stringResource(R.string.paint_working)
        CircularProgressIndicator(
            modifier = modifier.size(24.dp).semantics { contentDescription = label },
            color = SlicyColors.Cyan,
            strokeWidth = 3.dp,
        )
    }
}

@Composable
private fun PaintBar(kind: PaintKind, title: String, overhang: Double, enabled: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    val help = stringResource(R.string.paint_help_info)
    val detail = when (kind) {
        PaintKind.COLOR -> ""
        PaintKind.SUPPORT -> stringResource(R.string.paint_support_info)
        PaintKind.SEAM -> stringResource(R.string.paint_seam_info)
    }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(SlicyIcons.Close, stringResource(R.string.action_cancel), onCancel, enabled = enabled)
        Spacer(Modifier.width(4.dp))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = SlicyColors.Text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = WholeWords(min = 12.sp, max = MaterialTheme.typography.titleLarge.fontSize),
                )
                if (overhang > 0.0) {
                    Text(
                        stringResource(R.string.paint_overhangs) + " · " + stringResource(R.string.paint_angle_value, overhang.roundToInt()),
                        style = MaterialTheme.typography.labelSmall,
                        color = SlicyColors.Cyan,
                    )
                }
            }
            InfoButton(title, if (detail.isEmpty()) help else "$help\n\n$detail")
        }
        PillButton(stringResource(R.string.paint_done), onDone, modifier = Modifier.widthIn(max = 114.dp), enabled = enabled)
    }
}

// A pair of mirrored arrows matching the other 24 dp line icons.
private fun historyArrow(redo: Boolean): ImageVector {
    fun x(value: Float): Float = if (redo) 24f - value else value
    return ImageVector.Builder(if (redo) "Redo" else "Undo", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = PathData {
                moveTo(x(8.5f), 4f)
                lineTo(x(3f), 9.5f)
                lineTo(x(8.5f), 15f)
                moveTo(x(3f), 9.5f)
                lineTo(x(13f), 9.5f)
                curveTo(x(18.5f), 9.5f, x(21f), 13f, x(21f), 19.5f)
            },
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}

private val UndoIcon by lazy { historyArrow(redo = false) }
private val RedoIcon by lazy { historyArrow(redo = true) }
