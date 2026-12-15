package io.github.madtreasures.slicy.ui

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.ProbeResult
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.modelName
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.DiscoveredPrinter
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import io.github.madtreasures.slicy.printerlink.nozzleToSlicerExtruder
import kotlinx.coroutines.launch

/** Model code of the printer this app prepares prints for. */
const val SUPPORTED_MODEL = "O1D"

/** Reaching devices in the home network is a permission of its own from Android 17 on. */
private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
private const val FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION = 37

private fun localNetworkDenied(context: Context): Boolean =
    Build.VERSION.SDK_INT >= FIRST_SDK_WITH_LOCAL_NETWORK_PERMISSION &&
        ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED

/** What is wrong with the connection, in words. */
fun linkProblemText(resources: Resources, problem: LinkProblem, detail: String, ip: String): String = when (problem) {
    LinkProblem.UNREACHABLE -> resources.getString(R.string.link_unreachable, ip)
    LinkProblem.ACCESS_CODE -> resources.getString(R.string.link_access_code)
    LinkProblem.CERTIFICATE_UNKNOWN -> resources.getString(R.string.link_certificate_unknown)
    LinkProblem.CERTIFICATE_CHANGED -> resources.getString(R.string.link_certificate_changed)
    LinkProblem.SERIAL_MISMATCH -> resources.getString(R.string.link_serial_mismatch, detail.ifBlank { "?" })
    LinkProblem.NOT_LOCAL -> resources.getString(R.string.link_not_local)
    LinkProblem.CONNECTION_LOST -> resources.getString(R.string.link_connection_lost)
    LinkProblem.OTHER ->
        if (detail.isBlank()) resources.getString(R.string.link_failed) else resources.getString(R.string.link_failed_detail, detail)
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

/** "AMS A", "AMS HT A": the units are lettered in the order of their numbers. */
@Composable
fun amsName(amsId: Int): String =
    if (amsId >= 128) stringResource(R.string.tray_ams_ht, ('A' + (amsId - 128).coerceIn(0, 25)).toString())
    else stringResource(R.string.tray_ams, ('A' + amsId.coerceIn(0, 25)).toString())

/** Where a spool sits, e.g. "AMS A · slot 2". */
@Composable
fun trayName(amsId: Int, slotId: Int, dualNozzle: Boolean): String = when {
    amsId == EXTERNAL_SPOOL_LEFT -> stringResource(R.string.tray_external_left)
    amsId == EXTERNAL_SPOOL_RIGHT -> stringResource(if (dualNozzle) R.string.tray_external_right else R.string.tray_external)
    amsId >= 128 -> amsName(amsId)
    else -> stringResource(R.string.tray_slot, amsName(amsId), slotId + 1)
}

/** What is in a slot, e.g. "PLA Basic". */
@Composable
fun trayContent(tray: FilamentTray): String = when {
    !tray.loaded -> stringResource(if (tray.isExternal) R.string.tray_unknown else R.string.tray_empty)
    tray.name.isNotBlank() -> tray.name
    else -> tray.type
}

// --- overview -----------------------------------------------------------------------------------

/** The printer form is open: for a new printer, or for one that exists. */
private class FormTarget(val existing: SavedPrinter?)

@Composable
fun PrinterScreen(printerState: PrintersState, printers: PrinterRepository, prefs: Prefs, onBack: () -> Unit) {
    var form by remember { mutableStateOf<FormTarget?>(null) }
    val context = LocalContext.current

    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) printers.reconnect()
    }
    LaunchedEffect(Unit) {
        if (localNetworkDenied(context) && !prefs.askedForLocalNetwork) {
            prefs.askedForLocalNetwork = true
            runCatching { askLocalNetwork.launch(LOCAL_NETWORK_PERMISSION) }
        }
    }

    val target = form
    if (target != null) {
        BackHandler { form = null }
        PrinterForm(target.existing, printerState, printers, onClose = { form = null })
        return
    }

    SubScreen(
        title = stringResource(R.string.printer_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = { form = FormTarget(null) }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.printer_add))
            }
        },
    ) {
        if (!printerState.loaded) return@SubScreen
        val active = printerState.active
        if (active == null) {
            Text(
                stringResource(R.string.printer_none),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            )
            Button(onClick = { form = FormTarget(null) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.printer_add))
            }
        } else {
            ActivePrinter(active, printerState, printers, onEdit = { form = FormTarget(active) })
        }

        if (printerState.printers.isNotEmpty()) {
            SectionTitle(stringResource(R.string.printer_saved))
            for (printer in printerState.printers) {
                val selected = printer.id == printerState.activeId
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = selected,
                            enabled = printerState.send?.inProgress != true,
                            role = Role.RadioButton,
                            onClick = { printers.setActive(printer.id) },
                        )
                        .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(printer.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(modelName(printer.model).takeIf { it != printer.title }, printer.ip).filter { !it.isNullOrBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { form = FormTarget(printer) }) {
                        Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.printer_edit))
                    }
                }
            }
        }

        SectionTitle(stringResource(R.string.printer_help_title))
        Text(
            stringResource(R.string.printer_help_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Text(
            stringResource(R.string.printer_help_privacy),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        )
    }
}

/** The printer in use: its connection and what it is doing. */
@Composable
private fun ActivePrinter(printer: SavedPrinter, printerState: PrintersState, printers: PrinterRepository, onEdit: () -> Unit) {
    val status = printerState.status
    val resources = LocalResources.current
    val context = LocalContext.current
    var confirmStop by remember { mutableStateOf(false) }
    var acceptCertificate by remember { mutableStateOf<CertificateInfo?>(null) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .padding(12.dp)
            .fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(printer.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            when (val link = printerState.link) {
                null, LinkState.Closed -> {
                    Text(stringResource(R.string.link_closed), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { printers.reconnect() }) { Text(stringResource(R.string.link_connect)) }
                }
                LinkState.Connecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.link_connecting), style = MaterialTheme.typography.bodyMedium)
                }
                is LinkState.Offline -> {
                    var text = linkProblemText(resources, link.problem, link.detail, printer.ip)
                    if (link.problem == LinkProblem.UNREACHABLE && localNetworkDenied(context)) {
                        text += "\n" + stringResource(R.string.link_permission)
                    }
                    if (link.retrying) text += "\n" + stringResource(R.string.link_retrying)
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val certificate = link.certificate
                        when {
                            certificate != null && (link.problem == LinkProblem.CERTIFICATE_UNKNOWN || link.problem == LinkProblem.CERTIFICATE_CHANGED) ->
                                TextButton(onClick = { acceptCertificate = certificate }) { Text(stringResource(R.string.certificate_show)) }
                            link.problem == LinkProblem.ACCESS_CODE || link.problem == LinkProblem.SERIAL_MISMATCH || link.problem == LinkProblem.NOT_LOCAL ->
                                TextButton(onClick = onEdit) { Text(stringResource(R.string.printer_edit)) }
                            else -> TextButton(onClick = { printers.reconnect() }) { Text(stringResource(R.string.link_retry)) }
                        }
                    }
                }
                LinkState.Online -> PrintProgress(
                    status = status,
                    onPause = { printers.pausePrint() },
                    onResume = { printers.resumePrint() },
                    onStop = { confirmStop = true },
                )
            }
        }
    }

    if (printerState.isOnline) {
        if (status.acceptsLanCommands == false) {
            Hint(stringResource(R.string.printer_not_developer_mode), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.ERROR)
        }
        when (status.storage) {
            StorageState.NONE -> Hint(stringResource(R.string.printer_no_storage), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.WARNING)
            StorageState.ABNORMAL, StorageState.READ_ONLY ->
                Hint(stringResource(R.string.printer_bad_storage), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), HintKind.WARNING)
            else -> {}
        }
        val messages = status.hms.map { it.text }.filter { it != PrinterStatus.HMS_COMMAND_NOT_SIGNED }
        if (messages.isNotEmpty() || status.printError != 0L) {
            val codes = messages + listOfNotNull(if (status.printError != 0L) errorCode(status.printError) else null)
            Hint(
                stringResource(R.string.printer_messages, codes.joinToString(", ")),
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                HintKind.WARNING,
            )
        }
        PrinterFilaments(status)
        val details = listOfNotNull(
            status.firmware.takeIf { it.isNotBlank() }?.let { stringResource(R.string.printer_firmware, it) },
            status.wifiSignal.takeIf { it.isNotBlank() }?.let { stringResource(R.string.printer_wifi, it) },
        )
        if (details.isNotEmpty()) {
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    if (confirmStop) {
        ConfirmDialog(
            title = stringResource(R.string.print_stop_title),
            text = stringResource(R.string.print_stop_text),
            confirmLabel = stringResource(R.string.print_stop),
            onDismiss = { confirmStop = false },
            onConfirm = { printers.stopPrint() },
        )
    }
    acceptCertificate?.let { certificate ->
        CertificateDialog(
            certificate = certificate,
            ip = printer.ip,
            changed = (printerState.link as? LinkState.Offline)?.problem == LinkProblem.CERTIFICATE_CHANGED,
            onDismiss = { acceptCertificate = null },
            onAccept = {
                acceptCertificate = null
                printers.acceptCertificate(certificate.sha256)
            },
        )
    }
}

/** "0500-4003": the way the printers and Bambu Lab's documentation write error codes. */
private fun errorCode(value: Long): String = "%08X".format(value and 0xFFFFFFFFL).chunked(4).joinToString("-")

@Composable
private fun PrintProgress(status: PrinterStatus, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    val state = status.gcodeState
    Text(printStateText(status), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    if (status.isPrinting) {
        val preparing = state == "PREPARE" || state == "SLICING"
        Spacer(Modifier.height(8.dp))
        if (preparing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { status.percent / 100f }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            val parts = listOfNotNull(
                "${status.percent} %",
                if (status.totalLayers > 0) stringResource(R.string.print_layer, status.layer, status.totalLayers) else null,
                if (status.remainingMinutes > 0) stringResource(R.string.print_remaining, Format.minutes(status.remainingMinutes)) else null,
            )
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
        if (status.jobName.isNotBlank()) {
            Text(
                status.jobName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val temperatures = ArrayList<String>()
    for (nozzle in status.nozzles) {
        val temperature = nozzle.temperature
        if (temperature != null) {
            val label = if (status.isDualNozzle) nozzleName(nozzleToSlicerExtruder(nozzle.id)) else stringResource(R.string.machine_nozzle)
            temperatures.add(stringResource(R.string.print_temperature, label, temperature))
        }
    }
    status.bedTemperature?.let { temperatures.add(stringResource(R.string.print_temperature, stringResource(R.string.print_bed), it)) }
    status.chamberTemperature?.let { temperatures.add(stringResource(R.string.print_temperature, stringResource(R.string.print_chamber), it)) }
    if (temperatures.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(temperatures.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (status.isPrinting) {
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state == "RUNNING") OutlinedButton(onClick = onPause) { Text(stringResource(R.string.print_pause)) }
            if (state == "PAUSE") Button(onClick = onResume) { Text(stringResource(R.string.print_resume)) }
            TextButton(onClick = onStop) { Text(stringResource(R.string.print_stop), color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** The spools that the printer knows about. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterFilaments(status: PrinterStatus) {
    if (status.amsUnits.isEmpty() && status.externalSpools.isEmpty()) return
    val dual = status.isDualNozzle
    SectionTitle(stringResource(R.string.printer_filaments))
    val groups = ArrayList<Pair<String, List<FilamentTray>>>()
    for (unit in status.amsUnits) {
        val nozzle = unit.nozzleId
        val title = if (dual && nozzle != null) amsName(unit.id) + " · " + nozzleName(nozzleToSlicerExtruder(nozzle)) else amsName(unit.id)
        groups.add(title to unit.trays)
    }
    for (spool in status.externalSpools) groups.add(trayName(spool.amsId, 0, dual) to listOf(spool))
    for ((title, trays) in groups) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                for (tray in trays) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(if (tray.loaded) Format.parseColor(tray.color) else 0x00000000, size = 16.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(trayContent(tray), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Shows a certificate that the app cannot check by itself, for the user to decide. */
@Composable
private fun CertificateDialog(certificate: CertificateInfo, ip: String, changed: Boolean, onDismiss: () -> Unit, onAccept: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (changed) R.string.certificate_changed_title else R.string.certificate_title)) },
        text = {
            Column {
                Text(
                    stringResource(if (changed) R.string.certificate_changed_text else R.string.certificate_text, ip),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                if (certificate.commonName.isNotBlank()) {
                    Text(stringResource(R.string.certificate_serial, certificate.commonName), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.certificate_fingerprint), style = MaterialTheme.typography.bodySmall)
                Text(
                    certificate.sha256.uppercase().chunked(4).joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text(stringResource(R.string.certificate_accept)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// --- adding and changing a printer --------------------------------------------------------------

@Composable
private fun PrinterForm(existing: SavedPrinter?, printerState: PrintersState, printers: PrinterRepository, onClose: () -> Unit) {
    // Not saved with the instance state: the access code does not belong into a system bundle.
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var ip by remember { mutableStateOf(existing?.ip.orEmpty()) }
    var serial by remember { mutableStateOf(existing?.serial.orEmpty()) }
    var code by remember { mutableStateOf(existing?.accessCode.orEmpty()) }
    var model by remember { mutableStateOf(existing?.model.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var question by remember { mutableStateOf<CertificateInfo?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current

    if (existing == null) {
        DisposableEffect(Unit) {
            printers.startDiscovery()
            onDispose { printers.stopDiscovery() }
        }
    }

    fun store(address: String, serialNumber: String, pinned: String?) {
        printers.save(
            SavedPrinter(
                id = existing?.id ?: printers.newPrinterId(),
                name = name.trim(),
                ip = address,
                serial = serialNumber,
                accessCode = code.trim(),
                model = model,
                pinnedCertificate = pinned,
                product = existing?.product?.takeIf { existing.serial == serialNumber }.orEmpty(),
            ),
        )
        onClose()
    }

    /** Logs in once with what was entered; only a printer that answers is saved. */
    suspend fun login(address: String, serialNumber: String, pinned: String?) {
        when (val result = printers.test(PrinterEndpoint(address, serialNumber, code.trim(), pinned))) {
            is LinkState.Online -> store(address, serialNumber, pinned)
            is LinkState.Offline -> error = linkProblemText(resources, result.problem, result.detail, address)
            else -> error = resources.getString(R.string.link_failed)
        }
    }

    fun check() {
        val address = ip.trim().replace(',', '.')
        val typedSerial = serial.trim().uppercase()
        when {
            !LanGuard.isIpLiteral(address) -> {
                error = resources.getString(R.string.form_ip_invalid)
                return
            }
            code.isBlank() -> {
                error = resources.getString(R.string.form_code_missing)
                return
            }
        }
        // only the name has changed: nothing to ask the printer
        if (existing != null && address == existing.ip && typedSerial == existing.serial.uppercase() && code.trim() == existing.accessCode) {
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
                                error = resources.getString(R.string.link_serial_mismatch, certified)
                            probe.trusted && serialNumber.isEmpty() -> error = resources.getString(R.string.form_serial_missing)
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

    SubScreen(title = stringResource(if (existing == null) R.string.printer_add else R.string.printer_edit), onBack = onClose) {
        if (existing == null) Discovery(printerState) { found ->
            ip = found.ip
            serial = found.serial
            model = found.model
            if (name.isBlank()) name = found.name
            error = null
        }

        SectionTitle(stringResource(R.string.form_title))
        val fieldModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
        OutlinedTextField(
            value = ip,
            onValueChange = { ip = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(15) },
            label = { Text(stringResource(R.string.form_ip)) },
            supportingText = { Text(stringResource(R.string.form_ip_hint)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
            modifier = fieldModifier,
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter { c -> !c.isWhitespace() }.take(32) },
            label = { Text(stringResource(R.string.form_code)) },
            supportingText = { Text(stringResource(R.string.form_code_hint)) },
            singleLine = true,
            enabled = !busy,
            // the password keyboard keeps the code out of the suggestions; it stays readable for comparing
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = fieldModifier,
        )
        OutlinedTextField(
            value = serial,
            onValueChange = { serial = it.filter { c -> c.isLetterOrDigit() }.take(32).uppercase() },
            label = { Text(stringResource(R.string.form_serial)) },
            supportingText = { Text(stringResource(R.string.form_serial_hint)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
            ),
            modifier = fieldModifier,
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            label = { Text(stringResource(R.string.form_name)) },
            singleLine = true,
            enabled = !busy,
            modifier = fieldModifier,
        )

        if (model.isNotEmpty() && model != SUPPORTED_MODEL) {
            Hint(
                stringResource(R.string.form_other_model, modelName(model)),
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                HintKind.WARNING,
            )
        }
        error?.let { Hint(it, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), HintKind.ERROR) }

        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { check() }, enabled = !busy) { Text(stringResource(R.string.form_save)) }
            if (busy) {
                Spacer(Modifier.width(16.dp))
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.form_checking), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (existing != null) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TextButton(onClick = { confirmDelete = true }, enabled = !busy, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.printer_remove), color = MaterialTheme.colorScheme.error)
            }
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
                    error = resources.getString(R.string.form_serial_missing)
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
            text = stringResource(R.string.printer_remove_text, existing.title),
            confirmLabel = stringResource(R.string.printer_remove),
            onDismiss = { confirmDelete = false },
            onConfirm = {
                printers.delete(existing.id)
                onClose()
            },
        )
    }
}

/** The printers that have announced themselves in the Wi-Fi network. */
@Composable
private fun Discovery(printerState: PrintersState, onPick: (DiscoveredPrinter) -> Unit) {
    SectionTitle(stringResource(R.string.discovery_title))
    val known = printerState.printers.map { it.serial.uppercase() }.toSet()
    for (found in printerState.discovered) {
        val details = listOfNotNull(
            modelName(found.model).takeIf { it.isNotBlank() },
            found.ip,
            if (found.serial.uppercase() in known) stringResource(R.string.discovery_known) else null,
            if (found.connectType == "cloud") stringResource(R.string.discovery_cloud) else null,
        )
        ValueRow(
            label = found.name.ifBlank { found.serial },
            value = details.joinToString(" · "),
            onClick = { onPick(found) },
        )
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (printerState.discovering) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            stringResource(
                when {
                    printerState.discoveryFailed -> R.string.discovery_failed
                    printerState.discovered.isEmpty() -> R.string.discovery_searching
                    else -> R.string.discovery_pick
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
