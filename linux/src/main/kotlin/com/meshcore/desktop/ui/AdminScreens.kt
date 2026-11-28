package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.AppVersion
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.NearbyFilter
import com.meshcore.desktop.session.NearbyRepeaters
import com.meshcore.desktop.session.RepeaterAdminRules
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.BoardDatabase
import com.meshcore.repeater.model.DfuScanRules
import com.meshcore.repeater.model.LiveRepeater
import com.meshcore.repeater.model.LiveScanRules
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.MeshchoseiColors
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

const val REPO_URL = "https://github.com/meshchosei/meshchosei"

/** Link im Standardbrowser öffnen (AWT-Desktop, sonst `xdg-open`). */
fun openUrl(url: String) {
    val ok = runCatching {
        if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
            java.awt.Desktop.getDesktop().browse(java.net.URI(url)); true
        } else false
    }.getOrDefault(false)
    if (!ok) runCatching { ProcessBuilder("xdg-open", url).start() }
}

// ============================================================================ Über & Lizenz (Basis)

@Composable
fun AboutScreen(app: AppController) {
    val bc = LocalBauhausColors.current
    var showDisclaimer by remember { mutableStateOf(false) }
    var reportMsg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var report by remember { mutableStateOf<String?>(null) }   // gesammelter Bericht → Bestätigungsdialog
    var reportCopied by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxSize().padding(bottom = 22.dp), horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            // Nur das meshchōsei-Markenzeichen: ō mit drei Bauhaus-Blitzen, Schriftzug und Version – zentriert
            Column(Modifier.fillMaxWidth().background(MeshchoseiColors.Carbon, BauhausCornerShape).padding(bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                com.meshcore.repeater.ui.components.MeshchoseiLogo(emblemSize = 96.dp, fontSize = 20.sp)
                Text("v${AppVersion.NAME}", fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MeshchoseiColors.Paper.copy(alpha = 0.7f))
            }
            BauhausCard(title = tr("meshchōsei für Linux"), edge = bc.ochre) {
                KeyValueRow(tr("Version"), "${AppVersion.NAME} (Linux-Desktop)")
                KeyValueRow("Java", System.getProperty("java.version"))
                Gap(8)
                HintText(tr("Konfigurator für MeshCore- und ZephCore-Repeater: direkt per USB oder als Remote-Admin über LoRa (USB / Bluetooth LE). Mit lokaler KI-Brücke (MCP) und Schreibschutz."))
                Gap(10)
                OutlinedButton(onClick = { showDisclaimer = true }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) { Text(tr("Haftungsausschluss"), maxLines = 1) }
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Lizenz"), edge = bc.cobalt) {
                Text("GPL-3.0", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Gap(6)
                HintText(tr("Freie, quelloffene Software unter der GNU GPLv3: Jeder darf sie nutzen, untersuchen, verändern und weitergeben – zu den Bedingungen der GPLv3. Ohne jede Gewähr („wie besehen“)."))
                Gap(8)
                HintText(tr("Keine Gewähr – Änderungen an Funkparametern nur im Rahmen der geltenden Vorschriften."), bc.ochre)
            }
            BauhausCard(title = tr("Quellcode"), edge = bc.cobalt) {
                Text(REPO_URL, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = bc.cobalt,
                    modifier = Modifier.clickable { openUrl(REPO_URL) }.padding(vertical = 4.dp))
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openUrl(REPO_URL) }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("GitHub öffnen"), maxLines = 1) }
                    // Erst Bericht sammeln + in die Zwischenablage, dann Dialog – GitHub öffnet erst nach Bestätigung
                    OutlinedButton(onClick = {
                        reportMsg = null
                        runCatching {
                            val text = app.buildDebugReport()
                            // Zwischenablage kann fehlen (z. B. ohne Display) – der Dialog kommt trotzdem, mit Vorschau zum Kopieren
                            reportCopied = runCatching { copyToClipboard(text) }.isSuccess
                            report = text
                        }.onFailure { reportMsg = tr("Debug-Bericht fehlgeschlagen: {0}", it.message ?: it.javaClass.simpleName) to true }
                    }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Fehler melden"), maxLines = 1) }
                }
                reportMsg?.let { (m, err) -> Gap(8); HintText(m, if (err) bc.signalRed else bc.successGreen) }
                Gap(6)
                HintText(tr("Beim Klick auf „Fehler melden“ wird zuerst ein anonymisierter Debug-Bericht gesammelt (ohne Passwörter, Schlüssel, Token, Namen und Standort) und in die Zwischenablage kopiert. GitHub öffnet sich erst nach deiner Bestätigung; gesendet wird nichts automatisch."))
            }
            BauhausCard(title = tr("Open-Source-Komponenten")) {
                HintText("• Compose Multiplatform (Apache 2.0)\n• jSerialComm (Apache 2.0 / LGPL 3.0)\n• dbus-java (MIT)\n• kotlinx.coroutines (Apache 2.0)")
            }
        }
    }
    // Copyleft ganz unten rechts in der äußeren Ecke
    Text(com.meshcore.repeater.ui.components.MESHCHOSEI_SIGNATURE, modifier = Modifier.align(Alignment.BottomEnd),
        fontSize = 12.sp, letterSpacing = 2.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (showDisclaimer) com.meshcore.repeater.ui.components.DisclaimerDialog(isInitialAcceptance = false, onDismiss = { showDisclaimer = false })
    report?.let { text ->
        DebugReportDialog(text, copied = reportCopied,
            onCopyAgain = { runCatching { copyToClipboard(text) }.isSuccess },
            onOpenGitHub = { report = null; openUrl(com.meshcore.desktop.session.DesktopDebugReport.ISSUES_URL)
                reportMsg = tr("Debug-Bericht in die Zwischenablage kopiert – einfach im GitHub-Issue einfügen.") to false },
            onDismiss = { report = null })
    }
}

fun copyToClipboard(text: String) =
    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)

/** Ruhiger Bauhaus-Dialog: Bericht ist kopiert, kompakte Vorschau, erst dann „GitHub Issues öffnen“. */
@Composable
fun DebugReportDialog(text: String, copied: Boolean = true, onCopyAgain: () -> Boolean, onOpenGitHub: () -> Unit, onDismiss: () -> Unit) {
    val bc = LocalBauhausColors.current
    var copiedAgain by remember { mutableStateOf<Boolean?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss, shape = BauhausCornerShape, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(if (copied) tr("Debug-Bericht kopiert") else tr("Debug-Bericht erstellt"), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.width(620.dp)) {
                if (copied) Text(tr("Der anonymisierte Debug-Bericht wurde in die Zwischenablage kopiert. Bitte füge ihn im nächsten Schritt auf GitHub einfach mit Strg + V ein."), fontSize = 14.sp)
                else Text(tr("Die Zwischenablage ist nicht verfügbar. Bitte den Bericht in der Vorschau markieren (Strg + A, Strg + C) und auf GitHub einfügen."), fontSize = 14.sp, color = bc.ochre)
                Gap(10)
                Text(tr("Vorschau"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(4)
                ScrollColumn(Modifier.fillMaxWidth().height(260.dp).background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape)
                    .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(10.dp)) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
                Gap(6)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { copiedAgain = onCopyAgain() }) { Text(if (copied) tr("Erneut kopieren") else tr("Kopieren")) }
                    when (copiedAgain) { true -> HintText(tr("Kopiert."), bc.successGreen); false -> HintText(tr("Kopieren fehlgeschlagen."), bc.signalRed); null -> Unit }
                }
            }
        },
        confirmButton = {
            BusyButton(busy = false, onClick = onOpenGitHub, containerColor = bc.signalRed, modifier = Modifier.height(CONTROL_HEIGHT)) {
                Text(tr("GitHub Issues öffnen"), fontWeight = FontWeight.Bold, maxLines = 1)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } }
    )
}

/**
 * Haftungsausschluss beim ersten Start (Android-Dialog, gemeinsamer Code): erscheint bei jedem Start, bis er bestätigt
 * ist ([com.meshcore.desktop.settings.DesktopSettings.disclaimerAccepted]); „Abbrechen“ beendet die App.
 */
@Composable
fun FirstStartDisclaimer(settings: com.meshcore.desktop.settings.DesktopSettings, onQuit: () -> Unit) {
    var accepted by remember { mutableStateOf(settings.disclaimerAccepted) }
    if (!accepted) com.meshcore.repeater.ui.components.DisclaimerDialog(
        isInitialAcceptance = true,
        onAccept = { settings.disclaimerAccepted = true; accepted = true },
        onDismiss = onQuit
    )
}

// ============================================================================ Repeater in der Nähe (Companion)

/**
 * Live gehörte Repeater als Zweizeiler. Einfachklick = auswählen ([onPick] mit `false`), Doppelklick = auswählen und
 * sofort einloggen ([onPick] mit `true`). Unbekannte Repeater legt die Auswahl im Companion an (selectLiveRepeater).
 */
@Composable
fun NearbyRepeatersCard(app: AppController, modifier: Modifier = Modifier, filter: String = "", onPick: (doubleClick: Boolean) -> Unit = {}) {
    val s by app.session.state.collectAsState()
    val liveAll by app.session.liveScan.collectAsState()
    val live = liveAll.copy(results = liveAll.results.filter { r ->
        NearbyFilter.matches(filter, LiveScanRules.displayName(r, LiveScanRules.findKnown(r, s.contacts)), r.pubKeyHex) })
    val bc = LocalBauhausColors.current
    // Alter („vor 5 s“) laufend aktualisieren
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    BauhausCard(modifier, title = tr("Repeater in der Nähe ({0})", live.results.size), edge = bc.cobalt, trailing = {
        if (live.results.isNotEmpty()) TextButton(onClick = { app.session.clearLiveScan() }) { Text(tr("Leeren")) }
        BusyButton(busy = live.scanning, onClick = { app.session.startLiveScan() }, containerColor = bc.cobalt, busyText = tr("Suche…"),
            enabled = s.companionActive) { Text(tr("Suchen")) }
    }) {
        HintText(tr("Direkt (0 Hops) gehörte Repeater: Antworten auf „Suchen“ und Zero-Hop-Adverts in Echtzeit. SNR/RSSI = Empfang am Companion, ⇄ = wie der Repeater uns hört."))
        Gap(6)
        if (live.results.isEmpty()) { EmptyBox(if (live.scanning) tr("Suche läuft…") else tr("Noch kein Repeater gehört – „Suchen“ drücken oder auf Adverts warten.")) }
        var selected by remember { mutableStateOf(-1) }
        fun pick(r: LiveRepeater, dbl: Boolean) { if (s.companionActive) { app.session.selectLiveRepeater(r); onPick(dbl) } }
        KeyboardList(live.results, selected, key = { it.pubKeyHex }, onSelect = { selected = it },
            onEnter = { i -> live.results.getOrNull(i)?.let { pick(it, false) } }, modifier = Modifier.fillMaxWidth().weight(1f)) { r, sel, select ->
            NearbyRow(r, LiveScanRules.displayName(r, LiveScanRules.findKnown(r, s.contacts)), now, sel,
                isTarget = LiveScanRules.sameKey(s.target?.pubKeyHex, r.pubKeyHex),
                onClick = { select(); pick(r, false) }, onDoubleClick = { select(); pick(r, true) })
        }
    }
}

/** Einzeiliger Wert ohne Umbruch (nie wieder senkrecht umbrechende Wörter). */
@Composable
private fun OneLine(text: String, color: Color = MaterialTheme.colorScheme.onSurface, size: Int = 12, bold: Boolean = false, mono: Boolean = false) =
    Text(text, color = color, fontSize = size.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
        fontWeight = if (bold) FontWeight.Bold else null, fontFamily = if (mono) FontFamily.Monospace else null)

/**
 * Zweizeiler: oben der volle Name (fett, einzeilig), unten links `Key · vor X s`, rechts SNR, RSSI und ⇄.
 * Kein Knopf, kein Abzeichen – der gewählte Repeater ist dezent farbig hinterlegt und umrandet.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun NearbyRow(r: LiveRepeater, name: String, nowMs: Long, sel: Boolean, isTarget: Boolean, onClick: () -> Unit, onDoubleClick: () -> Unit) {
    val bc = LocalBauhausColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)
        .background(when { isTarget -> bc.cobalt.copy(alpha = 0.16f); sel -> bc.cobalt.copy(alpha = 0.07f); else -> Color.Transparent }, BauhausCornerShape)
        .border(1.dp, if (isTarget) bc.cobalt.copy(alpha = 0.7f) else Color.Transparent, BauhausCornerShape)
        .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick)
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${r.pubKeyHex.take(12)} · ${formatAgo(NearbyRepeaters.ageSecs(r, nowMs))}", fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneLine("SNR %+.1f dB".format(java.util.Locale.US, r.snr), snrColorOf(r.snr.toDouble()))
                OneLine("RSSI ${r.rssi} dBm")
                OneLine(if (r.remoteSnr.isNaN()) "⇄ —" else "⇄ %+.1f dB".format(java.util.Locale.US, r.remoteSnr), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun snrColorOf(snr: Double): Color = when {
    snr >= 5 -> LocalBauhausColors.current.successGreen
    snr >= -5 -> LocalBauhausColors.current.ochre
    else -> LocalBauhausColors.current.signalRed
}

// ============================================================================ Uhrzeit (Repeater)

private val CLOCK_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC)

/**
 * Knöpfe im Uhrzeit-Screen: Spinner nur am ausgelösten Knopf; „Jetzt synchronisieren“ nur mit aktivem Repeater und
 * solange weder gelesen noch synchronisiert wird (sonst ausgegraut). „Lesen“ ist während der Synchronisation gesperrt.
 */
data class ClockButtons(val readBusy: Boolean, val readEnabled: Boolean, val syncBusy: Boolean, val syncEnabled: Boolean) {
    companion object {
        fun of(repeaterActive: Boolean, reading: Boolean, syncing: Boolean) = ClockButtons(
            readBusy = reading, readEnabled = repeaterActive && !syncing,
            syncBusy = syncing, syncEnabled = repeaterActive && !reading && !syncing
        )
    }
}

@Composable
fun RepeaterClockScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    // Getrennte Arbeitszustände: nur der ausgelöste Knopf zeigt den Spinner, der andere ist solange gesperrt
    var reading by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    val buttons = ClockButtons.of(s.repeaterActive, reading, syncing)
    var reply by remember { mutableStateOf<String?>(null) }
    var repeaterSecs by remember { mutableStateOf<Long?>(null) }
    var readAt by remember { mutableStateOf(0L) }
    var now by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() / 1000 } }

    fun read() { if (reading) return; reading = true; scope.launch {
        try {
            val r = app.session.runCli("clock")
            repeaterSecs = RepeaterAdminRules.parseClock(r.reply); readAt = System.currentTimeMillis() / 1000
            if (repeaterSecs == null) reply = r.reply ?: r.error
        } finally { reading = false }
    } }
    LaunchedEffect(s.repeaterName) { if (s.repeaterActive) read() }

    // Repeater-Uhr läuft seit dem Lesen weiter
    val repNow = repeaterSecs?.let { it + (now - readAt) }
    val skew = RepeaterAdminRules.clockSkew(repeaterSecs, readAt)
    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Uhrzeit von {0}", s.repeaterName), edge = bc.successGreen, trailing = {
                BusyButton(busy = buttons.readBusy, onClick = { read() }, containerColor = bc.cobalt, busyText = tr("Lese…"),
                    enabled = buttons.readEnabled, modifier = Modifier.testTag("clock-read")) { Text(tr("Lesen")) }
            }) {
                KeyValueRow(tr("Repeater"), repNow?.let { CLOCK_FMT.format(Instant.ofEpochSecond(it)) })
                KeyValueRow(tr("Dieser PC"), CLOCK_FMT.format(Instant.ofEpochSecond(now)))
                KeyValueRow(tr("Abweichung"), skew?.let { if (RepeaterAdminRules.inSync(it)) tr("synchron (±1 min)") else tr("{0} min", it / 60) })
                if (skew != null && skew > 90) { Gap(6); HintText(tr("Die Repeater-Uhr geht vor. Die Firmware stellt die Uhr nur vorwärts – zurückstellen geht nur über einen Neustart (Uhr beginnt dann bei 1970) und anschließendes Stellen."), bc.ochre) }
            }
            BauhausCard(title = tr("Uhrzeit vom PC synchronisieren"), edge = bc.signalRed) {
                HintText(tr("Sendet „time <Unix-Zeit>“ mit der Uhrzeit dieses PCs (funktioniert per USB und über LoRa). Wichtig für Adverts, Logins und Statistiken."))
                Gap()
                BusyButton(busy = buttons.syncBusy, onClick = {
                    syncing = true; reply = null
                    scope.launch {
                        val r = try { app.session.syncRepeaterClock() } finally { syncing = false }
                        reply = when {
                            RepeaterAdminRules.backwardsRefused(r.reply) -> tr("Abgelehnt: Die Repeater-Uhr geht bereits vor (Firmware stellt nur vorwärts).")
                            else -> r.reply ?: r.error
                        }
                        if (r.ok) read()
                    }
                }, containerColor = bc.signalRed, busyText = tr("Sende…"), enabled = buttons.syncEnabled,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT).testTag("clock-sync")) { Text(tr("Jetzt synchronisieren"), fontWeight = FontWeight.Bold) }
                reply?.let { Gap(8); HintText(tr("Antwort: {0}", it)) }
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("„clock“ liefert die Repeater-Zeit minutengenau; Abweichungen unter 90 s gelten als synchron."))
                Gap(6)
                if (s.role == DeviceRole.COMPANION) HintText(tr("Über LoRa kommt der Befehl mit Laufzeit an – die Zeit wird beim Senden gesetzt."))
            }
        }
    }
}

// ============================================================================ Passwörter (Repeater)

@Composable
fun PasswordScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var admin1 by remember { mutableStateOf("") }
    var admin2 by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf("") }
    var guestClear by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }   // "admin" | "guest"
    val remote = s.role == DeviceRole.COMPANION

    val adminErr = RepeaterAdminRules.checkPassword(admin1)?.takeIf { admin1.isNotEmpty() }
        ?: if (admin2.isNotEmpty() && admin1 != admin2) "Passwörter stimmen nicht überein" else null
    val guestErr = if (guestClear) null else RepeaterAdminRules.checkPassword(guest)?.takeIf { guest.isNotEmpty() }

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Admin-Passwort von {0}", s.repeaterName), edge = bc.signalRed) {
                HintText(tr("Ändert das Passwort für den Admin-Zugang (Remote-Login). Höchstens 15 Zeichen."))
                Gap(8)
                CompactTextField(admin1, { admin1 = it }, label = { Text(tr("Neues Admin-Passwort")) }, singleLine = true, shape = BauhausCornerShape,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Gap(6)
                CompactTextField(admin2, { admin2 = it }, label = { Text(tr("Wiederholen")) }, singleLine = true, shape = BauhausCornerShape,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), isError = adminErr != null && admin2.isNotEmpty())
                adminErr?.let { Gap(4); HintText(tr(it), bc.signalRed) }
                Gap(10)
                BusyButton(busy = busy == "admin", onClick = { confirm = "admin" }, containerColor = bc.signalRed, busyText = tr("Sende…"),
                    enabled = busy == null && s.repeaterActive && admin1.isNotEmpty() && admin1 == admin2 && adminErr == null,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Admin-Passwort ändern"), fontWeight = FontWeight.Bold) }
            }
            BauhausCard(title = tr("Gast-Passwort"), edge = bc.ochre) {
                HintText(tr("Lese-/Gastzugang für Statusabfragen. Leer lassen und „Gastzugang aus“ wählen, um ihn abzuschalten."))
                Gap(8)
                CompactTextField(guest, { guest = it; if (it.isNotEmpty()) guestClear = false }, label = { Text(tr("Neues Gast-Passwort")) }, singleLine = true,
                    shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), enabled = !guestClear)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(guestClear, { guestClear = it; if (it) guest = "" })
                    Text(tr("Gastzugang aus (Passwort löschen)"), fontSize = 13.sp)
                }
                guestErr?.let { HintText(tr(it), bc.signalRed) }
                Gap(6)
                BusyButton(busy = busy == "guest", onClick = { confirm = "guest" }, containerColor = bc.ochre, busyText = tr("Sende…"),
                    enabled = busy == null && s.repeaterActive && (guestClear || guest.isNotEmpty()) && guestErr == null,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Gast-Passwort setzen"), fontWeight = FontWeight.Bold) }
            }
            msg?.let { (m, err) -> HintText(m, if (err) bc.signalRed else bc.successGreen) }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("Passwörter erscheinen nie im Protokoll und sind über die KI-Brücke nicht änderbar."))
                Gap(6)
                if (remote) HintText(tr("Remote-Login: Ein auf diesem Rechner gespeichertes Passwort für diesen Repeater wird nach der Änderung automatisch aktualisiert. Die laufende Sitzung bleibt eingeloggt."))
                else HintText(tr("USB direkt: Die Änderung gilt für künftige Remote-Logins über LoRa."))
            }
        }
    }

    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null }, shape = BauhausCornerShape,
            title = { Text(if (which == "admin") tr("Admin-Passwort ändern?") else tr("Gast-Passwort ändern?")) },
            text = { Text(if (which == "admin") tr("Ab sofort gilt das neue Passwort für den Admin-Login an „{0}“. Bitte gut merken – ohne Passwort ist der Repeater nur noch per USB erreichbar.", s.repeaterName)
                          else if (guestClear) tr("Der Gastzugang von „{0}“ wird abgeschaltet.", s.repeaterName) else tr("Das Gast-Passwort von „{0}“ wird geändert.", s.repeaterName)) },
            confirmButton = { TextButton(onClick = {
                confirm = null; busy = which; msg = null
                scope.launch {
                    val r = if (which == "admin") app.session.changeAdminPassword(admin1) else app.session.changeGuestPassword(if (guestClear) "" else guest)
                    val ok = r.ok && (which != "admin" || RepeaterAdminRules.passwordChanged(r.reply))
                    msg = if (ok) tr("Geändert.") to false else tr("Fehlgeschlagen: {0}", RepeaterAdminRules.redact(r.reply ?: tr(r.error ?: "?"))) to true
                    if (ok) { admin1 = ""; admin2 = ""; guest = "" }
                    busy = null
                }
            }) { Text(tr("Ändern"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Abbrechen")) } }
        )
    }
}

// ============================================================================ Firmware / OTA (Repeater)

@Composable
fun OtaScreen(app: AppController, window: Frame?) {
    val s by app.session.state.collectAsState()
    val auto by app.autoRead.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val board = BoardDatabase.match(auto.diagnostics["board"] ?: s.board)
    val nrf = board?.mcu?.contains("nRF52", true)
    val zeph = (auto.diagnostics["ver"] ?: s.firmware).contains("zeph", true)
    val direct = s.role == DeviceRole.DIRECT_REPEATER

    var file by remember { mutableStateOf<File?>(null) }
    var check by remember { mutableStateOf<RepeaterAdminRules.Uf2Check?>(null) }
    var phase by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var drive by remember { mutableStateOf<File?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }   // "dfu" | "flash" | "ota"
    var otaReply by remember { mutableStateOf<String?>(null) }

    // UF2-Laufwerk beobachten (Bootloader-Modus nach „start dfu“ bzw. Doppel-Reset)
    LaunchedEffect(Unit) { while (true) { drive = withContext(Dispatchers.IO) { RepeaterAdminRules.findUf2Drives().firstOrNull() }; delay(1500) } }
    // Mit gültiger Datei bleibt der Screen offen, auch wenn der Repeater für den Bootloader die Verbindung trennt
    val holdNeeded = check is RepeaterAdminRules.Uf2Check.Ok || phase != null || drive != null
    LaunchedEffect(holdNeeded) { app.otaHold.value = holdNeeded }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { app.otaHold.value = false } }

    fun pick() {
        val d = FileDialog(window, tr("Firmware wählen (.uf2)"), FileDialog.LOAD)
        d.setFilenameFilter { _, n -> n.endsWith(".uf2", true) }
        d.isVisible = true
        val f = d.file?.let { File(d.directory, it) } ?: return
        file = f; msg = null
        check = runCatching { RepeaterAdminRules.checkUf2(f.readBytes()) }.getOrElse { RepeaterAdminRules.Uf2Check.Bad(it.message ?: "Lesefehler") }
    }

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Gerät"), edge = bc.successGreen) {
                KeyValueRow(tr("Repeater"), s.repeaterName)
                KeyValueRow(tr("Firmware"), auto.diagnostics["ver"] ?: s.firmware.ifBlank { null })
                KeyValueRow(tr("Hardware"), board?.let { "${it.displayName} · ${it.mcu}" } ?: (auto.diagnostics["board"] ?: s.board).ifBlank { null })
                auto.diagnostics["get bootloader.ver"]?.let { KeyValueRow(tr("Bootloader"), it) }
                KeyValueRow(tr("Verbindung"), if (direct) tr("USB direkt") else tr("Remote über Companion"))
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("BLE-OTA (Nordic DFU)"), edge = bc.cobalt) {
                HintText(tr("„start ota“ versetzt einen nRF52-Repeater in den Bluetooth-Update-Modus (geht auch remote). Das Hochladen per BLE übernimmt die meshchōsei-Android-App (Menü „OTA-Update“) oder nRF Connect – unter Linux bietet meshchōsei dafür UF2 per USB."))
                Gap()
                BusyButton(busy = phase == "ota", onClick = { confirm = "ota" }, containerColor = bc.cobalt, busyText = tr("Sende…"),
                    enabled = s.repeaterActive && phase == null && nrf != false, modifier = Modifier.fillMaxWidth()) { Text(tr("OTA-Modus starten („start ota“)")) }
                otaReply?.let { r ->
                    val p = DfuScanRules.parseOtaReply(r)
                    Gap(8)
                    HintText(tr("Antwort: {0}", r))
                    when {
                        p.unsupported -> HintText(tr("Diese Firmware unterstützt kein BLE-OTA."), bc.signalRed)
                        p.nonNordic -> HintText(tr("ESP32: Update über WLAN/Browser bzw. MCUmgr – siehe Antwort."), bc.ochre)
                        p.ok -> HintText(tr("OTA-Modus aktiv{0}. Jetzt mit der Android-App oder nRF Connect in Bluetooth-Reichweite aktualisieren.", listOfNotNull(p.name, p.mac).joinToString(" · ").let { if (it.isEmpty()) "" else " ($it)" }), bc.successGreen)
                    }
                }
            }
            BauhausCard(title = tr("Firmware per USB (UF2)"), edge = bc.signalRed) {
                HintText(tr("nRF52-Repeater mit UF2-Bootloader: Der Repeater meldet sich als USB-Laufwerk, die .uf2-Datei wird darauf kopiert. Danach startet er mit der neuen Firmware neu; Einstellungen bleiben erhalten."))
                if (nrf == false) { Gap(6); HintText(tr("Dieses Board ist kein nRF52 – UF2 wird nicht unterstützt."), bc.signalRed) }
                Gap()
                OutlinedButton(onClick = { pick() }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) { Text(file?.name ?: tr("1. Firmware-Datei wählen (.uf2)")) }
                when (val c = check) {
                    is RepeaterAdminRules.Uf2Check.Ok -> {
                        Gap(4)
                        HintText(tr("{0} Blöcke · {1} kB · {2}", c.info.blocks, c.info.payloadBytes / 1024, c.info.familyName ?: tr("Familie unbekannt")),
                            if (RepeaterAdminRules.familyMatches(c.info, board?.mcu) == false) bc.signalRed else bc.successGreen)
                        if (RepeaterAdminRules.familyMatches(c.info, board?.mcu) == false) HintText(tr("Die Datei passt nicht zum Chip des Repeaters ({0}).", board?.mcu ?: "?"), bc.signalRed)
                    }
                    is RepeaterAdminRules.Uf2Check.Bad -> { Gap(4); HintText(tr(c.reason), bc.signalRed) }
                    null -> Unit
                }
                Gap(10)
                val fileOk = check is RepeaterAdminRules.Uf2Check.Ok && (check as RepeaterAdminRules.Uf2Check.Ok).let { RepeaterAdminRules.familyMatches(it.info, board?.mcu) != false }
                if (drive == null) {
                    if (zeph && direct) {
                        BusyButton(busy = phase == "dfu", onClick = { confirm = "dfu" }, containerColor = bc.signalRed, busyText = tr("Warte auf Laufwerk…"),
                            enabled = fileOk && s.repeaterActive && phase == null, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("2. Bootloader starten („start dfu“)"), fontWeight = FontWeight.Bold) }
                    } else {
                        HintText(tr("2. Bootloader starten: Reset-Taste des Repeaters zweimal schnell drücken (MeshCore) bzw. „start dfu“ per USB (ZephCore). Das Laufwerk erscheint dann hier."))
                    }
                    Gap(6); HintText(tr("Kein UF2-Laufwerk eingehängt. Erscheint es nicht automatisch, im Dateimanager einhängen."))
                } else {
                    val info = runCatching { File(drive, "INFO_UF2.TXT").readText() }.getOrDefault("")
                    StatusChip(tr("UF2-Laufwerk: {0}", drive!!.absolutePath), bc.successGreen)
                    RepeaterAdminRules.boardIdOf(info)?.let { Gap(4); HintText("Board-ID: $it") }
                    Gap(8)
                    BusyButton(busy = phase == "flash", onClick = { confirm = "flash" }, containerColor = bc.signalRed, busyText = tr("Kopiere…"),
                        enabled = fileOk && phase == null, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("3. Firmware aufspielen"), fontWeight = FontWeight.Bold) }
                }
                msg?.let { (m, err) -> Gap(8); HintText(m, if (err) bc.signalRed else bc.successGreen) }
            }
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("Vor einem Update ein Backup erstellen (Menü „Backup“). Während des Kopierens das Kabel nicht trennen. Bricht ein Update ab, bleibt der Bootloader erhalten – einfach erneut aufspielen."))
            }
        }
    }

    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null }, shape = BauhausCornerShape,
            title = { Text(when (which) { "dfu" -> tr("Bootloader starten?"); "flash" -> tr("Firmware aufspielen?"); else -> tr("OTA-Modus starten?") }) },
            text = { Text(when (which) {
                "dfu" -> tr("„{0}“ startet im UF2-Bootloader neu und ist bis zum Aufspielen nicht erreichbar.", s.repeaterName)
                "flash" -> tr("„{0}“ wird auf das Laufwerk {1} kopiert. Der Repeater startet danach neu.", file?.name ?: "", drive?.absolutePath ?: "")
                else -> tr("„{0}“ wechselt in den Bluetooth-Update-Modus (ZephCore startet dafür neu) und ist bis zum Update bzw. Neustart nicht normal erreichbar.", s.repeaterName)
            }) },
            confirmButton = { TextButton(onClick = {
                confirm = null; msg = null
                when (which) {
                    "dfu" -> { phase = "dfu"; scope.launch {
                        val r = app.session.runCli(RepeaterAdminRules.START_DFU, 3000L)
                        if (r.reply != null && !RepeaterAdminRules.dfuStarted(r.reply)) { msg = tr("Abgelehnt: {0}", r.reply) to true; phase = null; return@launch }
                        // Laufwerk abwarten (bis 60 s)
                        var waited = 0
                        while (drive == null && waited++ < 40) delay(1500)
                        if (drive == null) msg = tr("Kein UF2-Laufwerk erschienen – ggf. im Dateimanager einhängen.") to true
                        phase = null
                    } }
                    "flash" -> { phase = "flash"; scope.launch {
                        val f = file; val d = drive
                        msg = runCatching {
                            withContext(Dispatchers.IO) {
                                val out = File(d, "firmware.uf2")
                                java.io.FileOutputStream(out).use { o -> f!!.inputStream().use { it.copyTo(o) }; o.flush(); runCatching { o.fd.sync() } }
                            }
                            tr("Kopiert – der Repeater startet mit der neuen Firmware neu. Danach neu verbinden.") to false
                        }.getOrElse {
                            // Der Bootloader startet oft schon vor dem Schließen neu – das Laufwerk verschwindet mitten im Schreiben.
                            if (RepeaterAdminRules.findUf2Drives().isEmpty()) tr("Laufwerk verschwunden – der Repeater startet vermutlich bereits neu. Danach neu verbinden und Version prüfen.") to false
                            else tr("Kopieren fehlgeschlagen: {0}", it.message ?: "") to true
                        }
                        phase = null
                    } }
                    else -> { phase = "ota"; scope.launch {
                        val r = app.session.runCli("start ota", 6000L)
                        otaReply = r.reply ?: tr("(keine Antwort – ZephCore startet dabei sofort neu)")
                        phase = null
                    } }
                }
            }) { Text(tr("Ausführen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Abbrechen")) } }
        )
    }
}
