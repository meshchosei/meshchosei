package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.mcp.Risk
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.session.RepeaterBackup
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.components.BauhausSwitch
import com.meshcore.desktop.session.RepeaterValueRules
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.service.MeshCoreBackup
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

// ============================================================================ Konfiguration

@Composable
fun RepeaterConfigScreen(app: AppController, onOpenMap: () -> Unit = {}) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val auto by app.autoRead.state.collectAsState()
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var lastReply by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val remote = s.role == DeviceRole.COMPANION
    val entries = s.repeaterConfig.entries.toList()
    var selected by remember { mutableStateOf(-1) }
    val valueFocus = remember { FocusRequester() }
    // Gelesene Werte normalisiert übernehmen (gps-Statuszeile → on/off, "10.0% (auto)" → 10.0 …)
    fun take(i: Int) { entries.getOrNull(i)?.let { (k, v) -> key = k; value = RepeaterValueRules.normalizeEditableValue(k, v) } }
    // Typ/Optionen/Hilfe hängen am gelesenen Wert (z. B. „adaptive (rxdelay deprecated)“), nicht an der Eingabe
    val readRaw = s.repeaterConfig[key.trim().lowercase()] ?: value
    val spec = remember(key, readRaw) { RepeaterValueRules.spec(key, readRaw) }
    val problem = remember(key, value, readRaw) { if (key.isBlank() || value.isBlank()) null else RepeaterValueRules.check(key, value) }

    fun sendSet() {
        val req = WriteGuard.classifySetParam(key, value, remote)
        val run = {
            sending = true
            scope.launch {
                val r = app.session.runCli(RepeaterValueRules.setCommand(key, value))
                lastReply = r.reply ?: r.error
                if (r.ok) app.session.readRepeaterConfig(listOf(key.trim().lowercase()))
                sending = false
            }
            Unit
        }
        when (req.risk) {
            Risk.FORBIDDEN -> lastReply = tr(req.warning ?: "Nicht erlaubt")
            Risk.CRITICAL -> confirm = (tr(req.warning ?: "Kritischer Parameter.") + "\n\n" + req.summary) to run
            Risk.NORMAL -> run()
        }
    }

    Row(horizontalArrangement = CardSpacing) {
        BauhausCard(Modifier.weight(1.3f).fillMaxHeight(), title = tr("Werte von {0}", s.repeaterName), edge = bc.successGreen, trailing = {
            if (auto.running) OutlinedButton(onClick = { app.autoRead.cancel() }, shape = BauhausCornerShape) { Text(tr("Abbrechen"), color = bc.signalRed) }
            else BusyButton(busy = false, onClick = { app.autoRead.startRepeaterRead() }, containerColor = bc.cobalt) { Text(tr("Alle einlesen")) }
        }) {
            ReadProgress(auto)
            if (remote) HintText(tr("Über LoRa ist jeder Wert eine eigene Funkabfrage (einige Sekunden pro Wert)."))
            Gap(6)
            if (s.repeaterConfig.isEmpty()) EmptyBox(tr("Noch nichts eingelesen."))
            KeyboardList(
                items = entries, selectedIndex = selected, key = { it.key },
                onSelect = { selected = it; take(it) },
                onEnter = { take(it); runCatching { valueFocus.requestFocus() } },
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) { (k, v), sel, select ->
                Row(Modifier.fillMaxWidth().background(if (sel) bc.successGreen.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { select() }.padding(vertical = 4.dp, horizontal = 4.dp)) {
                    Text(k, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = if (sel) bc.successGreen else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(190.dp))
                    Text(v, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    if (RepeaterValueRules.isReadOnly(k, v)) Text(tr("nur lesbar"), fontSize = 11.sp, color = bc.ochre)
                }
            }
            if (s.configReadAtMs > 0) HintText(tr("Stand: {0}", SimpleDateFormat("HH:mm:ss").format(Date(s.configReadAtMs))))
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            DiagnosticsCard(auto.diagnostics)
            BauhausCard(title = tr("Wert setzen"), edge = bc.signalRed) {
                CompactTextField(key, { key = it.trim() }, label = { Text(tr("Variable (z. B. advert.interval)")) }, singleLine = true, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth())
                Gap(8)
                // Hilfe aus der CLI-Referenz (Android CliHelpData) – übersetzt über i18n.json
                spec.help?.let { HintText(tr(it)) }
                spec.param?.setSyntax?.let { HintText(tr("Syntax: {0}", it)) }
                spec.rangeText?.takeIf { spec.kind != RepeaterValueRules.Kind.READ_ONLY }?.let { HintText(tr("Bereich: {0}", trRange(it)), bc.cobalt) }
                spec.note?.let { HintText(tr(it), bc.ochre) }
                if (spec.help != null || spec.rangeText != null || spec.note != null) Gap(8)
                // Vollständiger ausgelesener Rohwert als Info außerhalb des Felds; ins Feld kommt nur der editierbare Wert
                s.repeaterConfig[key.trim().lowercase()]?.let { raw ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text(tr("Ausgelesen:"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(6.dp))
                        SelectionContainer { Text(raw, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface) }
                    }
                    Gap(8)
                }
                when (spec.kind) {
                    RepeaterValueRules.Kind.SWITCH -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Neuer Wert"), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        // Bauhaus-Umschalter: direkt on/off (bzw. 1/0) – nie die gelesene Statuszeile
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.focusRequester(valueFocus)) {
                            SegmentButton(spec.onValue, value == spec.onValue, { value = spec.onValue }, Modifier.width(72.dp))
                            SegmentButton(spec.offValue, value == spec.offValue, { value = spec.offValue }, Modifier.width(72.dp))
                        }
                    }
                    RepeaterValueRules.Kind.CHOICE -> Column(Modifier.focusRequester(valueFocus)) {
                        // Bauhaus-Auswahl: alle gültigen Werte als Knöpfe, bei vielen Optionen in Reihen zu 4
                        spec.options.chunked(4).forEach { rowOpts ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                                rowOpts.forEach { opt -> SegmentButton(opt, value.equals(opt, true), { value = opt }, Modifier.weight(1f)) }
                                repeat(4 - rowOpts.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    RepeaterValueRules.Kind.READ_ONLY -> {
                        // Gesperrtes Feld: zeigt den Wert, „Senden“ bleibt aus
                        CompactTextField(spec.value, {}, enabled = false, label = { Text(tr("Nur lesbar")) }, singleLine = true,
                            shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                        Gap(4)
                        HintText(
                            if (spec.deprecated) tr("Veraltet: Die Firmware ignoriert „set {0}“.", spec.key)
                            else tr("Nur lesbar ({0}) – dafür gibt es kein „set“.", tr(spec.readOnlyReason ?: "")), bc.ochre)
                    }
                    RepeaterValueRules.Kind.NUMBER, RepeaterValueRules.Kind.TEXT ->
                        CompactTextField(value, { value = it }, label = { Text(tr("Neuer Wert") + (spec.param?.unit?.let { " ($it)" } ?: "")) }, singleLine = true,
                            isError = problem != null, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth().focusRequester(valueFocus),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                }
                // Position: direkt zur Karte
                if (key.trim().lowercase() in setOf("lat", "lon", "gps")) {
                    Gap(8)
                    OutlinedButton(onClick = onOpenMap, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) { Text(tr("Auf Karte wählen…")) }
                    HintText(tr("Position per Klick auf der Karte setzen – speichert lat und lon zusammen."))
                }
                problem?.takeIf { spec.kind != RepeaterValueRules.Kind.READ_ONLY }?.let { (why, arg) -> Gap(4); HintText(tr(why, trRange(arg)), bc.signalRed) }
                if (key.isNotBlank() && value.isNotBlank() && spec.kind != RepeaterValueRules.Kind.READ_ONLY) {
                    Gap(6); HintText(tr("Befehl: {0}", RepeaterValueRules.setCommand(key, value)))
                }
                Gap(10)
                BusyButton(busy = sending, onClick = { sendSet() }, containerColor = bc.signalRed,
                    enabled = key.isNotBlank() && value.isNotBlank() && spec.kind != RepeaterValueRules.Kind.READ_ONLY && problem == null,
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Senden"), fontWeight = FontWeight.Bold) }
                lastReply?.let { Gap(8); HintText(tr("Antwort: {0}", it)) }
                Gap(6)
                HintText(tr("Klick oder ↑/↓ links übernimmt Variable und Wert, Enter springt hierher."))
            }
            BauhausCard(title = tr("Aktionen"), edge = bc.signalRed) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { scope.launch { lastReply = app.session.runCli("advert").let { it.reply ?: it.error } } }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Flood-Advert")) }
                    OutlinedButton(onClick = { scope.launch { lastReply = app.session.runCli("advert.zerohop").let { it.reply ?: it.error } } }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Zero-Hop-Advert")) }
                }
                Gap(8)
                OutlinedButton(onClick = {
                    confirm = tr("Repeater „{0}“ wirklich neu starten?", s.repeaterName) to { scope.launch { lastReply = app.session.runCli("reboot", 3000L).let { it.reply ?: tr("(keine Antwort – Neustart läuft)") } }; Unit }
                }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) { Text(tr("Neustart"), color = bc.signalRed) }
            }
        }
    }

    confirm?.let { (text, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null }, shape = BauhausCornerShape,
            title = { Text(tr("Bitte bestätigen")) }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { confirm = null; action() }) { Text(tr("Ausführen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Abbrechen")) } }
        )
    }
}

/** Bereichstext der CLI-Referenz („60–240 min · auch: 0 · max. 15 Zeichen“) übersetzen. */
fun trRange(t: String): String = t.replace("auch:", tr("auch:")).replace(Regex("""max\. (\d+) Zeichen""")) { tr("max. {0} Zeichen", it.groupValues[1]) }

/**
 * Fortschritt des (automatischen) Einlesens: grüner Bauhaus-Balken mit aktuellem Befehl **nur, solange gelesen wird**.
 * Danach verschwindet er; nur ein Abbruch oder Werte ohne Antwort hinterlassen eine kurze Textzeile.
 */
@Composable
fun ReadProgress(a: com.meshcore.desktop.AutoReadState) {
    val bc = LocalBauhausColors.current
    if (a.showProgressBar) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Box(Modifier.fillMaxWidth().height(6.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxWidth(a.progress.coerceIn(0.02f, 1f)).height(6.dp).background(bc.successGreen))
            }
            Gap(4)
            HintText(tr("Lese {0} ({1}/{2})", a.currentLabel, a.done + 1, a.total))
        }
        return
    }
    when (a.finishedNote) {
        com.meshcore.desktop.AutoReadState.FinishedNote.CANCELLED -> HintText(tr("Einlesen abgebrochen ({0}/{1}).", a.done, a.total), bc.ochre)
        com.meshcore.desktop.AutoReadState.FinishedNote.SOME_FAILED -> HintText(tr("Eingelesen – {0} Werte ohne Antwort.", a.failed))
        null -> Unit
    }
}

/** Hardware-Diagnose aus ver/board/power/clock (automatisch eingelesen). */
@Composable
fun DiagnosticsCard(d: Map<String, String>) {
    val bc = LocalBauhausColors.current
    BauhausCard(title = tr("Hardware-Diagnose"), edge = bc.successGreen) {
        if (d.isEmpty()) { HintText(tr("Wird nach dem Verbinden automatisch eingelesen.")); return@BauhausCard }
        KeyValueRow(tr("Firmware"), d["ver"])
        KeyValueRow(tr("Board"), d["board"])
        com.meshcore.repeater.model.BoardDatabase.match(d["board"])?.let {
            KeyValueRow(tr("Hardware"), "${it.displayName} · ${it.mcu} · ${it.transceiver} · max ${it.maxTxDbm.toInt()} dBm")
        }
        KeyValueRow(tr("Stromversorgung"), d["power"])
        d["clock"]?.let { KeyValueRow(tr("Uhrzeit"), it) }
        d["get bootloader.ver"]?.let { KeyValueRow(tr("Bootloader"), it) }
        d["stats-core"]?.let { KeyValueRow("stats-core", it, mono = true) }
        d["stats-radio"]?.let { KeyValueRow("stats-radio", it, mono = true) }
        d["stats-packets"]?.let { KeyValueRow("stats-packets", it, mono = true) }
    }
}

// ============================================================================ Nachbarn

@Composable
fun NeighborsScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    // Beim Öffnen (bzw. Wechsel des Repeaters) sofort im Hintergrund einlesen; „Einlesen“ bleibt für manuelles Aktualisieren
    LaunchedEffect(s.repeaterActive, s.target?.pubKeyHex, s.portLabel) {
        if (s.repeaterActive && !busy) { busy = true; try { app.session.readNeighbors() } finally { busy = false } }
    }
    BauhausCard(Modifier.fillMaxSize(), title = tr("Nachbarn von {0}", s.repeaterName), edge = bc.successGreen, trailing = {
        BusyButton(busy = busy, onClick = { busy = true; scope.launch { app.session.readNeighbors(); busy = false } }, containerColor = bc.cobalt, busyText = tr("Lese…")) { Text(tr("Einlesen")) }
    }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            listOf(tr("Key-Präfix") to 180, tr("Zuletzt gehört") to 200, tr("SNR") to 120, tr("Bekannt als") to 0).forEach { (h, w) ->
                Text(h, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = if (w > 0) Modifier.width(w.dp) else Modifier)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
        if (s.neighbors.isEmpty()) { Gap(); EmptyBox(tr("Keine Nachbarn eingelesen (oder Liste leer).")) }
        var selected by remember { mutableStateOf(-1) }
        KeyboardList(s.neighbors, selected, onSelect = { selected = it }, modifier = Modifier.fillMaxWidth().weight(1f)) { n, sel, select ->
                val known = s.contacts.firstOrNull { it.pubKeyHex.startsWith(n.keyPrefix, ignoreCase = true) }
                Row(Modifier.fillMaxWidth().background(if (sel) bc.successGreen.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { select() }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(n.keyPrefix, fontFamily = FontFamily.Monospace, modifier = Modifier.width(180.dp))
                    Text(n.heardSecondsAgo?.let { formatAgo(it) } ?: "—", modifier = Modifier.width(200.dp))
                    Text(n.snr?.let { "%.1f dB".format(it) } ?: "—", color = snrColor(n.snr), modifier = Modifier.width(120.dp))
                    Text(known?.name ?: "—", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
        }
    }
}

@Composable
private fun snrColor(snr: Double?) = when {
    snr == null -> MaterialTheme.colorScheme.onSurfaceVariant
    snr >= 5 -> LocalBauhausColors.current.successGreen
    snr >= -5 -> LocalBauhausColors.current.ochre
    else -> LocalBauhausColors.current.signalRed
}

fun formatAgo(secs: Long): String = when {
    secs < 120 -> tr("vor {0} s", secs)
    secs < 7200 -> tr("vor {0} min", secs / 60)
    secs < 172800 -> tr("vor {0} h", secs / 3600)
    else -> tr("vor {0} Tagen", secs / 86400)
}

// ============================================================================ Backup

/**
 * Backup & Restore des aktiven **Repeaters** (USB direkt oder per Remote-Admin eingeloggt) – nie des Companions.
 * Oben steht immer, welcher Repeater gesichert bzw. beschrieben wird.
 */
@Composable
fun BackupScreen(app: AppController, window: Frame?) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val target = RepeaterBackup.target(s)
    var busy by remember { mutableStateOf<String?>(null) }      // laufende Aktion (Statuszeile)
    var json by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }   // Text, Fehler?
    var plan by remember { mutableStateOf<RepeaterBackup.RestorePlan?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }

    fun pickFile(): File? {
        val d = FileDialog(window, tr("Backup einspielen"), FileDialog.LOAD)
        d.setFilenameFilter { _, n -> n.endsWith(".json", true) }
        d.isVisible = true
        return d.file?.let { File(d.directory, it) }
    }

    Column(Modifier.fillMaxSize()) {
        // ---- Ziel: welcher Repeater?
        BauhausCard(Modifier.fillMaxWidth(), title = tr("Ziel-Repeater"), edge = bc.successGreen) {
            if (target == null) HintText(tr("Kein Repeater aktiv."), bc.signalRed) else Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(target.name, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("${target.shortKey}…", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusChip(if (target.remote) tr("Remote-Admin über {0}", target.via ?: "Companion") else tr("USB direkt"), if (target.remote) bc.cobalt else bc.successGreen)
            }
        }
        Gap(14)
        Row(Modifier.weight(1f), horizontalArrangement = CardSpacing) {
            ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
                BauhausCard(title = tr("Backup erstellen"), edge = bc.successGreen) {
                    HintText(tr("Liest alle Variablen, Regionen, Board und Firmware vom Repeater. Der private Schlüssel wird nie exportiert, das Gast-Passwort als „XXX“ geschwärzt."))
                    Gap()
                    BusyButton(busy = busy?.startsWith("export") == true, onClick = {
                        message = null; json = null
                        scope.launch {
                            try { json = RepeaterBackup.export(app.session) { busy = "export:$it" } }
                            catch (e: Exception) { message = (e.message ?: e.javaClass.simpleName) to true }
                            busy = null
                        }
                    }, containerColor = bc.signalRed, enabled = target != null && busy == null, busyText = tr("Lese…"),
                        modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Backup erstellen"), fontWeight = FontWeight.Bold) }
                    Gap(8)
                    OutlinedButton(enabled = json != null && busy == null, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), onClick = {
                        val d = FileDialog(window, tr("Backup speichern"), FileDialog.SAVE)
                        d.file = RepeaterBackup.fileName(target)
                        d.isVisible = true
                        if (d.file != null) { val f = File(d.directory, d.file); f.writeText(json!!); message = tr("Gespeichert: {0}", f.absolutePath) to false }
                    }) { Text(tr("Speichern")) }
                }
                BauhausCard(title = tr("Backup einspielen"), edge = bc.signalRed) {
                    HintText(tr("Vergleicht die Datei mit den aktuellen Werten des Repeaters und sendet nur Abweichungen. Funkparameter und Sendeleistung kommen zuletzt."))
                    Gap()
                    OutlinedButton(enabled = target != null && busy == null, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), onClick = {
                        val f = pickFile() ?: return@OutlinedButton
                        message = null; plan = null
                        scope.launch {
                            try { plan = RepeaterBackup.planRestore(app.session, f.readText()) { busy = "plan:$it" } }
                            catch (e: Exception) { message = (e.message ?: e.javaClass.simpleName) to true }
                            busy = null
                        }
                    }) { Text(tr("Datei öffnen")) }
                }
                busy?.let { HintText(tr("Läuft: {0}", it.substringAfter(':'))) }
                message?.let { (m, err) -> HintText(m, if (err) bc.signalRed else bc.successGreen) }
            }

            // ---- rechts: Vorschau (Export-JSON bzw. Restore-Diff)
            BauhausCard(Modifier.weight(1.3f).fillMaxHeight(), title = if (plan != null) tr("Änderungen am Repeater") else tr("Vorschau")) {
                val p = plan
                when {
                    p != null -> RestorePreview(p, busy == null && target != null, onApply = { confirmRestore = true }, onDiscard = { plan = null })
                    json != null -> ScrollColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(10.dp)) {
                        SelectionContainer { Text(json!!, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                    }
                    else -> EmptyBox(tr("Noch kein Backup erstellt."))
                }
            }
        }
    }

    val p = plan
    if (confirmRestore && p != null) {
        val critical = p.changes.any { it.key in WriteGuard.CRITICAL_KEYS }
        AlertDialog(
            onDismissRequest = { confirmRestore = false }, shape = BauhausCornerShape,
            title = { Text(tr("Backup auf {0} einspielen?", p.target.name)) },
            text = {
                Column {
                    Text(tr("{0} Befehle werden an den Repeater gesendet.", p.commands.size))
                    if (critical && p.target.remote) { Gap(8); Text(tr("Achtung: Funk-/Sendeparameter ändern sich – der Remote-Repeater ist danach über diesen Companion evtl. nicht mehr erreichbar."), color = bc.signalRed, fontWeight = FontWeight.SemiBold) }
                    if (p.fromOtherRepeater) { Gap(8); Text(tr("Das Backup stammt von einem anderen Repeater ({0}).", p.backupName ?: p.backupKey?.take(12) ?: "?"), color = bc.ochre) }
                }
            },
            confirmButton = { TextButton(onClick = {
                confirmRestore = false
                scope.launch {
                    val r = RepeaterBackup.apply(app.session, p) { i, n, c -> busy = "apply:${i + 1}/$n $c" }
                    busy = null
                    message = (if (r.failed.isEmpty()) tr("{0} Werte eingespielt.", r.ok.size) else tr("{0} eingespielt, {1} fehlgeschlagen: {2}", r.ok.size, r.failed.size, r.failed.joinToString { it.first })) to r.failed.isNotEmpty()
                    plan = null
                    app.session.readRepeaterConfig(p.changes.map { it.key })
                }
            }) { Text(tr("Einspielen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text(tr("Abbrechen")) } }
        )
    }
}

@Composable
private fun RestorePreview(p: RepeaterBackup.RestorePlan, enabled: Boolean, onApply: () -> Unit, onDiscard: () -> Unit) {
    val bc = LocalBauhausColors.current
    Column(Modifier.fillMaxSize()) {
        HintText(tr("Backup von: {0}", listOfNotNull(p.backupName, p.backupKey?.take(12)?.let { "$it…" }).joinToString(" · ").ifEmpty { "—" }))
        if (p.fromOtherRepeater) HintText(tr("Anderer Repeater als das Ziel – wird als Vorlage eingespielt."), bc.ochre)
        Gap(6)
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(tr("Variable"), fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(150.dp))
            Text(tr("Aktuell"), fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(tr("Neu"), fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
        ScrollColumn(Modifier.weight(1f)) {
            if (p.changes.isEmpty()) { Gap(); EmptyBox(tr("Keine Variablen weichen ab.")) }
            p.changes.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(d.key, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.width(150.dp),
                        color = if (d.key in WriteGuard.CRITICAL_KEYS) bc.signalRed else MaterialTheme.colorScheme.onSurface)
                    Text(d.current ?: "—", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text(d.new, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = bc.successGreen, modifier = Modifier.weight(1f))
                }
            }
            if (p.otherCommands.isNotEmpty()) { Gap(8); HintText(tr("Zusätzlich {0} Regionen-Befehle.", p.otherCommands.size)) }
        }
        HintText(tr("{0} Werte unverändert · nicht eingespielt: {1}", p.unchanged, p.skippedPlaceholders.ifEmpty { listOf("—") }.joinToString()))
        Gap(8)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onDiscard, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Verwerfen")) }
            BusyButton(busy = false, onClick = onApply, containerColor = bc.signalRed, enabled = enabled && p.commands.isNotEmpty(), modifier = Modifier.weight(1f)) { Text(tr("Einspielen"), fontWeight = FontWeight.Bold) }
        }
    }
}
