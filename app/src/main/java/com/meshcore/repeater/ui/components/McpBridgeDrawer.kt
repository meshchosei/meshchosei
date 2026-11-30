package com.meshcore.repeater.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.mcp.McpBridge
import com.meshcore.repeater.mcp.McpBridgeRules
import com.meshcore.repeater.mcp.McpCallRecord
import com.meshcore.repeater.mcp.ToolAccess
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import com.meshcore.repeater.viewmodel.RepeaterViewModel
import kotlinx.coroutines.delay

/**
 * Rechte Seitenleiste „MCP-KI-Brücke“ (v2.0): Server-Schalter (Foreground-Service), Verbindungsdaten mit 1-Klick-Kopie,
 * Schreib-Freigabe und zwei aufklappbare Bereiche (Werkzeuge, letzte Aufrufe). Damit greifen CLAUDiA auf dem Desktop
 * oder Claude Code über das lokale WLAN auf den am Smartphone gekoppelten LoRa-Node zu.
 */
@Composable
fun McpBridgeDrawer(viewModel: RepeaterViewModel, onClose: () -> Unit) {
    val bColors = LocalBauhausColors.current
    val context = LocalContext.current
    val status by viewModel.mcpStatus.collectAsState()
    val token by viewModel.mcpToken.collectAsState()
    val writes by viewModel.mcpWritesEnabled.collectAsState()
    val calls by viewModel.mcpCalls.collectAsState()
    // WLAN-Adresse ändert sich mit dem Netz – solange die Leiste sichtbar ist, alle 5 s neu ermitteln
    var ip by remember { mutableStateOf(viewModel.mcpLanAddress()) }
    LaunchedEffect(Unit) { while (true) { ip = viewModel.mcpLanAddress(); delay(5000) } }
    val url = McpBridgeRules.url(ip, status.port)
    var showToken by remember { mutableStateOf(false) }
    var askRegenerate by remember { mutableStateOf(false) }
    var toolsOpen by remember { mutableStateOf(false) }
    var callsOpen by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copied) { if (copied != null) { delay(1800); copied = null } }
    fun copy(label: String, text: String, sensitive: Boolean = false) { com.meshcore.repeater.ui.screens.copyText(context, label, text, sensitive); copied = label }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.setMcpServerEnabled(true) }
    fun enableServer() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else viewModel.setMcpServerEnabled(true)
    }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
        drawerShape = BauhausCornerShape,
        modifier = Modifier.width(316.dp)
    ) {
        // v2.0: Kopf fest oben, darunter scrollt der Inhalt mit sichtbarer Scroll-Leiste (z. B. bei aufgeklappten Bereichen)
        val bodyScroll = rememberScrollState()
        Column(Modifier.fillMaxHeight()) {
            // ---------------------------------------------------------------- Kopf
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Hub, contentDescription = null, tint = if (status.running) bColors.cobalt else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("MCP-KI-Brücke"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(tr("CLAUDiA / Claude Code über WLAN"), fontSize = 10.sp, color = bColors.signalRed, letterSpacing = 0.5.sp)
                }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = tr("Schließen"), modifier = Modifier.size(CloseIconSize)) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 1.dp)

            Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().hintedVerticalScroll(bodyScroll, fadeColor = MaterialTheme.colorScheme.surface)
                .padding(start = 14.dp, end = 18.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // ---------------------------------------------------------------- Server
                Section(tr("SERVER")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (status.running) tr("Läuft auf Port {0}", status.port) else tr("Aus"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                                color = if (status.running) bColors.successGreen else MaterialTheme.colorScheme.onSurface)
                            Text(tr("Läuft als Hintergrunddienst mit Benachrichtigung weiter."), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BauhausSwitch(checked = status.running, onCheckedChange = { if (it) enableServer() else viewModel.setMcpServerEnabled(false) }, activeColor = bColors.cobalt)
                    }
                    status.error?.let { Text(it, fontSize = 11.sp, color = bColors.signalRed) }
                    if (status.running) Text(tr("{0} Anfragen{1}", status.requests, status.lastClient?.let { " · " + tr("zuletzt {0}", it) } ?: ""), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                // ---------------------------------------------------------------- Verbindungsdaten
                Section(tr("VERBINDUNGSDATEN")) {
                    if (ip == null) Text(tr("Kein WLAN – das Smartphone braucht eine Adresse im lokalen Netz (WLAN oder Hotspot)."), fontSize = 11.sp, color = bColors.ochre)
                    Label(tr("URL"))
                    Mono(url)
                    Label(tr("Bearer-Token"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Mono(if (showToken) token else token.take(6) + "•".repeat(18) + token.takeLast(4), Modifier.weight(1f))
                        IconButton(onClick = { showToken = !showToken }, modifier = Modifier.size(36.dp)) {
                            Icon(if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = tr("Token anzeigen"), modifier = Modifier.size(18.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CopyButton(tr("URL"), Modifier.weight(1f)) { copy(tr("URL"), url) }
                        CopyButton(tr("Token"), Modifier.weight(1f)) { copy(tr("Token"), token, sensitive = true) }
                    }
                    CopyButton(tr("claude mcp add …"), Modifier.fillMaxWidth()) { copy("claude mcp add", McpBridgeRules.claudeAddCommand(url, token), sensitive = true) }
                    copied?.let { Text(tr("„{0}“ kopiert", it), fontSize = 10.sp, color = bColors.successGreen) }
                    OutlinedButton(onClick = { askRegenerate = true }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(tr("Token neu generieren"), fontSize = 12.sp, color = bColors.ochre)
                    }
                }

                // ---------------------------------------------------------------- Sicherheit
                Section(tr("SICHERHEIT")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Schreibende Werkzeuge"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(if (writes) tr("Freigegeben – jede Aktion muss hier bestätigt werden.") else tr("Aus – nur lesende Werkzeuge (Standard)."),
                                fontSize = 10.sp, color = if (writes) bColors.ochre else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BauhausSwitch(checked = writes, onCheckedChange = { viewModel.setMcpWritesEnabled(it) })
                    }
                    Text(tr("Privater Schlüssel, BLE-PIN und Kanal-Schlüssel sind über MCP nie erreichbar. Nur Geräte im lokalen Netz werden angenommen."),
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                // ---------------------------------------------------------------- Werkzeuge (aufklappbar)
                val tools = McpBridge.core.tools.tools
                Collapsible(tr("Verfügbare MCP-Werkzeuge ({0})", tools.size), toolsOpen, { toolsOpen = !toolsOpen }) {
                    tools.forEach { t ->
                        val write = t.access == ToolAccess.WRITE
                        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(t.name, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Tag(if (write) tr("schreibt") else tr("liest"), when { !write -> bColors.successGreen; writes -> bColors.ochre; else -> MaterialTheme.colorScheme.outline })
                            }
                            Text(t.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                // ---------------------------------------------------------------- Letzte Aufrufe (aufklappbar)
                Collapsible(tr("Letzte MCP-Aufrufe ({0})", calls.size), callsOpen, { callsOpen = !callsOpen }) {
                    if (calls.isEmpty()) Text(tr("Noch keine Aufrufe."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
                    calls.take(20).forEach { c ->
                        val col = when (c.outcome) { McpCallRecord.Outcome.OK -> bColors.successGreen; McpCallRecord.Outcome.ERROR -> bColors.signalRed; McpCallRecord.Outcome.DENIED -> bColors.ochre }
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 4.dp).size(6.dp).background(col))
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${fmt.format(java.util.Date(c.atMs))}  ${c.tool}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(McpBridgeRules.describe(c).substringAfter(" · ") + (c.detail?.let { " – $it" } ?: ""), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (calls.isNotEmpty()) TextButton(onClick = { viewModel.clearMcpCalls() }, shape = BauhausCornerShape) { Text(tr("Liste leeren"), fontSize = 11.sp) }
                }
            }
            BauhausScrollbar(bodyScroll, Modifier.align(Alignment.CenterEnd))
            }
        }
    }
    if (askRegenerate) AlertDialog(onDismissRequest = { askRegenerate = false }, shape = BauhausCornerShape,
        title = { Text(tr("Token neu generieren?")) },
        text = { Text(tr("Bisher eingerichtete Clients (CLAUDiA, Claude Code) werden sofort abgewiesen und müssen das neue Token eintragen.")) },
        confirmButton = { TextButton(shape = BauhausCornerShape, onClick = { askRegenerate = false; viewModel.regenerateMcpToken() }) { Text(tr("Neu generieren"), fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(shape = BauhausCornerShape, onClick = { askRegenerate = false }) { Text(tr("Abbrechen")) } })
}

/**
 * Bestätigung einer schreibenden MCP-Aktion – app-weit über allem (nicht nur in der Seitenleiste), damit sie auch bei
 * geschlossener Leiste erscheint. Die älteste offene Rückfrage zuerst.
 */
@Composable
fun McpConfirmationDialog(viewModel: RepeaterViewModel) {
    val pending by viewModel.mcpPending.collectAsState()
    val p = pending.firstOrNull() ?: return
    val bColors = LocalBauhausColors.current
    AlertDialog(
        onDismissRequest = {}, shape = BauhausCornerShape,
        icon = { Icon(Icons.Default.Hub, contentDescription = null, tint = if (p.request.critical) bColors.signalRed else bColors.ochre) },
        title = { Text(tr("KI möchte den Node ändern")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Werkzeug: {0}", p.request.tool), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Text(p.request.summary, fontWeight = FontWeight.SemiBold)
                p.request.warning?.let { Text(it, color = bColors.signalRed, fontSize = 12.sp) }
                if (pending.size > 1) Text(tr("Weitere offene Anfragen: {0}", pending.size - 1), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(shape = BauhausCornerShape, onClick = { viewModel.answerMcpConfirmation(p.id, true) }) { Text(tr("Erlauben"), fontWeight = FontWeight.Bold, color = bColors.signalRed) } },
        dismissButton = { TextButton(shape = BauhausCornerShape, onClick = { viewModel.answerMcpConfirmation(p.id, false) }) { Text(tr("Ablehnen")) } }
    )
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = LocalBauhausColors.current.cobalt, letterSpacing = 0.5.sp)
        content()
    }
}

@Composable
private fun Collapsible(title: String, open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = LocalBauhausColors.current.cobalt, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        AnimatedVisibility(open) { Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) { content() } }
    }
}

@Composable private fun Label(t: String) = Text(t, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Mono(t: String, modifier: Modifier = Modifier.fillMaxWidth()) =
    Text(t, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = modifier.background(MaterialTheme.colorScheme.background).padding(6.dp))

@Composable
private fun Tag(t: String, color: Color) =
    Text(t, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = color, modifier = Modifier.background(color.copy(alpha = 0.14f), BauhausCornerShape).padding(horizontal = 5.dp, vertical = 1.dp))

@Composable
private fun CopyButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = BauhausCornerShape, modifier = modifier, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 11.sp, maxLines = 1)
    }
}
