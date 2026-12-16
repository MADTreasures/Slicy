package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.BuildConfig
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus

/**
 * The fourth part of the app: what is printed with (nozzles and plate, filaments, print settings)
 * and what the app is.
 */
@Composable
fun ProfileScreen(state: EngineState, onOpen: (Screen) -> Unit) {
    val catalog = state.catalog
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        TopBar(stringResource(R.string.tab_profile))
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            Panel {
                if (state.status == EngineStatus.READY) {
                    ValueRow(
                        label = stringResource(R.string.machine_title),
                        value = machineSummary(catalog),
                        leading = { RowIcon(SlicyIcons.Nozzle) },
                        chevron = true,
                        onClick = { onOpen(Screen.Machine) },
                    )
                    Hairline()
                    ValueRow(
                        label = stringResource(R.string.filaments_title),
                        value = filamentSummary(catalog.projectFilaments),
                        leading = { RowIcon(SlicyIcons.Spool) },
                        trailing = { FilamentDots(catalog.projectFilaments) },
                        chevron = true,
                        onClick = { onOpen(Screen.Filaments) },
                    )
                    Hairline()
                    ValueRow(
                        label = stringResource(R.string.process_title),
                        value = processSummary(catalog),
                        leading = { RowIcon(SlicyIcons.Sliders) },
                        chevron = true,
                        onClick = { onOpen(Screen.Process) },
                    )
                } else {
                    // the profiles belong to the engine; the rest of the page does not wait for it
                    EngineNotReady(state, Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(16.dp))
            Panel {
                ValueRow(
                    label = stringResource(R.string.about_title),
                    value = stringResource(R.string.app_name) + " · " + stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                    leading = { RowIcon(SlicyIcons.Info) },
                    chevron = true,
                    onClick = { onOpen(Screen.About) },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
