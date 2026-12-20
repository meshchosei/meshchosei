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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.CliConsoleRules
import com.meshcore.desktop.session.CliExchange
import com.meshcore.desktop.session.CliHistory
import com.meshcore.desktop.session.CliSource
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.LogEntry
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.FilterDialect
import com.meshcore.repeater.service.CliAutocomplete
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date

/**
 * CLI-Konsole (Repeater-Bereich): nur eigene Befehle und die Antworten des Repeaters – der Funkverkehr (0x88 …) und
 * Verbindungs-Events stehen im System-Protokoll (Basis) bzw. auf Wunsch in der rechten Spalte daneben.
 * Rechts die Befehls-Hilfe der Android-App (CliHelpData): Schnell-Chips, Suche, Übersicht – Klick übernimmt ins Feld.
 */
@Composable
fun CliScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val transcript by app.session.cliTranscript.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val usbDirect = s.role == DeviceRole.DIRECT_REPEATER
    var input by remember { mutableStateOf(TextFieldValue("")) }
    var busy by remember { mutableStateOf(false) }
    val history = remember { CliHistory() }
    var rightPane by remember { mutableStateOf("help") }   // "help" | "radio"
    var confirm by remember { mutableStateOf<String?>(null) }
    val inputFocus = remember { FocusRequester() }

    fun setInput(text: String) { input = TextFieldValue(text, TextRange(text.length)); runCatching { inputFocus.requestFocus() } }
    fun doSend(cmd: String) {
        history.add(cmd); setInput(""); busy = true
        scope.launch { app.session.runConsoleCommand(cmd); busy = false }
    }
    fun send() {
        val cmd = input.text.trim(); if (cmd.isEmpty() || busy) return
        if (CliConsoleRules.isDangerous(cmd)) confirm = cmd else doSend(cmd)
    }

    val suggestions = remember(input.text, usbDirect, s.filterDialect) { CliConsoleRules.suggest(input.text, usbDirect, dialect = s.filterDialect) }
    val explained = remember(input.text, usbDirect, s.filterDialect) { CliConsoleRules.explain(input.text, usbDirect, s.filterDialect) }
    // Nur eigene Konsolen-Befehle; Abfragen der App/KI stehen im System-Protokoll („Alles inkl. CLI“)
    val shown = transcript.filter { it.source == CliSource.CONSOLE }

    Row(Modifier.fillMaxSize(), horizontalArrangement = CardSpacing) {
        // ---------------------------------------------------------------- links: Transkript + Eingabe
        Column(Modifier.weight(1.35f).fillMaxHeight()) {
            BauhausCard(Modifier.fillMaxWidth().weight(1f), title = tr("CLI-Konsole · {0}", s.repeaterName), edge = bc.successGreen, trailing = {
                TextButton(onClick = { app.session.clearCliTranscript() }) { Text(tr("Leeren")) }
            }) {
                CliTranscriptList(shown, Modifier.fillMaxWidth().weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            // Vorschläge beim Tippen (Klick oder Tab übernimmt)
            if (suggestions.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).background(MaterialTheme.colorScheme.surface, BauhausCornerShape)
                    .border(1.dp, bc.successGreen.copy(alpha = 0.6f), BauhausCornerShape).padding(vertical = 4.dp)) {
                    ScrollColumn(Modifier.fillMaxWidth()) {
                        suggestions.forEach { e -> SuggestionRow(e) { setInput(e.insertText) } }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    input, { input = it }, singleLine = true, shape = BauhausCornerShape,
                    label = { Text(tr("Befehl an {0}", s.repeaterName)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardActions = KeyboardActions(onDone = { send() }),
                    modifier = Modifier.weight(1f).focusRequester(inputFocus).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.Enter, Key.NumPadEnter -> { send(); true }
                            Key.DirectionUp -> { history.up(input.text)?.let(::setInput); true }
                            Key.DirectionDown -> { history.down()?.let(::setInput); true }
                            Key.Tab -> { suggestions.firstOrNull()?.let { setInput(it.insertText) }; true }
                            Key.Escape -> { setInput(""); true }
                            else -> false
                        }
                    }
                )
                Spacer(Modifier.width(12.dp))
                BusyButton(busy = busy, onClick = { send() }, containerColor = bc.signalRed, busyText = null, modifier = Modifier.height(CONTROL_HEIGHT)) { Text(tr("Senden"), fontWeight = FontWeight.Bold) }
            }
            Gap(4)
            explained?.let { e ->
                Text("${e.syntax} – ${tr(e.description)}", fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                    color = if (e.dangerous) bc.signalRed else bc.successGreen)
            }
            HintText(tr("Enter sendet · ↑/↓ Verlauf · Tab übernimmt den ersten Vorschlag · Esc leert. Streng sequentiell: der nächste Befehl startet erst nach Antwort oder Timeout."))
        }

        // ---------------------------------------------------------------- rechts: Hilfe oder Funkverkehr
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SegmentButton(tr("Befehls-Hilfe"), rightPane == "help", { rightPane = "help" }, Modifier.weight(1f))
                SegmentButton(tr("System & Funk daneben"), rightPane == "radio", { rightPane = "radio" }, Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            if (rightPane == "help") CliHelpPanel(usbDirect, Modifier.fillMaxWidth().weight(1f), s.filterDialect) { setInput(it) }
            else LogScreen(app, filter = { it.category != LogEntry.Category.CLI }, modifier = Modifier.fillMaxWidth().weight(1f), showCategoryFilter = false)
        }
    }

    confirm?.let { cmd ->
        AlertDialog(
            onDismissRequest = { confirm = null }, shape = BauhausCornerShape,
            title = { Text(tr("Bitte bestätigen")) },
            text = { Text(tr("„{0}“ an „{1}“ senden? Der Befehl startet neu, setzt zurück oder ändert die Firmware/Identität.", cmd, s.repeaterName)) },
            confirmButton = { TextButton(onClick = { confirm = null; doSend(cmd) }) { Text(tr("Ausführen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Abbrechen")) } }
        )
    }
}

@Composable
private fun SuggestionRow(e: CliAutocomplete.Entry, onClick: () -> Unit) {
    val bc = LocalBauhausColors.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(e.syntax, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            color = if (e.dangerous) bc.signalRed else MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(280.dp))
        Text(tr(e.description), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** Transkript: › Befehl, darunter die Antwort (mehrzeilig), Fehler rot, laufende Abfragen „…“. */
@Composable
fun CliTranscriptList(items: List<CliExchange>, modifier: Modifier = Modifier) {
    val bc = LocalBauhausColors.current
    val listState = rememberLazyListState()
    val fmt = remember { SimpleDateFormat("HH:mm:ss") }
    LaunchedEffect(items.size, items.lastOrNull()?.done) { if (items.isNotEmpty()) listState.scrollToItem(items.size - 1) }
    if (items.isEmpty()) { Box(modifier) { EmptyBox(tr("Noch keine Befehle – unten eingeben oder rechts aus der Hilfe übernehmen.")) }; return }
    SelectionContainer(modifier) {
        ScrollLazyList(Modifier.fillMaxSize(), state = listState) {
            items(items, key = { it.id }) { e ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(fmt.format(Date(e.timeMs)), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("  › ", fontFamily = FontFamily.Monospace, color = bc.signalRed, fontWeight = FontWeight.Bold)
                        Text(e.command, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        if (e.source == CliSource.APP) { Spacer(Modifier.width(8.dp)); Text(tr("App/KI"), fontSize = 10.sp, color = bc.ochre) }
                        if (e.done) { Spacer(Modifier.width(8.dp)); Text("${e.durationMs} ms", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    val body = when {
                        !e.done -> "…"
                        e.error != null && e.reply != null -> e.reply
                        e.error != null -> tr(e.error)
                        else -> e.reply ?: ""
                    }
                    Text(body, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.padding(start = 86.dp),
                        color = when { !e.done -> MaterialTheme.colorScheme.onSurfaceVariant; e.error != null -> bc.signalRed; else -> bc.successGreen })
                }
            }
        }
    }
}

/** Befehls-Hilfe: Suchfeld und darunter eine ruhige Liste (Befehl fett + einzeilige Beschreibung), Klick = ins Eingabefeld. */
@Composable
fun CliHelpPanel(usbDirect: Boolean, modifier: Modifier = Modifier, dialect: FilterDialect = FilterDialect.LEGACY, onPick: (String) -> Unit) {
    val bc = LocalBauhausColors.current
    var filter by remember { mutableStateOf("") }
    val entries = remember(filter, usbDirect, dialect) { CliConsoleRules.helpList(filter, usbDirect, dialect) { tr(it) } }
    BauhausCard(modifier, title = tr("Befehls-Hilfe"), edge = bc.successGreen) {
        CompactTextField(filter, { filter = it }, label = { Text(tr("Befehl oder Stichwort suchen")) }, singleLine = true, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth())
        Gap(6)
        if (entries.isEmpty()) EmptyBox(tr("Kein passender Befehl."))
        ScrollColumn(Modifier.fillMaxWidth().weight(1f)) {
            entries.forEach { e ->
                Row(Modifier.fillMaxWidth().clickable { onPick(e.insertText) }.padding(vertical = 3.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(e.syntax, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        color = if (e.dangerous) bc.signalRed else MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(10.dp))
                    Text(tr(e.description), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
