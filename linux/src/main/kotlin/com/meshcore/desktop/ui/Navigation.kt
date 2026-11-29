package com.meshcore.desktop.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsApplications
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.ui.graphics.vector.ImageVector
import com.meshcore.desktop.session.SessionState

/**
 * Bereiche des festen Seitenmenüs (Bauhaus-Kantenlogik, STYLE_GUIDE §6):
 *  - BASIS: Verbindung & System – immer aktiv, Ocker-/Gelb-Kante
 *  - COMPANION: aktiv mit verbundenem Companion-Node – Kobalt-Kante
 *  - REPEATER: aktiv mit Repeater per USB direkt oder per Companion eingeloggt – Grün-Kante
 */
enum class MenuSection(val title: String) {
    BASIS("Basis · Verbindung & System"),
    COMPANION("Companion-Node"),
    REPEATER("Repeater");

    fun isActive(s: SessionState): Boolean = when (this) {
        BASIS -> true
        COMPANION -> s.companionActive
        REPEATER -> s.repeaterActive
    }

    /** Hinweis, warum der Bereich gesperrt ist (Tooltip/Untertitel). */
    val lockedHint: String get() = when (this) {
        BASIS -> ""
        COMPANION -> "Companion-Node per USB oder BLE verbinden"
        REPEATER -> "Repeater per USB verbinden oder über Companion einloggen"
    }
}

enum class Screen(val section: MenuSection, val title: String, val subtitle: String, val icon: ImageVector) {
    CONNECTION(MenuSection.BASIS, "Verbindung", "USB-Seriell & Bluetooth LE", Icons.Default.Usb),
    LOG(MenuSection.BASIS, "System-Protokoll", "Verbindung, Handshake & LoRa-Funk", Icons.Default.ReceiptLong),
    AI_BRIDGE(MenuSection.BASIS, "KI-Brücke", "MCP / JSON-RPC lokal", Icons.Default.Psychology),
    SETTINGS(MenuSection.BASIS, "Einstellungen", "Sprache & Design", Icons.Default.Settings),
    ABOUT(MenuSection.BASIS, "Über", "Version, Lizenz, Fehler melden", Icons.Default.Info),

    COMPANION_INFO(MenuSection.COMPANION, "Companion-Info", "Node, Kontakte, Nachrichten", Icons.Default.Hub),
    COMPANION_CONFIG(MenuSection.COMPANION, "Node-Konfiguration", "Name, Funk, TX, Position", Icons.Default.SettingsApplications),
    REMOTE_LOGIN(MenuSection.COMPANION, "Repeater-Login", "Remote-Admin über LoRa", Icons.Default.Login),

    REPEATER_CONFIG(MenuSection.REPEATER, "Konfiguration", "Werte lesen & setzen", Icons.Default.Tune),
    NEIGHBORS(MenuSection.REPEATER, "Nachbarn", "Direkt gehörte Repeater", Icons.Default.CellTower),
    CLI(MenuSection.REPEATER, "CLI-Konsole", "Befehle, Antworten & Hilfe", Icons.Default.Terminal),
    BACKUP(MenuSection.REPEATER, "Backup", "JSON exportieren", Icons.Default.Backup),
    POSITION(MenuSection.REPEATER, "Position & Karte", "Koordinaten auf Karte wählen", Icons.Default.Map),
    CLOCK(MenuSection.REPEATER, "Uhrzeit", "Vom PC synchronisieren", Icons.Default.Schedule),
    ANTENNA(MenuSection.REPEATER, "Antenne & EIRP", "Sendeleistung & Grenzwerte", Icons.Default.SettingsInputAntenna),
    PASSWORDS(MenuSection.REPEATER, "Passwörter", "Admin & Gast ändern", Icons.Default.Key),
    OTA(MenuSection.REPEATER, "Firmware", "ZIP & UF2 über USB flashen", Icons.Default.SystemUpdate);

    companion object {
        /** Ist der aktuelle Screen gesperrt (Link getrennt, Logout), fällt die Anzeige auf „Verbindung“ zurück. */
        fun effective(selected: Screen, s: SessionState, otaHold: Boolean = false, flashing: Boolean = false): Screen = when {
            // Während eines Flashs bleibt die Firmware-Ansicht fest stehen (Menü gesperrt)
            flashing -> OTA
            // Ein Firmware-Update trennt den Repeater (Bootloader) – der OTA-Screen bleibt dabei stehen
            selected.section.isActive(s) || (otaHold && selected == OTA) -> selected
            else -> CONNECTION
        }
    }
}
