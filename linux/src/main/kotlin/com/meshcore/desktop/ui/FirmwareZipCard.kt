package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.FirmwareFlashController
import com.meshcore.desktop.session.FirmwareZipInspector
import com.meshcore.desktop.session.FirmwareZipInspector.HwCheck
import com.meshcore.desktop.session.FirmwareZipInspector.Kind
import com.meshcore.desktop.session.NordicSerialDfu
import com.meshcore.desktop.session.Uf2Flasher
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.components.BrailleSpinner
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * „nRF52-DFU-ZIP nativ über USB flashen“: Paket prüfen ([FirmwareZipInspector]) und rein in Kotlin per Nordic Serial DFU
 * über jSerialComm übertragen ([NordicSerialDfu]) – ohne externe Programme.
 * [boardMcu]: MCU des verbundenen Boards (BoardDatabase); [onHold]: Screen offen halten, solange ein Paket gewählt ist/läuft.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirmwareZipCard(app: AppController, window: Frame?, boardMcu: String?, onHold: (Boolean) -> Unit) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()

    var insp by remember { mutableStateOf<FirmwareZipInspector.Inspection?>(null) }
    var ports by remember { mutableStateOf<List<String>>(emptyList()) }
    var port by remember { mutableStateOf<String?>(null) }
    val fs by app.flash.state.collectAsState()
    val running = fs.running == FirmwareFlashController.Kind.DFU
    val busyElsewhere = fs.running != null && !running
    val msg = fs.dfuResult
    val log = fs.log
    var inspecting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var portTick by remember { mutableStateOf(0) }

    LaunchedEffect(insp != null || running || msg != null) { onHold(insp != null || running || msg != null) }
    LaunchedEffect(portTick) {
        ports = withContext(Dispatchers.IO) { runCatching { app.session.listPorts(false).map { it.id } }.getOrDefault(emptyList()) }
        val current = s.portLabel?.takeIf { s.transport == TransportKind.USB_SERIAL }
        if (port == null || port !in ports) port = current?.takeIf { it in ports } ?: ports.firstOrNull() ?: current
    }
    val hw = insp?.let { FirmwareZipInspector.hardwareCheck(it, boardMcu) }

    fun pick() {
        val d = FileDialog(window, tr("nRF52-DFU-Paket wählen (.zip)"), FileDialog.LOAD)
        d.directory = Uf2Flasher.initialDirectory(app.settings.firmwareLastDir).absolutePath
        d.setFilenameFilter { _, n -> n.endsWith(".zip", true) }
        d.isVisible = true
        val f = d.file?.let { File(d.directory, it) } ?: return
        app.settings.firmwareLastDir = f.parentFile?.absolutePath
        app.flash.clearDfuResult()
        insp = null; inspecting = true
        // ZIP im Hintergrund prüfen – die Oberfläche bleibt bedienbar
        scope.launch {
            insp = withContext(Dispatchers.IO) { FirmwareZipInspector.inspect(f) }
            inspecting = false
            portTick++
        }
    }

    BauhausCard(title = tr("nRF52-DFU-ZIP nativ über USB flashen"), edge = bc.ochre) {
        HintText(tr("nRF52840-Repeater (z. B. Wio Tracker L1, ThinkNode M1, Heltec T114, RAK4631): Das DFU-Paket (manifest.json + .dat + .bin) wird direkt von meshchōsei über USB-Seriell an den Bootloader übertragen – ohne Zusatzprogramme."))
        Gap()
        OutlinedButton(onClick = { pick() }, enabled = !running && !inspecting, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) {
            Text(insp?.file?.name ?: tr("nRF52-DFU-Paket wählen (.zip)"))
        }
        if (inspecting) { Gap(4); Row(verticalAlignment = Alignment.CenterVertically) { BrailleSpinner(MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp); Spacer(Modifier.width(6.dp)); HintText(tr("Prüfe Datei…")) } }
        insp?.let { i ->
            Gap(8)
            StatusChip(tr(i.kind.label), if (i.kind == Kind.NRF52_DFU) bc.cobalt else bc.signalRed)
            Gap(6)
            i.firmwareName?.let { KeyValueRow(tr("Firmware"), it) }
            i.firmwareVersion?.let { KeyValueRow(tr("Version"), it) }
            i.nrf?.let { n ->
                KeyValueRow(tr("Image"), "${n.image} · ${n.binFile} (${n.binBytes / 1024} kB)", mono = true)
                if (n.softdeviceReq.isNotEmpty()) KeyValueRow("SoftDevice", n.softdeviceReq.joinToString(", ") { "0x%04X".format(it) }, mono = true)
                n.deviceType?.let { KeyValueRow(tr("Gerätetyp"), "0x%04X".format(it), mono = true) }
            }
            i.problems.forEach { Gap(4); HintText("✗ " + it.render(), bc.signalRed) }
            when (hw) {
                is HwCheck.Mismatch -> {
                    Gap(6)
                    Text("⚠ " + hw.message.render(), color = bc.signalRed, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().background(bc.signalRed.copy(alpha = 0.12f), BauhausCornerShape).padding(8.dp))
                }
                HwCheck.Match -> { Gap(4); HintText(tr("✓ Passt zum Board ({0}).", boardMcu ?: ""), bc.successGreen) }
                HwCheck.Unknown -> if (i.kind == Kind.NRF52_DFU) { Gap(4); HintText(tr("Board unbekannt – Architektur nicht prüfbar. Erst verbinden oder sicher sein, dass das Paket passt."), bc.ochre) }
                null -> Unit
            }
            if (i.kind == Kind.NRF52_DFU) {
                Gap(8)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("USB-Port"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { portTick++ }, enabled = !running) { Text(tr("Ports neu suchen")) }
                }
                if (busyElsewhere) HintText(tr("Ein anderer Flash-Vorgang läuft gerade."), bc.ochre)
                if (ports.isEmpty()) HintText(tr("Kein USB-Seriell-Port gefunden."), bc.signalRed)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ports.forEach { p -> SegmentButton(p, port == p, { if (!running) port = p }, Modifier) }
                }
                Gap(10)
                BusyButton(busy = running, onClick = { confirm = true }, containerColor = bc.signalRed, busyText = tr("Flashe…"),
                    enabled = fs.running == null && i.ok && port != null && hw !is HwCheck.Mismatch,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("DFU-Paket jetzt flashen"), fontWeight = FontWeight.Bold) }
            }
        }
        if (running || log.isNotEmpty()) {
            Gap(8)
            if (running) {
                LinearProgressIndicator(progress = { (fs.percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth(), color = bc.signalRed)
                Gap(6)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BrailleSpinner(bc.signalRed, fontSize = 13.sp); Spacer(Modifier.width(8.dp))
                    Text((fs.status?.render() ?: tr("Starte…")) + (fs.percent?.let { " · $it %" } ?: ""), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.flash.cancel() }) { Text(tr("Abbrechen"), color = bc.signalRed) }
                }
            }
            if (log.isNotEmpty()) {
                Gap(6)
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), BauhausCornerShape).padding(8.dp)) {
                        log.takeLast(12).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1) }
                    }
                }
            }
        }
        msg?.let { (m, err) -> Gap(8); HintText(m.render(), if (err) bc.signalRed else bc.successGreen) }
    }

    if (confirm) {
        val i = insp!!
        AlertDialog(
            onDismissRequest = { confirm = false }, shape = BauhausCornerShape,
            title = { Text(tr("DFU-Paket flashen?")) },
            text = { Text(tr("„{0}“ wird über {1} geflasht. Die Verbindung zum Repeater wird dafür getrennt; während des Vorgangs das Kabel nicht ziehen.", i.file.name, port ?: "") +
                if (hw == HwCheck.Unknown) "\n\n" + tr("Achtung: Das Board ist unbekannt – die Architektur konnte nicht geprüft werden.") else "") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val p0 = port ?: return@TextButton
                // Synchron festhalten, bevor der Repeater die USB-Seriell-Verbindung trennt
                app.otaHold.value = true
                app.flash.flashDfu(i.file, i.nrf!!, p0)
            }) { Text(tr("Flashen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("Abbrechen")) } }
        )
    }
}
