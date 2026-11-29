package com.meshcore.desktop.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.FirmwareFlashController
import com.meshcore.desktop.session.RepeaterAdminRules
import com.meshcore.desktop.session.Uf2Flasher
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.BoardDatabase
import com.meshcore.repeater.ui.components.BrailleSpinner
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * REPEATER → Firmware: nur nRF52-USB-Flash ohne externe Programme. Rechts oben UF2-Laufwerk, darunter nRF52-DFU-ZIP;
 * links Gerät und Hinweis. Die Vorgänge selbst laufen in [FirmwareFlashController] (App-Scope) – ein Seitenwechsel
 * bricht nichts ab; diese Ansicht beobachtet nur.
 */
@Composable
fun OtaScreen(app: AppController, window: Frame?) {
    val s by app.session.state.collectAsState()
    val auto by app.autoRead.state.collectAsState()
    val rebooting by app.otaRebooting.collectAsState()
    val fs by app.flash.state.collectAsState()
    val drive by app.flash.drive.collectAsState()
    val scanning by app.flash.scanning.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val board = BoardDatabase.match(auto.diagnostics["board"] ?: s.board)
    val nrf = board?.mcu?.contains("nRF52", true)
    val direct = s.role == DeviceRole.DIRECT_REPEATER
    val uf2Running = fs.running == FirmwareFlashController.Kind.UF2

    var file by remember { mutableStateOf<File?>(null) }
    var check by remember { mutableStateOf<RepeaterAdminRules.Uf2Check?>(null) }
    var checking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }   // "dfu" | "flash"
    var zipHold by remember { mutableStateOf(false) }
    // „In UF2-Bootloader starten“ mit gültiger Datei: sobald das Laufwerk (automatisch) eingehängt ist, direkt flashen
    var autoFlash by remember { mutableStateOf(false) }
    val autoMounted by app.flash.autoMounted.collectAsState()
    val fileOk = (check as? RepeaterAdminRules.Uf2Check.Ok)?.let { RepeaterAdminRules.familyMatches(it.info, board?.mcu) != false } == true
    LaunchedEffect(drive, autoFlash) {
        val f = file; val d = drive
        if (autoFlash && d != null && f != null && fileOk && fs.running == null) { autoFlash = false; app.otaHold.value = true; app.flash.flashUf2(f, d) }
    }
    LaunchedEffect(fs.waitingForDrive) { if (!fs.waitingForDrive && drive == null) autoFlash = false }

    // Wird gerade ein UF2-Bootloader erwartet? Dann alle 2 s suchen (sonst nur beim Öffnen und auf Knopfdruck).
    val expecting = fs.waitingForDrive || fs.running != null || rebooting != null || drive != null || !s.repeaterActive
    LaunchedEffect(Unit) { app.flash.rescan() }
    LaunchedEffect(expecting) { while (expecting) { delay(2000); if (!uf2Running) app.flash.rescan() } }

    // Repeater wieder normal verbunden → Bootloader-Übergang beendet
    LaunchedEffect(s.repeaterActive) { if (s.repeaterActive && rebooting != null && fs.running == null && !fs.waitingForDrive) app.otaRebooting.value = null }

    // Mit gültiger Datei/laufendem Update bleibt der Screen offen, auch wenn der Repeater die Verbindung trennt
    val holdNeeded = check is RepeaterAdminRules.Uf2Check.Ok || fs.running != null || fs.waitingForDrive || drive != null ||
        fs.uf2Result != null || rebooting != null || zipHold
    LaunchedEffect(holdNeeded) { app.otaHold.value = holdNeeded }
    // Beim Verlassen aufräumen – aber nie während eines laufenden Flashs (der läuft im App-Scope weiter)
    DisposableEffect(Unit) {
        onDispose {
            if (!app.flash.running.value) { app.otaHold.value = false; app.otaRebooting.value = null }
        }
    }

    fun pick() {
        val d = FileDialog(window, tr("Firmware wählen (.uf2)"), FileDialog.LOAD)
        d.directory = Uf2Flasher.initialDirectory(app.settings.firmwareLastDir).absolutePath
        d.setFilenameFilter { _, n -> n.endsWith(".uf2", true) }
        d.isVisible = true
        val f = d.file?.let { File(d.directory, it) } ?: return
        app.settings.firmwareLastDir = f.parentFile?.absolutePath
        file = f; check = null; checking = true; app.flash.clearUf2Result()
        // Datei im Hintergrund prüfen – die Oberfläche bleibt bedienbar
        scope.launch {
            check = withContext(Dispatchers.IO) {
                runCatching { RepeaterAdminRules.checkUf2(f.readBytes()) }.getOrElse { RepeaterAdminRules.Uf2Check.Bad(it.message ?: "Lesefehler") }
            }
            checking = false
        }
    }

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Gerät"), edge = bc.successGreen) {
                KeyValueRow(tr("Repeater"), s.repeaterName)
                KeyValueRow(tr("Board"), board?.displayName ?: (auto.diagnostics["board"] ?: s.board).ifBlank { null })
                KeyValueRow(tr("Chip-Architektur"), board?.mcu?.takeIf { it != "—" }?.let { mcu ->
                    when { mcu.contains("nRF52", true) -> "nRF52 ($mcu)"; mcu.contains("ESP32", true) -> "ESP32 ($mcu)"; else -> mcu }
                } ?: tr("unbekannt"))
                KeyValueRow(tr("Firmware"), auto.diagnostics["ver"] ?: s.firmware.ifBlank { null })
                auto.diagnostics["get bootloader.ver"]?.let { KeyValueRow(tr("Bootloader"), it) }
                KeyValueRow(tr("Verbindung"), if (direct) tr("USB direkt") else if (s.repeaterActive) tr("Remote über Companion") else tr("getrennt"))
            }
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("Vor einem Update ein Backup erstellen (Menü „Backup“). Während des Flashens das USB-Kabel nicht trennen. Bricht ein Update ab, bleibt der Bootloader erhalten – einfach erneut aufspielen."))
            }
            rebooting?.let { text ->
                BauhausCard(title = tr("Neustart"), edge = bc.ochre) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrailleSpinner(bc.ochre, fontSize = 14.sp); Spacer(Modifier.width(8.dp)); Text(text.render(), fontSize = 13.sp)
                    }
                }
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            // Karte 1: UF2-Laufwerk, Karte 2: nRF52-DFU-ZIP nativ (Nordic Serial DFU) – keine externen Programme
            BauhausCard(title = tr("Firmware-UF2 über USB flashen"), edge = bc.signalRed) {
                HintText(tr("nRF52-Repeater mit UF2-Bootloader: Der Repeater meldet sich als USB-Laufwerk, die .uf2-Datei wird darauf kopiert. Danach startet er mit der neuen Firmware neu; Einstellungen bleiben erhalten."))
                if (nrf == false) { Gap(6); HintText(tr("Dieses Board ist kein nRF52 – UF2 wird nicht unterstützt."), bc.signalRed) }
                Gap()

                // ---- 1. UF2-Laufwerk
                val d = drive
                if (d != null) {
                    StatusChip(tr("UF2-Laufwerk erkannt"), bc.successGreen)
                    Gap(6)
                    KeyValueRow(tr("Laufwerk"), d.root.absolutePath, mono = true)
                    if (autoMounted == d.root.path) HintText(tr("Von meshchōsei automatisch eingehängt (udisksctl)."), bc.successGreen)
                    d.model?.let { KeyValueRow("Model", it) }
                    d.boardId?.let { KeyValueRow("Board-ID", it, mono = true) }
                    d.bootloader?.let { KeyValueRow(tr("Bootloader"), it) }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (scanning || expecting) { BrailleSpinner(MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp); Spacer(Modifier.width(8.dp)) }
                        Text(if (expecting) tr("Warte auf UF2-Laufwerk…") else tr("Kein UF2-Laufwerk erkannt."), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { app.flash.rescan() } }, enabled = !scanning) { Text(tr("Erneut suchen")) }
                    }
                    if (s.repeaterActive && direct) {
                        Gap(6)
                        BusyButton(busy = fs.waitingForDrive, onClick = { confirm = "dfu" }, containerColor = bc.signalRed, busyText = tr("Warte auf Laufwerk…"),
                            enabled = fs.running == null && !fs.waitingForDrive && nrf != false, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) {
                            Text(if (fileOk) tr("In UF2-Bootloader starten & flashen") else tr("In UF2-Bootloader starten"), fontWeight = FontWeight.Bold)
                        }
                    }
                    Gap(6)
                    HintText(tr("Bootloader per Hand: Reset-Taste des Repeaters zweimal schnell drücken. meshchōsei hängt das Laufwerk automatisch ein, es erscheint dann hier."))
                }
                Gap()

                // ---- 2. Datei
                OutlinedButton(onClick = { pick() }, enabled = !uf2Running && !checking, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) {
                    Text(file?.name ?: tr("1. Firmware-Datei wählen (.uf2)"))
                }
                if (checking) { Gap(4); Row(verticalAlignment = Alignment.CenterVertically) { BrailleSpinner(MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp); Spacer(Modifier.width(6.dp)); HintText(tr("Prüfe Datei…")) } }
                when (val c = check) {
                    is RepeaterAdminRules.Uf2Check.Ok -> {
                        Gap(4)
                        val match = RepeaterAdminRules.familyMatches(c.info, board?.mcu)
                        HintText(tr("{0} Blöcke · {1} kB · {2}", c.info.blocks, c.info.payloadBytes / 1024, c.info.familyName ?: tr("Familie unbekannt")),
                            if (match == false) bc.signalRed else bc.successGreen)
                        if (match == false) HintText(tr("Die Datei passt nicht zum Chip des Repeaters ({0}).", board?.mcu ?: "?"), bc.signalRed)
                    }
                    is RepeaterAdminRules.Uf2Check.Bad -> { Gap(4); HintText(tr(c.reason), bc.signalRed) }
                    null -> Unit
                }
                Gap(10)

                // ---- 3. Flashen
                BusyButton(busy = uf2Running, onClick = { confirm = "flash" }, containerColor = bc.signalRed, busyText = tr("Flashe…"),
                    enabled = drive != null && fileOk && fs.running == null && !fs.waitingForDrive, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) {
                    Text(tr("Firmware jetzt flashen"), fontWeight = FontWeight.Bold)
                }
                if (uf2Running) {
                    val p = fs.uf2Progress
                    Gap(8)
                    val frac = (p as? Uf2Flasher.Progress.Copying)?.let { it.percent / 100f } ?: if (p == null) 0f else 1f
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = bc.signalRed)
                    Gap(6)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrailleSpinner(bc.signalRed, fontSize = 13.sp); Spacer(Modifier.width(8.dp))
                        Text(when (p) {
                            is Uf2Flasher.Progress.Copying -> tr("Kopiere… {0} % ({1} / {2} kB)", p.percent, p.written / 1024, p.total / 1024)
                            Uf2Flasher.Progress.Syncing -> tr("Schreibe Puffer auf das Laufwerk (sync)…")
                            Uf2Flasher.Progress.WaitingForReboot -> tr("Warte, bis sich das Laufwerk abmeldet und der Repeater neu startet…")
                            null -> tr("Starte…")
                        }, fontSize = 13.sp)
                    }
                }
                fs.uf2Result?.let { (m, err) -> Gap(8); HintText(m.render(), if (err) bc.signalRed else bc.successGreen) }
            }
            FirmwareZipCard(app, window, board?.mcu) { zipHold = it }
        }
    }

    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null }, shape = BauhausCornerShape,
            title = { Text(if (which == "dfu") tr("In UF2-Bootloader starten?") else tr("Firmware jetzt flashen?")) },
            text = { Text(if (which == "dfu") tr("„{0}“ startet im UF2-Bootloader neu und ist bis zum Aufspielen nicht erreichbar.", s.repeaterName) +
                    (if (fileOk && file != null) "\n\n" + tr("Sobald das Laufwerk eingehängt ist, wird „{0}“ automatisch aufgespielt.", file!!.name) else "")
                else tr("„{0}“ wird auf das Laufwerk {1} kopiert. Der Repeater startet danach neu.", file?.name ?: "", drive?.root?.absolutePath ?: "")) },
            confirmButton = { TextButton(onClick = {
                confirm = null
                // Synchron festhalten, bevor der Repeater die USB-Seriell-Verbindung trennt – kein Rücksprung auf „Verbindung“
                app.otaHold.value = true
                if (which == "dfu") { autoFlash = fileOk; app.flash.startUf2Bootloader() }
                else { val f = file; val d = drive; if (f != null && d != null) app.flash.flashUf2(f, d) }
            }) { Text(tr("Ausführen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Abbrechen")) } }
        )
    }
}

/** Fenster schließen, während ein Firmware-Flash läuft: deutliche Rückfrage (Abbruch kann ein halb geflashtes Board hinterlassen). */
@Composable
fun FlashCloseDialog(onQuit: () -> Unit, onStay: () -> Unit, stillRunning: StateFlow<Boolean>) {
    val running by stillRunning.collectAsState()
    val bc = LocalBauhausColors.current
    // Ist der Flash inzwischen fertig, braucht es keine Warnung mehr
    LaunchedEffect(running) { if (!running) onStay() }
    AlertDialog(
        onDismissRequest = onStay, shape = BauhausCornerShape,
        title = { Text(tr("Firmware wird gerade geflasht")) },
        text = { Text(tr("Wird meshchōsei jetzt beendet, bricht der Flash ab. Der Bootloader bleibt erhalten, die Firmware muss danach aber erneut aufgespielt werden. Trotzdem beenden?")) },
        confirmButton = { TextButton(onClick = onQuit) { Text(tr("Abbrechen und beenden"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onStay) { Text(tr("Weiter flashen")) } }
    )
}
