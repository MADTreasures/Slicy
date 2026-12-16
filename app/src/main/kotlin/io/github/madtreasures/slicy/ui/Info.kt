package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R

/** Marks the text of an open info box, so that a test can tell an explanation that was asked for from one that was not. */
const val INFO_BOX_TAG = "info-box"

/**
 * The small ⓘ. Explanations and operating hints are not written onto the screens; each waits
 * behind one of these, next to what it explains, until it is tapped.
 *
 * @param title what the explanation is about; also the title of the box
 */
@Composable
fun InfoButton(title: String, text: String, modifier: Modifier = Modifier, tint: Color = SlicyColors.TextSecondary) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.info_description, title)
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = { open = true })
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(SlicyIcons.Info, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
    }
    if (open) InfoDialog(title, text, onDismiss = { open = false })
}

/** The box that a ⓘ opens. */
@Composable
fun InfoDialog(title: String, text: String, onDismiss: () -> Unit) {
    SlicyDialog(
        title = title,
        onDismiss = onDismiss,
        buttons = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = SlicyColors.Text,
            modifier = Modifier.testTag(INFO_BOX_TAG),
        )
    }
}

enum class StatusKind { NOTE, WARNING, ERROR }

/**
 * Something that stands in the way or needs attention.
 * @param line what it is, short enough for one line of the screen
 * @param info what is behind it or what to do about it; waits behind the ⓘ of the line
 * @param detail values that belong to the line
 */
class Issue(val line: String, val info: String = "", val detail: String = "")

/**
 * Something that the user should not overlook, in one short line. What is behind it and what
 * to do about it is told by the ⓘ at its end.
 *
 * @param info the explanation, or "" if the line says it all
 * @param detail values that belong to the line, e.g. what the printer reports
 */
@Composable
fun StatusLine(
    text: String,
    modifier: Modifier = Modifier,
    kind: StatusKind = StatusKind.NOTE,
    info: String = "",
    detail: String = "",
    action: (@Composable () -> Unit)? = null,
) {
    val color = when (kind) {
        StatusKind.NOTE -> SlicyColors.TextSecondary
        StatusKind.WARNING -> SlicyColors.Amber
        StatusKind.ERROR -> SlicyColors.Red
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(color.copy(alpha = 0.08f), shape)
            .border(1.dp, color.copy(alpha = 0.32f), shape)
            .padding(start = 12.dp, end = if (info.isEmpty() && action == null) 12.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (kind != StatusKind.NOTE) {
            Icon(SlicyIcons.Warning, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
        ) {
            // never cut off: with a large font the line may need more room, and nothing else shows the rest
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (kind == StatusKind.NOTE) SlicyColors.Text else color)
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
            }
        }
        if (action != null) action()
        if (info.isNotEmpty()) InfoButton(title = text, text = info, tint = color)
    }
}

/**
 * A message that the engine or the printer wrote. Such texts can be long; the line shows their
 * beginning, the ⓘ the whole of it.
 */
@Composable
fun MessageLine(message: String, kind: StatusKind, title: String, modifier: Modifier = Modifier) {
    val text = message.trim()
    val first = text.lineSequence().first().trim()
    val short = isShortMessage(text)
    val shape = RoundedCornerShape(14.dp)
    val color = if (kind == StatusKind.ERROR) SlicyColors.Red else SlicyColors.Amber
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(color.copy(alpha = 0.08f), shape)
            .border(1.dp, color.copy(alpha = 0.32f), shape)
            .padding(start = 12.dp, end = if (short) 12.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SlicyIcons.Warning, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            first,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            // a short message is shown whole; of a long one the beginning, and the ⓘ has all of it
            maxLines = if (short) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
        )
        if (!short) InfoButton(title = title, text = text, tint = color)
    }
}

private const val MESSAGE_LINE_LENGTH = 90

/** A message of the engine or the printer that can be shown whole: one line, and not long. */
fun isShortMessage(message: String): Boolean {
    val text = message.trim()
    return text.length <= MESSAGE_LINE_LENGTH && text.lines().size == 1
}

/**
 * What the engine or the system said about a failure, under the line that names it: a short text
 * whole, of a long one its beginning, with all of it behind the ⓘ – such texts explain at length.
 *
 * @param title what the text is about; the title of its box
 */
@Composable
fun EngineDetail(detail: String, title: String, modifier: Modifier = Modifier) {
    val text = detail.trim()
    if (text.isEmpty()) return
    val short = isShortMessage(text)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (short) text else text.lineSequence().first().trim(),
            style = MaterialTheme.typography.bodyMedium,
            color = SlicyColors.TextSecondary,
            maxLines = if (short) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (!short) InfoButton(title = title, text = text)
    }
}
