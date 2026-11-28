package com.meshcore.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.MapStart
import com.meshcore.desktop.session.PositionRules
import com.meshcore.desktop.session.RepeaterValueRules
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.LiveScanRules
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch

/**
 * Position & Karte (Repeater): Koordinaten auf einer OSM-Karte wählen und als `set lat`/`set lon` speichern.
 * Startposition: eigene Koordinaten → Schwerpunkt bekannter Repeater (Kontakte mit Position, Nachbarn bevorzugt) →
 * Zeitzone. Keine Geo-Abfrage über das Netz (würde die IP-Adresse an einen Dritten senden).
 */
@Composable
fun PositionScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(s.target?.pubKeyHex, s.role) {
        val need = listOf("name", "lat", "lon", "gps").filter { s.repeaterConfig[it] == null }
        if (s.repeaterActive && need.isNotEmpty()) app.session.readRepeaterConfig(need)
    }

    val ownLat = PositionRules.parse(s.repeaterConfig["lat"]); val ownLon = PositionRules.parse(s.repeaterConfig["lon"])
    // Bekannte Repeater mit Position: zuerst die direkten Nachbarn, sonst alle Repeater-Kontakte des Companions
    val known = s.contacts.filter { it.isRepeater && PositionRules.isSet(it.gpsLat, it.gpsLon) && !LiveScanRules.sameKey(it.pubKeyHex, s.target?.pubKeyHex) }
    val neighborContacts = known.filter { c -> s.neighbors.any { LiveScanRules.sameKey(it.keyPrefix, c.pubKeyHex) } }.ifEmpty { known }
    val start = remember(ownLat, ownLon, neighborContacts.size) {
        MapStart.choose(ownLat, ownLon, neighborContacts.map { it.gpsLat to it.gpsLon }, java.util.TimeZone.getDefault().id)
    }
    var view by remember(start) { mutableStateOf(Triple(start.lat, start.lon, start.zoom)) }
    var latText by remember(ownLat) { mutableStateOf(if (PositionRules.isSet(ownLat, ownLon)) PositionRules.format(ownLat!!) else "") }
    var lonText by remember(ownLon) { mutableStateOf(if (PositionRules.isSet(ownLat, ownLon)) PositionRules.format(ownLon!!) else "") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val lat = PositionRules.parse(latText); val lon = PositionRules.parse(lonText)
    val valid = PositionRules.validLat(lat) && PositionRules.validLon(lon)
    val marker = if (valid) lat!! to lon!! else null
    val changed = valid && (ownLat == null || ownLon == null || PositionRules.format(lat!!) != PositionRules.format(ownLat) || PositionRules.format(lon!!) != PositionRules.format(ownLon))

    Row(horizontalArrangement = CardSpacing) {
        BauhausCard(Modifier.weight(1.7f).fillMaxHeight(), title = tr("Karte"), edge = bc.successGreen) {
            if (start.approximate && !PositionRules.isSet(lat, lon)) {
                HintText(when (start.source) {
                    MapStart.Source.NEIGHBORS -> tr("Ungefähre Startposition: Schwerpunkt von {0} bekannten Repeatern.", neighborContacts.size)
                    MapStart.Source.TIMEZONE -> tr("Ungefähre Startposition: aus der Zeitzone ({0}).", java.util.TimeZone.getDefault().id)
                    else -> tr("Ungefähre Startposition.")
                }, bc.ochre)
                Gap(6)
            }
            OsmMapView(view.first, view.second, view.third, marker,
                // Einstellungs-Karte: nur der aktive Repeater – keine fremden Pins (Namen anderer Repeater am Marker
                // haben verwechselt, wer gerade bearbeitet wird). Nachbarn dienen nur der Startposition.
                points = emptyList(),
                markerLabel = s.repeaterName.ifBlank { null },
                onViewChange = { a, b, z -> view = Triple(a, b, z) },
                onPick = { a, b -> latText = PositionRules.format(a); lonText = PositionRules.format(b); msg = null },
                modifier = Modifier.fillMaxWidth().weight(1f))
            Gap(6)
            HintText(tr("Klick setzt den Marker · Ziehen verschiebt · Mausrad, Doppelklick oder +/− zoomen."))
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Position von {0}", s.repeaterName), edge = bc.signalRed) {
                Text(tr("Gespeichert"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (PositionRules.isSet(ownLat, ownLon)) "${PositionRules.format(ownLat!!)}, ${PositionRules.format(ownLon!!)}" else tr("keine (0.0 / 0.0)"),
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1, softWrap = false)
                Gap(8)
                CompactTextField(latText, { latText = it; msg = null }, label = { Text(tr("Breitengrad (lat)")) }, singleLine = true, shape = BauhausCornerShape,
                    isError = latText.isNotBlank() && !PositionRules.validLat(lat), modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                Gap(6)
                CompactTextField(lonText, { lonText = it; msg = null }, label = { Text(tr("Längengrad (lon)")) }, singleLine = true, shape = BauhausCornerShape,
                    isError = lonText.isNotBlank() && !PositionRules.validLon(lon), modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { marker?.let { view = Triple(it.first, it.second, maxOf(view.third, 13)) } }, enabled = marker != null,
                        shape = BauhausCornerShape, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text(tr("Zentrieren"), maxLines = 1, softWrap = false) }
                    OutlinedButton(onClick = { latText = ownLat?.let(PositionRules::format) ?: ""; lonText = ownLon?.let(PositionRules::format) ?: ""; msg = null },
                        enabled = changed, shape = BauhausCornerShape, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text(tr("Zurücksetzen"), maxLines = 1, softWrap = false) }
                }
                if (valid) { Gap(6); HintText(tr("Befehle: {0}", PositionRules.commands(lat!!, lon!!).joinToString(" · "))) }
                Gap(10)
                BusyButton(busy = busy, onClick = {
                    busy = true; msg = null
                    scope.launch {
                        val r = app.session.saveRepeaterPosition(lat!!, lon!!)
                        msg = if (r.size == 2 && r.all { it.ok }) tr("Gespeichert.") to false
                              else tr("Fehlgeschlagen bei „{0}“: {1}", r.last().command, r.last().reply ?: tr(r.last().error ?: "?")) to true
                        busy = false
                    }
                }, containerColor = bc.signalRed, enabled = valid && changed && s.repeaterActive, busyText = tr("Sende…"),
                    modifier = Modifier.fillMaxWidth().height(CONTROL_HEIGHT)) { Text(tr("Position speichern"), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
                msg?.let { (m, err) -> Gap(8); HintText(m, if (err) bc.signalRed else bc.successGreen) }
            }
            GpsCard(app)
        }
    }
}

/** GPS-Status (`get gps`) mit Umschalter `gps on|off`. */
@Composable
private fun GpsCard(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val raw = s.repeaterConfig["gps"]
    val spec = RepeaterValueRules.spec("gps", raw ?: "")
    BauhausCard(title = tr("GPS"), edge = bc.successGreen) {
        // Statuszeile über die volle Kartenbreite (nicht in der schmalen Wertespalte umbrechen)
        Text(tr("Status"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(raw ?: "—", fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
        if (spec.kind == RepeaterValueRules.Kind.SWITCH) {
            Gap(8)
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf("on", "off").forEach { v ->
                    SegmentButton(v, raw != null && spec.value == v, {
                        if (!busy && spec.value != v) { busy = true; scope.launch { app.session.runCli(RepeaterValueRules.setCommand("gps", v)); app.session.readRepeaterConfig(listOf("gps")); busy = false } }
                    }, Modifier.width(80.dp), busy = busy && spec.value != v)
                    Spacer(Modifier.width(6.dp))
                }
            }
            Gap(6)
            HintText(tr("Mit GPS ermittelt der Repeater seine Position selbst; eine hier gesetzte Position kann dann überschrieben werden."))
        } else if (raw != null) { Gap(6); HintText(tr("Kein GPS-Modul.")) }
    }
}
