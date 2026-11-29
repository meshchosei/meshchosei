package com.meshcore.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppVersion
import com.meshcore.desktop.mcp.BridgeStatus
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.SessionState
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.components.BauhausSwitch
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors

/** Kantenfarbe eines Menübereichs. */
@Composable
fun MenuSection.color(): Color = when (this) {
    MenuSection.BASIS -> LocalBauhausColors.current.ochre
    MenuSection.COMPANION -> LocalBauhausColors.current.cobalt
    MenuSection.REPEATER -> LocalBauhausColors.current.successGreen
}

/**
 * Festes Seitenmenü (immer sichtbar, Teil des Fensters – kein Drawer). Gesperrte Bereiche bleiben an ihrem Platz
 * sichtbar, nur ausgegraut (wie Android v1.26, DrawerItemRules), mit Hinweis per Tooltip.
 */
@Composable
fun Sidebar(
    state: SessionState,
    current: Screen,
    bridge: BridgeStatus,
    bridgeEnabled: Boolean,
    onSelect: (Screen) -> Unit,
    onBridgeToggle: (Boolean) -> Unit,
    /** Firmware-Flash läuft: alle anderen Menüpunkte gesperrt, ruhiger Hinweis oben. */
    flashLock: Boolean = false,
) {
    Column(
        Modifier.width(272.dp).fillMaxHeight().background(MaterialTheme.colorScheme.background)
    ) {
        // Kopf: Emblem + Wortmarke auf abgesetzter Kartenfläche (wie die Menügruppen); der Verbindungsstatus steht oben
        // rechts in der Kopfleiste (connectionChipFor)
        Row(Modifier.padding(start = 12.dp, end = 14.dp, top = 12.dp, bottom = 2.dp).fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, BauhausCornerShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource("meshchosei.png"), contentDescription = null, modifier = Modifier.size(36.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("meshchōsei", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("v${AppVersion.NAME} · ${com.meshcore.desktop.Platform.label}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (com.meshcore.desktop.Platform.windows)
                    Text(tr(com.meshcore.desktop.Platform.WINDOWS_DEBUG_NOTE), fontSize = 10.sp, color = LocalBauhausColors.current.ochre)
            }
        }

        if (flashLock) {
            Text(tr(FLASH_LOCK_HINT), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 14.dp, top = 8.dp).fillMaxWidth()
                    .border(1.dp, LocalBauhausColors.current.ochre, BauhausCornerShape).padding(horizontal = 10.dp, vertical = 6.dp))
        }
        ScrollColumn(Modifier.weight(1f).padding(start = 12.dp, end = 2.dp)) {
            for (section in MenuSection.values()) {
                Spacer(Modifier.height(8.dp))
                SectionGroup(section, state, current, flashLock, onSelect)
            }
            Spacer(Modifier.height(8.dp))
        }

        // Fuß: KI-Brücke-Schalter, fest sichtbar
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp, top = 4.dp).border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)
                .background(MaterialTheme.colorScheme.surface, BauhausCornerShape).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).background(if (bridge.running) LocalBauhausColors.current.successGreen else MaterialTheme.colorScheme.outline))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("KI-Brücke"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    when { bridge.running -> "127.0.0.1:${bridge.port}"; bridge.error != null -> tr("Fehler"); else -> tr("aus") },
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            BauhausSwitch(checked = bridgeEnabled, onCheckedChange = onBridgeToggle, activeColor = LocalBauhausColors.current.ochre)
        }
    }
}

/** Hinweis im Seitenmenü, solange ein Firmware-Flash läuft. */
const val FLASH_LOCK_HINT = "Firmware wird geflasht – das Menü ist bis zum Abschluss gesperrt."

/** Status-Badges oben rechts: blau Node, grün Repeater, gelb KI-Brücke – jeweils nur, wenn aktiv. */
enum class HeaderBadge(val label: String) { NODE("Node OK"), REPEATER("Repeater OK"), BRIDGE("KI-Brücke an") }

fun headerBadges(s: SessionState, bridgeRunning: Boolean): List<HeaderBadge> = listOfNotNull(
    HeaderBadge.NODE.takeIf { s.companionActive },
    HeaderBadge.REPEATER.takeIf { s.repeaterActive },
    HeaderBadge.BRIDGE.takeIf { bridgeRunning }
)

/**
 * Verbindungsstatus als Text („Verbunden (ZephCore)“ …). Sobald die Rolle feststeht, heißt es „Verbunden (ZephCore/MeshCore)“ – auch wenn der
 * Handshake bzw. das Einlesen noch läuft (vorher hing hier „Verbinde …“). Companion = blauer, Repeater = grüner Punkt.
 */
fun badgeFor(s: SessionState, blue: Color, green: Color, ochre: Color, grey: Color): Pair<Color, String> {
    fun connected(family: String?) = if (family != null) tr("Verbunden ({0})", family) else tr("Verbunden")
    return when {
        s.connected && s.role == DeviceRole.COMPANION && s.loggedIn -> green to tr("Eingeloggt: {0}", s.target?.name ?: "")
        s.connected && s.role == DeviceRole.COMPANION ->
            blue to connected(s.companionFirmware ?: DeviceSession.firmwareFamily(s.companion?.firmwareVersion, s.companion?.model))
        s.connected && s.role == DeviceRole.DIRECT_REPEATER -> green to connected(DeviceSession.firmwareFamily(s.firmware, s.board))
        s.connecting || s.connected -> ochre to tr("Verbinde …")
        else -> grey to tr("Nicht verbunden")
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SectionGroup(section: MenuSection, state: SessionState, current: Screen, flashLock: Boolean, onSelect: (Screen) -> Unit) {
    val active = section.isActive(state)
    val edge = section.color()
    // Bauhaus-Kante (5 dp, volle Bereichsfarbe wenn aktiv, sonst Kontur) per drawBehind statt IntrinsicSize –
    // die Einträge enthalten TooltipArea, und Intrinsic-Messungen sind dort nicht sicher.
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, BauhausCornerShape)
            .border(1.dp, if (active) edge.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline, BauhausCornerShape)
            .edgeStripe(if (active) edge else MaterialTheme.colorScheme.outline, 5.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 5.dp, top = 4.dp, bottom = 4.dp)) {
            Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(section.title).uppercase(), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp,
                    color = if (active) edge else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (!active) Text("●", fontSize = 8.sp, color = MaterialTheme.colorScheme.outline)
            }
            for (screen in Screen.values().filter { it.section == section }) {
                val item: @Composable () -> Unit = { MenuItem(screen, selected = screen == current, enabled = active && (!flashLock || screen == current), edge = edge, onClick = { onSelect(screen) }) }
                if (active) item() else TooltipArea(
                    tooltip = {
                        Text(tr(section.lockedHint), fontSize = 12.sp, modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape)
                            .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(8.dp))
                    }
                ) { item() }
            }
        }
    }
}

@Composable
private fun MenuItem(screen: Screen, selected: Boolean, enabled: Boolean, edge: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .background(if (selected) edge.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(3.dp).height(30.dp).background(if (selected) edge else Color.Transparent))
        Spacer(Modifier.width(8.dp))
        Icon(screen.icon, contentDescription = null, tint = if (selected) edge else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(tr(screen.title), fontSize = 14.sp, lineHeight = 17.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            Text(tr(screen.subtitle), fontSize = 11.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
