package io.github.madtreasures.slicy.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow as BoxShadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.madtreasures.slicy.R
import kotlin.math.roundToInt

/**
 * Light around a shape: the glow of the buttons, the active tab and the dots. It is a blurred
 * copy of the shape behind it, which every supported Android version can draw.
 */
fun Modifier.glow(color: Color, shape: Shape, radius: Dp = 18.dp, alpha: Float = 0.45f, spread: Dp = 0.dp): Modifier =
    dropShadow(shape, BoxShadow(radius = radius, color = color, spread = spread, alpha = alpha))

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(SlicyColors.Hairline),
    )
}

/** A group of rows that belong together, on a surface that is a little lighter than the screen. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SlicyColors.Surface)
            .border(1.dp, SlicyColors.Hairline, shape),
        content = content,
    )
}

// --- buttons ------------------------------------------------------------------------------------

enum class PillStyle {
    /** the one thing to do next: cyan, with light around it */
    PRIMARY,

    /** everything else */
    SECONDARY,

    /** removes something */
    DANGER,
}

/** A rounded button. [large] is the size of the two buttons below the print progress. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.PRIMARY,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    large: Boolean = false,
) {
    val shape = RoundedCornerShape(if (large) 18.dp else 16.dp)
    val background = when (style) {
        PillStyle.PRIMARY -> Brush.verticalGradient(listOf(Color(0xFF63F4F9), SlicyColors.Cyan, Color(0xFF12C6D6)))
        else -> Brush.verticalGradient(listOf(SlicyColors.SurfaceHighest, SlicyColors.SurfaceHigh))
    }
    val content = when (style) {
        PillStyle.PRIMARY -> SlicyColors.OnCyan
        PillStyle.SECONDARY -> SlicyColors.Text
        PillStyle.DANGER -> SlicyColors.Red
    }
    val rim = when (style) {
        PillStyle.PRIMARY -> Color(0xFFA6FAFD)
        PillStyle.SECONDARY -> SlicyColors.Outline
        PillStyle.DANGER -> SlicyColors.Red.copy(alpha = 0.55f)
    }
    Row(
        modifier
            .heightIn(min = if (large) 56.dp else 48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .then(
                if (enabled && style == PillStyle.PRIMARY) {
                    Modifier.glow(SlicyColors.Cyan, shape, radius = if (large) 22.dp else 14.dp, alpha = if (large) 0.5f else 0.35f)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(background)
            .border(1.dp, rim, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (large) 14.dp else 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint ?: content, modifier = Modifier.size(if (large) 26.dp else 20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = if (large) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.labelLarge,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // in a narrow button or with a large font the label gets smaller, and only where that is
            // not enough, it takes a second line, between two words
            autoSize = OneLineFirst(min = 12.sp, max = if (large) 20.sp else 15.sp),
        )
    }
}

/** A round button with one icon, for the corners of a picture. */
@Composable
fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .background(SlicyColors.SurfaceHigh.copy(alpha = 0.9f), CircleShape)
                .border(1.dp, SlicyColors.Outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (enabled) SlicyColors.Text else SlicyColors.TextDisabled, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A small rounded button for one of several actions in a row. With [selected] it is a switch
 * that shows whether it is on.
 */
@Composable
fun Chip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(50)
    val on = selected == true
    val interaction = if (selected == null) {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
    }
    Box(
        modifier
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(shape)
            .then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 36.dp)
                .background(if (on) SlicyColors.Cyan.copy(alpha = 0.16f) else SlicyColors.SurfaceHigh, shape)
                .border(1.dp, if (on) SlicyColors.Cyan.copy(alpha = 0.7f) else SlicyColors.Outline, shape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(8.dp))
            }
            // a label wider than the row it stands in (a large font, a narrow panel) takes a second line
            Text(text, style = MaterialTheme.typography.labelMedium, color = if (on) SlicyColors.Cyan else SlicyColors.Text)
        }
    }
}

// --- the switch between two views ---------------------------------------------------------------

class ToggleOption<T>(val value: T, val label: String, val icon: ImageVector)

/** Two or three views to choose from, side by side in one pill. */
@Composable
fun <T> PillToggle(options: List<ToggleOption<T>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val pill = RoundedCornerShape(50)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .matchParentSize()
                .padding(vertical = 6.dp)
                .background(SlicyColors.Surface, pill)
                .border(1.dp, SlicyColors.Outline.copy(alpha = 0.8f), pill),
        )
        Row(Modifier.selectableGroup()) {
            for (option in options) {
                val active = option.value == selected
                Box(
                    Modifier
                        .width(106.dp)
                        .height(48.dp)
                        .clip(pill)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(option.value) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .then(
                                if (active) {
                                    Modifier
                                        .glow(SlicyColors.Cyan, pill, radius = 12.dp, alpha = 0.4f)
                                        .background(Brush.verticalGradient(listOf(Color(0xFF14808C), Color(0xFF0A4B5A))), pill)
                                        .border(1.dp, SlicyColors.Cyan.copy(alpha = 0.75f), pill)
                                } else {
                                    Modifier
                                },
                            ),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            option.icon,
                            contentDescription = null,
                            tint = if (active) SlicyColors.Cyan else SlicyColors.Text.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            option.label,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (active) SlicyColors.Text else SlicyColors.Text.copy(alpha = 0.85f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

// --- values -------------------------------------------------------------------------------------

/** A dot that says in which state something is, with light of its colour. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(
        modifier
            .size(size)
            .glow(color, CircleShape, radius = 8.dp, alpha = 0.7f)
            .background(color, CircleShape),
    )
}

/** The state of something in a word or two, behind a dot of its colour. */
@Composable
fun StateLine(color: Color, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StatusDot(color)
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = color)
    }
}

/**
 * One measured value with its icon: the temperature of the nozzle, the speed of the fan. Nothing
 * of it is ever cut off: where the room is too small, label and value wrap, and [FitRow] gives a
 * tile a row of its own before it comes to that.
 */
@Composable
fun StatTile(icon: ImageVector, label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = SlicyColors.TextSecondary)
            Text(
                value,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TABULAR_NUMBERS, fontSize = 18.sp, lineHeight = 24.sp),
                color = SlicyColors.Text,
            )
        }
    }
}

/**
 * Places [items] side by side as long as they fit into the width, and starts a new row for the
 * next one when it does not: on a narrow screen or with a large font, values and buttons move
 * below each other instead of being cut off. The room that a row leaves is shared out by
 * [weights]; an item with weight 0 keeps the width it needs, unless it is alone in its row.
 *
 * @param spacing the room between two items next to each other, on both sides of the [divider]
 * @param divider drawn between two items next to each other; it has to be one element
 */
@Composable
fun FitRow(
    items: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
    weights: List<Float> = List(items.size) { 1f },
    spacing: Dp = 0.dp,
    rowSpacing: Dp = 0.dp,
    divider: (@Composable () -> Unit)? = null,
) {
    require(weights.size == items.size) { "one weight per item" }
    val contents = buildList<@Composable () -> Unit> {
        // each item in a box of its own, which hands the width of its place on to the item
        for (item in items) add { Box(propagateMinConstraints = true) { item() } }
        if (divider != null) add { repeat((items.size - 1).coerceAtLeast(0)) { divider() } }
    }
    Layout(contents = contents, modifier = modifier) { measurables, constraints ->
        val cells = measurables.take(items.size).map { it.first() }
        val lines = if (divider != null) measurables[items.size] else emptyList()
        val gap = spacing.roundToPx()
        val between = if (divider != null) 2 * gap + (lines.firstOrNull()?.maxIntrinsicWidth(Constraints.Infinity) ?: 0) else gap
        val wants = cells.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val available = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE

        // the rows: as many items in each as fit, in their order
        val rows = ArrayList<IntRange>()
        var first = 0
        var used = 0
        for (i in cells.indices) {
            if (i > first && used + between + wants[i] > available) {
                rows.add(first until i)
                first = i
                used = 0
            }
            used += if (i == first) wants[i] else between + wants[i]
        }
        if (cells.isNotEmpty()) rows.add(first until cells.size)

        class Line(val items: List<Placeable>, val dividers: List<Placeable?>, val height: Int)
        var nextDivider = 0
        val measured = rows.map { row ->
            val natural = row.sumOf { wants[it] } + between * (row.count() - 1)
            val free = if (available == Int.MAX_VALUE) 0 else (available - natural).coerceAtLeast(0)
            val total = row.sumOf { weights[it].toDouble() }
            val lastWeighted = row.lastOrNull { weights[it] > 0f }
            var shared = 0
            val widths = row.map { i ->
                val share = if (total > 0.0) (free * weights[i] / total).toInt() else 0
                shared += share
                i to share
            }.map { (i, share) ->
                // what the rounding left goes to the last item that takes a share
                val rest = if (i == lastWeighted) free - shared else 0
                // an item alone in its row has all of it, so that it can keep its side
                if (row.count() == 1 && available != Int.MAX_VALUE) available else (wants[i] + share + rest).coerceAtMost(available)
            }
            val placeables = row.mapIndexed { k, i -> cells[i].measure(Constraints(minWidth = widths[k], maxWidth = widths[k])) }
            val height = placeables.maxOf { it.height }
            val dividers = (1 until row.count()).map { lines.getOrNull(nextDivider++)?.measure(Constraints(maxHeight = height)) }
            Line(placeables, dividers, height)
        }
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else measured.maxOfOrNull { line -> line.items.sumOf { it.width } + between * (line.items.size - 1) } ?: 0
        val rowGap = rowSpacing.roundToPx()
        val height = measured.sumOf { it.height } + rowGap * (measured.size - 1).coerceAtLeast(0)
        layout(width, constraints.constrainHeight(height)) {
            var y = 0
            for (line in measured) {
                var x = 0
                line.items.forEachIndexed { k, placeable ->
                    if (k > 0) {
                        line.dividers[k - 1]?.let { it.place(x + gap, y + (line.height - it.height) / 2) }
                        x += between
                    }
                    placeable.place(x, y + (line.height - placeable.height) / 2)
                    x += placeable.width
                }
                y += line.height + rowGap
            }
        }
    }
}

/**
 * A picture above its words, both in the middle of the place. Where the height does not hold
 * both, the picture is left out, so that the words are never cut.
 */
@Composable
fun PictureAboveWords(picture: @Composable () -> Unit, words: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 14.dp) {
    Layout(contents = listOf(picture, words), modifier = modifier) { (pictures, texts), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val text = texts.map { it.measure(loose) }
        val image = pictures.map { it.measure(loose) }
        val textHeight = text.sumOf { it.height }
        val imageHeight = image.maxOfOrNull { it.height } ?: 0
        val space = gap.roundToPx()
        val withPicture = !constraints.hasBoundedHeight || imageHeight + space + textHeight <= constraints.maxHeight
        val content = if (withPicture) imageHeight + space + textHeight else textHeight
        val widest = (text + image).maxOfOrNull { it.width } ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else widest
        val height = constraints.constrainHeight(content)
        layout(width, height) {
            var y = ((height - content) / 2).coerceAtLeast(0)
            if (withPicture) {
                image.forEach { it.place((width - it.width) / 2, y) }
                y += imageHeight + space
            }
            text.forEach {
                it.place((width - it.width) / 2, y)
                y += it.height
            }
        }
    }
}

/**
 * The largest font size from [max] down to [min] at which the text fits into its lines without a
 * word broken in the middle: a long German word ("Drucker-Einstellungen") on a narrow screen with
 * a large font becomes a little smaller, instead of being split after whatever letter has room
 * last. Where not even [min] is enough, the text keeps [min] and breaks where it has to.
 */
class WholeWords(private val min: TextUnit, private val max: TextUnit, private val step: TextUnit = 0.5.sp) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = max.value
        while (size > min.value) {
            val layout = performLayout(constraints, text, size.sp)
            if (!layout.hasVisualOverflow && !layout.breaksAWord()) return size.sp
            size -= step.value
        }
        return min
    }

    override fun equals(other: Any?): Boolean = other is WholeWords && other.min == min && other.max == max && other.step == step

    override fun hashCode(): Int = (min.hashCode() * 31 + max.hashCode()) * 31 + step.hashCode()
}

/**
 * The largest font size from [max] down to [min] at which the text fits on one line; where not even
 * [min] is enough, the largest at which it fits on the lines it may have without a word broken in
 * the middle: a label stays on one line as long as it can, and then breaks between two words.
 */
class OneLineFirst(private val min: TextUnit, private val max: TextUnit, private val step: TextUnit = 0.5.sp) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = max.value
        while (size >= min.value) {
            val layout = performLayout(constraints, text, size.sp)
            if (layout.lineCount == 1 && !layout.hasVisualOverflow) return size.sp
            size -= step.value
        }
        size = max.value
        while (size > min.value) {
            val layout = performLayout(constraints, text, size.sp)
            if (!layout.hasVisualOverflow && !layout.breaksAWord()) return size.sp
            size -= step.value
        }
        return min
    }

    override fun equals(other: Any?): Boolean = other is OneLineFirst && other.min == min && other.max == max && other.step == step

    override fun hashCode(): Int = ((min.hashCode() * 31 + max.hashCode()) * 31 + step.hashCode()) * 31 + 1
}

/** Whether a line of the text ends between two letters or digits of the same word. */
internal fun TextLayoutResult.breaksAWord(): Boolean {
    val text = layoutInput.text.text
    for (line in 0 until lineCount - 1) {
        val end = getLineEnd(line)
        if (end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()) return true
    }
    return false
}

/** A value with its name above it, without an icon. */
@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = SlicyColors.TextSecondary)
        Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = TABULAR_NUMBERS), color = SlicyColors.Text)
    }
}

/** How many of [count] marks are lit at [fraction]: none before the start, all of them only at the end. */
internal fun litMarks(fraction: Float, count: Int): Int {
    if (count <= 0 || fraction.isNaN() || fraction <= 0f) return 0
    if (fraction >= 1f) return count
    return (fraction * count).roundToInt().coerceIn(1, (count - 1).coerceAtLeast(1))
}

private val DimMark = Color(0xFF1A2338)

/**
 * Progress as a row of marks that light up from purple over blue to cyan.
 * @param fraction 0 to 1, or null while the progress is unknown: then a group of marks travels along the bar
 */
@Composable
fun SegmentedProgress(fraction: Float?, modifier: Modifier = Modifier) {
    val travel = if (fraction == null) {
        val transition = rememberInfiniteTransition(label = "progress")
        val position by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "position")
        position
    } else {
        0f
    }
    val semantics = if (fraction == null) Modifier.progressSemantics() else Modifier.progressSemantics(fraction.coerceIn(0f, 1f))
    Canvas(
        modifier
            .fillMaxWidth()
            .height(18.dp)
            .then(semantics),
    ) {
        val mark = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val count = ((size.width + gap) / (mark + gap)).toInt().coerceAtLeast(1)
        val step = size.width / count
        val lit = if (fraction == null) 0 else litMarks(fraction, count)
        val window = (count / 6).coerceAtLeast(3)
        val head = (travel * (count + window)).toInt()
        for (i in 0 until count) {
            val on = if (fraction == null) i <= head && i > head - window else i < lit
            val leading = fraction != null && i == lit - 1 && lit < count
            val color = when {
                !on -> DimMark
                leading -> Color(0xFFB8FBFF)
                fraction == null -> SlicyColors.glowAt((i - (head - window)).toFloat() / window)
                else -> SlicyColors.glowAt(if (lit > 1) i.toFloat() / (lit - 1) else 1f)
            }
            val height = if (leading) size.height else size.height * 0.88f
            val left = i * step + (step - mark) / 2
            if (leading) {
                // the light of the mark that was reached last
                drawCircle(
                    Brush.radialGradient(listOf(SlicyColors.Cyan.copy(alpha = 0.55f), Color.Transparent), Offset(left + mark / 2, size.height / 2), size.height * 1.3f),
                    radius = size.height * 1.3f,
                    center = Offset(left + mark / 2, size.height / 2),
                )
            }
            drawRoundRect(color, Offset(left, (size.height - height) / 2), Size(mark, height), CornerRadius(mark / 2))
        }
    }
}

// --- a screen held sideways ---------------------------------------------------------------------

/** From this width on, a screen that is wider than high shows its picture next to the rest. */
private val SIDE_BY_SIDE = 560.dp

/**
 * Whether a part of the app of this size puts its picture (the printer's, the plate) beside what
 * belongs to it rather than above: a phone held sideways has no room for both one above the other.
 */
internal fun sideBySide(width: Dp, height: Dp): Boolean = width > height && width >= SIDE_BY_SIDE

// --- the bar with the four parts of the app -----------------------------------------------------

private class BarEntry(val tab: Tab, val icon: ImageVector, val label: Int)

private val BAR_HEIGHT = 62.dp

private val BarEntries = listOf(
    BarEntry(Tab.PRINTER, SlicyIcons.Printer, R.string.tab_printer),
    BarEntry(Tab.FILES, SlicyIcons.Folder, R.string.tab_files),
    BarEntry(Tab.HISTORY, SlicyIcons.Clock, R.string.tab_history),
    BarEntry(Tab.PROFILE, SlicyIcons.Person, R.string.tab_profile),
)

/** @param printerOnline the printer is connected: from the other parts of the app, a dot at its icon tells so */
@Composable
fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier, printerOnline: Boolean = false) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(SlicyColors.BackgroundRaised, SlicyColors.Background))),
    ) {
        Hairline()
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = BAR_HEIGHT)
                .selectableGroup(),
        ) {
            for (entry in BarEntries) {
                val active = entry.tab == selected
                val color = if (active) SlicyColors.Cyan else SlicyColors.TextSecondary
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = BAR_HEIGHT)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(entry.tab) })
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box {
                        Icon(entry.icon, contentDescription = null, tint = color, modifier = Modifier.size(26.dp))
                        // the printer's own page says it with the dot in its bar at the top
                        if (entry.tab == Tab.PRINTER && printerOnline && !active) {
                            val online = stringResource(R.string.link_online)
                            StatusDot(
                                SlicyColors.Green,
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 4.dp, y = (-2).dp)
                                    .semantics { contentDescription = online },
                                size = 7.dp,
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        stringResource(entry.label),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // with a large font the name gets smaller rather than losing letters
                        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 13.sp, stepSize = 0.5.sp),
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                    Spacer(Modifier.height(5.dp))
                    // the line of light below the part that is open
                    Box(
                        Modifier
                            .width(78.dp)
                            .height(2.5.dp)
                            .then(
                                if (active) {
                                    Modifier
                                        .glow(SlicyColors.Cyan, RoundedCornerShape(50), radius = 10.dp, alpha = 0.8f)
                                        .background(
                                            Brush.horizontalGradient(listOf(Color.Transparent, SlicyColors.Cyan, SlicyColors.Cyan, Color.Transparent)),
                                            RoundedCornerShape(50),
                                        )
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
            }
        }
    }
}
