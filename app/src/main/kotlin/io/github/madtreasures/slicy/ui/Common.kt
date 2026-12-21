package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.madtreasures.slicy.R

// --- bars ---------------------------------------------------------------------------------------

/** An icon that can be pressed, with the touch area that fingers need. */
@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = SlicyColors.Text) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Icon(icon, contentDescription = description, tint = if (enabled) tint else SlicyColors.TextDisabled, modifier = Modifier.size(24.dp))
    }
}

/**
 * The line at the top of a screen: its title, the way back if there is one, and the ⓘ with what
 * the screen as a whole needs explained.
 */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    info: String = "",
    infoTitle: String = title,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(start = if (onBack == null) 20.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconAction(SlicyIcons.Back, stringResource(R.string.action_back), onBack)
            Spacer(Modifier.width(4.dp))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            // A long title gets a second line on a narrow screen, and becomes smaller before a
            // word is split; a compound like "Drucker-Einstellungen" may break after its hyphen,
            // which Android allows only where hyphenation is on. Only a name that is longer still
            // gives way to "…".
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(hyphens = Hyphens.Auto),
                color = SlicyColors.Text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                autoSize = WholeWords(min = 12.sp, max = MaterialTheme.typography.titleLarge.fontSize),
                modifier = Modifier.weight(1f, fill = false),
            )
            if (info.isNotEmpty()) InfoButton(infoTitle, info)
        }
        actions()
    }
}

@Composable
fun SlicySnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        Snackbar(
            data,
            shape = RoundedCornerShape(16.dp),
            containerColor = SlicyColors.SurfaceHighest,
            contentColor = SlicyColors.Text,
            actionColor = SlicyColors.Cyan,
        )
    }
}

/** A screen above the four parts of the app: a title, a way back and scrolling content. */
@Composable
fun SubScreen(
    title: String,
    onBack: () -> Unit,
    snackbar: SnackbarHostState? = null,
    info: String = "",
    infoTitle: String = title,
    actions: @Composable RowScope.() -> Unit = {},
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(SlicyColors.Background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            TopBar(title, onBack = onBack, info = info, infoTitle = infoTitle, actions = actions)
            // The space that the system bar and the keyboard take is given away here, once.
            val base = Modifier
                .fillMaxWidth()
                .weight(1f)
                .navigationBarsPadding()
                .imePadding()
            Column(if (scrollable) base.verticalScroll(rememberScrollState()) else base, content = content)
        }
        if (snackbar != null) {
            SlicySnackbarHost(
                snackbar,
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding(),
            )
        }
    }
}

/** A menu that drops down from what was tapped. */
@Composable
fun SlicyMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        containerColor = SlicyColors.SurfaceHigh,
        border = BorderStroke(1.dp, SlicyColors.Outline),
        content = content,
    )
}

// --- small parts --------------------------------------------------------------------------------

/** A filament colour. The rim keeps dark colours visible on the dark screen. */
@Composable
fun ColorDot(argb: Int, modifier: Modifier = Modifier, size: Dp = 20.dp, selected: Boolean = false) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(argb))
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) SlicyColors.Cyan else SlicyColors.Outline,
                shape = CircleShape,
            ),
    )
}

/** The title of a group of rows. What the group needs explained waits behind the ⓘ next to it. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, info: String = "") {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp, top = 14.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall.copy(letterSpacing = 0.4.sp),
            color = SlicyColors.TextSecondary,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (info.isNotEmpty()) InfoButton(text, info)
    }
}

/** A row that leads somewhere or opens a choice: a label, and the current value below it. */
@Composable
fun ValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    info: String = "",
    chevron: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(start = 20.dp, end = if (info.isEmpty() && !chevron) 20.dp else 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) SlicyColors.Text else SlicyColors.TextDisabled,
                // a long word ("Druckeinstellungen") becomes a little smaller with a large font, instead of being split
                autoSize = WholeWords(min = 12.sp, max = MaterialTheme.typography.bodyLarge.fontSize),
            )
            if (value.isNotEmpty()) {
                Text(value, style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
        if (info.isNotEmpty()) InfoButton(label, info)
        if (chevron) {
            Icon(SlicyIcons.ChevronRight, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
fun RadioRow(selected: Boolean, label: String, modifier: Modifier = Modifier, detail: String = "", enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
        }
    }
}

@Composable
fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            // a row of one line is still large enough to be hit with a finger
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        content()
    }
}

/**
 * What a part of the app shows while it has nothing to show: a picture, one line, and the way on.
 * @param compact for little room: without the picture, and with less space around
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    info: String = "",
    compact: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    Column(modifier.padding(if (compact) 16.dp else 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (!compact) {
            Box(
                Modifier
                    .size(96.dp)
                    .glow(SlicyColors.Blue, CircleShape, radius = 30.dp, alpha = 0.35f)
                    .background(SlicyColors.Surface, CircleShape)
                    .border(1.dp, SlicyColors.Outline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(20.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // keeps the title in the middle although the ⓘ stands next to it; a long word becomes a
            // little smaller on a narrow screen with a large font, instead of being split
            if (info.isNotEmpty()) Spacer(Modifier.width(48.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = SlicyColors.Text,
                textAlign = TextAlign.Center,
                autoSize = WholeWords(min = 12.sp, max = MaterialTheme.typography.titleMedium.fontSize),
                modifier = Modifier.weight(1f, fill = false),
            )
            if (info.isNotEmpty()) InfoButton(title, info)
        }
        if (action != null) {
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            action()
        }
    }
}

// --- dialogs ------------------------------------------------------------------------------------

/**
 * The frame of all dialogs: a title, the ⓘ for what the dialog needs explained, content and
 * the buttons at the bottom. The content scrolls where the screen is too small for it (a small
 * phone, a large font), and buttons that do not fit side by side go below each other: nothing
 * of a dialog is ever out of reach.
 *
 * @param backCloses the system's way back closes the dialog
 * @param outsideCloses a tap beside the dialog closes it
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SlicyDialog(
    title: String,
    onDismiss: () -> Unit,
    info: String = "",
    backCloses: Boolean = true,
    outsideCloses: Boolean = true,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The dialog sets its width itself: what Android would pick differs from device to device.
    val properties = DialogProperties(dismissOnBackPress = backCloses, dismissOnClickOutside = outsideCloses, usePlatformDefaultWidth = false)
    Dialog(onDismissRequest = onDismiss, properties = properties) {
        val shape = RoundedCornerShape(28.dp)
        Column(
            Modifier
                .padding(horizontal = 24.dp, vertical = 24.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(SlicyColors.Surface)
                .border(1.dp, SlicyColors.Outline.copy(alpha = 0.7f), shape)
                .padding(top = 18.dp, bottom = 8.dp),
        ) {
            Row(
                Modifier
                    .padding(start = 24.dp, end = if (info.isEmpty()) 24.dp else 8.dp)
                    .heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    // a line of a screen that became the title of its info box is longer than a title
                    style = if (title.length > LONG_TITLE) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    color = SlicyColors.Text,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (info.isNotEmpty()) InfoButton(title, info)
            }
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, top = 10.dp),
                content = content,
            )
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                buttons()
            }
        }
    }
}

private const val LONG_TITLE = 24

/** One of several options. [color] shows a filament colour next to it. */
class Choice(val key: String, val label: String, val detail: String = "", val color: Int? = null)

/**
 * Pick one of several options.
 * @param info what the choice is about, behind the ⓘ of the title
 * @param warning one line about what choosing costs, or ""
 * @param note a value that belongs to the choice, e.g. its default
 */
@Composable
fun ChoiceDialog(
    title: String,
    choices: List<Choice>,
    selected: String?,
    onDismiss: () -> Unit,
    info: String = "",
    warning: String = "",
    note: String = "",
    onSelect: (String) -> Unit,
) {
    SlicyDialog(
        title = title,
        info = info,
        onDismiss = onDismiss,
        buttons = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        Column {
            if (warning.isNotEmpty()) StatusLine(warning, Modifier.padding(bottom = 8.dp), StatusKind.WARNING)
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary, modifier = Modifier.padding(bottom = 4.dp))
            }
            for (choice in choices) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = choice.key == selected, role = Role.RadioButton, onClick = { onSelect(choice.key) })
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = choice.key == selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(choice.label, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
                        if (choice.detail.isNotEmpty()) {
                            Text(choice.detail, style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
                        }
                    }
                    if (choice.color != null) {
                        Spacer(Modifier.width(8.dp))
                        ColorDot(choice.color, size = 22.dp)
                    }
                }
            }
        }
    }
}

/**
 * Ask for one line of text.
 * @param info what is asked for, behind the ⓘ of the title
 * @param note a value that belongs to the input, e.g. the allowed range
 * @param check returns an error text for input that cannot be accepted, or null
 */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    label: String = "",
    info: String = "",
    note: String = "",
    suffix: String = "",
    keyboard: KeyboardType = KeyboardType.Text,
    check: (String) -> String? = { null },
    extraButton: (@Composable () -> Unit)? = null,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    SlicyDialog(
        title = title,
        info = info,
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = {
                val problem = check(text.trim())
                if (problem == null) onConfirm(text.trim()) else error = problem
            }) { Text(stringResource(R.string.action_ok)) }
        },
    ) {
        Column {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    error = null
                },
                label = if (label.isNotEmpty()) ({ Text(label) }) else null,
                suffix = if (suffix.isNotEmpty()) ({ Text(suffix) }) else null,
                singleLine = true,
                isError = error != null,
                // the error says what is wrong, the note (e.g. the allowed range) how to make it right: both stay
                supportingText = if (error == null && note.isEmpty()) {
                    null
                } else {
                    {
                        Column {
                            error?.let { Text(it) }
                            if (note.isNotEmpty()) Text(note, color = SlicyColors.TextSecondary)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            if (extraButton != null) extraButton()
        }
    }
}

/**
 * Asks before something is done that cannot be taken back.
 * @param info what will happen, behind the ⓘ of the title
 * @param subject what it is done to, e.g. the name of the printer that is removed
 */
@Composable
fun ConfirmDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    info: String = "",
    subject: String = "",
    onConfirm: () -> Unit,
) {
    SlicyDialog(
        title = title,
        info = info,
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirmLabel, fontWeight = FontWeight.Bold) }
        },
    ) {
        if (subject.isNotEmpty()) Text(subject, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.TextSecondary)
    }
}

@Composable
fun ColumnScope.Gap(height: Dp = 12.dp) {
    Spacer(Modifier.height(height))
}
