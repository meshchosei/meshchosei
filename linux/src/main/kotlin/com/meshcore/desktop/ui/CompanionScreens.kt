package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.NearbyFilter
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.InlineRefreshIcon
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun CompanionInfoScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val c = s.companion
    Row(horizontalArrangement = CardSpacing) {
        BauhausCard(Modifier.weight(1f), title = tr("Companion-Node"), edge = bc.cobalt) {
            KeyValueRow(tr("Name"), c?.name)
            KeyValueRow(tr("Public Key"), c?.publicKeyHex?.chunked(16)?.joinToString("\n"), mono = true)
            KeyValueRow(tr("Modell"), c?.model)
            KeyValueRow(tr("Firmware"), c?.firmwareVersion)
            com.meshcore.repeater.model.BoardDatabase.match(c?.model)?.let {
                KeyValueRow(tr("Hardware"), "${it.displayName} · ${it.mcu} · ${it.transceiver}")
            }
            KeyValueRow(tr("Akku"), s.companionBatteryMv?.let { String.format(Locale.US, "%.2f V (%d mV)", it / 1000.0, it) })
            KeyValueRow(tr("Uhr"), s.companionClockSkewSecs?.let { if (kotlin.math.abs(it) <= 30) tr("synchron") else tr("{0} s Abweichung", it) })
            PathHashModeRow(app, c?.pathHashMode)
            KeyValueRow(tr("Build-Datum"), c?.buildDate)
            KeyValueRow(tr("Protokoll"), c?.protocolVersion?.toString())
            KeyValueRow(tr("Verbindung"), s.portLabel, mono = true)
        }
        BauhausCard(Modifier.weight(1f), title = tr("Funk"), edge = bc.cobalt) {
            KeyValueRow(tr("Frequenz"), c?.freqMhz?.let { String.format(Locale.US, "%.3f MHz", it) })
            KeyValueRow(tr("Bandbreite"), c?.bwKhz?.let { String.format(Locale.US, "%.1f kHz", it) })
            KeyValueRow("SF / CR", if (c?.sf != null) "SF${c.sf} · 4/${c.cr}" else null)
            KeyValueRow(tr("Sendeleistung"), c?.txPowerDbm?.let { "$it dBm (max ${c.maxTxPowerDbm ?: "?"})" })
            KeyValueRow(tr("Kontakte"), "${s.contacts.size}${c?.maxContacts?.let { " / $it" } ?: ""}")
            KeyValueRow(tr("davon Repeater"), s.contacts.count { it.isRepeater }.toString())
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun RemoteLoginScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var remember by remember { mutableStateOf(false) }
    val passwordFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    fun focusPassword() { runCatching { passwordFocus.requestFocus() } }
    /**
     * Doppelklick: sofort einloggen – mit eingegebenem oder gespeichertem Passwort. Ohne beides kein Versuch mit leerem
     * Passwort (kostet Sendezeit und scheitert beim Admin-Zugang), stattdessen Cursor ins Passwortfeld.
     */
    fun loginNow() {
        val t = app.session.state.value.target ?: return
        if (app.session.state.value.loggingIn) return
        if (password.isEmpty() && !app.session.hasSavedPassword(t)) { focusPassword(); return }
        scope.launch { app.session.loginRepeater(t.pubKeyHex, password.ifEmpty { null }, remember) }
    }
    val repeaters = s.contacts.filter { it.isRepeater && NearbyFilter.matches(filter, it.name, it.pubKeyHex) }
    // Live-Suche in der Nähe beim Öffnen sofort starten (Zero-Hop, kein Flooding)
    LaunchedEffect(s.companionActive) { if (s.companionActive && !app.session.liveScan.value.scanning) app.session.startLiveScan() }

    Row(horizontalArrangement = CardSpacing) {
      Column(Modifier.weight(1.2f).fillMaxHeight(), verticalArrangement = CardSpacing) {
        // 50/50: oben live gehörte Repeater, unten die Kontakte des Companions, dazwischen ein gemeinsames Suchfeld
        NearbyRepeatersCard(app, Modifier.fillMaxWidth().weight(1f), filter = filter, onPick = { dbl -> if (dbl) loginNow() else focusPassword() })
        CompactTextField(filter, { filter = it }, label = { Text(tr("Suchen in beiden Listen (Name oder Key)")) }, singleLine = true,
            shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth())
        BauhausCard(Modifier.fillMaxWidth().weight(1f), title = tr("Repeater im Companion ({0})", repeaters.size), edge = bc.cobalt, trailing = {
            InlineRefreshIcon(onClick = { scope.launch { app.session.refreshContacts() } }, busy = s.contactsLoading)
        }) {
            KeyboardList(
                items = repeaters,
                selectedIndex = repeaters.indexOfFirst { it.pubKeyHex == s.target?.pubKeyHex },
                key = { it.pubKeyHex },
                onSelect = { i -> repeaters.getOrNull(i)?.let { if (it.pubKeyHex != s.target?.pubKeyHex) { app.session.selectTarget(it); password = "" } } },
                onEnter = { runCatching { passwordFocus.requestFocus() } },
                modifier = Modifier.fillMaxWidth().weight(1f)
            ) { r, sel, select ->
                    // Einfachklick = auswählen + Passwortfeld, Doppelklick = sofort einloggen
                    Row(
                        Modifier.fillMaxWidth().background(if (sel) bc.cobalt.copy(alpha = 0.16f) else Color.Transparent, BauhausCornerShape)
                            .border(1.dp, if (sel) bc.cobalt.copy(alpha = 0.7f) else Color.Transparent, BauhausCornerShape)
                            .combinedClickable(onClick = { select(); focusPassword() }, onDoubleClick = { select(); loginNow() })
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(width = 3.dp, height = 30.dp).background(if (sel) bc.cobalt else Color.Transparent))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name, fontWeight = FontWeight.Medium)
                            Text(r.pubKeyHex.take(12), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (app.session.hasSavedPassword(r)) Text("🔑", fontSize = 12.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(if (r.outPathLen < 0 || r.outPathLen == 0xFF) tr("Flood") else tr("{0} Hops", r.outPathLen), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
            }
        }
      }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            val loginEdge = when { s.loggedIn -> bc.successGreen; s.target != null -> bc.cobalt; else -> MaterialTheme.colorScheme.outline }
            BauhausCard(title = tr("Admin-Login"), edge = loginEdge) {
                val t = s.target
                if (t == null) {
                    HintText(tr("Links einen Repeater auswählen."))
                } else {
                    Text(t.name, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(t.pubKeyHex.take(24) + "…", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap()
                    val saved = app.session.hasSavedPassword(t)
                    CompactTextField(password, { password = it }, label = { Text(if (saved) tr("Passwort (leer = gespeichertes)") else tr("Admin-Passwort")) },
                        modifier = Modifier.fillMaxWidth().focusRequester(passwordFocus),
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = BauhausCornerShape)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(remember, { remember = it }, colors = CheckboxDefaults.colors(checkedColor = bc.cobalt))
                        Text(tr("Passwort auf diesem Rechner merken"), fontSize = 13.sp)
                    }
                    Gap(6)
                    BusyButton(
                        busy = s.loggingIn,
                        onClick = { scope.launch { app.session.loginRepeater(t.pubKeyHex, password.ifEmpty { null }, remember) } },
                        containerColor = bc.signalRed, busyText = tr("Login läuft…"), modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)
                    ) { Text(if (s.loggedIn) tr("Erneut einloggen") else tr("Einloggen"), fontWeight = FontWeight.Bold) }
                    Gap(8)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusChip(s.loginStatus.ifBlank { "—" }.let { tr(it) }, if (s.loggedIn) bc.successGreen else bc.cobalt)
                    }
                    s.lastError?.let { Gap(6); HintText(tr(it), bc.signalRed) }
                }
            }
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("Das Login läuft über LoRa und kann bei mehreren Hops bis zu 45 s dauern. Eingeloggt ist die Sitzung erst mit der Bestätigung des Repeaters – danach wird der Bereich „Repeater“ im Menü grün."))
                Gap(6)
                HintText(tr("Gespeicherte Passwörter kann die KI-Brücke nutzen, ohne sie je zu sehen (login_repeater ohne password)."))
            }
        }
    }
}

/** Kleine leere Fläche mit Rahmen (Platzhalter für leere Listen). */
@Composable
fun EmptyBox(text: String) {
    Box(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(20.dp), contentAlignment = Alignment.Center) {
        HintText(text)
    }
}



/** Pfad-Hash-Modus des Companions (Einstellung): Anzeige und Umschalten 0/1/2 mit Bestätigung. */
@Composable
private fun PathHashModeRow(app: AppController, mode: Int?) {
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<Int?>(null) }
    KeyValueRow(tr("Pfad-Hash-Modus"), mode?.let { tr("{0} ({1}-Byte-Hashes)", it, it + 1) })
    if (mode == null) return
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0, 1, 2).forEach { m -> com.meshcore.repeater.ui.components.SegmentButton("$m", mode == m, { if (m != mode) ask = m }, Modifier.weight(1f)) }
    }
    ask?.let { m -> ConfirmPathHashDialog(m, onDismiss = { ask = null }) { ask = null; scope.launch { app.session.setCompanionPathHashMode(m) } } }
}

@Composable
private fun ConfirmPathHashDialog(mode: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, shape = BauhausCornerShape,
        title = { Text(tr("Pfad-Hash-Modus auf {0} setzen?", mode)) },
        text = { Text(tr("Ändert eine Einstellung des Companion-Nodes (wird dort gespeichert): Größe der Pfad-Hashes in gefluteten Paketen (0 = 1 Byte, 1 = 2 Byte, 2 = 3 Byte).")) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm) { Text(tr("Übernehmen"), fontWeight = FontWeight.Bold) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } }
    )
}
