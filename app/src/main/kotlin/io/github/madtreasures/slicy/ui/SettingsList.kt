package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.engine.SettingInfo
import io.github.madtreasures.slicy.engine.SettingType
import io.github.madtreasures.slicy.engine.SettingsGroup
import kotlinx.coroutines.launch

/** How the engine writes "no value of its own": the printer's value applies. */
private const val NIL = "nil"

/**
 * The options of some groups with their current values. Changes go to the engine right away;
 * after each change the values are read again, because the engine may adjust them.
 *
 * @param version changes when the values have to be read again
 * @param titles translations of the group titles
 */
@Composable
fun SettingsGroups(
    engine: EngineRepository,
    scope: String,
    groups: List<SettingsGroup>,
    version: Int,
    titles: Map<String, String>,
    onRefused: (String) -> Unit,
) {
    var settings by remember(scope) { mutableStateOf<Map<String, SettingInfo>>(emptyMap()) }
    var loaded by remember(scope) { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SettingInfo?>(null) }
    // the engine answers from its own thread; the list takes the answers over on the main thread
    val coroutines = rememberMainScope()

    LaunchedEffect(scope, groups, version) {
        onMain {
            settings = engine.describeSettings(scope, groups.flatMap { it.keys }.distinct()).associateBy { it.key }
            loaded = true
        }
    }

    fun change(info: SettingInfo, value: String) {
        coroutines.launch {
            val refusal = engine.setSetting(scope, info.key, value)
            if (refusal != null) onRefused(refusal)
        }
    }

    Column {
        for (group in groups) {
            val items = group.keys.mapNotNull { settings[it] }
            if (items.isEmpty()) continue
            if (group.title.isNotEmpty()) SectionTitle(titles[group.title] ?: group.title)
            for (info in items) {
                SettingRow(info, onToggle = { change(info, if (it) "1" else "0") }, onOpen = { editing = info })
            }
        }
        if (loaded && groups.all { group -> group.keys.none { it in settings } }) {
            Text(
                stringResource(R.string.settings_none),
                style = MaterialTheme.typography.bodyMedium,
                color = SlicyColors.TextSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
        }
    }

    editing?.let { info ->
        SettingDialog(
            info = info,
            onDismiss = { editing = null },
            onChange = { value ->
                editing = null
                change(info, value)
            },
        )
    }
}

@Composable
private fun valueText(info: SettingInfo, value: String = info.value): String = when {
    value == NIL -> stringResource(R.string.settings_printer_default)
    info.type == SettingType.BOOL -> stringResource(if (value == "1" || value == "true") R.string.settings_on else R.string.settings_off)
    info.type == SettingType.ENUM -> info.displayValue(value)
    info.unit.isNotEmpty() && info.type != SettingType.PERCENT && !value.endsWith("%") -> "$value ${info.unit}"
    else -> value
}

@Composable
private fun SettingRow(info: SettingInfo, onToggle: (Boolean) -> Unit, onOpen: () -> Unit) {
    val plainSwitch = info.type == SettingType.BOOL && !info.nullable
    val editable = info.type != SettingType.POINT && info.type != SettingType.OTHER
    val tooltip = info.tooltip.trim()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = editable, onClick = onOpen)
            .heightIn(min = 56.dp)
            .padding(start = 20.dp, end = if (tooltip.isEmpty()) 20.dp else 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                info.label,
                style = MaterialTheme.typography.bodyLarge,
                color = SlicyColors.Text,
                fontWeight = if (info.modified) FontWeight.SemiBold else FontWeight.Normal,
            )
            if (!plainSwitch) {
                Text(
                    valueText(info),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (info.modified) SlicyColors.Cyan else SlicyColors.TextSecondary,
                )
            } else if (info.modified) {
                Text(stringResource(R.string.settings_modified), style = MaterialTheme.typography.bodySmall, color = SlicyColors.Cyan)
            }
        }
        if (plainSwitch) {
            Spacer(Modifier.width(12.dp))
            Switch(checked = info.isOn, onCheckedChange = onToggle)
        }
        // what the engine has to say about the option
        if (tooltip.isNotEmpty()) InfoButton(info.label, tooltip)
    }
}

/** Lets the user change one option. What the option does waits behind the ⓘ of the title. */
@Composable
internal fun SettingDialog(info: SettingInfo, onDismiss: () -> Unit, onChange: (String) -> Unit) {
    val defaultText = valueText(info, info.default)
    val tooltip = info.tooltip.trim()
    val defaultNote = if (info.modified) stringResource(R.string.settings_default_is, defaultText) else ""
    when {
        info.type == SettingType.BOOL || info.type == SettingType.ENUM -> {
            val choices = ArrayList<Choice>()
            if (info.nullable) choices.add(Choice(NIL, stringResource(R.string.settings_printer_default)))
            if (info.type == SettingType.BOOL) {
                choices.add(Choice("1", stringResource(R.string.settings_on)))
                choices.add(Choice("0", stringResource(R.string.settings_off)))
            } else {
                info.enumValues.forEachIndexed { i, value -> choices.add(Choice(value, info.enumLabels.getOrElse(i) { value })) }
            }
            val current = if (info.type == SettingType.BOOL && info.value != NIL) (if (info.isOn) "1" else "0") else info.value
            ChoiceDialog(
                title = info.label,
                choices = choices,
                selected = current,
                info = tooltip,
                note = defaultNote,
                onDismiss = onDismiss,
                onSelect = { if (it == current) onDismiss() else onChange(it) },
            )
        }

        else -> {
            val numeric = info.type == SettingType.FLOAT || info.type == SettingType.INT || info.type == SettingType.PERCENT
            val rangeText = when {
                !numeric -> ""
                // the limits that checkValue applies, written like the value in the field
                info.min != null && info.max != null -> stringResource(R.string.settings_range, Format.plain(info.min!!), Format.plain(info.max!!))
                info.min != null -> stringResource(R.string.settings_min, Format.plain(info.min!!))
                info.max != null -> stringResource(R.string.settings_max, Format.plain(info.max!!))
                else -> ""
            }
            val invalid = stringResource(R.string.settings_invalid)
            val outOfRange = stringResource(R.string.settings_out_of_range)
            TextInputDialog(
                title = info.label,
                initial = when {
                    info.value == NIL -> ""
                    info.type == SettingType.PERCENT -> info.value.removeSuffix("%")
                    else -> info.value
                },
                suffix = if (info.type == SettingType.PERCENT) "%" else info.unit,
                keyboard = when (info.type) {
                    SettingType.INT -> KeyboardType.Number
                    SettingType.FLOAT, SettingType.PERCENT -> KeyboardType.Decimal
                    else -> KeyboardType.Text
                },
                info = tooltip,
                note = listOf(rangeText, defaultNote).filter { it.isNotEmpty() }.joinToString(" · "),
                check = { text -> checkValue(info, text, invalid, outOfRange) },
                extraButton = if (info.modified) {
                    { TextButton(onClick = { onChange(info.default) }) { Text(stringResource(R.string.settings_reset_one, defaultText)) } }
                } else {
                    null
                },
                onDismiss = onDismiss,
                onConfirm = { text -> onChange(engineValue(info, text)) },
            )
        }
    }
}

private fun normalized(text: String): String = text.trim().replace(',', '.')

/** @return an error text, or null if the engine can be asked to take the value */
private fun checkValue(info: SettingInfo, input: String, invalid: String, outOfRange: String): String? {
    val text = normalized(input)
    if (text.isEmpty()) return if (info.nullable || info.type == SettingType.STRING) null else invalid
    val number: Double? = when (info.type) {
        SettingType.INT -> text.toIntOrNull()?.toDouble() ?: return invalid
        SettingType.FLOAT, SettingType.PERCENT -> text.removeSuffix("%").toDoubleOrNull() ?: return invalid
        SettingType.FLOAT_OR_PERCENT -> {
            text.removeSuffix("%").toDoubleOrNull() ?: return invalid
            null // the limits are for plain numbers only
        }
        else -> null
    }
    if (number != null) {
        if (number.isNaN() || number.isInfinite()) return invalid
        val min = info.min
        val max = info.max
        if ((min != null && number < min) || (max != null && number > max)) return outOfRange
    }
    return null
}

/** The user's input in the engine's notation. */
private fun engineValue(info: SettingInfo, input: String): String {
    val text = normalized(input)
    if (text.isEmpty() && info.nullable) return NIL
    return when (info.type) {
        SettingType.PERCENT -> text.removeSuffix("%") + "%"
        else -> text
    }
}
