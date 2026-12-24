package io.github.madtreasures.slicy.ui

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.LoginResult
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrinterSync
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.ProbeResult
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.core.printerModel
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.DiscoveredPrinter
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_FIRST
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterModel
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterSeries
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageKind
import io.github.madtreasures.slicy.printerlink.nozzleToSlicerExtruder
import kotlinx.coroutines.launch

/** Reaching devices in the home network is a permission of its own from Android 17 on. */
private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
private const val FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION = 37

fun localNetworkDenied(context: Context): Boolean =
    Build.VERSION.SDK_INT >= FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION &&
        ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED

/**
 * Asks once for the access to the local network, where Android wants to be asked.
 * @param wanted the user is at a place where the app talks to a printer
 */
@Composable
fun LocalNetworkPermission(printers: PrinterRepository, prefs: Prefs, wanted: Boolean) {
    val context = LocalContext.current
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) printers.reconnect()
    }
    LaunchedEffect(wanted) {
        if (wanted && localNetworkDenied(context) && !prefs.askedForLocalNetwork) {
            prefs.askedForLocalNetwork = true
            runCatching { askLocalNetwork.launch(LOCAL_NETWORK_PERMISSION) }
        }
    }
}

/** What is wrong with the connection: one line, and what is behind it. */
fun linkProblemText(resources: Resources, problem: LinkProblem, detail: String, ip: String): Issue = when (problem) {
    // what the system said about the failure is for those who want to know
    LinkProblem.UNREACHABLE -> Issue(
        resources.getString(R.string.link_unreachable, ip),
        resources.getString(R.string.link_unreachable_info) +
            if (detail.isBlank()) "" else "\n\n" + resources.getString(R.string.link_system_message_info, detail.trim()),
    )
    LinkProblem.ACCESS_CODE -> Issue(resources.getString(R.string.link_access_code), resources.getString(R.string.link_access_code_info))
    LinkProblem.CERTIFICATE_UNKNOWN ->
        Issue(resources.getString(R.string.link_certificate_unknown), resources.getString(R.string.link_certificate_unknown_info))
    LinkProblem.CERTIFICATE_CHANGED ->
        Issue(resources.getString(R.string.certificate_changed_title), resources.getString(R.string.link_certificate_changed_info))
    LinkProblem.SERIAL_MISMATCH ->
        Issue(resources.getString(R.string.link_serial_mismatch, detail.ifBlank { "?" }), resources.getString(R.string.link_serial_mismatch_info))
    LinkProblem.NOT_LOCAL -> Issue(resources.getString(R.string.link_not_local), resources.getString(R.string.link_not_local_info))
    LinkProblem.CONNECTION_LOST -> Issue(resources.getString(R.string.link_connection_lost))
    // what the system said about the failure is for those who want to know
    LinkProblem.OTHER -> Issue(resources.getString(R.string.link_failed), detail.trim())
}

@Composable
fun printStateText(status: PrinterStatus): String = when (status.gcodeState) {
    "" -> stringResource(R.string.state_unknown)
    "IDLE" -> stringResource(R.string.state_idle)
    "PREPARE", "SLICING" -> stringResource(R.string.state_preparing)
    "RUNNING" -> stringResource(R.string.state_printing)
    "PAUSE" -> stringResource(R.string.state_paused)
    "FINISH" -> stringResource(R.string.state_finished)
    "FAILED" -> stringResource(R.string.state_failed)
    else -> status.gcodeState
}

/** Regular units and high-temperature units each count from A. Built-in units have a fixed name. */
@Composable
fun amsName(amsId: Int, unit: AmsUnit? = null): String = when {
    amsId >= 128 -> stringResource(R.string.tray_ams_ht, ('A' + (amsId - 128).coerceIn(0, 25)).toString())
    unit?.kind == AmsUnit.KIND_AMS_2_PRO -> stringResource(R.string.tray_ams_pro, ('A' + amsId.coerceIn(0, 25)).toString())
    unit != null && unit.kind != AmsUnit.KIND_UNKNOWN && unit.kind != AmsUnit.KIND_AMS -> unit.name
    else -> stringResource(R.string.tray_ams, ('A' + amsId.coerceIn(0, 25)).toString())
}

/** Where a spool sits, e.g. "AMS A · slot 2". */
@Composable
fun trayName(amsId: Int, slotId: Int, dualNozzle: Boolean, status: PrinterStatus? = null): String {
    val unit = status?.amsUnits?.firstOrNull { it.id == amsId }
    return when {
        amsId == EXTERNAL_SPOOL_LEFT -> stringResource(if (dualNozzle) R.string.tray_external_left else R.string.tray_external)
        amsId == EXTERNAL_SPOOL_RIGHT -> stringResource(if (dualNozzle) R.string.tray_external_right else R.string.tray_external)
        amsId >= EXTERNAL_SPOOL_FIRST -> stringResource(R.string.tray_rack_inlet, amsId)
        amsId >= 128 || unit?.kind == AmsUnit.KIND_AMS_HT -> amsName(amsId, unit)
        else -> stringResource(R.string.tray_slot, amsName(amsId, unit), slotId + 1)
    }
}

/** What is in a slot, e.g. "PLA Basic". */
@Composable
fun trayContent(tray: FilamentTray): String = when {
    !tray.loaded -> stringResource(if (tray.isExternal) R.string.tray_unknown else R.string.tray_empty)
    tray.name.isNotBlank() -> tray.name
    else -> tray.type
}

@Composable
fun storageName(storage: StorageKind): String = stringResource(
    when (storage) {
        StorageKind.SD_CARD -> R.string.printer_storage_sd
        StorageKind.USB -> R.string.printer_storage_usb
        StorageKind.UNKNOWN -> R.string.printer_storage_generic
    },
)

/** Family-specific instructions only appear inside the help dialog. */
@Composable
private fun printerHelp(model: PrinterModel?, storage: StorageKind = StorageKind.UNKNOWN): String {
    val lan = when (model?.series) {
        PrinterSeries.P1 -> R.string.help_a3_p1_info
        PrinterSeries.A1, PrinterSeries.A2 -> R.string.help_a3_a_info
        PrinterSeries.X1 -> R.string.help_a3_x1_info
        PrinterSeries.H2, PrinterSeries.H3, PrinterSeries.X2, PrinterSeries.P2, PrinterSeries.P3 -> R.string.help_a3_touch_info
        else -> R.string.help_a3_unknown_info
    }
    val medium = storage.takeUnless { it == StorageKind.UNKNOWN } ?: model?.storage ?: StorageKind.UNKNOWN
    return listOf(
        stringResource(R.string.printer_help_info),
        stringResource(lan),
        stringResource(R.string.help_a3_developer_info),
        stringResource(if (model?.series == PrinterSeries.P1 || model?.series == PrinterSeries.A1 || model?.series == PrinterSeries.A2)
            R.string.help_a3_camera_local_info else R.string.help_a3_camera_info),
        stringResource(R.string.help_a3_storage_info, storageName(medium)),
        stringResource(R.string.printer_help_privacy_info),
    ).joinToString("\n\n")
}

@Composable
private fun UnknownModel(code: String) {
    if (code.isNotBlank() && PrinterModels.find(PrinterSync.canonicalCode(code)) == null) {
        StatusLine(
            stringResource(R.string.printer_unknown_model),
            Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            StatusKind.WARNING,
            info = stringResource(R.string.printer_unknown_model_info, modelName(code)),
        )
    }
}

// --- the connection -----------------------------------------------------------------------------

/**
 * The state of the connection to the printer in use, what is wrong with it in one line, and
 * the one thing that can be done about it.
 */
@Composable
fun LinkStatus(
    printer: SavedPrinter,
    printerState: PrintersState,
    onReconnect: () -> Unit,
    onEdit: () -> Unit,
    onAcceptCertificate: (String) -> Unit,
    modifier: Modifier = Modifier,
    localNetworkRefused: Boolean = localNetworkDenied(LocalContext.current),
) {
    val resources = LocalResources.current
    var shownCertificate by remember { mutableStateOf<CertificateInfo?>(null) }

    Column(modifier) {
        when (val link = printerState.link) {
            null, LinkState.Closed -> {
                StateLine(SlicyColors.Red, stringResource(R.string.link_closed))
                Spacer(Modifier.height(12.dp))
                PillButton(stringResource(R.string.link_connect), onClick = onReconnect, style = PillStyle.SECONDARY)
            }
            LinkState.Connecting -> StateLine(SlicyColors.Amber, stringResource(R.string.link_connecting))
            is LinkState.Offline -> {
                // that the app keeps trying is a part of the state, not an explanation
                StateLine(SlicyColors.Red, stringResource(if (link.retrying) R.string.link_closed_retrying else R.string.link_closed))
                Spacer(Modifier.height(10.dp))
                // Without the permission the printer cannot answer, whatever its state: that comes first.
                if (link.problem == LinkProblem.UNREACHABLE && localNetworkRefused) {
                    StatusLine(stringResource(R.string.link_permission), kind = StatusKind.ERROR, info = stringResource(R.string.link_permission_info))
                    Spacer(Modifier.height(8.dp))
                }
                val problem = linkProblemText(resources, link.problem, link.detail, printer.ip)
                StatusLine(problem.line, kind = StatusKind.ERROR, info = problem.info)
                Spacer(Modifier.height(12.dp))
                val certificate = link.certificate
                when {
                    certificate != null && (link.problem == LinkProblem.CERTIFICATE_UNKNOWN || link.problem == LinkProblem.CERTIFICATE_CHANGED) ->
                        PillButton(stringResource(R.string.certificate_show), onClick = { shownCertificate = certificate }, style = PillStyle.SECONDARY)
                    link.problem == LinkProblem.ACCESS_CODE || link.problem == LinkProblem.SERIAL_MISMATCH || link.problem == LinkProblem.NOT_LOCAL ->
                        PillButton(stringResource(R.string.printer_edit), onClick = onEdit, style = PillStyle.SECONDARY)
                    else -> PillButton(stringResource(R.string.link_retry), onClick = onReconnect, style = PillStyle.SECONDARY)
                }
            }
            LinkState.Online -> StateLine(SlicyColors.Green, stringResource(R.string.link_online) + " · " + printStateText(printerState.status))
        }
    }

    shownCertificate?.let { certificate ->
        CertificateDialog(
            certificate = certificate,
            ip = printer.ip,
            changed = (printerState.link as? LinkState.Offline)?.problem == LinkProblem.CERTIFICATE_CHANGED,
            onDismiss = { shownCertificate = null },
            onAccept = {
                shownCertificate = null
                onAcceptCertificate(certificate.sha256)
            },
        )
    }
}

/** Shows a certificate that the app cannot check by itself, for the user to decide. */
@Composable
internal fun CertificateDialog(certificate: CertificateInfo, ip: String, changed: Boolean, onDismiss: () -> Unit, onAccept: () -> Unit) {
    SlicyDialog(
        title = stringResource(if (changed) R.string.certificate_changed_title else R.string.certificate_title),
        info = stringResource(if (changed) R.string.certificate_changed_info else R.string.certificate_info, ip),
        onDismiss = onDismiss,
        buttons = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = onAccept) { Text(stringResource(R.string.certificate_accept)) }
        },
    ) {
        if (!changed) {
            StatusLine(stringResource(R.string.link_certificate_unknown), kind = StatusKind.WARNING)
            Spacer(Modifier.height(12.dp))
        }
        Text(stringResource(R.string.certificate_device, ip), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text)
        if (certificate.commonName.isNotBlank()) {
            Text(stringResource(R.string.certificate_serial, certificate.commonName), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.certificate_fingerprint), style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
        Text(
            certificate.sha256.uppercase().chunked(4).joinToString(" "),
            style = MaterialTheme.typography.bodySmall,
            color = SlicyColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
        )
    }
}

// --- the printers that are set up ---------------------------------------------------------------

@Composable
fun PrinterSettingsScreen(
    printerState: PrintersState,
    printers: PrinterRepository,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
    profileSwitch: @Composable () -> Unit = {},
) {
    LocalNetworkPermission(printers, prefs, wanted = true)
    val current = printerState.status.takeIf { printerState.isOnline }
    val activeModel = current?.model?.takeIf { it.known } ?: printerState.active?.resolvedModel

    SubScreen(
        title = stringResource(R.string.printer_settings),
        onBack = onBack,
        info = printerHelp(activeModel, current?.capabilities?.storage ?: StorageKind.UNKNOWN),
        infoTitle = stringResource(R.string.printer_help_title),
        actions = { IconAction(SlicyIcons.Add, stringResource(R.string.printer_add), onClick = { onOpen(Screen.PrinterForm(null)) }) },
    ) {
        if (!printerState.loaded) return@SubScreen
        val active = printerState.active
        if (active == null) {
            EmptyState(
                SlicyIcons.Printer,
                stringResource(R.string.printer_none),
                Modifier.fillMaxWidth(),
                info = stringResource(R.string.printer_none_info),
            ) {
                PillButton(stringResource(R.string.printer_add), onClick = { onOpen(Screen.PrinterForm(null)) }, icon = SlicyIcons.Add)
            }
        } else {
            // the printer in use and its connection
            Panel(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(active.title, style = MaterialTheme.typography.titleMedium, color = SlicyColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    LinkStatus(
                        printer = active,
                        printerState = printerState,
                        onReconnect = { printers.reconnect() },
                        onEdit = { onOpen(Screen.PrinterForm(active.id)) },
                        onAcceptCertificate = { printers.acceptCertificate(it) },
                    )
                }
            }
        }

        if (active != null) profileSwitch()
        if (printerState.printers.isNotEmpty()) {
            SectionTitle(stringResource(R.string.printer_saved))
            for (printer in printerState.printers) {
                val selected = printer.id == printerState.activeId
                val model = if (selected && activeModel != null) activeModel else printer.resolvedModel
                val shortName = if (model.known) model.shortName else modelName(printer.model)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = selected,
                            enabled = printerState.send?.inProgress != true,
                            role = Role.RadioButton,
                            onClick = { printers.setActive(printer.id) },
                        )
                        .heightIn(min = 60.dp)
                        .padding(start = 20.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(printer.title, style = MaterialTheme.typography.bodyLarge, color = SlicyColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(shortName.takeIf { it.isNotBlank() && it != printer.title && model.name != printer.title }, printer.ip).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = SlicyColors.TextSecondary,
                        )
                    }
                    IconAction(SlicyIcons.Edit, stringResource(R.string.printer_edit), onClick = { onOpen(Screen.PrinterForm(printer.id)) })
                }
                UnknownModel(printer.model)
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** The spools that the printer knows about. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrinterFilaments(status: PrinterStatus, modifier: Modifier = Modifier) {
    if (status.amsUnits.isEmpty() && status.externalSpools.isEmpty() && status.rackSpools.isEmpty()) return
    val dual = status.isDualNozzle
    Column(modifier) {
        SectionTitle(stringResource(R.string.printer_filaments))
        val groups = ArrayList<Pair<String, List<FilamentTray>>>()
        for (unit in status.amsUnits) {
            val nozzle = unit.nozzleId
            val name = amsName(unit.id, unit)
            val title = if (dual && nozzle != null) name + " · " + nozzleName(nozzleToSlicerExtruder(nozzle)) else name
            groups.add(title to unit.trays)
        }
        for (spool in status.externalSpools + status.rackSpools) groups.add(trayName(spool.amsId, 0, dual) to listOf(spool))
        for ((title, trays) in groups) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = SlicyColors.Text)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    for (tray in trays) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ColorDot(if (tray.loaded) Format.parseColor(tray.color) else 0x00000000, size = 16.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(trayContent(tray), style = MaterialTheme.typography.bodySmall, color = SlicyColors.TextSecondary)
                        }
                    }
                }
            }
        }
    }
}

// --- adding and changing a printer --------------------------------------------------------------

@Composable
fun PrinterFormScreen(existing: SavedPrinter?, printerState: PrintersState, printers: PrinterRepository, prefs: Prefs, onClose: () -> Unit) {
    // Not saved with the instance state: the access code does not belong into a system bundle.
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var ip by remember { mutableStateOf(existing?.ip.orEmpty()) }
    var serial by remember { mutableStateOf(existing?.serial.orEmpty()) }
    // A saved access code is never put on the screen, not even into the field: the field starts
    // empty, and as long as it stays empty, the saved code stays in use. The eye shows only what
    // was typed here.
    val savedCode = existing?.accessCode.orEmpty()
    var code by remember { mutableStateOf("") }
    var codeShown by remember { mutableStateOf(false) }
    // A discovery code belongs to one serial. Editing the serial must not keep the old model.
    var announcedModel by remember { mutableStateOf(existing?.model.orEmpty()) }
    var announcedSerial by remember { mutableStateOf(existing?.serial.orEmpty()) }
    fun modelCode(number: String) = announcedModel.takeIf { number.equals(announcedSerial, ignoreCase = true) }.orEmpty()
    val model = modelCode(serial)
    val selectedModel = printerModel(model, existing?.product?.takeIf { existing.serial == serial }.orEmpty(), serial)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Issue?>(null) }
    var question by remember { mutableStateOf<CertificateInfo?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    // the answers of the printer come from threads of the connection; the form takes them over on the main thread
    val scope = rememberMainScope()
    val resources = LocalResources.current

    LocalNetworkPermission(printers, prefs, wanted = true)
    if (existing == null) {
        DisposableEffect(Unit) {
            printers.startDiscovery()
            onDispose { printers.stopDiscovery() }
        }
    }

    /** The code to log in with: what was typed, or else the one that is saved. */
    fun accessCode(): String = code.trim().ifEmpty { savedCode }

    fun store(address: String, serialNumber: String, pinned: String?) {
        printers.save(
            SavedPrinter(
                id = existing?.id ?: printers.newPrinterId(),
                name = name.trim(),
                ip = address,
                serial = serialNumber,
                accessCode = accessCode(),
                model = modelCode(serialNumber),
                pinnedCertificate = pinned,
                product = existing?.product?.takeIf { existing.serial == serialNumber }.orEmpty(),
            ),
        )
        onClose()
    }

    /** Logs in once with what was entered; only a printer that answers is saved. */
    suspend fun login(address: String, serialNumber: String, pinned: String?) {
        when (val result = printers.test(PrinterEndpoint(address, serialNumber, accessCode(), pinned, model = modelCode(serialNumber)))) {
            LoginResult.Works -> store(address, serialNumber, pinned)
            is LoginResult.Failed -> error = linkProblemText(resources, result.problem, result.detail, address)
            // The access code fits, but the printer says nothing under this number: saved like
            // this, the printer's page would stay empty without a word about the reason.
            LoginResult.NoReport -> error = Issue(
                resources.getString(R.string.form_serial_no_report, serialNumber),
                resources.getString(R.string.form_serial_no_report_info),
            )
        }
    }

    fun check() {
        val address = ip.trim().replace(',', '.')
        val typedSerial = serial.trim().uppercase()
        when {
            !LanGuard.isIpLiteral(address) -> {
                error = Issue(resources.getString(R.string.form_ip_invalid))
                return
            }
            accessCode().isEmpty() -> {
                error = Issue(resources.getString(R.string.form_code_missing))
                return
            }
        }
        // only the name has changed: nothing to ask the printer
        if (existing != null && address == existing.ip && typedSerial == existing.serial.uppercase() && accessCode() == existing.accessCode) {
            store(existing.ip, existing.serial, existing.pinnedCertificate)
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                when (val probe = printers.probe(address)) {
                    is ProbeResult.Failed -> error = linkProblemText(resources, probe.problem, probe.detail, address)
                    is ProbeResult.Found -> {
                        val certified = probe.certificate.commonName.trim().uppercase()
                        val serialNumber = certified.ifEmpty { typedSerial }
                        when {
                            // The certificate is signed by Bambu Lab: it says which printer this is.
                            probe.trusted && certified.isNotEmpty() && typedSerial.isNotEmpty() && typedSerial != certified ->
                                error = linkProblemText(resources, LinkProblem.SERIAL_MISMATCH, certified, address)
                            probe.trusted && serialNumber.isEmpty() -> error = serialMissing(resources)
                            probe.trusted -> {
                                serial = serialNumber
                                login(address, serialNumber, null)
                            }
                            // Accepted before, for this printer.
                            existing?.pinnedCertificate.equals(probe.certificate.sha256, ignoreCase = true) && typedSerial.isNotEmpty() ->
                                login(address, typedSerial, probe.certificate.sha256)
                            else -> question = probe.certificate
                        }
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    SubScreen(
        title = stringResource(if (existing == null) R.string.printer_add else R.string.printer_edit),
        onBack = onClose,
        info = printerHelp(selectedModel),
        infoTitle = stringResource(R.string.printer_help_title),
    ) {
        if (existing == null) Discovery(printerState, enabled = !busy) { found ->
            ip = found.ip
            serial = found.serial
            announcedSerial = found.serial
            announcedModel = found.model
            if (name.isBlank()) name = found.name
            error = null
        }

        SectionTitle(stringResource(R.string.form_title))
        val fieldModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
        val fieldShape = RoundedCornerShape(14.dp)
        val ipLabel = stringResource(R.string.form_ip)
        OutlinedTextField(
            value = ip,
            onValueChange = { ip = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(15) },
            label = { Text(ipLabel) },
            trailingIcon = { InfoButton(ipLabel, stringResource(R.string.form_ip_info)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
            shape = fieldShape,
            modifier = fieldModifier,
        )
        val codeLabel = stringResource(R.string.form_code)
        val codeInfo = stringResource(R.string.form_code_info)
        val keepInfo = stringResource(R.string.form_code_keep_info)
        val codeSaved = stringResource(R.string.form_code_saved)
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter { c -> !c.isWhitespace() }.take(32) },
            label = { Text(codeLabel) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RevealToggle(codeShown, stringResource(R.string.form_code_show), onChange = { codeShown = it })
                    InfoButton(codeLabel, if (savedCode.isEmpty()) codeInfo else codeInfo + "\n\n" + keepInfo)
                }
            },
            // the state of the field while it is empty: a code is saved and stays in use
            supportingText = if (savedCode.isNotEmpty() && code.isEmpty()) ({ Text(codeSaved) }) else null,
            singleLine = true,
            enabled = !busy,
            // What is typed is not shown unasked; the eye shows it for comparing with the printer's screen.
            // The password keyboard keeps it out of the suggestions.
            visualTransformation = if (codeShown) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            shape = fieldShape,
            modifier = fieldModifier,
        )
        val serialLabel = stringResource(R.string.form_serial)
        OutlinedTextField(
            value = serial,
            onValueChange = { serial = it.filter { c -> c.isLetterOrDigit() }.take(32).uppercase() },
            label = { Text(serialLabel) },
            trailingIcon = { InfoButton(serialLabel, stringResource(R.string.form_serial_info)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
            ),
            shape = fieldShape,
            modifier = fieldModifier,
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            label = { Text(stringResource(R.string.form_name)) },
            singleLine = true,
            enabled = !busy,
            shape = fieldShape,
            modifier = fieldModifier,
        )

        if (selectedModel.known || model.isNotBlank()) {
            ValueRow(stringResource(R.string.printer_model_label), if (selectedModel.known) selectedModel.name else modelName(model))
            UnknownModel(model)
        }
        error?.let { StatusLine(it.line, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), StatusKind.ERROR, info = it.info) }

        Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(stringResource(R.string.form_save), onClick = { check() }, enabled = !busy)
            if (busy) {
                Spacer(Modifier.width(16.dp))
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.form_checking), style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            }
        }
        if (existing != null) {
            Hairline(Modifier.padding(vertical = 8.dp))
            PillButton(
                stringResource(R.string.printer_remove),
                onClick = { confirmDelete = true },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = PillStyle.DANGER,
                enabled = !busy,
                icon = SlicyIcons.Delete,
            )
        }
        Spacer(Modifier.height(32.dp))
    }

    question?.let { certificate ->
        val address = ip.trim().replace(',', '.')
        CertificateDialog(
            certificate = certificate,
            ip = address,
            changed = false,
            onDismiss = { question = null },
            onAccept = {
                question = null
                val serialNumber = serial.trim().uppercase().ifEmpty { certificate.commonName.trim().uppercase() }
                if (serialNumber.isEmpty()) {
                    error = serialMissing(resources)
                } else {
                    serial = serialNumber
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            login(address, serialNumber, certificate.sha256)
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )
    }
    if (confirmDelete && existing != null) {
        ConfirmDialog(
            title = stringResource(R.string.printer_remove),
            info = stringResource(R.string.printer_remove_info, existing.title),
            subject = existing.title,
            confirmLabel = stringResource(R.string.printer_remove),
            onDismiss = { confirmDelete = false },
            onConfirm = {
                printers.delete(existing.id)
                onClose()
            },
        )
    }
}

private fun serialMissing(resources: Resources): Issue =
    Issue(resources.getString(R.string.form_serial_missing), resources.getString(R.string.form_serial_missing_info))

/** The eye in a field that hides what is typed: a tap shows it, the next one hides it again. */
@Composable
private fun RevealToggle(shown: Boolean, label: String, onChange: (Boolean) -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .toggleable(value = shown, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(SlicyIcons.Eye, contentDescription = null, tint = if (shown) SlicyColors.Cyan else SlicyColors.TextSecondary, modifier = Modifier.size(22.dp))
    }
}

/** The printers that have announced themselves in the Wi-Fi network. */
@Composable
internal fun Discovery(printerState: PrintersState, enabled: Boolean = true, onPick: (DiscoveredPrinter) -> Unit) {
    val found = printerState.discovered
    SectionTitle(stringResource(R.string.discovery_title), info = if (found.isEmpty()) "" else stringResource(R.string.discovery_pick_info))
    val known = printerState.printers.map { it.serial.uppercase() }.toSet()
    for (printer in found) {
        val model = printerModel(printer.model, "", printer.serial)
        val details = listOfNotNull(
            if (model.known) model.shortName else modelName(printer.model).takeIf { it.isNotBlank() },
            printer.ip,
            if (printer.serial.uppercase() in known) stringResource(R.string.discovery_known) else null,
            if (printer.connectType == "cloud") stringResource(R.string.discovery_cloud) else null,
        )
        ValueRow(
            label = printer.name.ifBlank { printer.serial },
            value = details.joinToString(" · "),
            enabled = enabled,
            leading = { Icon(SlicyIcons.Printer, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(26.dp)) },
            onClick = { onPick(printer) },
        )
        UnknownModel(printer.model)
    }
    when {
        printerState.discoveryFailed -> StatusLine(
            stringResource(R.string.discovery_failed),
            Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            StatusKind.WARNING,
            info = stringResource(R.string.discovery_failed_info),
        )
        printerState.discovering || found.isEmpty() -> Row(
            Modifier
                .padding(start = 20.dp, end = 8.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (printerState.discovering) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
            }
            val searching = stringResource(R.string.discovery_searching)
            Text(searching, style = MaterialTheme.typography.bodyMedium, color = SlicyColors.TextSecondary)
            // what to do if nothing shows up is only of interest while nothing has
            if (found.isEmpty()) InfoButton(searching, stringResource(R.string.discovery_searching_info))
        }
    }
}
