package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.ImportedFile
import io.github.madtreasures.slicy.engine.StepOptions

internal enum class StepQuality(val label: Int, private val preset: StepOptions) {
    FINE(R.string.step_fine, StepOptions.FINE),
    NORMAL(R.string.step_normal, StepOptions.NORMAL),
    COARSE(R.string.step_coarse, StepOptions.COARSE);

    fun options(split: Boolean): StepOptions = preset.copy(splitCompound = split)
}

/** Each incoming STEP file gets its own conversion settings, even in a mixed batch. */
@Composable
internal fun StepImportDialog(pending: ImportedFile, onConfirm: (StepOptions) -> Unit, onCancel: () -> Unit) {
    var quality by rememberSaveable(pending) { mutableStateOf(StepQuality.NORMAL) }
    var split by rememberSaveable(pending) { mutableStateOf(StepOptions.NORMAL.splitCompound) }
    SlicyDialog(
        title = pending.displayName,
        info = stringResource(R.string.step_import_info),
        onDismiss = onCancel,
        buttons = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = { onConfirm(quality.options(split)) }) { Text(stringResource(R.string.action_add)) }
        },
    ) {
        val qualityTitle = stringResource(R.string.step_quality)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(qualityTitle, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = SlicyColors.Text)
            InfoButton(qualityTitle, stringResource(R.string.step_quality_info))
        }
        Column(Modifier.selectableGroup()) {
            for (choice in StepQuality.entries) {
                RadioRow(choice == quality, stringResource(choice.label)) { quality = choice }
            }
        }
        Hairline(Modifier.padding(vertical = 8.dp))
        val splitTitle = stringResource(R.string.step_split)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CheckRow(split, { split = it }, Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(splitTitle, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text)
            }
            InfoButton(splitTitle, stringResource(R.string.step_split_info))
        }
    }
}
