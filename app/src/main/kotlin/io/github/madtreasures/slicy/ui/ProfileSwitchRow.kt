package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.ProfileSwitch

/** The connected printer is a suggestion. Only an explicit tap can change the project. */
@Composable
internal fun ProfileSwitchRow(state: EngineState, printers: PrintersState, onSwitch: (ProfileSwitch) -> Unit) {
    if (state.status != EngineStatus.READY) return
    val target = PrinterSync.profileSwitch(printers, state.catalog) ?: return
    val name = target.model.removePrefix("Bambu Lab ")
    val diameter = stringResource(R.string.machine_nozzle_size, target.nozzle)
    val label = if (target.model == state.catalog.printerModel) "$name · $diameter" else name
    val title = stringResource(R.string.profile_switch_action, label)
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PillButton(
            title, onClick = { onSwitch(target) }, modifier = Modifier.weight(1f), style = PillStyle.SECONDARY,
            enabled = state.busy == null && state.pendingImport == null && printers.send?.inProgress != true,
        )
        InfoButton(title, stringResource(R.string.profile_switch_info, name, diameter))
    }
}
