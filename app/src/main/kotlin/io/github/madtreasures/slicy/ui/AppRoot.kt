package io.github.madtreasures.slicy.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Busy
import io.github.madtreasures.slicy.core.BusyKind
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Notice
import io.github.madtreasures.slicy.core.PendingImport
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.engine.ImportOptions
import io.github.madtreasures.slicy.engine.SettingsLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Workspace : Screen

    data object Machine : Screen

    data object Filaments : Screen

    data class FilamentSettings(val index: Int) : Screen

    data object Process : Screen

    data object Printer : Screen

    data object Send : Screen

    data object About : Screen
}

/** Which screen is shown, and the way back. */
class Navigator {
    private val stack = mutableStateListOf<Screen>(Screen.Workspace)

    val current: Screen get() = stack.last()

    val canGoBack: Boolean get() = stack.size > 1

    fun open(screen: Screen) {
        if (stack.last() != screen) stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}

/**
 * What the user interface keeps in mind while the app runs: the screen that is open, the way back, and
 * whether the preview is shown. It stays when Android builds the screen anew (another language, another
 * font size …). It ends with the app itself, as the plate does: the models are not kept either.
 */
class UiState : ViewModel() {
    val navigator = Navigator()

    var previewWanted by mutableStateOf(false)

    /** The slicing run whose preview has been opened: a preview that the user closed stays closed. */
    var previewedSerial: Long? = null
}

@Composable
fun SlicyRoot(engine: EngineRepository, printers: PrinterRepository, prefs: Prefs) {
    val state by engine.state.collectAsStateWithLifecycle()
    val printerState by printers.state.collectAsStateWithLifecycle()
    val ui: UiState = viewModel()
    val navigator = ui.navigator
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current
    var failure by remember { mutableStateOf<Notice.Failure?>(null) }
    val showPreview = ui.previewWanted && state.slice != null

    LaunchedEffect(engine) {
        engine.notices.collect { notice ->
            when (notice) {
                is Notice.Message -> launch { snackbar.showSnackbar(resources.getString(notice.textRes, *notice.args.toTypedArray())) }
                is Notice.Failure -> failure = notice
            }
        }
    }
    // a finished slicing run leads to its preview, once
    LaunchedEffect(state.slice?.serial) {
        val serial = state.slice?.serial ?: return@LaunchedEffect
        if (ui.previewedSerial != serial) {
            ui.previewedSerial = serial
            ui.previewWanted = true
        }
    }

    val openFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) engine.open(uris)
    }
    // The file picker keeps the name only if it fits the type that is asked for.
    val exportType = remember { MimeTypeMap.getSingleton().getMimeTypeFromExtension("3mf") ?: "application/octet-stream" }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(exportType)) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = engine.exportTo(uri)
                snackbar.showSnackbar(resources.getString(if (saved) R.string.notice_file_saved else R.string.notice_file_not_saved))
            }
        }
    }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val slicing = state.busy?.kind == BusyKind.SLICING
    LaunchedEffect(slicing) {
        // The progress of a long task is shown as a notification; Android asks the user for that once.
        if (slicing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !prefs.askedForNotifications) {
            prefs.askedForNotifications = true
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) runCatching { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    KeepScreenOn(slicing || printerState.send?.inProgress == true)

    BackHandler(enabled = navigator.canGoBack || showPreview || state.selectedObject >= 0) {
        when {
            navigator.canGoBack -> navigator.back()
            showPreview -> ui.previewWanted = false
            else -> engine.select(-1)
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (state.status) {
            EngineStatus.STARTING -> StartingScreen()
            EngineStatus.FAILED -> FailedScreen(state.startError)
            EngineStatus.READY -> when (val screen = navigator.current) {
                Screen.Workspace -> WorkspaceScreen(
                    state = state,
                    printerState = printerState,
                    engine = engine,
                    showPreview = showPreview,
                    onShowPreview = { ui.previewWanted = true },
                    onClosePreview = { ui.previewWanted = false },
                    onAddFiles = { runCatching { openFiles.launch(arrayOf("*/*")) } },
                    onSave = {
                        val name = io.github.madtreasures.slicy.printerlink.PrintJob.remoteFileName(state.slice?.jobName.orEmpty())
                        runCatching { exportFile.launch(name) }
                    },
                    onOpen = { navigator.open(it) },
                )
                Screen.Machine -> MachineScreen(state, printerState, engine, onBack = navigator::back)
                Screen.Filaments -> FilamentsScreen(state, printerState, engine, onBack = navigator::back, onOpen = { navigator.open(it) })
                is Screen.FilamentSettings -> FilamentSettingsScreen(state, engine, screen.index, onBack = navigator::back)
                Screen.Process -> ProcessScreen(state, engine, onBack = navigator::back)
                Screen.Printer -> PrinterScreen(printerState, printers, prefs, onBack = navigator::back)
                Screen.Send -> SendScreen(state, printerState, printers, prefs, onBack = navigator::back, onOpen = { navigator.open(it) })
                Screen.About -> AboutScreen(state.catalog.engineVersion, onBack = navigator::back)
            }
        }

        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 88.dp),
        )
    }

    state.pendingImport?.let { pending ->
        ImportDialog(pending, localize = engine::localize, onConfirm = engine::confirmImport, onCancel = engine::cancelImport)
    }
    state.busy?.let { busy ->
        if (state.status == EngineStatus.READY) BusyDialog(busy, onCancel = engine::cancel)
    }
    failure?.let { notice ->
        AlertDialog(
            onDismissRequest = { failure = null },
            title = { Text(stringResource(notice.titleRes)) },
            text = {
                if (notice.detail.isNotEmpty()) Text(notice.detail, Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

/** Slicing takes a while; the display should not switch off and take the app's speed with it. */
@Composable
private fun KeepScreenOn(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun StartingScreen() {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            androidx.compose.foundation.Image(
                painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.size(140.dp),
            )
            CircularProgressIndicator()
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.starting_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.starting_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun FailedScreen(error: String) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.failed_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.failed_text), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BusyDialog(busy: Busy, onCancel: () -> Unit) {
    // short tasks are over before a dialog would be readable
    var visible by remember(busy.kind) { mutableStateOf(busy.kind == BusyKind.SLICING) }
    LaunchedEffect(busy.kind) {
        if (!visible && busy.kind != BusyKind.WORKING) {
            delay(400)
            visible = true
        }
    }
    if (!visible) return
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
            Column(Modifier.padding(24.dp)) {
                val title = when (busy.kind) {
                    BusyKind.SLICING -> R.string.busy_slicing
                    BusyKind.OPENING -> R.string.busy_opening
                    BusyKind.IMPORTING -> R.string.busy_importing
                    BusyKind.ARRANGING -> R.string.busy_arranging
                    else -> R.string.busy_working
                }
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(20.dp))
                if (busy.percent in 0..100) {
                    LinearProgressIndicator(progress = { busy.percent / 100f }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    if (busy.cancelling) stringResource(R.string.busy_cancelling) else busy.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    minLines = 2,
                    maxLines = 2,
                )
                if (busy.kind == BusyKind.SLICING) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onCancel, enabled = !busy.cancelling) { Text(stringResource(R.string.action_cancel)) }
                    }
                }
            }
        }
    }
}

private const val MAX_IMPORT_SETTINGS = 6

/** Asks how a file with more than plain geometry is put onto the plate. */
@Composable
private fun ImportDialog(
    pending: PendingImport,
    localize: suspend (Collection<String>) -> Map<String, String>,
    onConfirm: (ImportOptions) -> Unit,
    onCancel: () -> Unit,
) {
    val info = pending.info
    val shownSettings = remember(pending) { info.settings.take(MAX_IMPORT_SETTINGS) }
    // "Enable: Off" says nothing; with the title of its group ("Prime tower") it does
    val groups by produceState(emptyMap<String, String>(), pending) {
        value = localize(shownSettings.mapNotNull { SettingsLayout.groupOf(it.key) }.distinct())
    }
    var plate by remember(pending) { mutableIntStateOf(0) }
    var useFilaments by remember(pending) { mutableStateOf(true) }
    var useSettings by remember(pending) { mutableStateOf(true) }
    var convert by remember(pending) { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(pending.file.displayName, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.import_summary, info.objects, Format.number(info.triangles)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (info.isProject) {
                    val madeFor = listOf(info.printer, info.process).filter { it.isNotBlank() }.joinToString(" · ")
                    if (madeFor.isNotEmpty()) {
                        Text(
                            stringResource(R.string.import_made_for, madeFor),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (info.plates.size > 1) {
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.import_which_plate), style = MaterialTheme.typography.titleSmall)
                        val options = listOf(0 to stringResource(R.string.import_all_plates)) + info.plates.map { p ->
                            p.index to stringResource(R.string.import_plate, p.index, p.objects) + if (p.name.isNotBlank()) " · ${p.name}" else ""
                        }
                        for ((index, label) in options) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(selected = plate == index, role = Role.RadioButton, onClick = { plate = index })
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = plate == index, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(label)
                            }
                        }
                    }
                    if (pending.plateIsEmpty && info.filaments.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        CheckRow(useFilaments, { useFilaments = it }) {
                            Column {
                                Text(stringResource(R.string.import_use_filaments))
                                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (filament in info.filaments.take(12)) ColorDot(Format.parseColor(filament.color), size = 16.dp)
                                }
                            }
                        }
                    }
                    if (pending.plateIsEmpty && info.settings.isNotEmpty()) {
                        CheckRow(useSettings, { useSettings = it }) {
                            Column {
                                Text(stringResource(R.string.import_use_settings, info.settings.size))
                                val on = stringResource(R.string.settings_on)
                                val off = stringResource(R.string.settings_off)
                                val shown = shownSettings.joinToString("\n") { setting ->
                                    val group = SettingsLayout.groupOf(setting.key)?.let { groups[it] ?: it }
                                    val name = if (group == null || group.equals(setting.label, ignoreCase = true)) setting.label else "$group – ${setting.label}"
                                    val value = when {
                                        setting.display.isNotEmpty() -> setting.display
                                        setting.isSwitch -> if (setting.value == "1" || setting.value == "true") on else off
                                        setting.unit.isNotEmpty() && !setting.value.endsWith("%") -> "${setting.value} ${setting.unit}"
                                        else -> setting.value
                                    }
                                    "$name: $value"
                                }
                                Text(
                                    if (info.settings.size > shownSettings.size) "$shown\n…" else shown,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (info.unitHint.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    val meters = info.unitHint == "m"
                    Text(stringResource(if (meters) R.string.import_unit_meters else R.string.import_unit_inches))
                    CheckRow(convert, { convert = it }) {
                        Text(stringResource(if (meters) R.string.import_convert_meters else R.string.import_convert_inches))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val scale = when {
                    info.isProject || !convert -> 1.0
                    info.unitHint == "m" -> 1000.0
                    info.unitHint == "in" -> 25.4
                    else -> 1.0
                }
                onConfirm(ImportOptions(plate = plate, scale = scale, useFilaments = useFilaments, useSettings = useSettings))
            }) { Text(stringResource(R.string.action_add)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        content()
    }
}
