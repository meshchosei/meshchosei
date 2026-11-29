package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.DesktopDebugReport
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.settings.PreferencesSettings
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.ui.AboutScreen
import com.meshcore.desktop.ui.FirstStartDisclaimer
import com.meshcore.desktop.ui.Screen
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.MeshContact
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.prefs.Preferences

/** Einmaliger Haftungsausschluss (persistiert) und anonymisierter Debug-Bericht für „Fehler melden“. */
class DisclaimerAndReportTest {
    @get:Rule val rule = createComposeRule()

    // ---------------------------------------------------------------- Haftungsausschluss

    @Test fun disclaimerFlagIsPersisted() {
        val node = Preferences.userRoot().node("com/meshcore/desktop-test-${System.nanoTime()}")
        try {
            val a = PreferencesSettings(node)
            assertFalse("neu installiert: noch nicht bestätigt", a.disclaimerAccepted)
            a.disclaimerAccepted = true
            assertTrue("nach Neustart weiterhin bestätigt", PreferencesSettings(node).disclaimerAccepted)
            assertTrue(a.keys().contains("disclaimer_accepted"))
        } finally { node.removeNode() }
    }

    @Test fun firstStartShowsDialogUntilAccepted() {
        val settings = InMemorySettings()
        var quit = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { FirstStartDisclaimer(settings) { quit = true } } } }
        rule.onNodeWithText("Wichtiger Hinweis").assertExists()
        rule.onNodeWithText("Akzeptieren").performClick()
        rule.waitForIdle()
        assertTrue(settings.disclaimerAccepted)
        assertFalse(quit)
        rule.onNodeWithText("Wichtiger Hinweis").assertDoesNotExist()
    }

    @Test fun acceptedDisclaimerIsNotShownAgainAndCancelQuits() {
        val done = InMemorySettings().apply { disclaimerAccepted = true }
        val fresh = InMemorySettings()
        var quit = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface {
            FirstStartDisclaimer(done) {}
            FirstStartDisclaimer(fresh) { quit = true }
        } } }
        rule.onNodeWithText("Abbrechen").performClick()
        rule.waitForIdle()
        assertTrue("Abbrechen beim Erststart beendet die App", quit)
        assertFalse(fresh.disclaimerAccepted)
    }

    @Test fun aboutCanReopenDisclaimerAndMenuIsNamedUeber() {
        assertEquals("Über", Screen.ABOUT.title)
        val app = AppController(InMemorySettings())
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1100.dp, 760.dp)) { AboutScreen(app) } } } }
        rule.onNodeWithText("🄯2026 AHGH").assertExists()
        rule.onNodeWithText("Haftungsausschluss").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Wichtiger Hinweis").assertExists()
        app.shutdown()
    }

    /** „Fehler melden“: erst Bericht in die Zwischenablage + Dialog mit Vorschau – GitHub öffnet erst auf Klick. */
    @Test fun reportBugShowsDialogWithPreviewBeforeOpeningGitHub() {
        var opened = 0
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface {
            com.meshcore.desktop.ui.DebugReportDialog("# meshchōsei Debug-Bericht (Linux)\n- Board: Seeed Wio Tracker L1",
                onCopyAgain = { true }, onOpenGitHub = { opened++ }, onDismiss = {})
        } } }
        rule.onNodeWithText("Der anonymisierte Debug-Bericht wurde in die Zwischenablage kopiert", substring = true).assertExists()
        rule.onNodeWithText("Seeed Wio Tracker L1", substring = true).assertExists()
        assertEquals("Browser noch nicht geöffnet", 0, opened)
        rule.onNodeWithText("GitHub Issues öffnen").performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
    }

    @Test fun aboutClickCopiesReportAndOpensDialog() {
        val app = AppController(InMemorySettings())
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1100.dp, 760.dp)) { AboutScreen(app) } } } }
        rule.onNodeWithText("zuerst ein anonymisierter Debug-Bericht", substring = true).assertExists()   // fester Hinweis
        rule.onNodeWithText("Fehler melden").performClick()
        rule.waitForIdle()
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            // Test-JVM ohne Display: keine Zwischenablage – der Dialog erscheint trotzdem, mit Vorschau zum Kopieren
            rule.onNodeWithText("Debug-Bericht erstellt").assertExists()
        } else {
            rule.onNodeWithText("Debug-Bericht kopiert").assertExists()
            val clip = java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as String
            assertTrue(clip.startsWith("# meshchōsei Debug-Bericht (${Platform.label})"))
        }
        rule.onNodeWithText("# meshchōsei Debug-Bericht (${Platform.label})", substring = true).assertExists()   // Vorschau
        rule.onNodeWithText("Schließen").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Vorschau").assertDoesNotExist()
        app.shutdown()
    }

    // ---------------------------------------------------------------- Debug-Bericht

    private val pub = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val prv = "f".repeat(128)
    private val token = "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a3928"

    private fun input(logs: List<LogEntry>) = DesktopDebugReport.Input(
        generatedAt = "2026-11-28 16:00 CET", appVersion = "2.0", os = "Linux 7.3.6 amd64", java = "21.0.13 (Eclipse Adoptium)",
        desktop = "KDE / wayland", language = "de", theme = "DARK", bluetooth = "BlueZ erreichbar", bridgeRunning = true,
        state = SessionState(
            connected = true, transport = TransportKind.BLE, portLabel = "MeshCore-Test (DF:79:2A:33:EB:CF)", role = DeviceRole.COMPANION,
            companion = CompanionNodeInfo(name = "Andreas M1", model = "ThinkNode M1", firmwareVersion = "v1.18.2-zephcore", publicKeyHex = pub),
            companionFirmware = "ZephCore",
            contacts = listOf(MeshContact(ByteArray(32), pub, pub.take(12), 2, name = "Le Chemin de Tennis")),
            target = MeshContact(ByteArray(32), pub, pub.take(12), 2, name = "Le Chemin de Tennis"),
            loggedIn = true, firmware = "v1.14.0 (Build: 1-Nov-2026)", board = "Seeed Wio Tracker L1",
            lastError = "Login-Timeout bei Le Chemin de Tennis"
        ),
        diagnostics = mapOf("ver" to "v1.14.0 (Build: 1-Nov-2026)", "board" to "Seeed Wio Tracker L1"),
        logs = logs,
        knownSecrets = listOf(token, "geheimPW1"),
        homeDir = "/home/andreas"
    )

    private fun e(dir: LogEntry.Direction, text: String, cat: LogEntry.Category = LogEntry.Category.SYSTEM) = LogEntry(0L, dir, text, cat)

    @Test fun reportKeepsDiagnosticsButNoSecrets() {
        val logs = listOf(
            e(LogEntry.Direction.SYSTEM, "Verbunden mit MeshCore-Test (DF:79:2A:33:EB:CF)"),
            e(LogEntry.Direction.OUT, "[→ Le Chemin de Tennis #a1] password geheimPW1", LogEntry.Category.CLI),
            e(LogEntry.Direction.OUT, "get prv.key", LogEntry.Category.CLI),
            e(LogEntry.Direction.IN, "  -> > $prv", LogEntry.Category.CLI),
            e(LogEntry.Direction.OUT, "set guest.password gast123", LogEntry.Category.CLI),
            e(LogEntry.Direction.OUT, "set lat 46.183850", LogEntry.Category.CLI),
            e(LogEntry.Direction.IN, "  -> > 6.142350", LogEntry.Category.CLI),
            e(LogEntry.Direction.SYSTEM, "KI-Brücke: Authorization Bearer $token"),
            e(LogEntry.Direction.SYSTEM, "Einstellungen in /home/andreas/.java/.userPrefs"),
            e(LogEntry.Direction.IN, "[LoRa RX] SNR +12.0 dB · ADVERT Repeater „Berg-Süd“", LogEntry.Category.LORA),
            e(LogEntry.Direction.SYSTEM, "[Companion] Uhr des Companions gestellt: 1970-01-01T02:40:18Z → 2026-11-28T15:00:00Z")
        )
        val r = DesktopDebugReport.build(input(logs))
        // Diagnose bleibt erhalten
        for (k in listOf("ThinkNode M1", "ZephCore v1.18.2-zephcore", "Seeed Wio Tracker L1", "MeshCore v1.14.0", "Linux 7.3.6", "21.0.13", "Uhr des Companions gestellt"))
            assertTrue("fehlt: $k\n$r", r.contains(k))
        // Geheimnisse und Personenbezug sind weg
        for (k in listOf("geheimPW1", "gast123", prv, token, pub, "a1b2c3d4e5f6", "DF:79:2A:33", "Le Chemin de Tennis", "Andreas M1", "46.183850", "6.142350", "/home/andreas", "MeshCore-Test"))
            assertFalse("enthält: $k\n$r", r.contains(k))
        assertTrue(r.contains("<Node-"))
        assertTrue(r.contains("XX:XX:XX:XX:XX:CF"))
        assertTrue(r.contains("[REDACTED]"))
        assertTrue(r.contains("set lat [POS]"))
        assertFalse("Funkverkehr nicht im Bericht", r.contains("[LoRa RX]"))
        assertTrue(r.contains("~/.java"))
    }

    @Test fun anonymizeHelpers() {
        val names = listOf("Le Chemin de Tennis", "Berg")
        assertEquals("<Node-1> und <Node-2>", DesktopDebugReport.anonymize("Le Chemin de Tennis und Berg", names, null))
        assertEquals("Key a1b2…", DesktopDebugReport.anonymize("Key a1b2c3d4e5f6", emptyList(), null))
        assertEquals("869.618 MHz SF8", DesktopDebugReport.anonymize("869.618 MHz SF8", emptyList(), null))   // Frequenz bleibt
        assertEquals("pos [POS], [POS]", DesktopDebugReport.anonymize("pos 52.520008, 13.404954", emptyList(), null))
    }
}
