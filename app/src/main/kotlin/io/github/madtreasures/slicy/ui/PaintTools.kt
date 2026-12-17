package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintState
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.gl.PaintColors
import java.text.DecimalFormat
import kotlin.math.round

/** The engine accepts all three freehand tools for every kind of paint. */
internal val paintShapes = listOf(
    PaintTool.CIRCLE to R.string.paint_circle,
    PaintTool.SPHERE to R.string.paint_sphere,
    PaintTool.TRIANGLE to R.string.paint_triangle,
)

internal class PaintChoice(val state: Int, val color: Int, val label: Int)

internal fun paintChoices(kind: PaintKind, colors: IntArray): List<PaintChoice> = when (kind) {
    PaintKind.COLOR -> colors.mapIndexed { i, color -> PaintChoice(i + 1, color, R.string.paint_filament) }
    PaintKind.SUPPORT, PaintKind.SEAM -> listOf(
        PaintChoice(PaintState.ENFORCER, PaintColors.of(kind, PaintState.ENFORCER, colors), R.string.paint_enforce),
        PaintChoice(PaintState.BLOCKER, PaintColors.of(kind, PaintState.BLOCKER, colors), R.string.paint_block),
    )
}

/** Round the radius to 0.05 mm without losing access to either end of the engine's range. */
internal fun PaintSessionInfo.brushRadius(value: Float): Double =
    (round(value.toDouble() * 20.0) / 20.0).coerceIn(radiusMin, radiusMax)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaintTools(
    paint: Painting,
    colors: IntArray,
    engine: EngineRepository,
    canClear: Boolean,
    plateHeights: ClosedFloatingPointRange<Double>?,
    onClear: () -> Unit,
) {
    val brush = paint.brush
    val kind = paint.session.kind
    val choices = remember(kind, colors) { paintChoices(kind, colors) }
    var more by rememberSaveable { mutableStateOf(false) }
    var area by rememberSaveable { mutableDoubleStateOf(1.0) }
    var beforeErase by rememberSaveable { mutableIntStateOf(brush.state.coerceAtLeast(1)) }
    val erase = brush.state == PaintState.NONE
    val eraser = @Composable {
        Chip(
            stringResource(R.string.paint_erase),
            selected = erase,
            onClick = {
                if (!erase) beforeErase = brush.state
                engine.paintBrush(brush.copy(state = if (erase) beforeErase else PaintState.NONE))
            },
        )
    }
    // Keep the plate's size constant when switching tools. On very short screens the tools scroll.
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for ((tool, name) in paintShapes) {
                    Chip(
                        stringResource(name),
                        onClick = { engine.paintBrush(brush.copy(tool = tool)) },
                        selected = brush.tool == tool,
                    )
                }
            }
            if (paint.session.hasMore) {
                IconAction(
                    SlicyIcons.Sliders, stringResource(R.string.paint_more), onClick = { more = true },
                    tint = if (brush.tool.regionLabel != null || brush.overhangAngle > 0.0) SlicyColors.Cyan else SlicyColors.Text,
                )
            }
            IconAction(SlicyIcons.Delete, stringResource(R.string.paint_clear), onClear, enabled = canClear, tint = SlicyColors.Red)
        }
        if (brush.tool.regionLabel == null) {
            BrushSize(brush, paint.session) { engine.paintBrush(brush.copy(radius = it)) }
        } else {
            Chip(regionSummary(brush), onClick = { more = true }, selected = true)
        }
        if (kind == PaintKind.COLOR) {
            // A project can have sixteen filaments. Keep the eraser next to the swatch strip.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup()) {
                    for (choice in choices) {
                        Swatch(choice, brush.state == choice.state) { engine.paintBrush(brush.copy(state = choice.state)) }
                    }
                }
                eraser()
            }
        } else {
            // Make both kinds of mark visible even on a narrow side panel with large text.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (choice in choices) {
                    Chip(
                        stringResource(choice.label),
                        onClick = { engine.paintBrush(brush.copy(state = choice.state)) },
                        selected = brush.state == choice.state,
                        leading = { ColorDot(choice.color, size = 14.dp) },
                    )
                }
                eraser()
            }
        }
    }
    if (more) {
        PaintMoreDialog(paint, engine, area, plateHeights, onArea = { area = it }, onDismiss = { more = false })
    }
}

@Composable
private fun BrushSize(brush: Brush, session: PaintSessionInfo, onRadius: (Double) -> Unit) {
    val adjustable = brush.tool == PaintTool.CIRCLE || brush.tool == PaintTool.SPHERE
    val title = stringResource(R.string.paint_radius)
    val format = remember { DecimalFormat("0.##") }
    val value = stringResource(R.string.paint_radius_value, format.format(brush.radius))
    val textColor = if (adjustable) SlicyColors.TextSecondary else SlicyColors.TextDisabled
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = textColor, modifier = Modifier.widthIn(max = 80.dp))
        Slider(
            value = brush.radius.toFloat(),
            onValueChange = { onRadius(session.brushRadius(it)) },
            enabled = adjustable,
            valueRange = session.radiusMin.toFloat()..session.radiusMax.toFloat(),
            modifier = Modifier.weight(1f).semantics {
                contentDescription = title
                stateDescription = value
            },
        )
        Text(
            value,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TABULAR_NUMBERS),
            color = textColor,
            modifier = Modifier.widthIn(min = 56.dp, max = 96.dp),
        )
    }
}

/** Numbers keep two filaments distinguishable even if their colours are identical. */
@Composable
private fun Swatch(choice: PaintChoice, selected: Boolean, choose: () -> Unit) {
    val description = stringResource(choice.label, choice.state)
    val color = Color(choice.color)
    val requester = remember { BringIntoViewRequester() }
    Box(
        Modifier
            .size(48.dp)
            .bringIntoViewRequester(requester)
            .clip(CircleShape)
            .selectable(selected, role = Role.RadioButton, onClick = choose)
            .semantics { contentDescription = description }
            .padding(3.dp)
            .border(2.dp, if (selected) SlicyColors.Cyan else Color.Transparent, CircleShape)
            .padding(4.dp)
            .background(color, CircleShape)
            .border(1.dp, SlicyColors.Outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            choice.state.toString(), style = MaterialTheme.typography.labelLarge,
            color = if (color.luminance() > 0.2f) Color.Black else Color.White,
            maxLines = 1, autoSize = OneLineFirst(10.sp, 15.sp),
        )
    }
    LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
}
