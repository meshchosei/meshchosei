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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import com.meshcore.repeater.ui.components.BrailleSpinner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.AppVersion
import com.meshcore.desktop.mcp.ToolAccess
import com.meshcore.desktop.mcp.WritePolicy
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.Platform
import com.meshcore.desktop.transport.Ble
import com.meshcore.desktop.transport.PortInfo
import com.meshcore.desktop.transport.SerialTransport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.i18n.I18n
import com.meshcore.repeater.i18n.LanguageCode
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.BoardDatabase
import com.meshcore.repeater.ui.components.BauhausSwitch
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.InlineRefreshIcon
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date

// ============================================================================ Verbindung

@Composable
fun ConnectionScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    var ports by remember { mutableStateOf<List<PortInfo>>(emptyList()) }
    var selected by remember { mutableStateOf<PortInfo?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var baud by remember { mutableStateOf(SerialTransport.DEFAULT_BAUD.toString()) }

    fun refresh() {
        refreshing = true
        scope.launch {
            val l = withContext(Dispatchers.IO) { app.session.listPorts(includeBle = false) }
            ports = l
            if (selected == null || l.none { it.id == selected?.id }) selected = l.firstOrNull()
            refreshing = false
        }
    }
    LaunchedEffect(Unit) { refresh() }

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            // ---- USB-Seriell
            BauhausCard(title = tr("USB-Seriell"), edge = bc.ochre, trailing = { InlineRefreshIcon(onClick = { refresh() }, busy = refreshing) }) {
                var open by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { open = true }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), enabled = !s.connecting,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                        Column(Modifier.weight(1f)) {
                            Text(selected?.label ?: tr("Kein Port gefunden"), fontFamily = FontFamily.Monospace)
                            selected?.description?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        Icon(Icons.Default.ArrowDropDown, null)
                    }
                    DropdownMenu(open, onDismissRequest = { open = false }) {
                        if (ports.isEmpty()) DropdownMenuItem(text = { Text(tr(SerialTransport.noPortsText())) }, onClick = { open = false })
                        ports.forEach { p ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(p.label, fontFamily = FontFamily.Monospace)
                                        Text(listOfNotNull(p.description.takeIf { it.isNotBlank() }, p.vendorId?.let { "VID:PID %04x:%04x".format(it, p.productId ?: 0) }).joinToString(" · "),
                                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                },
                                onClick = { selected = p; open = false }
                            )
                        }
                    }
                }
                Gap()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CompactTextField(baud, { baud = it.filter(Char::isDigit).take(7) }, label = { Text(tr("Baudrate")) }, singleLine = true,
                        shape = BauhausCornerShape, modifier = Modifier.width(150.dp))
                    Spacer(Modifier.width(12.dp))
                    BusyButton(
                        busy = s.connecting && s.transport == TransportKind.USB_SERIAL,
                        onClick = { selected?.let { p -> scope.launch { app.session.connect(TransportKind.USB_SERIAL, p.id, baud.toIntOrNull() ?: 115200) } } },
                        containerColor = bc.signalRed, enabled = selected != null && !s.connecting, busyText = tr("Verbinde…"),
                        modifier = Modifier.weight(1f).height(CONTROL_HEIGHT)
                    ) { Text(tr("Verbinden"), fontWeight = FontWeight.Bold) }
                }
                Gap(8)
                HintText(tr(SerialTransport.permissionHint()))
            }

            // ---- Bluetooth LE: Live-Suche
            BleLiveCard(app, enabled = !s.connecting, autoScan = !s.connected && !s.connecting)
        }

        // ---- Status
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Status"), edge = when { s.repeaterActive -> bc.successGreen; s.companionActive -> bc.cobalt; else -> MaterialTheme.colorScheme.outline }) {
                KeyValueRow(tr("Verbindung"), when { s.connecting -> tr("Verbinde …"); s.connected -> tr("verbunden"); else -> tr("getrennt") })
                KeyValueRow(tr("Port"), s.portLabel, mono = true)
                KeyValueRow(tr("Gerät"), when (s.role) { DeviceRole.DIRECT_REPEATER -> tr("Repeater (USB direkt)"); DeviceRole.COMPANION -> tr("Companion-Node"); DeviceRole.UNKNOWN -> if (s.connected) tr("wird erkannt …") else null })
                KeyValueRow(tr("Firmware"), s.firmware.ifBlank { s.companion?.firmwareVersion })
                val board = s.board.ifBlank { s.companion?.model.orEmpty() }
                KeyValueRow(tr("Board"), board)
                BoardDatabase.match(board)?.let { KeyValueRow(tr("Hardware"), "${it.displayName} · ${it.mcu} · ${it.transceiver} · max ${it.maxTxDbm.toInt()} dBm") }
                if (s.role == DeviceRole.COMPANION) KeyValueRow(tr("Remote-Repeater"), s.target?.let { "${it.name} · ${s.loginStatus}" })
                s.lastError?.let { Gap(8); HintText(tr(it), bc.signalRed) }
                // BLE ohne Antwort: gespeicherte Kopplung/GATT-Cache zurücksetzen (PIN wird beim nächsten Verbinden neu abgefragt)
                val bleMac = s.portLabel?.let { Regex("([0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5})").find(it)?.value }
                if (s.transport == TransportKind.BLE && s.lastError == DeviceSession.MSG_BLE_NO_REPLY && bleMac != null) {
                    Gap(8)
                    OutlinedButton(onClick = {
                        app.session.disconnect()
                        scope.launch(Dispatchers.IO) { Ble.backend.removeBond(bleMac) }
                    }, shape = BauhausCornerShape) { Text(tr("Kopplung zurücksetzen"), color = bc.signalRed) }
                }
                if (s.connected) {
                    Gap()
                    OutlinedButton(onClick = { app.session.disconnect() }, shape = BauhausCornerShape) { Text(tr("Trennen")) }
                }
            }
            BauhausCard(title = tr("Bereiche")) {
                SectionLegend(MenuSection.BASIS, true, tr("immer aktiv"))
                SectionLegend(MenuSection.COMPANION, s.companionActive, if (s.companionActive) tr("Companion verbunden") else tr(MenuSection.COMPANION.lockedHint))
                SectionLegend(MenuSection.REPEATER, s.repeaterActive, if (s.repeaterActive) tr("Repeater bereit: {0}", s.repeaterName) else tr(MenuSection.REPEATER.lockedHint))
            }
        }
    }
}

@Composable
private fun SectionLegend(section: MenuSection, active: Boolean, text: String) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 5.dp, height = 22.dp).background(if (active) section.color() else MaterialTheme.colorScheme.outline))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(tr(section.title), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(text, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * BLE-Live-Suche: Geräte erscheinen sofort, sobald BlueZ sie meldet (InterfacesAdded), RSSI und Name aktualisieren
 * sich laufend (PropertiesChanged). Während der Suche ruhiger Braille-Spinner + „Stop“; Klick auf ein Gerät stoppt
 * die Suche und verbindet.
 */
/** Feste Breite des BLE-Scan-/Stopp-Knopfs (beide Zustände passen hinein). */
val BLE_SCAN_BUTTON_WIDTH = 132.dp

/** Kobalt „BLE-Scan“ ↔ Bauhaus-Rot „Stopp“ mit Braille-Spinner im Knopf – feste Breite und Höhe. */
@Composable
fun BleScanButton(scanning: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bc = LocalBauhausColors.current
    Button(
        onClick = onClick, enabled = enabled || scanning, shape = BauhausCornerShape,
        modifier = modifier.size(width = BLE_SCAN_BUTTON_WIDTH, height = CONTROL_HEIGHT),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (scanning) bc.signalRed else bc.cobalt, contentColor = Color.White)
    ) {
        if (scanning) { BrailleSpinner(Color.White, fontSize = 14.sp); Spacer(Modifier.width(8.dp)); Text(tr("Stopp"), maxLines = 1, softWrap = false) }
        else { Icon(Icons.Default.Bluetooth, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("BLE-Scan"), maxLines = 1, softWrap = false) }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun BleLiveCard(app: AppController, enabled: Boolean, autoScan: Boolean) {
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val backend = Ble.backend
    val scanner = backend.liveScan
    val scanning by scanner.scanning.collectAsState()
    val error by scanner.error.collectAsState()
    val all by scanner.model.devices.collectAsState()
    var showAll by remember { mutableStateOf(false) }
    val list = remember(all, showAll) { scanner.model.snapshot(showAll) }
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(1000); value = System.currentTimeMillis() } }
    var picked by remember { mutableStateOf<String?>(null) }
    // Stiller Auto-Scan beim Öffnen der Verbindungsansicht: ohne Adapter/Treffer keine Meldung
    LaunchedEffect(autoScan) { if (autoScan && !scanner.scanning.value) withContext(Dispatchers.IO) { scanner.start(silent = true) } }
    fun connect(addr: String, name: String) {
        scanner.stop()
        scope.launch { app.session.connect(TransportKind.BLE, addr, displayName = name) }
    }

    BauhausCard(title = tr("Bluetooth LE ({0})", backend.name), edge = bc.ochre) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Ein Knopf fester Größe: Kobalt „BLE-Scan“ ↔ Rot „Stopp“ mit Braille-Spinner im Knopf (kein Größenwechsel)
            BleScanButton(scanning, enabled && backend.unsupportedReason == null) { if (scanning) scanner.stop() else scope.launch(Dispatchers.IO) { scanner.start(silent = false) } }
            Spacer(Modifier.width(12.dp))
            HintText(if (scanning) tr("Live-Suche läuft – {0} Nodes", list.size) else tr("{0} Geräte", list.size))
            Spacer(Modifier.weight(1f))
            Checkbox(showAll, { showAll = it }, colors = CheckboxDefaults.colors(checkedColor = bc.cobalt))
            Text(tr("Alle"), fontSize = 12.sp)
        }
        // Windows Debug-Testversion: kein BLE-Stack – klarer Hinweis auf USB statt Fehlermeldung
        backend.unsupportedReason?.let { Gap(8); HintText(tr(it), bc.ochre) }
        error?.takeIf { backend.unsupportedReason == null }?.let { Gap(8); HintText(tr("BLE nicht verfügbar: {0}", it), bc.signalRed) }
        Gap(8)
        Column(Modifier.fillMaxWidth()) {
            list.take(15).forEach { d ->
                val fresh = now - d.lastSeenMs < 10_000L
                val isPicked = picked == d.address
                // Einfachklick = auswählen, Doppelklick = sofort verbinden
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (isPicked) bc.cobalt.copy(alpha = 0.16f) else Color.Transparent, BauhausCornerShape)
                        .border(1.dp, if (isPicked) bc.cobalt.copy(alpha = 0.6f) else Color.Transparent, BauhausCornerShape)
                        .combinedClickable(enabled = enabled, onClick = { picked = d.address },
                            onDoubleClick = { picked = d.address; connect(d.address, d.name ?: d.address) })
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).background(if (d.meshNode) bc.cobalt else MaterialTheme.colorScheme.outline))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name ?: d.address, fontWeight = FontWeight.Medium, color = if (fresh) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${d.address} · ${tr(if (d.meshNode) "MeshCore-Node" else "BLE-Gerät")}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(d.rssi?.let { "$it dBm" } ?: "—", fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                        color = when { d.rssi == null -> MaterialTheme.colorScheme.onSurfaceVariant; d.rssi >= -70 -> bc.successGreen; d.rssi >= -90 -> bc.ochre; else -> bc.signalRed })
                }
            }
            if (list.isEmpty() && scanning) HintText(tr("Noch keine MeshCore-Nodes gefunden …"))
        }
        Gap(4)
        HintText(tr("Doppelklick auf ein Gerät verbindet direkt. Bei geschützten Nodes wird die PIN beim Verbinden abgefragt."))
    }
}

// ============================================================================ Protokoll

/** Ansichten des System-Protokolls. */
enum class LogView(val label: String) {
    SYSTEM_AND_RADIO("System & Funk"), SYSTEM("System"), RADIO("LoRa-Funk"), ALL("Alles inkl. CLI");

    fun accepts(e: LogEntry): Boolean = when (this) {
        SYSTEM_AND_RADIO -> e.category != LogEntry.Category.CLI
        SYSTEM -> e.category == LogEntry.Category.SYSTEM
        RADIO -> e.category == LogEntry.Category.LORA
        ALL -> true
    }

    companion object {
        /** Ein USB-Direkt-Repeater streamt keine binären 0x88-LoRa-Pakete – nur ein Companion liefert Live-Frames. */
        const val DIRECT_RADIO_HINT = "USB-Direkt-Repeater: Die Repeater-Firmware sendet über die USB-Konsole keine Live-LoRa-Pakete. Live-LoRa-Frames werden nur über einen verbundenen Companion-Node empfangen."
        fun showDirectRadioHint(view: LogView, role: com.meshcore.desktop.session.DeviceRole): Boolean =
            view == RADIO && role == com.meshcore.desktop.session.DeviceRole.DIRECT_REPEATER
    }
}

@Composable
fun LogScreen(app: AppController, filter: ((LogEntry) -> Boolean)? = null, modifier: Modifier = Modifier.fillMaxSize(), showCategoryFilter: Boolean = true) {
    val version by app.session.logVersion.collectAsState()
    val role = app.session.state.collectAsState().value.role
    // System-Protokoll: standardmäßig System + LoRa-Funk; die CLI-Befehle stehen in der CLI-Konsole
    var view by remember { mutableStateOf(LogView.SYSTEM_AND_RADIO) }
    val entries = remember(version, view) {
        app.session.logs(2000).filter { (filter == null || filter(it)) && (!showCategoryFilter || view.accepts(it)) }
    }
    val listState = rememberLazyListState()
    val bc = LocalBauhausColors.current
    val fmt = remember { SimpleDateFormat("HH:mm:ss.SSS") }
    // Neuen Einträgen nur folgen, wenn man unten steht – wer hochgescrollt hat, wird nicht zurückgerissen
    var lastSize by remember { mutableStateOf(0) }
    LaunchedEffect(entries.size) {
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (entries.isNotEmpty() && (lastSize == 0 || lastVisible >= lastSize - 2)) listState.scrollToItem(entries.size - 1)
        lastSize = entries.size
    }
    Column(modifier.background(MaterialTheme.colorScheme.surface, BauhausCornerShape).border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showCategoryFilter) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    LogView.values().forEach { v -> SegmentButton(tr(v.label), view == v, { view = v }, Modifier.width(150.dp)) }
                }
                Spacer(Modifier.width(12.dp))
            }
            Text(tr("{0} Einträge", entries.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = if (showCategoryFilter) Modifier else Modifier.weight(1f))
            TextButton(onClick = { app.session.clearLogs() }, shape = BauhausCornerShape) { Text(tr("Leeren")) }
        }
        if (showCategoryFilter && LogView.showDirectRadioHint(view, role)) {
            Text(tr(LogView.DIRECT_RADIO_HINT), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        }
        SelectionContainer {
            ScrollLazyList(Modifier.fillMaxSize().padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp), state = listState) {
                items(entries) { e ->
                    val (mark, color) = when (e.direction) {
                        LogEntry.Direction.OUT -> "›" to bc.signalRed
                        LogEntry.Direction.IN -> "‹" to bc.cobalt
                        LogEntry.Direction.SYSTEM -> "·" to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(Modifier.padding(vertical = 1.dp)) {
                        Text(fmt.format(Date(e.timeMs)), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("  $mark ", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = color, fontWeight = FontWeight.Bold)
                        Text(e.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (e.direction == LogEntry.Direction.SYSTEM) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

// ============================================================================ KI-Brücke

@Composable
fun AiBridgeScreen(app: AppController) {
    val bc = LocalBauhausColors.current
    val status by app.bridge.status.collectAsState()
    val policy by app.writePolicy.collectAsState()
    var enabled by remember { mutableStateOf(app.settings.bridgeEnabled) }
    var token by remember { mutableStateOf(app.settings.bridgeToken) }
    var showToken by remember { mutableStateOf(false) }
    var portText by remember { mutableStateOf(app.settings.bridgePort.toString()) }
    val port = app.settings.bridgePort
    val url = "http://127.0.0.1:$port/mcp"
    val launcher = DesktopPaths.launcherPath()

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Lokaler KI-Brücken-Server"), edge = bc.ochre) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (status.running) tr("Läuft – nur lokal erreichbar") else tr("Ausgeschaltet"), fontWeight = FontWeight.Bold)
                        Text(if (status.running) status.url else tr("Keine KI kann auf meshchōsei zugreifen."), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    BauhausSwitch(checked = enabled, onCheckedChange = { enabled = it; app.setBridgeEnabled(it) }, activeColor = bc.ochre)
                }
                status.error?.let { Gap(8); HintText(it, bc.signalRed) }
                Gap()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip(if (status.running) tr("aktiv") else tr("aus"), if (status.running) bc.successGreen else MaterialTheme.colorScheme.outline)
                    StatusChip(tr("{0} Anfragen", status.requests), bc.cobalt, filled = false)
                    status.lastTool?.let { StatusChip(it, bc.ochre, filled = false) }
                }
                Gap()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CompactTextField(portText, { portText = it.filter(Char::isDigit).take(5) }, label = { Text(tr("Port")) }, singleLine = true,
                        shape = BauhausCornerShape, modifier = Modifier.width(130.dp))
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(onClick = {
                        portText.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { app.settings.bridgePort = it; if (enabled) app.setBridgeEnabled(true) }
                    }, shape = BauhausCornerShape, enabled = portText.toIntOrNull() != port) { Text(tr("Übernehmen")) }
                    Spacer(Modifier.width(10.dp))
                    HintText(tr("Bindung fest an 127.0.0.1"))
                }
            }

            BauhausCard(title = tr("Schreibschutz für KI-Aktionen"), edge = bc.signalRed) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SegmentButton(tr("Nur lesen"), policy == WritePolicy.READ_ONLY, { app.setWritePolicy(WritePolicy.READ_ONLY) }, Modifier.weight(1f), color = bc.cobalt)
                    SegmentButton(tr("Bestätigen"), policy == WritePolicy.CONFIRM, { app.setWritePolicy(WritePolicy.CONFIRM) }, Modifier.weight(1f), color = bc.ochre)
                    SegmentButton(tr("Freigeben"), policy == WritePolicy.ALLOW, { app.setWritePolicy(WritePolicy.ALLOW) }, Modifier.weight(1f), color = bc.signalRed)
                }
                Gap(10)
                HintText(when (policy) {
                    WritePolicy.READ_ONLY -> tr("Die KI darf nur lesen. connect_device, login_repeater, set_repeater_param, send_advert, reboot_device, set_companion_config und send_companion_message werden abgelehnt.")
                    WritePolicy.CONFIRM -> tr("Jede steuernde Aktion erscheint hier als Rückfrage und läuft erst nach deinem OK (Zeitlimit 90 s).")
                    WritePolicy.ALLOW -> tr("Normale Aktionen laufen ohne Rückfrage. Kritische (Funkparameter, Sendeleistung, Weiterleitung, Neustart) brauchen trotzdem immer dein OK.")
                })
                Gap(6)
                HintText(tr("Immer gesperrt: privater Schlüssel (prv.key) und Admin-Passwort. Höchstens 20 Schreibaktionen pro Minute."))
            }

            BauhausCard(title = tr("Tools")) {
                app.tools.tools.forEach { t ->
                    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(if (t.access == ToolAccess.READ) bc.cobalt else bc.signalRed))
                        Spacer(Modifier.width(8.dp))
                        Text(t.name, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.width(170.dp))
                        Text(if (t.access == ToolAccess.READ) tr("lesen") else tr("steuern · geschützt"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        ScrollColumn(Modifier.weight(1.15f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Zugriffs-Token"), edge = bc.ochre, trailing = {
                TextButton(onClick = { showToken = !showToken }, shape = BauhausCornerShape) { Text(if (showToken) tr("Verbergen") else tr("Anzeigen")) }
                TextButton(onClick = { token = app.settings.regenerateBridgeToken() }, shape = BauhausCornerShape) { Text(tr("Neu erzeugen")) }
            }) {
                CopyBlock(tr("Bearer-Token (nur lokal gespeichert)"), token, if (showToken) token else token.take(6) + "•".repeat(20))
                Gap(6)
                HintText(tr("Nach „Neu erzeugen“ die Konfiguration in den KI-Clients aktualisieren."))
            }
            BauhausCard(title = tr("MCP-Konfiguration kopieren")) {
                val t = if (showToken) token else "<TOKEN>"
                CopyBlock("Claude Code", claudeCodeCommand(url, token), claudeCodeCommand(url, t))
                Gap()
                CopyBlock(tr("Claude Desktop (claude_desktop_config.json)"), claudeDesktopJson(launcher))
                Gap()
                CopyBlock(tr("Gemini CLI (~/.gemini/settings.json)"), geminiJson(url, token), geminiJson(url, t))
                Gap()
                CopyBlock(tr("Test mit curl (JSON-RPC)"), curlTest(url, token), curlTest(url, t))
                Gap(6)
                HintText(tr("Claude Desktop startet meshchōsei mit --mcp-stdio als Adapter zur laufenden App; die App muss dafür geöffnet und die Brücke eingeschaltet sein."))
            }
        }
    }
}

fun claudeCodeCommand(url: String, token: String) =
    "claude mcp add --transport http meshchosei $url --header \"Authorization: Bearer $token\""

fun claudeDesktopJson(launcher: String) = """{
  "mcpServers": {
    "meshchosei": {
      "command": "$launcher",
      "args": ["--mcp-stdio"]
    }
  }
}"""

fun geminiJson(url: String, token: String) = """{
  "mcpServers": {
    "meshchosei": {
      "httpUrl": "$url",
      "headers": { "Authorization": "Bearer $token" }
    }
  }
}"""

fun curlTest(url: String, token: String) =
    "curl -s $url -H \"Authorization: Bearer $token\" -H 'Content-Type: application/json' \\\n  -d '{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"get_connection_status\"}'"

object DesktopPaths {
    /** Pfad des installierten Starters (jpackage: /opt/meshchosei/bin/meshchosei), sonst Gradle-Hinweis. */
    fun launcherPath(): String {
        return System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() } ?: "/opt/meshchosei/bin/meshchosei"
    }
}

// ============================================================================ Einstellungen

@Composable
fun SettingsScreen(app: AppController, themeMode: String, onThemeChange: (String) -> Unit) {
    val bc = LocalBauhausColors.current
    var lang by remember { mutableStateOf(app.settings.language) }
    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Sprache"), edge = bc.ochre) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to tr("System"), "de" to "DE", "en" to "EN", "nl" to "NL", "fr" to "FR").forEach { (code, label) ->
                        SegmentButton(label, lang == code, {
                            lang = code; app.settings.language = code
                            I18n.language = LanguageCode.effective(code, java.util.Locale.getDefault().language)
                        }, Modifier.weight(if (code == "system") 1.6f else 1f))   // „System“ ungekürzt
                    }
                }
            }
            BauhausCard(title = tr("Automatik"), edge = bc.ochre) {
                var auto by remember { mutableStateOf(app.settings.autoRead) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Nach Verbinden automatisch einlesen"), fontWeight = FontWeight.SemiBold)
                        HintText(tr("Wechselt nach Verbindung bzw. Login in den passenden Bereich und liest Werte und Diagnose ein."))
                    }
                    BauhausSwitch(checked = auto, onCheckedChange = { auto = it; app.settings.autoRead = it }, activeColor = bc.ochre)
                }
            }
            BauhausCard(title = tr("Darstellung"), edge = bc.ochre) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("SYSTEM" to tr("System"), "LIGHT" to tr("Hell"), "DARK" to tr("Dunkel")).forEach { (code, label) ->
                        SegmentButton(label, themeMode == code, { onThemeChange(code) }, Modifier.weight(1f))
                    }
                }
                Gap(12)
                Text(tr("Farbpalette"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(6)
                PalettePicker(onChange = { app.settings.palette = it })
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("System")) {
                KeyValueRow(tr("Version"), "${AppVersion.NAME} (${Platform.label}-Desktop)")
                KeyValueRow("Java", System.getProperty("java.version"))
                KeyValueRow(tr("Bluetooth"), tr(remember { Ble.backend.statusText() }))
                Gap(8)
                HintText(tr("Lizenz, Quellcode und Fehler melden: Menü „Über“."))
            }
        }
    }
}


/**
 * Bauhaus-Farbpaletten wie in der Android-App (BauhausPalette): je drei Farbbalken (Primär/Sekundär/Tertiär →
 * Signalrot/Kobalt/Ocker im Theme). Die Wahl wirkt sofort auf Buttons, Schalter, Markierungen und Akzente
 * (LocalBauhausPalette) und wird über [onChange] gespeichert.
 */
@Composable
fun PalettePicker(onChange: (com.meshcore.repeater.ui.theme.BauhausPalette) -> Unit) {
    val state = com.meshcore.repeater.ui.theme.LocalBauhausPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.meshcore.repeater.ui.theme.BauhausPalette.values().forEach { pal ->
            val selected = state.value == pal
            Column(
                Modifier.weight(1f)
                    .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, BauhausCornerShape)
                    .clickable { state.value = pal; onChange(pal) }
                    .semantics { contentDescription = "palette-${pal.name}"; this.selected = selected }
                    .padding(8.dp)
            ) {
                Row(Modifier.fillMaxWidth().height(10.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(pal.primary))
                    Box(Modifier.weight(1f).fillMaxHeight().background(pal.secondary))
                    Box(Modifier.weight(1f).fillMaxHeight().background(pal.tertiary))
                }
                Spacer(Modifier.height(6.dp))
                Text(pal.name.lowercase().replaceFirstChar { it.uppercase() }, fontSize = 12.sp, maxLines = 1, softWrap = false,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
