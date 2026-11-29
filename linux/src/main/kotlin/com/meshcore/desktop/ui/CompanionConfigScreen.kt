package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.width
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.CompanionConfigChange
import com.meshcore.desktop.session.CompanionConfigRules
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.repeater.service.CompanionProtocol
import com.meshcore.desktop.session.MapStart
import com.meshcore.desktop.session.PositionRules
import com.meshcore.desktop.session.RadioParams
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.components.BauhausSwitch
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.InlineRefreshIcon
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * COMPANION-NODE → Node-Konfiguration: Name, Funkprofil, Sendeleistung, Advert-Position, Pfad-Hash-Modus, Kontakt-Verhalten
 * und Advert senden. Werte werden beim Öffnen neu eingelesen; Speichern geht ohne Rückfrage direkt an den Node.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanionConfigScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val c = s.companion
    val pos = s.companionPosition?.takeIf { PositionRules.isSet(it.first, it.second) }

    var reading by remember { mutableStateOf(false) }
    LaunchedEffect(s.companionActive) {
        if (s.companionActive) { reading = true; try { app.session.refreshCompanionSettings() } finally { reading = false } }
    }

    // Eingaben (beim Einlesen neuer Werte zurückgesetzt)
    var name by remember(c?.name) { mutableStateOf(c?.name ?: "") }
    var freq by remember(c?.freqMhz) { mutableStateOf(c?.freqMhz?.let { String.format(Locale.US, "%.3f", it) } ?: "") }
    var bw by remember(c?.bwKhz) { mutableStateOf(c?.bwKhz?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() } ?: "") }
    var sf by remember(c?.sf) { mutableStateOf(c?.sf?.toString() ?: "") }
    var cr by remember(c?.cr) { mutableStateOf(c?.cr?.toString() ?: "") }
    var tx by remember(c?.txPowerDbm) { mutableStateOf(c?.txPowerDbm?.toString() ?: "") }
    var latText by remember(pos) { mutableStateOf(pos?.first?.let(PositionRules::format) ?: "") }
    var lonText by remember(pos) { mutableStateOf(pos?.second?.let(PositionRules::format) ?: "") }

    var pin by remember { mutableStateOf("") }
    var importText by remember { mutableStateOf("") }
    var askExport by remember { mutableStateOf(false) }
    var askImport by remember { mutableStateOf(false) }
    // Exportierter Schlüssel: nur solange der Dialog offen ist; beim Verlassen der Ansicht verworfen
    var shownKey by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { shownKey = null } }
    var busy by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<Pair<String, Pair<String, Boolean>>?>(null) }   // Abschnitt → (Text, Fehler?)

    fun apply(section: String, change: CompanionConfigChange) {
        val problems = CompanionConfigRules.validate(change, c)
        if (problems.isNotEmpty()) { msg = section to (problems.joinToString(" · ") { tr(it) } to true); return }
        // Vom Nutzer selbst ausgelöst: direkt speichern (Bestätigung nur für KI-Aufrufe und destruktive Aktionen)
        busy = section; msg = null
        scope.launch {
            val r = app.session.setCompanionConfig(change)
            msg = section to (if (r.ok) tr("Gespeichert.") to false else tr("Fehlgeschlagen: {0}", r.errors.joinToString(" · ") { tr(it) }) to true)
            busy = null
        }
    }

    fun sendAdvert(flood: Boolean) {
        busy = "advert"; msg = null
        scope.launch {
            val r = app.session.sendCompanionAdvert(flood)
            msg = "advert" to (if (r.ok) tr("Advert gesendet.") to false else tr("Fehlgeschlagen: {0}", r.errors.joinToString(" · ")) to true)
            busy = null
        }
    }

    @Composable
    fun androidx.compose.foundation.layout.ColumnScope.Result(section: String) {
        msg?.takeIf { it.first == section }?.let { (_, m) -> Gap(6); HintText(m.first, if (m.second) bc.signalRed else bc.successGreen) }
    }

    @Composable
    fun androidx.compose.foundation.layout.ColumnScope.SaveButton(section: String, enabled: Boolean, onClick: () -> Unit) {
        Gap(8)
        BusyButton(busy = busy == section, onClick = onClick, containerColor = bc.cobalt, busyText = tr("Speichere…"),
            enabled = enabled && busy == null && s.companionActive, modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Auf dem Node speichern")) }
        Result(section)
    }

    val radioIn = run {
        val f = freq.replace(',', '.').toDoubleOrNull(); val b = bw.replace(',', '.').toDoubleOrNull()
        val sfi = sf.toIntOrNull(); val cri = cr.toIntOrNull()
        if (f != null && b != null && sfi != null && cri != null) RadioParams(f, b, sfi, cri) else null
    }
    val radioChanged = radioIn != null && (c?.freqMhz == null || kotlin.math.abs(radioIn.freqMhz - c.freqMhz) > 0.0005 ||
        kotlin.math.abs(radioIn.bwKhz - (c.bwKhz ?: 0.0)) > 0.05 || radioIn.sf != c.sf || radioIn.cr != c.cr)
    val lat = PositionRules.parse(latText); val lon = PositionRules.parse(lonText)
    val posValid = PositionRules.validLat(lat) && PositionRules.validLon(lon)

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Node-Name"), edge = bc.cobalt, trailing = {
                InlineRefreshIcon(onClick = { scope.launch { reading = true; try { app.session.refreshCompanionSettings() } finally { reading = false } } }, busy = reading)
            }) {
                CompactTextField(name, { name = it }, label = { Text(tr("Name (höchstens 31 Byte)")) }, singleLine = true,
                    isError = name.toByteArray(Charsets.UTF_8).size > 31 || name.isBlank(), modifier = Modifier.fillMaxWidth())
                Gap(4); HintText(tr("{0} / 31 Byte", name.toByteArray(Charsets.UTF_8).size))
                SaveButton("name", name.isNotBlank() && name.trim() != c?.name) { apply("name", CompanionConfigChange(name = name.trim())) }
            }
            BauhausCard(title = tr("Funkprofil (LoRa)"), edge = bc.signalRed) {
                HintText(tr("Aktuell: {0}", c?.freqMhz?.let { RadioParams(it, c.bwKhz ?: 0.0, c.sf ?: 0, c.cr ?: 0).label } ?: "—"))
                CompanionConfigRules.presetOf(c)?.let { Gap(2); HintText(tr("Entspricht: {0}", it.label), bc.successGreen) }
                Gap(8)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompanionConfigRules.PRESETS.forEach { p ->
                        val sel = radioIn == p.radio
                        PresetChip(p.label.substringBefore(" ("), sel, {
                            freq = String.format(Locale.US, "%.3f", p.radio.freqMhz)
                            bw = if (p.radio.bwKhz % 1.0 == 0.0) p.radio.bwKhz.toInt().toString() else p.radio.bwKhz.toString()
                            sf = p.radio.sf.toString(); cr = p.radio.cr.toString()
                        })
                    }
                }
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactTextField(freq, { freq = it }, label = { Text(tr("Frequenz (MHz)")) }, modifier = Modifier.weight(1.3f),
                        isError = freq.replace(',', '.').toDoubleOrNull()?.let { it in 150.0..2500.0 } != true)
                    CompactTextField(bw, { bw = it }, label = { Text(tr("Bandbreite (kHz)")) }, modifier = Modifier.weight(1f),
                        isError = bw.replace(',', '.').toDoubleOrNull()?.let { it in 7.0..500.0 } != true)
                }
                Gap(6)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactTextField(sf, { sf = it }, label = { Text("SF (5–12)") }, modifier = Modifier.weight(1f), isError = sf.toIntOrNull()?.let { it in 5..12 } != true)
                    CompactTextField(cr, { cr = it }, label = { Text("CR (5–8)") }, modifier = Modifier.weight(1f), isError = cr.toIntOrNull()?.let { it in 5..8 } != true)
                }
                Gap(6)
                HintText(tr("Achtung: Mit einem anderen Funkprofil hört der Node das bisherige Mesh nicht mehr."), bc.ochre)
                SaveButton("radio", radioIn != null && radioChanged) { radioIn?.let { apply("radio", CompanionConfigChange(radio = it)) } }
            }
            BauhausCard(title = tr("Sendeleistung"), edge = bc.signalRed) {
                CompactTextField(tx, { tx = it }, label = { Text(tr("TX-Leistung (dBm, −9 … {0})", c?.maxTxPowerDbm ?: "?")) }, modifier = Modifier.fillMaxWidth(),
                    isError = tx.toIntOrNull()?.let { it in -9..(c?.maxTxPowerDbm ?: 30) } != true)
                Gap(4); HintText(tr("Die gesetzlichen Grenzwerte (ERP) berechnet das Menü „Antenne & EIRP“ im Repeater-Bereich."))
                SaveButton("tx", tx.toIntOrNull() != null && tx.toIntOrNull() != c?.txPowerDbm) { apply("tx", CompanionConfigChange(txPowerDbm = tx.toInt())) }
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Standort (Advert-Position)"), edge = bc.cobalt) {
                val start = remember(pos) {
                    val known = s.contacts.filter { PositionRules.isSet(it.gpsLat, it.gpsLon) }.map { it.gpsLat to it.gpsLon }
                    MapStart.choose(pos?.first, pos?.second, known, java.util.TimeZone.getDefault().id)
                }
                var view by remember(start) { mutableStateOf(Triple(start.lat, start.lon, start.zoom)) }
                OsmMapView(view.first, view.second, view.third, if (posValid) lat!! to lon!! else null, points = emptyList(),
                    markerLabel = c?.name?.ifBlank { null },
                    onViewChange = { a, b, z -> view = Triple(a, b, z) },
                    onPick = { a, b -> latText = PositionRules.format(a); lonText = PositionRules.format(b) },
                    modifier = Modifier.fillMaxWidth().height(230.dp))
                Gap(4); HintText(tr("Klick in die Karte übernimmt die Position."))
                Gap(6)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactTextField(latText, { latText = it }, label = { Text(tr("Breitengrad (lat)")) }, modifier = Modifier.weight(1f),
                        isError = latText.isNotBlank() && !PositionRules.validLat(lat),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                    CompactTextField(lonText, { lonText = it }, label = { Text(tr("Längengrad (lon)")) }, modifier = Modifier.weight(1f),
                        isError = lonText.isNotBlank() && !PositionRules.validLon(lon),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                }
                Gap(4); HintText(tr("0 / 0 = keine Position im Advert."))
                SaveButton("pos", posValid) { apply("pos", CompanionConfigChange(lat = lat, lon = lon)) }
            }
            BauhausCard(title = tr("Pfad-Hash-Modus"), edge = bc.cobalt) {
                HintText(tr("Größe der Pfad-Hashes in gefluteten Paketen: 0 = 1 Byte, 1 = 2 Byte, 2 = 3 Byte."))
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 1, 2).forEach { m ->
                        SegmentButton("$m", c?.pathHashMode == m, { if (m != c?.pathHashMode) apply("phm", CompanionConfigChange(pathHashMode = m)) }, Modifier.weight(1f))
                    }
                }
                if (c?.pathHashMode == null) { Gap(4); HintText(tr("Firmware meldet keinen Pfad-Hash-Modus.")) }
                Result("phm")
            }
            BauhausCard(title = tr("Kontakte & Advert"), edge = bc.cobalt) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Neue Kontakte automatisch hinzufügen (Auto-Add)"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    BauhausSwitch(checked = c?.manualAddContacts == false, onCheckedChange = { on -> apply("other", CompanionConfigChange(manualAddContacts = !on)) },
                        activeColor = bc.cobalt)
                }
                HintText(tr("An: Der Node übernimmt jedes empfangene Advert automatisch in die Kontaktliste."))
                if (c?.manualAddContacts == true) {
                    val cfg = c.autoaddConfig
                    if (cfg == null) { Gap(4); HintText(tr("Firmware meldet keine Auto-Add-Typen.")) }
                    else {
                        Gap(6)
                        Text(tr("Trotzdem automatisch hinzufügen:"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Gap(4)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(CompanionProtocol.AUTO_ADD_CHAT to tr("Chat"), CompanionProtocol.AUTO_ADD_REPEATER to tr("Repeater"),
                                CompanionProtocol.AUTO_ADD_ROOM to tr("Room"), CompanionProtocol.AUTO_ADD_SENSOR to tr("Sensor"),
                                CompanionProtocol.AUTO_ADD_OVERWRITE_OLDEST to tr("Älteste überschreiben, wenn voll")).forEach { (bit, label) ->
                                SegmentButton(label, cfg and bit != 0, { apply("other", CompanionConfigChange(autoaddConfig = cfg xor bit)) }, Modifier, color = bc.cobalt)
                            }
                        }
                    }
                }
                Result("other")
                Gap(10)
                Text(tr("Eigenes Advert senden"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Gap(6)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { sendAdvert(false) }, enabled = busy == null && s.companionActive, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Zero-Hop")) }
                    OutlinedButton(onClick = { sendAdvert(true) }, enabled = busy == null && s.companionActive, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Flood")) }
                }
                Result("advert")
            }
            BauhausCard(title = tr("Telemetrie teilen"), edge = bc.cobalt) {
                HintText(tr("Wer Telemetrie dieses Nodes abfragen darf: niemand, nur Favoriten oder alle."))
                val (tb, tl, te) = CompanionProtocol.telemetryModesOf(c?.telemetryModes ?: 0)
                listOf(Triple(tr("Akku & Status"), tb, 0), Triple(tr("Standort"), tl, 1), Triple(tr("Sensoren"), te, 2)).forEach { (label, cur, kind) ->
                    Gap(6)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, fontSize = 13.sp, modifier = Modifier.width(110.dp))
                        listOf(CompanionProtocol.TELEM_DENY to tr("Niemand"), CompanionProtocol.TELEM_FAVOURITES to tr("Favoriten"), CompanionProtocol.TELEM_ALL to tr("Alle")).forEach { (m, l) ->
                            SegmentButton(l, c?.telemetryModes != null && cur == m, {
                                if (m != cur) apply("tel", when (kind) { 0 -> CompanionConfigChange(telemetryBase = m); 1 -> CompanionConfigChange(telemetryLoc = m); else -> CompanionConfigChange(telemetryEnv = m) })
                            }, Modifier.weight(1f), color = bc.cobalt)
                        }
                    }
                }
                Result("tel")
            }
            BauhausCard(title = tr("BLE-Kopplungs-PIN"), edge = bc.ochre) {
                CompactTextField(pin, { v -> pin = v.filter { it.isDigit() }.take(6) }, label = { Text(tr("Neue PIN (6 Ziffern)")) }, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    isError = pin.isNotEmpty() && pin.toIntOrNull()?.let { it in 100_000..999_999 } != true)
                Gap(4); HintText(tr("Nach dem Ändern muss das Gerät per Bluetooth neu gekoppelt werden (alte Kopplung in den Bluetooth-Einstellungen entfernen)."))
                SaveButton("pin", pin.toIntOrNull()?.let { it in 100_000..999_999 } == true) { apply("pin", CompanionConfigChange(devicePin = pin.toInt())); pin = "" }
            }
            BauhausCard(title = tr("Identität (privater Schlüssel)"), edge = bc.signalRed) {
                HintText(tr("Der private Schlüssel ist die Identität des Nodes. Wer ihn kennt, kann sich als dieser Node ausgeben. Er wird nie gespeichert, protokolliert oder an die KI-Brücke gegeben."), bc.ochre)
                Gap(8)
                OutlinedButton(onClick = { askExport = true }, enabled = busy == null && s.companionActive, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Privaten Schlüssel anzeigen (Export)…"))
                }
                Gap(10)
                CompactTextField(importText, { importText = it }, label = { Text(tr("Schlüssel importieren (128 Hex-Zeichen)")) }, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    isError = importText.isNotBlank() && CompanionProtocol.parsePrivateKeyHex(importText) == null)
                Gap(6)
                OutlinedButton(onClick = { askImport = true }, enabled = busy == null && s.companionActive && CompanionProtocol.parsePrivateKeyHex(importText) != null,
                    shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) { Text(tr("Schlüssel importieren…"), color = bc.signalRed) }
                Result("key")
            }
        }
    }

    if (askExport) {
        AlertDialog(
            onDismissRequest = { askExport = false }, shape = BauhausCornerShape,
            title = { Text(tr("Privaten Schlüssel anzeigen?")) },
            text = { Text(tr("Der Schlüssel erscheint im Klartext auf dem Bildschirm. Nur anzeigen, wenn niemand mitliest und du ihn sicher aufbewahren willst (z. B. Passwort-Manager).")) },
            confirmButton = { TextButton(onClick = {
                askExport = false; busy = "key"; msg = null
                scope.launch {
                    when (val r = app.session.exportCompanionPrivateKey()) {
                        is DeviceSession.KeyExport.Key -> if (r.bytes.size == CompanionProtocol.PRV_KEY_SIZE) shownKey = r.bytes.joinToString("") { "%02x".format(it) }
                            else msg = "key" to (tr("Unvollständige Antwort vom Node.") to true)
                        DeviceSession.KeyExport.Disabled -> msg = "key" to (tr("Die Firmware dieses Nodes erlaubt keinen Schlüssel-Export.") to true)
                        is DeviceSession.KeyExport.Error -> msg = "key" to (tr("Fehlgeschlagen: {0}", CompanionProtocol.errorName(r.code)) to true)
                        DeviceSession.KeyExport.Timeout -> msg = "key" to (tr("Keine Antwort vom Companion.") to true)
                    }
                    busy = null
                }
            }) { Text(tr("Anzeigen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { askExport = false }) { Text(tr("Abbrechen")) } }
        )
    }
    shownKey?.let { key ->
        AlertDialog(
            onDismissRequest = { shownKey = null }, shape = BauhausCornerShape,
            title = { Text(tr("Privater Schlüssel von „{0}“", c?.name ?: "")) },
            text = {
                androidx.compose.foundation.layout.Column {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(key.chunked(32).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    }
                    Gap(8)
                    HintText(tr("Wird beim Schließen sofort verworfen."), bc.ochre)
                }
            },
            confirmButton = { TextButton(onClick = { copyToClipboard(key) }) { Text(tr("Kopieren")) } },
            dismissButton = { TextButton(onClick = { shownKey = null }) { Text(tr("Schließen"), fontWeight = FontWeight.Bold) } }
        )
    }
    if (askImport) {
        AlertDialog(
            onDismissRequest = { askImport = false }, shape = BauhausCornerShape,
            title = { Text(tr("Identität des Nodes ersetzen?")) },
            text = { Text(tr("Der Node übernimmt den neuen privaten Schlüssel und damit einen anderen Public Key. Andere Nodes kennen ihn danach unter der alten Identität nicht mehr: Direktnachrichten, Repeater-Logins (ACL) und Pfade müssen neu aufgebaut werden. Die alte Identität ist ohne Export unwiederbringlich verloren.")) },
            confirmButton = { TextButton(onClick = {
                askImport = false
                val key = CompanionProtocol.parsePrivateKeyHex(importText) ?: return@TextButton
                busy = "key"; msg = null
                scope.launch {
                    val r = app.session.importCompanionPrivateKey(key)
                    key.fill(0)
                    if (r.ok) importText = ""
                    msg = "key" to (if (r.ok) tr("Neue Identität übernommen. Public Key: {0}", app.session.state.value.companion?.publicKeyHex?.take(16) ?: "?") to false
                        else tr("Fehlgeschlagen: {0}", r.errors.joinToString(" · ") { tr(it) }) to true)
                    busy = null
                }
            }) { Text(tr("Identität ersetzen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { askImport = false }) { Text(tr("Abbrechen")) } }
        )
    }
}

/**
 * Funkprofil-Preset: 12 sp, knappe Polsterung, kein Abschneiden (die Labels sind länger als SegmentButton-Text).
 * Ausgewählt = Kobalt-Rahmen und -Fläche wie SegmentButton.
 */
@Composable
private fun PresetChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val bc = LocalBauhausColors.current
    androidx.compose.foundation.layout.Box(
        Modifier
            .background(if (selected) bc.cobalt.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent, BauhausCornerShape)
            .border(1.dp, if (selected) bc.cobalt else MaterialTheme.colorScheme.outline, BauhausCornerShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1, softWrap = false,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) bc.cobalt else MaterialTheme.colorScheme.onSurface)
    }
}
