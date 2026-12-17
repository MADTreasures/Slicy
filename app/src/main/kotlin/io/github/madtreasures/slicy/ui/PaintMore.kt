package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.engine.PaintTool
import kotlin.math.round
import kotlin.math.roundToInt

/** The session tells us which region tools the slicer offers for this kind. */
internal val PaintTool.regionLabel: Int?
    get() = when (this) {
        PaintTool.SMART_FILL -> R.string.paint_smart
        PaintTool.BUCKET_FILL -> R.string.paint_bucket
        PaintTool.HEIGHT_RANGE -> R.string.paint_height_range
        else -> null
    }

internal val PaintSessionInfo.hasMore: Boolean
    get() = gapFill || kind == PaintKind.SUPPORT || tools.any { it.regionLabel != null }

internal fun PaintSessionInfo.initialOverhang(brush: Brush): Double = when {
    brush.overhangAngle > 0 -> brush.overhangAngle
    overhangAngle > 0 -> overhangAngle
    else -> 45.0
}.coerceIn(1.0, angleMax)

/** A band starts in plate coordinates. Contact with a flat top or bottom is sufficient. */
internal fun paintBottom(value: String, height: Double, plateHeights: ClosedFloatingPointRange<Double>?): Double? {
    val edge = value.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    if (plateHeights != null && (edge > plateHeights.endInclusive || edge + height < plateHeights.start)) return null
    return edge
}

@Composable
internal fun regionSummary(brush: Brush): String {
    val title = brush.tool.regionLabel ?: return ""
    val parameter = when {
        brush.tool == PaintTool.HEIGHT_RANGE -> stringResource(R.string.paint_radius_value, Format.mm(brush.height))
        brush.fillAngle == Brush.SAME_COLOR -> stringResource(R.string.paint_same_color)
        else -> stringResource(R.string.paint_angle_value, brush.fillAngle.roundToInt())
    }
    return stringResource(title) + " · " + parameter
}

/**
 * Draft settings live in this dialog. Cancel leaves the brush unchanged. A typed band uses
 * the new brush immediately, whereas gap fill uses only the area and leaves the brush alone.
 */
@Composable
internal fun PaintMoreDialog(
    paint: Painting,
    engine: EngineRepository,
    area: Double,
    plateHeights: ClosedFloatingPointRange<Double>?,
    onArea: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    val session = paint.session
    val brush = paint.brush
    val freehand = brush.tool.takeIf { it.regionLabel == null } ?: PaintTool.CIRCLE
    var tool by rememberSaveable { mutableStateOf(brush.tool) }
    var sameColor by rememberSaveable { mutableStateOf(brush.fillAngle == Brush.SAME_COLOR) }
    var fillAngle by rememberSaveable { mutableDoubleStateOf(if (sameColor) Brush.FILL_ANGLE_DEFAULT else brush.fillAngle) }
    var height by rememberSaveable { mutableDoubleStateOf(brush.height) }
    var bottom by rememberSaveable { mutableStateOf("") }
    var overhangs by rememberSaveable { mutableStateOf(brush.overhangAngle > 0.0) }
    var overhangAngle by rememberSaveable { mutableDoubleStateOf(session.initialOverhang(brush)) }
    var gapArea by rememberSaveable { mutableDoubleStateOf(area.coerceAtMost(session.gapAreaMax)) }

    fun accept() {
        engine.paintBrush(
            brush.copy(
                tool = tool,
                fillAngle = if (sameColor) Brush.SAME_COLOR else fillAngle,
                height = height,
                overhangAngle = if (overhangs) overhangAngle else 0.0,
            ),
        )
        onArea(gapArea)
        onDismiss()
    }

    SlicyDialog(
        title = stringResource(R.string.paint_more),
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = { accept() }) { Text(stringResource(R.string.action_ok)) }
        },
    ) {
        PaintOption(R.string.paint_brush, tool == freehand, R.string.paint_help_info) { tool = freehand }
        for (item in session.tools) {
            val title = item.regionLabel ?: continue
            val info = when (item) {
                PaintTool.BUCKET_FILL -> R.string.paint_bucket_info
                PaintTool.SMART_FILL -> R.string.paint_smart_info
                else -> R.string.paint_height_range_info
            }
            PaintOption(title, tool == item, info) { tool = item }
            if (item != tool) continue
            if (item == PaintTool.BUCKET_FILL) {
                PaintOption(R.string.paint_same_color, sameColor, R.string.paint_same_color_info, check = true) { sameColor = !sameColor }
            }
            if (item == PaintTool.HEIGHT_RANGE) {
                PaintScale(
                    R.string.paint_height, height, session.heightMin, session.heightMax,
                    stringResource(R.string.paint_radius_value, Format.mm(height)), step = 0.1,
                ) { height = it }
                TypedBand(bottom, paintBottom(bottom, height, plateHeights), onBottom = { bottom = it }) { edge ->
                    accept()
                    engine.paintHeightRange(edge)
                }
            } else if (item != PaintTool.BUCKET_FILL || !sameColor) {
                PaintScale(
                    R.string.paint_fill_angle, fillAngle, 0.0, session.angleMax,
                    stringResource(R.string.paint_angle_value, fillAngle.roundToInt()),
                ) { fillAngle = it }
            }
        }

        if (session.kind == PaintKind.SUPPORT) {
            Hairline()
            PaintOption(R.string.paint_overhangs, overhangs, R.string.paint_overhangs_info, check = true) { overhangs = !overhangs }
            if (overhangs) {
                PaintScale(
                    R.string.paint_overhang_angle, overhangAngle, 1.0, session.angleMax,
                    stringResource(R.string.paint_angle_value, overhangAngle.roundToInt()),
                ) { overhangAngle = it }
            }
        }

        if (session.gapFill) {
            Hairline()
            Gap(12.dp)
            PaintScale(
                R.string.paint_gap_area, gapArea, 0.0, session.gapAreaMax,
                stringResource(R.string.paint_area_value, Format.mm(gapArea)), step = Brush.GAP_AREA_STEP,
            ) { gapArea = it }
            val fill = stringResource(R.string.paint_fill_gaps)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    fill,
                    modifier = Modifier.weight(1f),
                    style = PillStyle.SECONDARY,
                    enabled = gapArea > 0 && paint.surface.triangleCount > 0 && !paint.pending,
                    onClick = {
                        onArea(gapArea)
                        onDismiss()
                        engine.paintFillGaps(gapArea)
                    },
                )
                InfoButton(fill, stringResource(R.string.paint_fill_gaps_info))
            }
        }
    }
}

@Composable
private fun PaintOption(label: Int, selected: Boolean, info: Int, check: Boolean = false, onClick: () -> Unit) {
    val title = stringResource(label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val choice = if (check) {
            Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { onClick() })
        } else {
            Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
        }
        Row(
            Modifier.weight(1f).then(choice).heightIn(min = 48.dp).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (check) Checkbox(checked = selected, onCheckedChange = null) else RadioButton(selected, onClick = null)
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
        }
        InfoButton(title, stringResource(info))
    }
}

@Composable
private fun PaintScale(
    label: Int,
    value: Double,
    minimum: Double,
    maximum: Double,
    display: String,
    step: Double = 1.0,
    onChange: (Double) -> Unit,
) {
    val title = stringResource(label)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
        Text(display, style = MaterialTheme.typography.labelLarge, color = SlicyColors.Cyan)
    }
    Slider(
        value = value.toFloat(),
        valueRange = minimum.toFloat()..maximum.toFloat(),
        onValueChange = { onChange((round(it / step) * step).coerceIn(minimum, maximum)) },
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = title
            stateDescription = display
        },
    )
}

@Composable
private fun TypedBand(bottom: String, edge: Double?, onBottom: (String) -> Unit, onPaint: (Double) -> Unit) {
    val title = stringResource(R.string.paint_bottom)
    val invalid = bottom.isNotBlank() && edge == null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = bottom,
            onValueChange = onBottom,
            label = { Text(title) },
            singleLine = true,
            isError = invalid,
            supportingText = if (invalid) {
                { Text(stringResource(R.string.settings_invalid)) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
        )
        InfoButton(title, stringResource(R.string.paint_bottom_info))
    }
    PillButton(
        text = stringResource(R.string.paint_apply_height),
        onClick = { if (edge != null) onPaint(edge) },
        enabled = edge != null,
        style = PillStyle.SECONDARY,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
    )
}
