package com.meshcore.repeater.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionConfigRules
import com.meshcore.repeater.model.CompanionMessageRules
import com.meshcore.repeater.model.ConnectionState
import com.meshcore.repeater.model.RadioParams
import com.meshcore.repeater.service.CompanionCommandClient
import com.meshcore.repeater.service.CompanionProtocol
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.BusyOutlinedButton
import com.meshcore.repeater.ui.components.BauhausSwitch
import com.meshcore.repeater.ui.components.OsmTileMap
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.components.excludeFromDrawerGesture
import com.meshcore.repeater.ui.components.hintedVerticalScroll
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import com.meshcore.repeater.viewmodel.BusyKey
import com.meshcore.repeater.viewmodel.RepeaterViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Node-Konfiguration des per BLE/USB verbundenen Companion-Nodes (v2.0, übernommen aus der Linux-App v2.0):
 * Name, Funkprofil, Sendeleistung, Standort (Smartphone-GPS oder Karte), Pfad-Hash-Modus, Kontakte & Telemetrie,
 * BLE-PIN, privater Schlüssel (Export nur nach Bestätigung) und die vom Node entschlüsselten Nachrichten.
 */
@Composable
fun NodeConfigScreen(viewModel: RepeaterViewModel) {
    val bColors = LocalBauhausColors.current
    val info by viewModel.companionInfo.collectAsState()
    val connection by viewModel.connectionState.collectAsState()
    val caps by viewModel.deviceCapabilities.collectAsState()
    val busy by viewModel.busyActions.collectAsState()
    val position by viewModel.companionPosition.collectAsState()
    val battery by viewModel.companionBatteryMv.collectAsState()
    val contacts by viewModel.meshContacts.collectAsState()
    val active = connection is ConnectionState.Connected && caps.isCompanion && !caps.isDirectRepeater

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).hintedVerticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!active) {
            ConfigCard(tr("NODE-KONFIGURATION")) {
                Text(tr("Bitte zuerst einen Companion-Node per BLE oder USB verbinden."), fontSize = 13.sp)
            }
            return@Column
        }
        val ci = info
        // ------------------------------------------------------------------ Übersicht
        ConfigCard(tr("COMPANION-NODE")) {
            InfoLine(tr("Name"), ci?.name?.ifBlank { null } ?: "—")
            InfoLine(tr("Modell"), listOfNotNull(ci?.model?.ifBlank { null }, ci?.firmwareVersion?.ifBlank { null }).joinToString(" · ").ifBlank { "—" })
            InfoLine(tr("Akku"), battery?.let { "%.2f V".format(Locale.US, it / 1000.0) } ?: "—")
            InfoLine(tr("Kontakte"), "${contacts.size}${ci?.maxContacts?.let { " / $it" } ?: ""}")
            Text(tr("Public Key:"), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(ci?.publicKeyHex?.ifBlank { null } ?: tr("(wird gelesen …)"), fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BusyOutlinedButton(busy = BusyKey.NODE_REFRESH in busy, onClick = { viewModel.refreshCompanionSettings() }, color = bColors.cobalt, busyText = tr("Lese…"), modifier = Modifier.weight(1f)) { Text(tr("Neu lesen"), fontSize = 12.sp) }
                BusyOutlinedButton(busy = BusyKey.NODE_ADVERT in busy, onClick = { viewModel.sendCompanionAdvert(false) }, color = bColors.cobalt, busyText = tr("Sende…"), modifier = Modifier.weight(1f)) { Text(tr("Advert (Zero-Hop)"), fontSize = 12.sp) }
            }
            BusyOutlinedButton(busy = false, onClick = { viewModel.sendCompanionAdvert(true) }, enabled = BusyKey.NODE_ADVERT !in busy, color = bColors.cobalt, modifier = Modifier.fillMaxWidth()) { Text(tr("Advert ins ganze Mesh (Flood)"), fontSize = 12.sp) }
        }

        // ------------------------------------------------------------------ Name
        ConfigCard(tr("NODE-NAME")) {
            var name by remember(ci?.name) { mutableStateOf(ci?.name ?: "") }
            val bytes = name.trim().toByteArray(Charsets.UTF_8).size
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Name (höchstens 31 Byte)"), fontSize = 12.sp) }, isError = bytes > CompanionProtocol.MAX_NAME_BYTES || name.isBlank(),
                supportingText = { Text("$bytes / ${CompanionProtocol.MAX_NAME_BYTES} Byte", fontSize = 10.sp) })
            SaveButton(BusyKey.NODE_NAME in busy, changed = name.trim() != (ci?.name ?: "") && name.isNotBlank() && bytes <= CompanionProtocol.MAX_NAME_BYTES) {
                viewModel.applyCompanionConfig(CompanionConfigChange(name = name.trim()), BusyKey.NODE_NAME)
            }
        }

        // ------------------------------------------------------------------ Funkprofil
        ConfigCard(tr("FUNKPROFIL (LORA)")) {
            var freq by remember(ci?.freqMhz) { mutableStateOf(ci?.freqMhz?.let { fmt(it, 3) } ?: "") }
            var bw by remember(ci?.bwKhz) { mutableStateOf(ci?.bwKhz?.let { trimNum(it) } ?: "") }
            var sf by remember(ci?.sf) { mutableStateOf(ci?.sf?.toString() ?: "") }
            var cr by remember(ci?.cr) { mutableStateOf(ci?.cr?.toString() ?: "") }
            var confirm by remember { mutableStateOf<RadioParams?>(null) }
            Text(tr("Aktuell: {0}", CompanionConfigRules.presetOf(ci)?.label ?: ci?.freqMhz?.let { RadioParams(it, ci?.bwKhz ?: 0.0, ci?.sf ?: 0, ci?.cr ?: 0).label } ?: "—"),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CompanionConfigRules.PRESETS.forEach { p ->
                val sel = freq.toDoubleOrNull()?.let { kotlin.math.abs(it - p.radio.freqMhz) < 0.0005 } == true && bw.toDoubleOrNull() == p.radio.bwKhz && sf == "${p.radio.sf}" && cr == "${p.radio.cr}"
                OutlinedButton(onClick = { freq = fmt(p.radio.freqMhz, 3); bw = trimNum(p.radio.bwKhz); sf = "${p.radio.sf}"; cr = "${p.radio.cr}" },
                    shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, if (sel) bColors.cobalt else MaterialTheme.colorScheme.outline)) {
                    Text(p.label, fontSize = 11.sp, color = if (sel) bColors.cobalt else MaterialTheme.colorScheme.onSurface, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumField(freq, { freq = it }, tr("Frequenz MHz"), Modifier.weight(1.4f))
                NumField(bw, { bw = it }, tr("BW kHz"), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumField(sf, { sf = it }, "SF (5–12)", Modifier.weight(1f), decimal = false)
                NumField(cr, { cr = it }, "CR (5–8)", Modifier.weight(1f), decimal = false)
            }
            val radio = run {
                val f = freq.replace(',', '.').toDoubleOrNull(); val b = bw.replace(',', '.').toDoubleOrNull(); val s = sf.toIntOrNull(); val c = cr.toIntOrNull()
                if (f != null && b != null && s != null && c != null) RadioParams(f, b, s, c) else null
            }
            val problems = radio?.let { CompanionConfigRules.validate(CompanionConfigChange(radio = it), ci) } ?: listOf(tr("Alle vier Werte angeben"))
            if (problems.isNotEmpty() && (freq + bw + sf + cr).isNotEmpty()) Text(problems.joinToString("; "), fontSize = 11.sp, color = bColors.signalRed)
            val changed = radio != null && (radio.freqMhz != ci?.freqMhz || radio.bwKhz != ci?.bwKhz || radio.sf != ci?.sf || radio.cr != ci?.cr)
            Text(tr("Achtung: Mit einem anderen Funkprofil hört der Node das bisherige Mesh nicht mehr."), fontSize = 11.sp, color = bColors.ochre)
            SaveButton(BusyKey.NODE_RADIO in busy, changed = changed && problems.isEmpty()) { confirm = radio }
            confirm?.let { r ->
                ConfirmDialog(tr("Funkprofil ändern?"), tr("Neues Profil: {0}\n\nDer Node wechselt sofort die Frequenz und hört danach ggf. das bisherige Mesh nicht mehr.", r.label), tr("Ändern"),
                    onConfirm = { confirm = null; viewModel.applyCompanionConfig(CompanionConfigChange(radio = r), BusyKey.NODE_RADIO) }, onDismiss = { confirm = null })
            }
        }

        // ------------------------------------------------------------------ Sendeleistung
        ConfigCard(tr("SENDELEISTUNG (TX POWER)")) {
            val max = ci?.maxTxPowerDbm ?: 22
            var tx by remember(ci?.txPowerDbm) { mutableFloatStateOf((ci?.txPowerDbm ?: max).toFloat()) }
            var confirm by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${tx.toInt()} dBm", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = bColors.signalRed, modifier = Modifier.width(84.dp))
                Text(tr("Bereich −9 … {0} dBm (Node-Maximum)", max), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(value = tx, onValueChange = { tx = it.toInt().toFloat() }, valueRange = -9f..max.toFloat(), steps = (max + 9 - 1).coerceAtLeast(0),
                modifier = Modifier.fillMaxWidth().excludeFromDrawerGesture())
            SaveButton(BusyKey.NODE_TX in busy, changed = tx.toInt() != ci?.txPowerDbm) { confirm = true }
            if (confirm) ConfirmDialog(tr("Sendeleistung ändern?"), tr("Neue Sendeleistung: {0} dBm. Beachte die zulässige Strahlungsleistung (ERP) deiner Region.", tx.toInt()), tr("Ändern"),
                onConfirm = { confirm = false; viewModel.applyCompanionConfig(CompanionConfigChange(txPowerDbm = tx.toInt()), BusyKey.NODE_TX) }, onDismiss = { confirm = false })
        }

        // ------------------------------------------------------------------ Standort
        ConfigCard(tr("STANDORT (ADVERT-POSITION)")) {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            var lat by remember(position) { mutableStateOf(position?.first?.let { fmt(it, 6) } ?: "") }
            var lon by remember(position) { mutableStateOf(position?.second?.let { fmt(it, 6) } ?: "") }
            var locating by remember { mutableStateOf(false) }
            var gpsMsg by remember { mutableStateOf<String?>(null) }
            val pLat = lat.replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
            val pLon = lon.replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
            val hasPos = pLat != null && pLon != null && !(pLat == 0.0 && pLon == 0.0)
            fun useGps() {
                locating = true; gpsMsg = null
                scope.launch {
                    val loc = currentPhoneLocation(context)
                    locating = false
                    if (loc == null) gpsMsg = tr("Kein Smartphone-Standort verfügbar (GPS aus oder kein Empfang).")
                    else { lat = fmt(loc.latitude, 6); lon = fmt(loc.longitude, 6); gpsMsg = tr("Smartphone-GPS übernommen (±{0} m) – noch nicht gespeichert.", loc.accuracy.toInt()) }
                }
            }
            val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> if (r.values.any { it }) useGps() else gpsMsg = tr("Standort-Berechtigung verweigert.") }
            OsmTileMap(
                lat = pLat?.takeIf { it in -85.0..85.0 && hasPos } ?: 51.8810, lon = pLon?.takeIf { hasPos } ?: 10.5620, hasPosition = hasPos,
                markerColor = bColors.signalRed, radiusColor = bColors.cobalt,
                onPositionChange = { a, o -> lat = fmt(a, 6); lon = fmt(o, 6) },
                modifier = Modifier.fillMaxWidth().height(260.dp).clip(BauhausCornerShape).border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumField(lat, { lat = it }, tr("Breitengrad"), Modifier.weight(1f), signed = true)
                NumField(lon, { lon = it }, tr("Längengrad"), Modifier.weight(1f), signed = true)
            }
            BusyOutlinedButton(busy = locating, onClick = {
                val perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (perms.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) useGps() else permLauncher.launch(perms)
            }, color = bColors.cobalt, busyText = tr("Suche…"), modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Smartphone-GPS übernehmen"), fontSize = 12.sp)
            }
            gpsMsg?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text(tr("Die Position wird mit jedem Advert des Nodes öffentlich gesendet. 0, 0 = keine Position."), fontSize = 11.sp, color = bColors.ochre)
            val changed = pLat != null && pLon != null && (position == null || kotlin.math.abs(pLat - position!!.first) > 1e-6 || kotlin.math.abs(pLon - position!!.second) > 1e-6)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { lat = "0.000000"; lon = "0.000000" }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Position entfernen"), fontSize = 12.sp) }
                SaveButton(BusyKey.NODE_POS in busy, changed = changed, modifier = Modifier.weight(1f)) {
                    viewModel.applyCompanionConfig(CompanionConfigChange(lat = pLat, lon = pLon), BusyKey.NODE_POS)
                }
            }
        }

        // ------------------------------------------------------------------ Pfad-Hash-Modus
        ConfigCard(tr("PFAD-HASH-MODUS")) {
            var mode by remember(ci?.pathHashMode) { mutableIntStateOf(ci?.pathHashMode ?: -1) }
            Text(tr("Länge der Pfad-Hashes in gefluteten Paketen: 0 = 1 Byte (Standard), 1 = 2 Byte, 2 = 3 Byte. Alle Nodes im Mesh sollten denselben Modus nutzen."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ci?.pathHashMode == null) Text(tr("Die Firmware meldet den Modus nicht (erst ab Protokoll v10)."), fontSize = 11.sp, color = bColors.ochre)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "0 · 1 Byte", 1 to "1 · 2 Byte", 2 to "2 · 3 Byte").forEach { (m, l) -> SegmentButton(l, selected = mode == m, onClick = { mode = m }, modifier = Modifier.weight(1f)) }
            }
            SaveButton(BusyKey.NODE_PATH_HASH in busy, changed = mode in 0..2 && mode != ci?.pathHashMode) {
                viewModel.applyCompanionConfig(CompanionConfigChange(pathHashMode = mode), BusyKey.NODE_PATH_HASH)
            }
        }

        // ------------------------------------------------------------------ Kontakte & Telemetrie
        ConfigCard(tr("KONTAKTE & TELEMETRIE TEILEN")) {
            val tel0 = ci?.telemetryModes?.let { CompanionProtocol.telemetryModesOf(it) }
            var manual by remember(ci?.manualAddContacts) { mutableStateOf(ci?.manualAddContacts == true) }
            var tBase by remember(tel0) { mutableIntStateOf(tel0?.first ?: 0) }
            var tLoc by remember(tel0) { mutableIntStateOf(tel0?.second ?: 0) }
            var tEnv by remember(tel0) { mutableIntStateOf(tel0?.third ?: 0) }
            var auto by remember(ci?.autoaddConfig) { mutableIntStateOf(ci?.autoaddConfig ?: 0) }
            if (tel0 == null) Text(tr("Werte werden noch gelesen …"), fontSize = 11.sp, color = bColors.ochre)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Kontakte nur manuell hinzufügen"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("Aus = jeder gehörte Node wird automatisch Kontakt."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BauhausSwitch(checked = manual, onCheckedChange = { manual = it }, activeColor = bColors.cobalt)
            }
            if (manual && ci?.autoaddConfig != null) {
                Text(tr("Trotzdem automatisch übernehmen:"), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                listOf(CompanionProtocol.AUTO_ADD_CHAT to tr("Chat-Nodes"), CompanionProtocol.AUTO_ADD_REPEATER to tr("Repeater"), CompanionProtocol.AUTO_ADD_ROOM to tr("Room-Server"),
                    CompanionProtocol.AUTO_ADD_SENSOR to tr("Sensoren"), CompanionProtocol.AUTO_ADD_OVERWRITE_OLDEST to tr("Älteste überschreiben, wenn voll")).forEach { (bit, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(checked = auto and bit != 0, onCheckedChange = { auto = if (it) auto or bit else auto and bit.inv() })
                        Text(label, fontSize = 12.sp)
                    }
                }
            }
            HorizontalDivider()
            Text(tr("Telemetrie teilen (wer darf sie abfragen?)"), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            TelemetryRow(tr("Akku & Status"), tBase) { tBase = it }
            TelemetryRow(tr("Standort"), tLoc) { tLoc = it }
            TelemetryRow(tr("Sensoren"), tEnv) { tEnv = it }
            val change = CompanionConfigChange(
                manualAddContacts = manual.takeIf { it != (ci?.manualAddContacts == true) },
                telemetryBase = tBase.takeIf { tel0 != null && it != tel0.first }, telemetryLoc = tLoc.takeIf { tel0 != null && it != tel0.second },
                telemetryEnv = tEnv.takeIf { tel0 != null && it != tel0.third },
                autoaddConfig = auto.takeIf { ci?.autoaddConfig != null && it != ci?.autoaddConfig }
            )
            SaveButton(BusyKey.NODE_OTHER in busy, changed = !change.isEmpty && tel0 != null) { viewModel.applyCompanionConfig(change, BusyKey.NODE_OTHER) }
        }

        // ------------------------------------------------------------------ BLE-PIN
        ConfigCard(tr("BLE-KOPPLUNGS-PIN")) {
            var pin by remember { mutableStateOf("") }
            val valid = pin == "0" || (pin.length == 6 && pin.all { it.isDigit() } && pin.first() != '0')
            Text(tr("Sechsstellige PIN für die Bluetooth-Kopplung (0 = Firmware-Standard). Danach muss das Smartphone neu gekoppelt werden."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = pin, onValueChange = { v -> pin = v.filter { it.isDigit() }.take(6) }, singleLine = true, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Neue PIN"), fontSize = 12.sp) }, visualTransformation = PasswordVisualTransformation(), isError = pin.isNotEmpty() && !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            SaveButton(BusyKey.NODE_PIN in busy, changed = valid) {
                val p = pin.toInt(); pin = ""
                viewModel.applyCompanionConfig(CompanionConfigChange(devicePin = p), BusyKey.NODE_PIN)
            }
        }

        // ------------------------------------------------------------------ Privater Schlüssel
        PrivateKeyCard(viewModel, BusyKey.NODE_KEY in busy)

        // ------------------------------------------------------------------ Nachrichten
        MessagesCard(viewModel)
    }
}

@Composable
private fun PrivateKeyCard(viewModel: RepeaterViewModel, importBusy: Boolean) {
    val bColors = LocalBauhausColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var askExport by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exported by remember { mutableStateOf<String?>(null) }
    var exportMsg by remember { mutableStateOf<String?>(null) }
    var importHex by remember { mutableStateOf("") }
    var askImport by remember { mutableStateOf(false) }
    // Schlüssel nie über das Verlassen des Screens hinaus im Speicher halten
    DisposableEffect(Unit) { onDispose { exported = null } }
    ConfigCard(tr("PRIVATER SCHLÜSSEL (IDENTITÄT)")) {
        Text(tr("Der private Schlüssel ist die Identität des Nodes. Wer ihn kennt, kann sich als dieser Node ausgeben und seine Direktnachrichten lesen."), fontSize = 11.sp, color = bColors.signalRed)
        BusyOutlinedButton(busy = exporting, onClick = { askExport = true }, color = bColors.ochre, busyText = tr("Lese…"), modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(tr("Exportieren …"), fontSize = 12.sp)
        }
        exportMsg?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        HorizontalDivider()
        OutlinedTextField(value = importHex, onValueChange = { importHex = it }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), minLines = 2,
            label = { Text(tr("Import: 128 Hex-Zeichen"), fontSize = 12.sp) }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
            isError = importHex.isNotBlank() && CompanionProtocol.parsePrivateKeyHex(importHex) == null)
        BusyButton(busy = importBusy, onClick = { askImport = true }, containerColor = bColors.signalRed, enabled = CompanionProtocol.parsePrivateKeyHex(importHex) != null, modifier = Modifier.fillMaxWidth()) {
            Text(tr("Schlüssel importieren …"), fontWeight = FontWeight.Bold)
        }
    }
    if (askExport) ConfirmDialog(tr("Privaten Schlüssel anzeigen?"), tr("Der Schlüssel wird nur hier angezeigt und nicht gespeichert. Gib ihn niemals weiter und zeige ihn nicht in Bildschirmaufnahmen."), tr("Anzeigen"),
        onConfirm = {
            askExport = false; exporting = true; exportMsg = null
            scope.launch {
                when (val r = viewModel.exportCompanionPrivateKey()) {
                    is CompanionCommandClient.KeyExport.Key -> if (r.bytes.size == CompanionProtocol.PRV_KEY_SIZE) exported = r.bytes.joinToString("") { "%02x".format(it) }.also { r.bytes.fill(0) } else exportMsg = tr("Antwort unvollständig.")
                    CompanionCommandClient.KeyExport.Disabled -> exportMsg = tr("Export ist in dieser Firmware deaktiviert (MeshCore ohne ENABLE_PRIVATE_KEY_EXPORT).")
                    is CompanionCommandClient.KeyExport.Error -> exportMsg = tr("Fehler: {0}", CompanionProtocol.errorName(r.code))
                    CompanionCommandClient.KeyExport.Timeout -> exportMsg = tr("Keine Antwort vom Node.")
                }
                exporting = false
            }
        }, onDismiss = { askExport = false })
    exported?.let { hex ->
        AlertDialog(onDismissRequest = { exported = null }, shape = BauhausCornerShape,
            title = { Text(tr("Privater Schlüssel")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(hex.chunked(32).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text(tr("Kopieren legt den Schlüssel als „vertraulich“ in die Zwischenablage."), fontSize = 11.sp, color = bColors.ochre)
                }
            },
            confirmButton = { TextButton(shape = BauhausCornerShape, onClick = { copyText(context, "private key", hex, sensitive = true) }) { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(tr("Kopieren")) } },
            dismissButton = { TextButton(shape = BauhausCornerShape, onClick = { exported = null }) { Text(tr("Schließen")) } })
    }
    if (askImport) ConfirmDialog(tr("Schlüssel importieren?"), tr("Der Node übernimmt die Identität dieses Schlüssels (neuer Public Key). Kontakte anderer Nodes kennen ihn danach unter der neuen Identität."), tr("Importieren"),
        onConfirm = { askImport = false; val h = importHex; importHex = ""; viewModel.importCompanionPrivateKey(h) }, onDismiss = { askImport = false })
}

@Composable
private fun MessagesCard(viewModel: RepeaterViewModel) {
    val bColors = LocalBauhausColors.current
    val messages by viewModel.companionMessages.collectAsState()
    val channels by viewModel.channelNames.collectAsState()
    var filter by remember { mutableStateOf(CompanionMessageRules.Filter.ALL) }
    var showAll by remember { mutableStateOf(false) }
    ConfigCard(tr("NACHRICHTEN ({0})", messages.size)) {
        Text(tr("Vom Node entschlüsselte Kanal- und Direktnachrichten dieser Verbindung (nur Empfang)."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SegmentButton(tr("Alle"), filter == CompanionMessageRules.Filter.ALL, { filter = CompanionMessageRules.Filter.ALL }, Modifier.weight(1f))
            SegmentButton(tr("Kanäle"), filter == CompanionMessageRules.Filter.CHANNEL, { filter = CompanionMessageRules.Filter.CHANNEL }, Modifier.weight(1f))
            SegmentButton(tr("Direkt"), filter == CompanionMessageRules.Filter.DIRECT, { filter = CompanionMessageRules.Filter.DIRECT }, Modifier.weight(1f))
        }
        val list = CompanionMessageRules.filter(messages, filter).asReversed()
        if (list.isEmpty()) Text(tr("Noch keine Nachrichten empfangen."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val shown = if (showAll) list else list.take(30)
        val timeFmt = remember { java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
        shown.forEach { m ->
            Column(Modifier.fillMaxWidth().border(1.dp, if (m.channel) MaterialTheme.colorScheme.outline else bColors.cobalt, BauhausCornerShape).padding(8.dp)) {
                Row {
                    Text(CompanionMessageRules.header(m, channels, viewModel::companionContactName), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                        color = if (m.channel) bColors.successGreen else bColors.cobalt, modifier = Modifier.weight(1f))
                    Text(timeFmt.format(java.util.Date(m.receivedAtMs)), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(m.body, fontSize = 13.sp)
                Text(CompanionMessageRules.routeText(m), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (list.size > 30) OutlinedButton(onClick = { showAll = !showAll }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(if (showAll) tr("Weniger") else tr("Alle {0} zeigen", list.size), fontSize = 12.sp) }
            if (messages.isNotEmpty()) OutlinedButton(onClick = { viewModel.clearCompanionMessages() }, shape = BauhausCornerShape, modifier = Modifier.weight(1f)) { Text(tr("Verlauf leeren"), fontSize = 12.sp) }
        }
    }
}

// ---------------------------------------------------------------------------------------------- Bausteine

@Composable
private fun ConfigCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), shape = BauhausCornerShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = LocalBauhausColors.current.cobalt)
            content()
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SaveButton(busy: Boolean, changed: Boolean, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    BusyButton(busy = busy, onClick = onClick, containerColor = LocalBauhausColors.current.signalRed, hasUnsavedChanges = changed, modifier = modifier) {
        Text(tr("Auf Node speichern"), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun NumField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier, decimal: Boolean = true, signed: Boolean = false) {
    OutlinedTextField(value = value, onValueChange = { v -> onChange(v.replace(',', '.').filter { it.isDigit() || (decimal && it == '.') || (signed && it == '-') }) },
        singleLine = true, shape = BauhausCornerShape, modifier = modifier, label = { Text(label, fontSize = 11.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
}

@Composable
private fun TelemetryRow(label: String, value: Int, onChange: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(CompanionProtocol.TELEM_DENY to tr("Niemand"), CompanionProtocol.TELEM_FAVOURITES to tr("Favoriten"), CompanionProtocol.TELEM_ALL to tr("Alle")).forEach { (v, l) ->
                SegmentButton(l, selected = value == v, onClick = { onChange(v) }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, shape = BauhausCornerShape,
        title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(shape = BauhausCornerShape, onClick = onConfirm) { Text(confirmLabel, fontWeight = FontWeight.Bold, color = LocalBauhausColors.current.signalRed) } },
        dismissButton = { TextButton(shape = BauhausCornerShape, onClick = onDismiss) { Text(tr("Abbrechen")) } })
}

/** Text in die Zwischenablage; [sensitive] blendet ihn ab Android 13 in der Vorschau aus. */
internal fun copyText(context: Context, label: String, text: String, sensitive: Boolean = false) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
    val clip = android.content.ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
    cm.setPrimaryClip(clip)
}

private fun fmt(v: Double, decimals: Int) = "%.${decimals}f".format(Locale.US, v)
private fun trimNum(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()

/** Aktueller Smartphone-Standort (GPS/Netz), höchstens 15 s warten; null ohne Berechtigung oder Fix. */
@android.annotation.SuppressLint("MissingPermission")
private suspend fun currentPhoneLocation(context: Context): Location? {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    if (!granted) return null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    val fresh = withTimeoutOrNull(15_000L) {
        for (p in providers) {
            val l = suspendCancellableCoroutine<Location?> { cont ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val cancel = android.os.CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    lm.getCurrentLocation(p, cancel, ContextCompat.getMainExecutor(context)) { if (cont.isActive) cont.resumeWith(Result.success(it)) }
                } else {
                    val listener = object : android.location.LocationListener {
                        override fun onLocationChanged(location: Location) { lm.removeUpdates(this); if (cont.isActive) cont.resumeWith(Result.success(location)) }
                        @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                        override fun onProviderDisabled(provider: String) { lm.removeUpdates(this); if (cont.isActive) cont.resumeWith(Result.success(null)) }
                    }
                    cont.invokeOnCancellation { lm.removeUpdates(listener) }
                    @Suppress("DEPRECATION") lm.requestSingleUpdate(p, listener, android.os.Looper.getMainLooper())
                }
            }
            if (l != null) return@withTimeoutOrNull l
        }
        null
    }
    return fresh ?: providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
}
