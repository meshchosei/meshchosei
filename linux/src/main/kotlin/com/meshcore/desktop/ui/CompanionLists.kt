package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.CompanionConfigRules
import com.meshcore.desktop.session.NearbyFilter
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.MeshContact
import com.meshcore.repeater.ui.components.InlineRefreshIcon
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date

/** Filter-Chips der Kontaktliste: 0 = alle, sonst ADV_TYPE (2 Repeater, 1 Chat, 3 Room, 4 Sensor). */
internal val CONTACT_FILTERS = listOf(0 to "Alle", 2 to "Repeater", 1 to "Nodes", 3 to "Rooms", 4 to "Sensoren")

/** Durchsuchbare Kontaktliste des Companions mit Pfad-Reset und Löschen (jeweils nach Bestätigung). */
@Composable
fun CompanionContactsCard(app: AppController, modifier: Modifier = Modifier) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(0) }   // 0 = alle, sonst ADV_TYPE
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<Pair<String, MeshContact>?>(null) }   // "reset" | "delete"
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busy by remember { mutableStateOf(false) }

    val list = s.contacts.filter { (type == 0 || it.type == type) && NearbyFilter.matches(filter, it.name, it.pubKeyHex) }
    val sel = list.firstOrNull { it.pubKeyHex == selectedKey }

    BauhausCard(modifier, title = tr("Kontakte im Companion ({0})", list.size), edge = bc.cobalt, trailing = {
        InlineRefreshIcon(onClick = { scope.launch { app.session.refreshContacts() } }, busy = s.contactsLoading)
    }) {
        // Suchfeld eigene Zeile (volle Breite) – in einer Zeile mit den Chips wurde es in der 50/50-Spalte zu einem
        // schmalen, hohen leeren Kästchen gequetscht. Darunter gleich breite, gleich hohe Typ-Chips.
        CompactTextField(filter, { filter = it }, label = { Text(tr("Suchen (Name oder Key)")) }, modifier = Modifier.fillMaxWidth())
        Gap(6)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            CONTACT_FILTERS.forEach { (t, l) -> SegmentButton(tr(l), type == t, { type = t }, Modifier.weight(1f), color = bc.cobalt) }
        }
        Gap(6)
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            listOf(tr("Name") to 0, tr("Typ") to 80, tr("Key-Präfix") to 120, tr("Pfad") to 80).forEach { (h, w) ->
                Text(h, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = if (w > 0) Modifier.width(w.dp) else Modifier.weight(1f))
            }
        }
        if (list.isEmpty()) { Gap(); EmptyBox(if (s.contacts.isEmpty()) tr("Keine Kontakte eingelesen.") else tr("Kein Kontakt passt zur Suche.")) }
        KeyboardList(list, list.indexOfFirst { it.pubKeyHex == selectedKey }, onSelect = { i -> selectedKey = list.getOrNull(i)?.pubKeyHex; msg = null },
            key = { it.pubKeyHex }, modifier = Modifier.fillMaxWidth().weight(1f)) { c, isSel, select ->
            Row(Modifier.fillMaxWidth().background(if (isSel) bc.cobalt.copy(alpha = 0.16f) else Color.Transparent).clickable { select() }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                Text(tr(CompanionConfigRules.contactType(c.type)), modifier = Modifier.width(80.dp), fontSize = 12.sp,
                    color = if (c.isRepeater) bc.successGreen else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(c.pubKeyHex.take(12), fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.width(120.dp))
                Text(tr(CompanionConfigRules.pathText(c.outPathLen)), fontSize = 12.sp, modifier = Modifier.width(80.dp))
            }
        }
        Gap(6)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(sel?.let { "${it.name} · ${it.pubKeyHex.take(12)}" } ?: tr("Kontakt auswählen für Aktionen"), fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            OutlinedButton(onClick = { sel?.let { ask = "reset" to it } }, enabled = sel != null && !busy, shape = BauhausCornerShape) { Text(tr("Pfad zurücksetzen")) }
            OutlinedButton(onClick = { sel?.let { ask = "delete" to it } }, enabled = sel != null && !busy, shape = BauhausCornerShape) { Text(tr("Löschen"), color = bc.signalRed) }
        }
        msg?.let { (m, err) -> Gap(4); HintText(m, if (err) bc.signalRed else bc.successGreen) }
    }

    ask?.let { (what, c) ->
        AlertDialog(
            onDismissRequest = { ask = null }, shape = BauhausCornerShape,
            title = { Text(if (what == "reset") tr("Pfad zu „{0}“ zurücksetzen?", c.name) else tr("Kontakt „{0}“ löschen?", c.name)) },
            text = { Text(if (what == "reset") tr("Der Companion vergisst den gelernten Pfad; die nächste Nachricht an diesen Kontakt geht per Flood.")
                else tr("Der Kontakt wird im Companion-Node gelöscht. Er erscheint erst wieder nach seinem nächsten Advert.")) },
            confirmButton = { TextButton(onClick = {
                ask = null; busy = true
                scope.launch {
                    val r = if (what == "reset") app.session.resetContactPath(c.pubKeyHex) else app.session.removeContact(c.pubKeyHex)
                    msg = if (r.ok) (if (what == "reset") tr("Pfad zurückgesetzt.") else tr("Kontakt gelöscht.")) to false
                        else tr("Fehlgeschlagen: {0}", r.errors.joinToString(" · ")) to true
                    if (r.ok && what == "delete") selectedKey = null
                    busy = false
                }
            }) { Text(if (what == "reset") tr("Zurücksetzen") else tr("Löschen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(tr("Abbrechen")) } }
        )
    }
}

/** Vom Companion entschlüsselte Kanal- und Direktnachrichten dieser Verbindung (rein empfangen). */
@Composable
fun CompanionMessagesCard(app: AppController, modifier: Modifier = Modifier) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    var kind by remember { mutableStateOf(0) }   // 0 alle, 1 Kanal, 2 direkt
    val fmt = remember { SimpleDateFormat("HH:mm:ss") }
    val list = s.messages.filter { kind == 0 || (kind == 1) == it.channel }.asReversed()

    BauhausCard(modifier, title = tr("Empfangene Nachrichten ({0})", list.size), edge = bc.cobalt, trailing = {
        TextButton(onClick = { app.session.clearCompanionMessages() }, enabled = s.messages.isNotEmpty(), shape = BauhausCornerShape) { Text(tr("Verlauf leeren")) }
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to tr("Alle"), 1 to tr("Kanäle"), 2 to tr("Direkt")).forEach { (k, l) -> SegmentButton(l, kind == k, { kind = k }, Modifier.width(100.dp), color = bc.cobalt) }
        }
        Gap(6)
        HintText(tr("Vom Companion entschlüsselt und aus seiner Warteschlange abgeholt – meshchōsei sendet nichts. Der Verlauf gilt nur für diese Verbindung."))
        Gap(6)
        if (list.isEmpty()) { EmptyBox(tr("Noch keine Nachrichten empfangen.")); return@BauhausCard }
        SelectionContainer {
            ScrollLazyList(Modifier.fillMaxWidth().weight(1f)) {
                items(list) { m ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        val where = if (m.channel) tr("Kanal {0}", m.channelIdx ?: "?") + (s.channelNames[m.channelIdx]?.let { " · $it" } ?: "")
                            else tr("Direkt von {0}", m.senderPrefix?.let { p -> s.contacts.firstOrNull { it.pubKeyHex.startsWith(p, true) }?.name ?: p } ?: "?")
                        val route = if (m.direct) tr("direkt") else tr("{0} Hops", m.hops ?: "?")
                        Text("${fmt.format(Date(m.receivedAtMs))} · $where · $route" + (m.snr?.let { " · SNR %+.1f dB".format(java.util.Locale.US, it) } ?: ""),
                            fontSize = 11.sp, color = if (m.channel) bc.cobalt else bc.ochre, fontFamily = FontFamily.Monospace)
                        Row {
                            m.sender?.let { Text("$it: ", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                            Text(m.body, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}
