package io.github.madtreasures.slicy.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Busy
import io.github.madtreasures.slicy.core.BusyKind
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Notice
import io.github.madtreasures.slicy.core.PendingImport
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.engine.ImportOptions
import io.github.madtreasures.slicy.engine.ImportPlate
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.gl.CameraMemory
import io.github.madtreasures.slicy.core.history.JobHistory
import io.github.madtreasures.slicy.printerlink.PrintJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The four parts of the app, in the order of the bar at the bottom. */
enum class Tab { PRINTER, FILES, HISTORY, PROFILE }

/** A screen that opens above the four parts and has a way back. */
sealed interface Screen {
    data object Machine : Screen

    data object Filaments : Screen

    data class FilamentSettings(val index: Int) : Screen

    data object Process : Screen

    /** the printers that are set up, and the connection to the one in use */
    data object PrinterSettings : Screen

    /** the form for a new printer, or for the one with this id */
    data class PrinterForm(val printerId: String?) : Screen

    data object Send : Screen

    data object About : Screen

    /** a job of the history */
    data class Job(val id: String) : Screen

    /** the send screen for a job of the history, once more */
    data class SendAgain(val id: String) : Screen
}

/** Which part of the app is shown, which screens are open above it, and the way back. */
class Navigator(start: Tab = Tab.PRINTER) {
    var tab by mutableStateOf(start)
        private set

    private val stack = mutableStateListOf<Screen>()

    /** The screen above the four parts, or null if one of them is shown itself. */
    val current: Screen? get() = stack.lastOrNull()

    val canGoBack: Boolean get() = stack.isNotEmpty()

    fun open(screen: Screen) {
        if (stack.lastOrNull() != screen) stack.add(screen)
    }

    fun back() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    /** Shows one of the four parts. What was open above them is closed. */
    fun select(tab: Tab) {
        stack.clear()
        this.tab = tab
    }
}

/**
 * What the user interface keeps in mind while the app runs: the part and the screen that are open, the
 * way back, and what is shown of the plate and of the printer. It stays when Android builds the screen
 * anew (another language, another font size …). It ends with the app itself, as the plate does: the
 * models are not kept either.
 */
class UiState : ViewModel() {
    val navigator = Navigator()

    var previewWanted by mutableStateOf(false)

    /** The slicing run whose preview has been opened: a preview that the user closed stays closed. */
    var previewedSerial: Long? = null

    /** Which picture the printer's page shows: the model or the camera. */
    var heroMode by mutableStateOf(HeroMode.MODEL)

    private var fullScreen by mutableStateOf(false)

    /** That picture fills the whole screen. */
    var heroFullScreen: Boolean
        get() = fullScreen
        set(value) {
            fullScreen = value
            fullScreenByTurn = false
        }

    // the picture fills the screen because the phone was turned on its side, not because it was asked for
    private var fullScreenByTurn = false
    private var sideways: Boolean? = null

    /**
     * The printer's page is shown with the phone upright or on its side. Turned on its side,
     * the phone shows the picture of the camera on the whole screen, and the page again once it
     * is upright. Only a turn does that: a screen that is wider than high from the start (a
     * tablet) keeps its page.
     */
    internal fun turned(nowSideways: Boolean) {
        val before = sideways
        sideways = nowSideways
        if (before == null || before == nowSideways) return
        if (nowSideways) {
            if (heroMode == HeroMode.LIVE && !fullScreen) {
                fullScreen = true
                fullScreenByTurn = true
            }
        } else if (fullScreenByTurn) {
            heroFullScreen = false
        }
    }

    /** The printer's page has left the screen: what the phone does meanwhile is no turn of the page. */
    internal fun pageLeft() {
        sideways = null
    }

    /** Keep the last reported layer across a screen change, even if the print fails off the dashboard. */
    internal val jobDisplay = JobDisplayTracker()

    /** From where the plate is looked at. Kept here, so that a visit to another part of the app does not turn it back. */
    val plateCamera = CameraMemory()

    /** Keep the close-up across rotation without changing the view of the whole plate. */
    var paintCamera = CameraMemory()

    /**
     * What went wrong and waits to be read, the oldest first. Files that fail one after the other each get their
     * dialog, and the one that is open stays when Android builds the screen anew.
     */
    val failures = mutableStateListOf<Notice.Failure>()

    /** A file came from another app: it goes onto the plate, so the plate is what the user gets to see. */
    fun showFiles() {
        heroFullScreen = false
        navigator.select(Tab.FILES)
    }
}

/**
 * The whole screen.
 * @param runId tells this run of the app from an earlier one, see [SavedInThisRun]
 */
@Composable
fun SlicyRoot(engine: EngineRepository, printers: PrinterRepository, prefs: Prefs, history: JobHistory, runId: Long) {
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberMainScope()
    // Android's file pickers are other apps. Android may end this one while one of them is open, and
    // hands the answer to the screen that it builds then. So the two are found again in every run of
    // the app, unlike what the pages keep.
    val openFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) engine.open(uris)
    }
    // The file picker keeps the name only if it fits the type that is asked for.
    val exportType = remember { MimeTypeMap.getSingleton().getMimeTypeFromExtension("3mf") ?: "application/octet-stream" }
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(exportType)) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = engine.exportTo(uri)
                snackbar.showSnackbar(resources.getString(if (saved) R.string.notice_file_saved else R.string.notice_file_not_saved))
            }
        }
    }
    SavedInThisRun(runId) {
        SlicyPages(engine, printers, prefs, history, snackbar, openFiles, exportFile)
    }
}

private const val PAGES_STATE = "slicy:pages"
private const val SAVED_BY = "run"
private const val SAVED_VALUES = "values"

/**
 * What [content] keeps for a screen that Android builds anew (`rememberSaveable`: a choice in a dialog,
 * the spools picked on the send page) belongs to the plate and the jobs of the run of the app that
 * saved it. Android hands it back also after it has ended the app, when all of that is gone and the
 * same dialog or page is about another file or job. So it is saved with the run that it belongs to,
 * and only that run gets it back.
 */
@Composable
private fun SavedInThisRun(runId: Long, content: @Composable () -> Unit) {
    val all = LocalSaveableStateRegistry.current
    val own = remember(all, runId) {
        val saved = all?.consumeRestored(PAGES_STATE) as? Map<*, *>
        @Suppress("UNCHECKED_CAST")
        val values = if (saved?.get(SAVED_BY) == runId) saved[SAVED_VALUES] as? Map<String, List<Any?>> else null
        SaveableStateRegistry(values) { all?.canBeSaved(it) ?: true }
    }
    DisposableEffect(all, own) {
        val entry = all?.registerProvider(PAGES_STATE) { mapOf(SAVED_BY to runId, SAVED_VALUES to own.performSave()) }
        onDispose { entry?.unregister() }
    }
    CompositionLocalProvider(LocalSaveableStateRegistry provides own, content = content)
}

@Composable
private fun SlicyPages(
    engine: EngineRepository,
    printers: PrinterRepository,
    prefs: Prefs,
    history: JobHistory,
    snackbar: SnackbarHostState,
    openFiles: ActivityResultLauncher<Array<String>>,
    exportFile: ActivityResultLauncher<String>,
) {
    val state by engine.state.collectOnMain()
    val printerState by printers.state.collectOnMain()
    val historyState by history.state.collectOnMain()
    val ui: UiState = viewModel()
    val navigator = ui.navigator
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberMainScope()

    val screen = navigator.current
    val tab = navigator.tab
    val showPreview = ui.previewWanted && state.slice != null
    val previewOpen = screen == null && tab == Tab.FILES && showPreview && state.status == EngineStatus.READY
    val heroFullScreen = screen == null && tab == Tab.PRINTER && ui.heroFullScreen
    val painting = state.paint != null
    val barVisible = screen == null && !previewOpen && !heroFullScreen && !painting
    val display = remember(printerState, historyState) {
        ui.jobDisplay.update(printerState, historyState, System.currentTimeMillis())
    }
    val dashboardVisible = !painting && screen == null && tab == Tab.PRINTER
    val modelVisible = dashboardVisible && ui.heroMode == HeroMode.MODEL
    val dashboardScene = dashboardJobScene(display, visible = modelVisible)
    val remotePrint = printerState.foreignJob(display)
    val foreign = foreignPreview(printers, printerState, state, remotePrint, visible = modelVisible)
    // Keep a single camera connection when the picture moves between the tab and full screen.
    val camera = rememberLiveCamera(printerState, visible = dashboardVisible && ui.heroMode == HeroMode.LIVE)
    // The screen turns with the phone while the picture of the camera is on it, and on the full
    // screen of either picture: turned on its side there, the phone stays so when the model is chosen.
    if (dashboardVisible && (ui.heroMode == HeroMode.LIVE || ui.heroFullScreen)) TurnWithThePhone()
    LaunchedEffect(painting) {
        if (!painting) ui.paintCamera = CameraMemory()
    }

    val profileSwitch: @Composable () -> Unit = {
        ProfileSwitchRow(state, printerState, onSwitch = { target ->
            engine.selectPrinter(target.model, target.nozzle)
            // A new printer invalidates the slice. A stored job cannot change with the profile.
            if (screen == Screen.Send || screen is Screen.SendAgain) {
                ui.previewWanted = false
                navigator.select(Tab.FILES)
            }
        })
    }

    LaunchedEffect(history) {
        history.unsaved.collectOnMain { launch { snackbar.showSnackbar(resources.getString(R.string.history_not_saved)) } }
    }
    LaunchedEffect(engine) {
        engine.notices.collectOnMain { notice ->
            when (notice) {
                is Notice.Message -> launch { snackbar.showSnackbar(resources.getString(notice.textRes, *notice.args.toTypedArray())) }
                is Notice.Failure -> ui.failures.add(notice)
            }
        }
    }
    // a pause, resume, stop or switch of the lamp that did not reach the printer; one from before this screen was built is not told again
    var toldFailedCommands by remember { mutableIntStateOf(printerState.failedCommands) }
    LaunchedEffect(printerState.failedCommands) {
        if (printerState.failedCommands > toldFailedCommands) {
            toldFailedCommands = printerState.failedCommands
            snackbar.showSnackbar(resources.getString(R.string.notice_command_failed))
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
    KeepScreenOn(slicing || state.busy?.kind == BusyKind.STEP || printerState.send?.inProgress == true)

    // Back leads out of what is open, then to the printer's page, and from there out of the app.
    val objectSelected = screen == null && tab == Tab.FILES && state.selectedObject >= 0
    BackHandler(enabled = !painting && (screen != null || heroFullScreen || previewOpen || objectSelected || tab != Tab.PRINTER)) {
        when {
            screen != null -> navigator.back()
            heroFullScreen -> ui.heroFullScreen = false
            previewOpen -> ui.previewWanted = false
            objectSelected -> engine.select(-1)
            else -> navigator.select(Tab.PRINTER)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(SlicyColors.Background)
            // Held sideways, a phone has its system bar or its camera at one side. Nothing is put below
            // them; the bars at the top and the bottom are left to the parts that stand there. Only the
            // picture of the camera on the full screen reaches there too: it has the whole screen, and
            // keeps what is written over it clear of the edges itself.
            .then(
                if (heroFullScreen && ui.heroMode == HeroMode.LIVE) Modifier
                else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ),
    ) {
        // A native paint session belongs to this object until it is applied or discarded.
        // Keep its controls reachable even if another app delivers a file in the meantime.
        if (painting) {
            PaintScreen(state, engine, ui.paintCamera)
        } else if (screen == null) {
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // the bar below stands on the system's bar; what is above it must not make room for that again
                        .then(if (barVisible) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier),
                ) {
                    when (tab) {
                        Tab.PRINTER -> {
                            DashboardTab(
                                printerState, printers, prefs, ui, onOpen = navigator::open,
                                matchedOutcome = display.sent?.record?.outcome,
                                hero3d = {
                                    if (foreign == null || state.status == EngineStatus.FAILED) {
                                        val scene = when {
                                            remotePrint == null -> dashboardScene
                                            state.status == EngineStatus.FAILED -> JobSceneState.Failed
                                            else -> JobSceneState.Loading
                                        }
                                        DashboardJobHero(scene, display.progress, ui.heroFullScreen, Modifier.fillMaxSize())
                                    } else {
                                        ForeignHero(
                                            foreign.state, display.progress, ui.heroFullScreen, Modifier.fillMaxSize(),
                                            onCancel = foreign::cancel, onRetry = foreign::retry,
                                        )
                                    }
                                },
                                heroLive = { CameraHero(camera, ui.heroFullScreen, Modifier.fillMaxSize()) },
                                profileSwitch = { if (printerState.printers.size == 1 && prefs.profileUntouched) profileSwitch() },
                            )
                        }
                        Tab.FILES -> EngineGate(state, stringResource(R.string.tab_files)) {
                            WorkspaceScreen(
                                state = state,
                                engine = engine,
                                memory = ui.plateCamera,
                                showPreview = showPreview,
                                onShowPreview = { ui.previewWanted = true },
                                profileSwitch = profileSwitch,
                                onClosePreview = { ui.previewWanted = false },
                                // Some file providers report CAD models only as generic binary data.
                                onAddFiles = {
                                    runCatching { openFiles.launch(arrayOf("*/*")) }.onFailure {
                                        scope.launch { snackbar.showSnackbar(resources.getString(R.string.error_file)) }
                                    }
                                },
                                onSave = {
                                    val name = PrintJob.remoteFileName(state.slice?.jobName.orEmpty())
                                    runCatching { exportFile.launch(name) }.onFailure {
                                        scope.launch { snackbar.showSnackbar(resources.getString(R.string.notice_file_not_saved)) }
                                    }
                                },
                                onOpen = navigator::open,
                            )
                        }
                        Tab.HISTORY -> HistoryScreen(historyState, onOpen = navigator::open, onClear = history::clear)
                        Tab.PROFILE -> ProfileScreen(state, onOpen = navigator::open)
                    }
                }
                if (barVisible) BottomBar(selected = tab, onSelect = { navigator.select(it) }, printerOnline = printerState.isOnline)
            }
        } else {
            when (screen) {
                Screen.Machine -> MachineScreen(state, printerState, engine, onBack = navigator::back)
                Screen.Filaments -> FilamentsScreen(state, printerState, engine, onBack = navigator::back, onOpen = navigator::open)
                is Screen.FilamentSettings -> FilamentSettingsScreen(state, engine, screen.index, onBack = navigator::back)
                Screen.Process -> ProcessScreen(state, engine, onBack = navigator::back)
                Screen.PrinterSettings -> PrinterSettingsScreen(
                    printerState, printers, prefs, onBack = navigator::back, onOpen = navigator::open, profileSwitch = profileSwitch,
                )
                is Screen.PrinterForm -> {
                    val existing = printerState.printers.firstOrNull { it.id == screen.printerId }
                    if (screen.printerId != null && existing == null) {
                        // the printer was removed meanwhile
                        LaunchedEffect(screen) { navigator.back() }
                    } else {
                        PrinterFormScreen(existing, printerState, printers, prefs, onClose = navigator::back)
                    }
                }
                Screen.Send -> SendScreen(
                    profileSwitch = profileSwitch,
                    engineState = state,
                    // Multiple plates are selected in SendScreen. Avoid constructing every
                    // history snapshot twice when opening the screen.
                    job = remember(state.slice, state.catalog, state.scene.plates.size) {
                        if (state.scene.plates.size <= 1) SendJob.of(state) else null
                    },
                    catalog = state.catalog,
                    printerState = printerState,
                    printers = printers,
                    prefs = prefs,
                    onBack = navigator::back,
                    onOpen = navigator::open,
                    onShowPrinter = { navigator.select(Tab.PRINTER) },
                )
                Screen.About -> AboutScreen(state.catalog.engineVersion, onBack = navigator::back)
                is Screen.Job -> {
                    val entry = historyState.job(screen.id)
                    if (entry == null) {
                        // the job was removed meanwhile
                        if (historyState.loaded) LaunchedEffect(screen) { navigator.back() }
                    } else {
                        JobScreen(
                            entry = entry,
                            printerState = printerState,
                            picture = { job, modifier -> HistoryJobHero(job, modifier) },
                            onBack = navigator::back,
                            onSendAgain = { navigator.open(Screen.SendAgain(screen.id)) },
                            onDelete = {
                                history.delete(screen.id)
                                navigator.back()
                            },
                        )
                    }
                }
                is Screen.SendAgain -> SendAgainScreen(
                    profileSwitch = profileSwitch,
                    entry = historyState.job(screen.id),
                    printerState = printerState,
                    printers = printers,
                    prefs = prefs,
                    onBack = navigator::back,
                    onOpen = navigator::open,
                    onShowPrinter = { navigator.select(Tab.PRINTER) },
                )
            }
        }

        SlicySnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (barVisible) 136.dp else 88.dp),
        )
    }

    state.pendingImport?.let { pending ->
        ImportDialog(pending, localize = engine::localize, onConfirm = engine::confirmImport, onCancel = engine::cancelImport)
    }
    state.pendingStep?.let { pending ->
        StepImportDialog(pending, onConfirm = engine::confirmStep, onCancel = engine::cancelStep)
    }
    state.busy?.let { busy ->
        if (state.status == EngineStatus.READY) BusyDialog(busy, onCancel = engine::cancel)
    }
    ui.failures.firstOrNull()?.let { notice ->
        // each failure in a dialog of its own: what the one before had open does not carry over
        key(notice) { FailureDialog(notice, onDismiss = { ui.failures.remove(notice) }) }
    }
}

/** Something the engine was asked for did not work: what, and the engine's own words about it. */
@Composable
internal fun FailureDialog(notice: Notice.Failure, onDismiss: () -> Unit) {
    SlicyDialog(
        title = stringResource(notice.titleRes),
        onDismiss = onDismiss,
        buttons = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    ) {
        when {
            notice.detail.isEmpty() -> {}
            // what is behind the message waits behind its ⓘ
            notice.infoRes != 0 -> StatusLine(notice.detail, kind = StatusKind.ERROR, info = stringResource(notice.infoRes))
            // the engine's own words: a long text waits behind its ⓘ
            else -> EngineDetail(notice.detail, stringResource(notice.titleRes), Modifier.fillMaxWidth())
        }
    }
}

/** Keep the screen awake during long operations. */
@Composable
private fun KeepScreenOn(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}

/** The parts of the app that slice wait here until the engine runs. The printer's page does not need it. */
@Composable
private fun EngineGate(state: EngineState, title: String, content: @Composable () -> Unit) {
    if (state.status == EngineStatus.READY) {
        content()
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        TopBar(title)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EngineNotReady(state)
        }
    }
}

/** Says that the engine is still starting, or that it could not be started. It does not scroll by itself. */
@Composable
fun EngineNotReady(state: EngineState, modifier: Modifier = Modifier) {
    if (state.status == EngineStatus.FAILED) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyState(SlicyIcons.Warning, stringResource(R.string.failed_title), info = stringResource(R.string.failed_info))
            // what the system said; a long text waits behind its ⓘ
            EngineDetail(state.startError, stringResource(R.string.failed_detail), Modifier.padding(start = 32.dp, end = 20.dp, bottom = 24.dp))
        }
    } else {
        EmptyState(SlicyIcons.Layers, stringResource(R.string.starting_title), modifier, info = stringResource(R.string.starting_info)) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        }
    }
}

@Composable
internal fun BusyDialog(busy: Busy, onCancel: () -> Unit) {
    // Show Cancel immediately. Other tasks may be over before a dialog would be readable.
    val lengthy = busy.kind == BusyKind.SLICING || busy.kind == BusyKind.STEP
    // Most files are read before the dialog would be readable, but one can also be huge, or not a model at all.
    val cancellable = lengthy || busy.kind == BusyKind.OPENING
    var visible by remember(busy.kind) { mutableStateOf(lengthy) }
    LaunchedEffect(busy.kind) {
        if (!visible && busy.kind != BusyKind.WORKING) {
            delay(400)
            visible = true
        }
    }
    if (!visible) return
    val title = when (busy.kind) {
        BusyKind.SLICING -> R.string.busy_slicing
        BusyKind.STEP -> R.string.busy_step
        BusyKind.OPENING -> R.string.busy_opening
        BusyKind.IMPORTING -> R.string.busy_importing
        BusyKind.ARRANGING -> R.string.busy_arranging
        BusyKind.WRITING -> R.string.busy_writing
        else -> R.string.busy_working
    }
    SlicyDialog(
        title = stringResource(title),
        onDismiss = {},
        backCloses = false,
        outsideCloses = false,
        buttons = {
            if (cancellable) {
                TextButton(onClick = onCancel, enabled = !busy.cancelling) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    ) {
        Spacer(Modifier.height(6.dp))
        SegmentedProgress(if (busy.percent in 0..100) busy.percent / 100f else null)
        Spacer(Modifier.height(12.dp))
        Text(
            when {
                busy.cancelling -> stringResource(R.string.busy_cancelling)
                busy.kind != BusyKind.STEP -> busy.message
                busy.percent in 0..100 -> stringResource(R.string.busy_step_percent, busy.percent)
                else -> stringResource(R.string.busy_working)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = SlicyColors.TextSecondary,
            minLines = if (busy.kind == BusyKind.STEP) 1 else 2,
            maxLines = 2,
        )
    }
}

private const val MAX_IMPORT_SETTINGS = 6
private const val KEEP_PLATES = -1

/** Import plate numbers are 1-based. Zero combines all geometry on the current plate. */
internal fun importPlateOptions(selection: Int, scale: Double, filaments: Boolean, settings: Boolean) = ImportOptions(
    plate = selection.coerceAtLeast(0),
    keepPlates = selection == KEEP_PLATES,
    scale = scale,
    useFilaments = filaments,
    useSettings = settings,
)

/** The engine exposes plate overrides for review, but applies just one project profile. */
@Composable
private fun PlateOverrides(plates: List<ImportPlate>, selected: Int) {
    val affected = plates.filter { (selected <= 0 || it.index == selected) && it.settings.isNotEmpty() }
    if (affected.isEmpty()) return
    val on = stringResource(R.string.settings_on)
    val off = stringResource(R.string.settings_off)
    val heading = stringResource(R.string.import_plate_settings_info)
    val rows = affected.map { plate ->
        val title = stringResource(R.string.import_plate, plate.index, plate.objects)
        val values = plate.settings.joinToString("\n") { setting ->
            val value = when {
                setting.display.isNotBlank() -> setting.display
                setting.isSwitch -> if (setting.value == "1" || setting.value == "true") on else off
                else -> setting.value
            }
            "${setting.label.ifBlank { setting.key }}: $value"
        }
        "$title\n$values"
    }
    Spacer(Modifier.height(8.dp))
    StatusLine(
        stringResource(R.string.import_plate_settings_warning),
        kind = StatusKind.WARNING,
        info = (listOf(heading) + rows).joinToString("\n\n"),
    )
}

/** Pauses, filament changes and G-code that the project plans at its layers and this import leaves out. */
@Composable
private fun LayerChangesNotice(lost: Int) {
    if (lost == 0) return
    Spacer(Modifier.height(8.dp))
    StatusLine(
        stringResource(R.string.import_layer_changes_warning, lost),
        kind = StatusKind.WARNING,
        info = stringResource(R.string.import_layer_changes_info),
    )
}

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
        onMain { value = localize(shownSettings.mapNotNull { SettingsLayout.groupOf(it.key) }.distinct()) }
    }
    var plate by rememberSaveable(pending) { mutableIntStateOf(if (info.plates.size > 1) KEEP_PLATES else 0) }
    var useFilaments by rememberSaveable(pending) { mutableStateOf(true) }
    var useSettings by rememberSaveable(pending) { mutableStateOf(true) }
    var convert by rememberSaveable(pending) { mutableStateOf(true) }

    SlicyDialog(
        title = pending.file.displayName,
        onDismiss = onCancel,
        buttons = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = {
                val scale = when {
                    info.isProject || !convert -> 1.0
                    info.unitHint == "m" -> 1000.0
                    info.unitHint == "in" -> 25.4
                    else -> 1.0
                }
                onConfirm(importPlateOptions(plate, scale, useFilaments, useSettings))
            }) { Text(stringResource(R.string.action_add)) }
        },
    ) {
        Column {
            Text(
                stringResource(R.string.import_summary, info.objects, Format.number(info.triangles)),
                style = MaterialTheme.typography.bodyMedium,
                color = SlicyColors.Text,
            )
            if (info.isProject) {
                val madeFor = listOf(info.printer, info.process).filter { it.isNotBlank() }.joinToString(" · ")
                if (madeFor.isNotEmpty()) {
                    Text(
                        stringResource(R.string.import_made_for, madeFor),
                        style = MaterialTheme.typography.bodySmall,
                        color = SlicyColors.TextSecondary,
                    )
                }
                if (info.plates.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.import_which_plate), style = MaterialTheme.typography.titleSmall, color = SlicyColors.Text)
                    val options = listOf(
                        KEEP_PLATES to stringResource(R.string.import_all_plates),
                        0 to stringResource(R.string.import_one_plate),
                    ) + info.plates.map { p ->
                        p.index to stringResource(R.string.import_plate, p.index, p.objects) + if (p.name.isNotBlank()) " · ${p.name}" else ""
                    }
                    for ((index, label) in options) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = plate == index, role = Role.RadioButton, onClick = { plate = index })
                                // large enough to be hit with a finger, as a CheckRow
                                .heightIn(min = 48.dp)
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = plate == index, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(label, color = SlicyColors.Text)
                        }
                    }
                }
                PlateOverrides(info.plates, plate)
                LayerChangesNotice(pending.lostLayerChanges(importPlateOptions(plate, 1.0, useFilaments, useSettings)))
                if (pending.plateIsEmpty && info.filaments.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    CheckRow(useFilaments, { useFilaments = it }) {
                        Column {
                            Text(stringResource(R.string.import_use_filaments), color = SlicyColors.Text)
                            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (filament in info.filaments.take(12)) ColorDot(Format.parseColor(filament.color), size = 16.dp)
                            }
                        }
                    }
                }
                if (pending.plateIsEmpty && info.settings.isNotEmpty()) {
                    CheckRow(useSettings, { useSettings = it }) {
                        Column {
                            Text(stringResource(R.string.import_use_settings, info.settings.size), color = SlicyColors.Text)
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
                                color = SlicyColors.TextSecondary,
                            )
                        }
                    }
                }
            } else if (info.unitHint.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                val meters = info.unitHint == "m"
                StatusLine(
                    stringResource(if (meters) R.string.import_unit_meters else R.string.import_unit_inches),
                    info = stringResource(if (meters) R.string.import_unit_meters_info else R.string.import_unit_inches_info),
                )
                CheckRow(convert, { convert = it }) {
                    Text(stringResource(if (meters) R.string.import_convert_meters else R.string.import_convert_inches), color = SlicyColors.Text)
                }
            }
        }
    }
}
