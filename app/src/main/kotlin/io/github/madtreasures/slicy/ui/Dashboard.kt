package io.github.madtreasures.slicy.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.StorageState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What the printer's page can ask for. */
class DashboardActions(
    val onOpenSettings: () -> Unit = {},
    val onAddPrinter: () -> Unit = {},
    val onEditPrinter: () -> Unit = {},
    val onSelectPrinter: (String) -> Unit = {},
    val onReconnect: () -> Unit = {},
    val onAcceptCertificate: (String) -> Unit = {},
    val onPause: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onChamberLight: (Boolean) -> Unit = {},
)

/**
 * The first part of the app: the printer in use and what it is doing.
 *
 * @param hero3d draws the model of the running job into the large picture
 * @param heroLive draws the picture of the printer's camera there
 */
@Composable
fun DashboardTab(
    printerState: PrintersState,
    printers: PrinterRepository,
    prefs: Prefs,
    ui: UiState,
    onOpen: (Screen) -> Unit,
    hero3d: @Composable () -> Unit = { EmptyPlateHero(Modifier.fillMaxSize()) },
    heroLive: @Composable () -> Unit = { NoCameraHero(Modifier.fillMaxSize()) },
    profileSwitch: @Composable () -> Unit = {},
    matchedOutcome: JobOutcome? = null,
) {
    // from Android 17 on the app has to ask before it may talk to the printer
    LocalNetworkPermission(printers, prefs, wanted = printerState.printers.isNotEmpty())

    // turned on its side, the phone shows the picture of the camera on the whole screen
    val sideways = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(Unit) { onDispose { ui.pageLeft() } }
    LaunchedEffect(sideways) { ui.turned(sideways) }

    if (ui.heroFullScreen) {
        HeroFullScreen(
            ui.heroMode,
            onMode = { ui.heroMode = it },
            onClose = { ui.heroFullScreen = false },
            hero3d = hero3d,
            heroLive = heroLive,
            model = remember(printerState, matchedOutcome) { dashboardModel(printerState, matchedOutcome) },
        )
        return
    }
    val active = printerState.active
    Dashboard(
        state = printerState,
        actions = DashboardActions(
            onOpenSettings = { onOpen(Screen.PrinterSettings) },
            onAddPrinter = { onOpen(Screen.PrinterForm(null)) },
            onEditPrinter = { if (active != null) onOpen(Screen.PrinterForm(active.id)) },
            onSelectPrinter = { printers.setActive(it) },
            onReconnect = { printers.reconnect() },
            onAcceptCertificate = { printers.acceptCertificate(it) },
            onPause = { printers.pausePrint() },
            onResume = { printers.resumePrint() },
            onStop = { printers.stopPrint() },
            onChamberLight = { printers.setChamberLight(it) },
        ),
        heroMode = ui.heroMode,
        onHeroMode = { ui.heroMode = it },
        onHeroFullScreen = { ui.heroFullScreen = true },
        hero3d = hero3d,
        heroLive = heroLive,
        profileSwitch = profileSwitch,
        matchedOutcome = matchedOutcome,
    )
}

/** The printer's page, drawn from a state that is handed in: it does not talk to the printer itself. */
@Composable
fun Dashboard(
    state: PrintersState,
    actions: DashboardActions,
    heroMode: HeroMode,
    onHeroMode: (HeroMode) -> Unit,
    onHeroFullScreen: () -> Unit,
    modifier: Modifier = Modifier,
    hero3d: @Composable () -> Unit = { EmptyPlateHero(Modifier.fillMaxSize()) },
    heroLive: @Composable () -> Unit = { NoCameraHero(Modifier.fillMaxSize()) },
    localNetworkRefused: Boolean = localNetworkDenied(LocalContext.current),
    profileSwitch: @Composable () -> Unit = {},
    matchedOutcome: JobOutcome? = null,
) {
    val model = remember(state, matchedOutcome) { dashboardModel(state, matchedOutcome) }
    // A confirmation belongs to this job on this connection. Normal progress can continue
    // while the question is open, but a replacement job needs a new question.
    var confirmStop by remember(
        state.activeId, state.connectionId, model.canStop,
        state.status.jobId, model.jobName, state.status.gcodeFile, state.status.plateIndex,
    ) { mutableStateOf(false) }
    // A pause or a resume takes the printer a moment before it reports it. Until then, and for some seconds at
    // most, the button waits: a second tap would send the command again or, once the report has turned the
    // button over, the opposite one.
    var waiting by remember(
        state.activeId, state.connectionId, model.canPause, model.canResume, state.status.jobId, state.failedCommands,
    ) { mutableStateOf(false) }
    if (waiting) {
        LaunchedEffect(Unit) {
            delay(COMMAND_WAIT_MS)
            waiting = false
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        DashboardBar(state, model, actions)
        profileSwitch()
        when (model.phase) {
            DashboardPhase.LOADING -> {}
            DashboardPhase.NO_PRINTER -> NoPrinter(actions, Modifier.weight(1f))
            else -> BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                // A phone held sideways has no room for the picture above the state: it stands next to it.
                val sideBySide = sideBySide(maxWidth, maxHeight)
                val hero: @Composable () -> Unit = {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        HeroToggle(heroMode, onHeroMode)
                        Hero(
                            heroMode,
                            hero3d,
                            heroLive,
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            onFullScreen = onHeroFullScreen,
                        )
                    }
                }
                val body: @Composable () -> Unit = {
                    if (model.online) {
                        PrintState(
                            state, model, actions, onStop = { confirmStop = true }, controlsFirst = sideBySide,
                            waiting = waiting, onCommand = { waiting = true },
                        )
                    } else {
                        val active = state.active
                        if (active != null) {
                            LinkStatus(
                                printer = active,
                                printerState = state,
                                onReconnect = actions.onReconnect,
                                onEdit = actions.onEditPrinter,
                                onAcceptCertificate = actions.onAcceptCertificate,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
                                localNetworkRefused = localNetworkRefused,
                            )
                        }
                    }
                }
                if (sideBySide) {
                    // the state gets the larger part, so that the job and its number keep one line
                    Row(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .weight(0.8f)
                                .fillMaxHeight(),
                        ) { hero() }
                        Column(
                            Modifier
                                .weight(1.2f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(top = 4.dp),
                        ) {
                            body()
                            if (model.online) PrinterDetails(state, model)
                        }
                    }
                } else {
                    val viewport = maxHeight
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        // What matters most fills the screen exactly: the picture takes the room that the rest leaves.
                        FirstPage(viewport = viewport, hero = hero, body = body)
                        if (model.online) PrinterDetails(state, model)
                    }
                }
            }
        }
    }

    if (confirmStop) {
        ConfirmDialog(
            title = stringResource(R.string.print_stop_title),
            info = stringResource(R.string.print_stop_info),
            subject = model.jobName,
            confirmLabel = stringResource(R.string.print_stop),
            onDismiss = { confirmStop = false },
            onConfirm = actions.onStop,
        )
    }
}

private val MIN_HERO = 220.dp

/** How long the button of a pause or a resume waits for the printer to report the new state. */
private const val COMMAND_WAIT_MS = 10_000L

/**
 * Lays [hero] and [body] out below each other so that both together are as high as [viewport], if
 * the body leaves enough room. If it does not, the picture keeps a part of the screen, and the page
 * scrolls.
 */
@Composable
private fun FirstPage(viewport: Dp, hero: @Composable () -> Unit, body: @Composable () -> Unit) {
    Layout(
        content = {
            Box { hero() }
            Box { body() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val below = measurables[1].measure(Constraints(minWidth = width, maxWidth = width))
        // on a short screen the picture gives up some of its least height, so that the state stays in view
        val least = minOf(MIN_HERO.roundToPx(), (viewport.toPx() * 0.4f).roundToInt())
        val heroHeight = maxOf(least, viewport.roundToPx() - below.height)
        val above = measurables[0].measure(Constraints.fixed(width, heroHeight))
        layout(width, heroHeight + below.height) {
            above.place(0, 0)
            below.place(0, heroHeight)
        }
    }
}

// --- the bar at the top -------------------------------------------------------------------------

@Composable
private fun DashboardBar(state: PrintersState, model: DashboardModel, actions: DashboardActions) {
    var menuOpen by remember { mutableStateOf(false) }
    val active = state.active
    Row(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(start = 18.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SlicyIcons.Layers, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(32.dp))
        Spacer(Modifier.width(8.dp))
        if (active == null) {
            Text(
                stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = SlicyColors.Text,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp),
            )
        } else {
            Box(Modifier.weight(1f)) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = stringResource(R.string.printer_switch), role = Role.DropdownList) { menuOpen = true }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        active.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = SlicyColors.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(SlicyIcons.ChevronDown, contentDescription = null, tint = SlicyColors.Text, modifier = Modifier.size(22.dp))
                }
                SlicyMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                    for (printer in state.printers) {
                        val selected = printer.id == state.activeId
                        DropdownMenuItem(
                            text = { Text(printer.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = {
                                if (selected) {
                                    Icon(SlicyIcons.Check, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(22.dp))
                                } else {
                                    Spacer(Modifier.size(22.dp))
                                }
                            },
                            // the printer cannot be changed while a file is on its way to it
                            enabled = selected || state.send?.inProgress != true,
                            onClick = {
                                menuOpen = false
                                if (!selected) actions.onSelectPrinter(printer.id)
                            },
                        )
                    }
                    Hairline()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.printer_add)) },
                        leadingIcon = { Icon(SlicyIcons.Add, contentDescription = null, modifier = Modifier.size(22.dp)) },
                        onClick = {
                            menuOpen = false
                            actions.onAddPrinter()
                        },
                    )
                }
            }
            LinkDot(state.link)
            if (state.link is LinkState.Online) ChamberLightSwitch(state.status.chamberLight, active.id, state.failedCommands, actions.onChamberLight)
        }
        IconAction(SlicyIcons.Gear, stringResource(R.string.printer_settings), actions.onOpenSettings, Modifier.size(52.dp))
    }
}

/**
 * The switch of the printer's lamp. It shows the state that the printer reports; after a tap it
 * shows the new state at once, until the printer reports it, or for 8 s if the printer does not.
 */
@Composable
private fun ChamberLightSwitch(reported: Boolean?, printerId: String, failedCommands: Int, onSwitch: (Boolean) -> Unit) {
    // a command that did not reach the printer shows the state that the printer reported at once
    var wanted by remember(printerId, failedCommands) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(wanted, reported) {
        val target = wanted ?: return@LaunchedEffect
        if (reported != target) delay(8_000)
        wanted = null
    }
    val on = wanted ?: (reported == true)
    IconToggleButton(
        checked = on,
        onCheckedChange = {
            wanted = it
            onSwitch(it)
        },
        modifier = Modifier.size(52.dp),
    ) {
        Icon(
            if (on) SlicyIcons.LampOn else SlicyIcons.Lamp,
            contentDescription = stringResource(R.string.printer_lamp),
            tint = if (on) SlicyColors.Cyan else SlicyColors.Text,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** Green while the printer is connected, amber while the connection is being built, red without one. */
@Composable
private fun LinkDot(link: LinkState?) {
    val (color, text) = when (link) {
        LinkState.Online -> SlicyColors.Green to R.string.link_online
        LinkState.Connecting -> SlicyColors.Amber to R.string.link_connecting
        else -> SlicyColors.Red to R.string.link_closed
    }
    val description = stringResource(text)
    Box(
        Modifier
            .size(36.dp)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        StatusDot(color, size = 10.dp)
    }
}

// --- no printer yet -----------------------------------------------------------------------------

@Composable
private fun NoPrinter(actions: DashboardActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        EmptyPlateHero(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        )
        val title = stringResource(R.string.printer_none)
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // keeps the line in the middle although the ⓘ stands next to it
            Spacer(Modifier.width(48.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = SlicyColors.Text,
                modifier = Modifier.weight(1f, fill = false),
            )
            InfoButton(title, stringResource(R.string.printer_none_info))
        }
        Spacer(Modifier.height(14.dp))
        PillButton(
            stringResource(R.string.printer_add),
            onClick = actions.onAddPrinter,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            icon = SlicyIcons.Add,
            large = true,
        )
        Spacer(Modifier.height(28.dp))
    }
}

// --- what the printer is doing ------------------------------------------------------------------

/** Keep the compact full-screen overlay and the page in sync, including missing readings. */
internal val DashboardModel.showReadings: Boolean
    get() = phase == DashboardPhase.PRINTING || phase == DashboardPhase.PAUSED

@Composable
internal fun DashboardModel.layerText(): String? = when {
    totalLayers > 0 -> stringResource(R.string.print_layer, layer, totalLayers)
    showReadings -> stringResource(R.string.print_layer_unknown)
    else -> null
}

@Composable
internal fun DashboardModel.remainingText(): String =
    stringResource(R.string.print_remaining, if (remainingMinutes > 0) Format.minutes(remainingMinutes) else "–")

@Composable
internal fun DashboardModel.phaseDescription(other: String = ""): Pair<Color, String> = when (phase) {
    DashboardPhase.IDLE -> SlicyColors.Green to stringResource(R.string.state_idle)
    DashboardPhase.PREPARING -> SlicyColors.Cyan to stringResource(R.string.state_preparing)
    DashboardPhase.PRINTING -> SlicyColors.Cyan to stringResource(R.string.state_printing)
    DashboardPhase.PAUSED -> SlicyColors.Amber to stringResource(R.string.state_paused)
    DashboardPhase.FINISHED -> SlicyColors.Green to stringResource(R.string.state_finished)
    DashboardPhase.FAILED -> if (cancelled) SlicyColors.Amber to stringResource(R.string.job_outcome_cancelled)
        else SlicyColors.Red to stringResource(R.string.state_failed)
    DashboardPhase.DISCONNECTED, DashboardPhase.OFFLINE -> SlicyColors.Red to stringResource(R.string.link_closed)
    DashboardPhase.CONNECTING -> SlicyColors.Amber to stringResource(R.string.link_connecting)
    DashboardPhase.OTHER -> SlicyColors.TextSecondary to other
    else -> SlicyColors.Amber to stringResource(R.string.state_unknown)
}

/**
 * @param controlsFirst the buttons come right after the progress, where a short screen still shows them
 * @param waiting a pause or a resume was asked for, and the printer has not reported it yet
 * @param onCommand a pause or a resume is asked for
 */
@Composable
private fun PrintState(
    state: PrintersState,
    model: DashboardModel,
    actions: DashboardActions,
    onStop: () -> Unit,
    controlsFirst: Boolean = false,
    waiting: Boolean = false,
    onCommand: () -> Unit = {},
) {
    val (color, stateText) = model.phaseDescription(state.status.gcodeState)
    val hasJob = model.busy || model.phase == DashboardPhase.FINISHED || model.phase == DashboardPhase.FAILED
    val title = when {
        hasJob -> model.jobName
        model.phase == DashboardPhase.IDLE -> stringResource(R.string.dashboard_no_job)
        // the printer has not said yet whether there is one
        else -> ""
    }

    Column(Modifier.fillMaxWidth()) {
        JobAndPercent(model, Modifier.padding(horizontal = 20.dp)) {
            Column(Modifier.padding(bottom = 4.dp)) {
                StateLine(color, stateText)
                if (title.isNotEmpty()) {
                    // a long name gets a second line; the end of a longer one gives way to "…"
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = SlicyColors.Text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (model.showReadings) {
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(SlicyIcons.Clock, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            model.remainingText(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = SlicyColors.TextSecondary,
                        )
                    }
                }
            }
        }

        if (model.showProgress) {
            Spacer(Modifier.height(if (controlsFirst) 4.dp else 10.dp))
            SegmentedProgress(model.progress, Modifier.padding(horizontal = 20.dp))
        }
        if (controlsFirst) Controls(model, actions, onStop, top = 8.dp, waiting = waiting, onCommand = onCommand)

        val tray = model.activeTray
        val layer = model.layerText()
        if (layer != null || tray != null) {
            val items = buildList<@Composable () -> Unit> {
                if (layer != null) {
                    add {
                        Text(
                            layer,
                            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = TABULAR_NUMBERS),
                            color = SlicyColors.TextSecondary,
                        )
                    }
                }
                if (tray != null || model.showReadings) {
                    add {
                        // alone in the line, the spool keeps its place on the right
                        Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            Icon(SlicyIcons.Spool, contentDescription = null, tint = SlicyColors.Blue, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(8.dp))
                            val filament = tray?.let { trayContent(it) }?.takeIf { it.isNotBlank() } ?: "–"
                            Text(filament, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.TextSecondary)
                        }
                    }
                }
            }
            // the layer on the left, the spool on the right – or below, where both do not fit into one line
            FitRow(
                items,
                Modifier
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                    .fillMaxWidth(),
                weights = if (items.size == 2) listOf(1f, 0f) else listOf(1f),
                spacing = 12.dp,
                rowSpacing = 2.dp,
            )
        }

        Hairline(Modifier.padding(start = 20.dp, end = 20.dp, top = 13.dp, bottom = 14.dp))
        Temperatures(model)

        if (!controlsFirst) Controls(model, actions, onStop, waiting = waiting, onCommand = onCommand)

        // what the user should not overlook, each in one line
        val line = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)
        if (model.developerModeOff) {
            StatusLine(
                stringResource(R.string.printer_not_developer_mode),
                line,
                StatusKind.ERROR,
                info = stringResource(R.string.printer_not_developer_mode_info),
            )
        }
        when (model.storage) {
            StorageState.NONE ->
                StatusLine(
                    stringResource(R.string.printer_no_storage), line, StatusKind.WARNING,
                    info = stringResource(R.string.printer_no_storage_info), detail = storageName(model.storageKind),
                )
            StorageState.ABNORMAL, StorageState.READ_ONLY ->
                StatusLine(
                    stringResource(R.string.printer_bad_storage), line, StatusKind.WARNING,
                    info = stringResource(R.string.printer_bad_storage_info), detail = storageName(model.storageKind),
                )
            else -> {}
        }
        if (model.messages.isNotEmpty()) {
            StatusLine(
                stringResource(R.string.printer_messages, model.messages.joinToString(", ")),
                line,
                StatusKind.WARNING,
                info = stringResource(R.string.printer_messages_info),
            )
        }
        Spacer(Modifier.height(26.dp))
    }
}

/**
 * Pause or go on, and stop: side by side where they fit, else below each other.
 * @param waiting the printer has not reported the pause or resume that was asked for: that button waits
 */
@Composable
private fun Controls(
    model: DashboardModel,
    actions: DashboardActions,
    onStop: () -> Unit,
    top: Dp = 22.dp,
    waiting: Boolean = false,
    onCommand: () -> Unit = {},
) {
    if (!model.canStop) return
    val main: @Composable () -> Unit = if (model.canResume) {
        {
            PillButton(
                stringResource(R.string.print_resume),
                {
                    onCommand()
                    actions.onResume()
                },
                icon = SlicyIcons.Play,
                large = true,
                enabled = !waiting,
            )
        }
    } else {
        {
            PillButton(
                stringResource(R.string.print_pause),
                {
                    onCommand()
                    actions.onPause()
                },
                icon = SlicyIcons.Pause,
                large = true,
                enabled = !waiting,
            )
        }
    }
    val stop: @Composable () -> Unit = {
        PillButton(
            stringResource(R.string.print_stop_short),
            onStop,
            style = PillStyle.SECONDARY,
            icon = SlicyIcons.Stop,
            iconTint = SlicyColors.Red,
            large = true,
        )
    }
    FitRow(
        if (model.canPause || model.canResume) listOf(main, stop) else listOf(stop),
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = top),
        weights = if (model.canPause || model.canResume) listOf(1.8f, 1f) else listOf(1f),
        spacing = 12.dp,
        rowSpacing = 12.dp,
    )
}

/** The large number of the page. */
@Composable
private fun Percent(value: Int?) {
    Text(
        percentText(value),
        style = percentStyle(),
        color = SlicyColors.Cyan,
        maxLines = 1,
        // where the job leaves too little room, the number becomes smaller before it moves below
        autoSize = TextAutoSize.StepBased(minFontSize = PERCENT_LEAST.sp, maxFontSize = PERCENT_SIZE.sp, stepSize = 2.sp),
    )
}

private const val PERCENT_SIZE = 70
private const val PERCENT_LEAST = 40

internal fun percentText(value: Int?) = buildAnnotatedString {
    if (value == null) {
        append("–")
        return@buildAnnotatedString
    }
    append(value.toString())
    // the sign keeps its proportion to the number at every size
    withStyle(SpanStyle(fontSize = 0.52.em)) { append("\u2009%") }
}

@Composable
private fun percentStyle() = MaterialTheme.typography.displayLarge.copy(
    fontSize = PERCENT_SIZE.sp,
    lineHeight = 1.em,
    fontFeatureSettings = TABULAR_NUMBERS,
    shadow = glowShadow(SlicyColors.Cyan),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
)

/**
 * The job on the left and its percentage on the right, as in the design. The number has the
 * room that the longest word of the job leaves, and becomes smaller where that is not enough for
 * its full size; where not even "100 %" at its least size would fit, it stands below the job – a
 * name is never broken in the middle of a word. Measured for "100 %", the arrangement stays the
 * same while the number grows.
 */
@Composable
private fun JobAndPercent(model: DashboardModel, modifier: Modifier = Modifier, job: @Composable () -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = percentStyle()
    val least = remember(measurer, style) {
        measurer.measure(percentText(100), style.copy(fontSize = PERCENT_LEAST.sp), maxLines = 1, softWrap = false).size.width
    }
    val number: @Composable () -> Unit = { if (model.showReadings || model.percent != null) Percent(model.percent) }
    Layout(contents = listOf(job, number), modifier) { (jobs, numbers), constraints ->
        val name = jobs.first()
        val figure = numbers.firstOrNull()
        val gap = 12.dp.roundToPx()
        if (figure == null || !constraints.hasBoundedWidth) {
            val text = name.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val shown = figure?.measure(Constraints())
            val width = text.width + (shown?.let { gap + it.width } ?: 0)
            val height = maxOf(text.height, shown?.height ?: 0)
            return@Layout layout(constraints.constrainWidth(width), height) {
                text.place(0, height - text.height)
                shown?.place(width - shown.width, height - shown.height)
            }
        }
        val room = constraints.maxWidth
        val shortest = name.minIntrinsicWidth(Constraints.Infinity)
        if (shortest + gap + least <= room) {
            val shown = figure.measure(Constraints(maxWidth = minOf(figure.maxIntrinsicWidth(Constraints.Infinity), room - gap - shortest)))
            val text = name.measure(Constraints(maxWidth = room - gap - shown.width))
            val height = maxOf(text.height, shown.height)
            layout(room, height) {
                // both stand on the same line at the bottom
                text.place(0, height - text.height)
                shown.place(room - shown.width, height - shown.height)
            }
        } else {
            val text = name.measure(Constraints(maxWidth = room))
            val shown = figure.measure(Constraints(maxWidth = room))
            layout(room, text.height + shown.height) {
                text.place(0, 0)
                shown.place(room - shown.width, text.height)
            }
        }
    }
}

private fun degrees(value: Int?): String = if (value == null) "–" else "$value °C"

private fun fanSpeed(value: Int?): String = if (value == null) "–" else "$value %"

@Composable
private fun Temperatures(model: DashboardModel) {
    val dual = model.nozzles.size >= 2
    val nozzleValue = when {
        model.nozzles.isEmpty() -> "–"
        dual -> model.nozzles.joinToString(" · ") { it.temperature?.toString() ?: "–" } + " °C"
        else -> degrees(model.nozzles[0].temperature)
    }
    val nozzleLabel = stringResource(if (dual) R.string.print_nozzles else R.string.machine_nozzle)
    val bedLabel = stringResource(R.string.print_bed)
    val fanLabel = stringResource(R.string.print_fan)
    // side by side where they fit, as in the design; below each other on a narrow screen or with a large font
    FitRow(
        listOf(
            { StatTile(SlicyIcons.Nozzle, nozzleLabel, nozzleValue) },
            { StatTile(SlicyIcons.Bed, bedLabel, degrees(model.bedTemperature)) },
            { StatTile(SlicyIcons.Fan, fanLabel, fanSpeed(model.fanPercent)) },
        ),
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        weights = listOf(if (dual) 1.35f else 1f, 1.05f, 0.9f),
        spacing = 9.dp,
        rowSpacing = 10.dp,
        divider = { Divider() },
    )
}

@Composable
private fun Divider() {
    Box(
        Modifier
            .width(1.dp)
            .height(38.dp)
            .background(SlicyColors.Hairline),
    )
}

/** What is further down the page: the spools in the printer and the printer itself. */
@Composable
private fun PrinterDetails(state: PrintersState, model: DashboardModel) {
    val status = state.status
    PrinterFilaments(status)
    val dual = model.nozzles.size > 1
    val source = listOfNotNull(
        model.activeExtruder?.takeIf { dual }?.let { stringResource(R.string.print_active_nozzle, nozzleName(it)) },
        model.activeTray?.let { trayName(it.amsId, it.slotId, dual, status) },
    )
    val fans = buildList<@Composable () -> Unit> {
        if (model.hasAuxFan) add {
            StatTile(SlicyIcons.Fan, stringResource(R.string.print_aux_fan), fanSpeed(model.auxFanPercent))
        }
        if (model.hasChamberFan) add {
            StatTile(SlicyIcons.Fan, stringResource(R.string.print_chamber_fan), fanSpeed(model.chamberFanPercent))
        }
    }
    // Storage problems and their remedies already have a separate warning above.
    val storage = when (model.storage) {
        StorageState.NORMAL -> stringResource(R.string.print_storage_detected)
        StorageState.UNKNOWN -> "–"
        else -> null
    }
    val details = listOfNotNull(
        if (model.hasChamberSensor) {
            val chamber = stringResource(R.string.print_chamber)
            model.chamberTemperature?.let { stringResource(R.string.print_temperature, chamber, it) } ?: "$chamber –"
        } else null,
        storage?.let { storageName(model.storageKind) + " · " + it },
        status.firmware.takeIf { it.isNotBlank() }?.let { stringResource(R.string.printer_firmware, it) },
        status.wifiSignal.takeIf { it.isNotBlank() }?.let { stringResource(R.string.printer_wifi, it) },
    )
    if (source.isNotEmpty() || fans.isNotEmpty() || details.isNotEmpty()) {
        SectionTitle(stringResource(R.string.printer_device))
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (source.isNotEmpty()) {
                Text(source.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text)
            }
            if (fans.isNotEmpty()) {
                FitRow(fans, Modifier.fillMaxWidth(), spacing = 10.dp, rowSpacing = 8.dp, divider = { Divider() })
            }
            if (details.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (item in details) Text(item, style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
                }
            }
        }
    }
    Spacer(Modifier.height(28.dp))
}
