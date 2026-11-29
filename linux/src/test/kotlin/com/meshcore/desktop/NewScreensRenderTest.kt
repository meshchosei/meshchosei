package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.ui.AboutScreen
import com.meshcore.desktop.ui.NearbyRow
import com.meshcore.desktop.ui.CliScreen
import com.meshcore.desktop.ui.LogScreen
import com.meshcore.desktop.ui.NearbyRepeatersCard
import com.meshcore.desktop.ui.OtaScreen
import com.meshcore.desktop.ui.PasswordScreen
import com.meshcore.desktop.ui.RemoteLoginScreen
import com.meshcore.desktop.ui.RepeaterClockScreen
import com.meshcore.desktop.ui.RepeaterConfigScreen
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test

/**
 * Die neuen Screens (Über, „In der Nähe“-Karte im Login, Uhrzeit, Passwörter, Firmware, Antenne & EIRP) und „Wert setzen“ rendern im
 * Querformat ohne Layout-Absturz (z. B. Intrinsic-Messung mit LazyColumn, Gewichte in unbegrenzter Höhe).
 */
class NewScreensRenderTest {
    @get:Rule val rule = createComposeRule()
    private val app = AppController(InMemorySettings())

    @After fun tearDown() { app.shutdown() }

    private fun show(content: @Composable () -> Unit) {
        // Sekundentakt-Schleifen („vor 5 s“, Uhr, UF2-Laufwerk) würden die Testuhr endlos vorspulen
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Box(Modifier.size(1280.dp, 760.dp)) { content() } } }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test fun about() {
        show { AboutScreen(app) }
        rule.onNodeWithText("GPL-3.0").assertIsDisplayed()
        rule.onNodeWithText("https://github.com/meshchosei/meshchosei").assertExists()
        rule.onNodeWithText("🄯2026 AHGH").assertExists()
        rule.onNodeWithText("v${AppVersion.NAME}").assertIsDisplayed()
        rule.onNodeWithText("Konfigurator für MeshCore- und ZephCore-Repeater: direkt per USB oder als Remote-Admin über LoRa (USB / Bluetooth LE). Mit lokaler KI-Brücke (MCP) und Schreibschutz.").assertExists()
    }

    /** Zweizeiler ohne Knopf/Abzeichen: Name volle Breite, darunter Key · Alter und SNR/RSSI/⇄ einzeilig. */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun nearbyRowIsTwoLinesClickSelectsDoubleClickLogsIn() {
        val key = ByteArray(32) { (0xCC + it).toByte() }
        val r = com.meshcore.repeater.model.LiveRepeater(key, key.joinToString("") { "%02x".format(it) }, snr = 12f, rssi = -45, remoteSnr = 12f, seenAtMs = 0L)
        var clicks = 0; var doubles = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            BauhausTheme(ThemeMode.DARK) {
                Box(Modifier.size(520.dp, 120.dp)) {
                    NearbyRow(r, "Funkturm-Nord mit sehr langem Namen am Berg", 2000L, sel = false, isTarget = true, onClick = { clicks++ }, onDoubleClick = { doubles++ })
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        val line = rule.onNodeWithText("RSSI -45 dBm", useUnmergedTree = true).fetchSemanticsNode().size.height
        for (t in listOf("SNR +12.0 dB", "RSSI -45 dBm", "⇄ +12.0 dB")) {
            val h = rule.onNodeWithText(t, useUnmergedTree = true).fetchSemanticsNode().size.height
            org.junit.Assert.assertTrue("$t umgebrochen ($h px)", h <= line * 1.5)
        }
        rule.onNodeWithText("cccdcecfd0d1 · ", substring = true, useUnmergedTree = true).assertExists()
        val name = rule.onNodeWithText("Funkturm-Nord", substring = true, useUnmergedTree = true).fetchSemanticsNode()
        org.junit.Assert.assertTrue("Name einzeilig", name.size.height < 40)
        // volle Zeilenbreite für den Namen: dieser Name passt bei 520 dp ungekürzt hinein (früher „DO-Funktu…“)
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        name.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        org.junit.Assert.assertFalse("Name gekürzt", layouts.first().isLineEllipsized(0))
        rule.onNodeWithText("Übernehmen").assertDoesNotExist()
        rule.onNodeWithText("gewählt").assertDoesNotExist()
        // Doppelklick → Login, Einfachklick → Auswahl
        rule.onNodeWithText("Funkturm-Nord", substring = true).performMouseInput { doubleClick() }
        rule.mainClock.advanceTimeBy(1000)
        org.junit.Assert.assertEquals(1, doubles)
        rule.onNodeWithText("Funkturm-Nord", substring = true).performMouseInput { click() }
        rule.mainClock.advanceTimeBy(1000)
        org.junit.Assert.assertEquals(1, clicks)
    }

    @Test fun nearbyWithoutCompanionDisablesSearch() {
        show { NearbyRepeatersCard(app, Modifier.size(900.dp, 500.dp)) }
        rule.onNodeWithText("Suchen").assertIsNotEnabled()
        rule.onNodeWithText("REPEATER IN DER NÄHE (0)").assertIsDisplayed()
    }

    @Test fun loginScreenEmbedsNearbyList() {
        show { RemoteLoginScreen(app) }
        rule.onNodeWithText("REPEATER IN DER NÄHE (0)").assertIsDisplayed()
        rule.onNodeWithText("REPEATER IM COMPANION (0)").assertIsDisplayed()
    }

    @Test fun clockPasswordsOta() {
        show { RepeaterClockScreen(app) }
        rule.onNodeWithText("Jetzt synchronisieren").assertExists()
    }

    @Test fun passwords() {
        show { PasswordScreen(app) }
        rule.onNodeWithText("Admin-Passwort ändern").assertIsNotEnabled()
    }

    @Test fun ota() {
        show { OtaScreen(app, null) }
        rule.onNodeWithText("1. Firmware-Datei wählen (.uf2)").assertExists()
        // Ohne UF2-Laufwerk und .uf2-Datei bleibt „Firmware jetzt flashen“ gesperrt
        rule.onNodeWithText("Firmware jetzt flashen").assertIsNotEnabled()
        rule.onNodeWithText("Erneut suchen").assertExists()
        rule.onNodeWithText("nRF52-DFU-Paket wählen (.zip)").assertExists()
        // Nur nRF52-USB-Flash ohne externe Programme: UF2 oben, nRF52-DFU-ZIP darunter, keine BLE-OTA-Karte
        val uf2Top = rule.onNodeWithText("FIRMWARE-UF2 ÜBER USB FLASHEN").fetchSemanticsNode().boundsInRoot.top
        val zipTop = rule.onNodeWithText("NRF52-DFU-ZIP NATIV ÜBER USB FLASHEN").fetchSemanticsNode().boundsInRoot.top
        org.junit.Assert.assertTrue(uf2Top < zipTop)
        for (t in listOf("esptool", "nrfutil", "ESP32")) org.junit.Assert.assertTrue(t, rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("FIRMWARE PER BLUETOOTH (BLE-OTA)").assertDoesNotExist()
        rule.onNodeWithText("OTA-Modus starten („start ota“)").assertDoesNotExist()
        rule.onNodeWithText("Chip-Architektur").assertExists()
        org.junit.Assert.assertEquals("Firmware", com.meshcore.desktop.ui.Screen.OTA.title)
    }

    @Test fun companionConfigAndInfoWithContactsAndMessages() {
        show { com.meshcore.desktop.ui.CompanionConfigScreen(app) }
        rule.onNodeWithText("FUNKPROFIL (LORA)").assertExists()
        rule.onNodeWithText("PFAD-HASH-MODUS").assertExists()
    }

    @Test fun companionInfoTabs() {
        show { com.meshcore.desktop.ui.CompanionInfoScreen(app) }
        rule.onNodeWithText("Kontakte (0)").assertExists()
        // Filterleiste: kein gequetschtes Leer-Kästchen vor „Alle“ – Suchfeld eigene Zeile, fünf gleich hohe Chips
        val chips = listOf("Alle", "Repeater", "Nodes", "Rooms", "Sensoren").map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        org.junit.Assert.assertEquals(1, chips.map { it.height }.distinct().size)
        org.junit.Assert.assertEquals(1, chips.map { it.top }.distinct().size)
        val search = rule.onNodeWithText("Suchen (Name oder Key)").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("Suchfeld über den Chips", search.bottom <= chips.first().top)
        rule.onNodeWithText("Nachrichten (0)").performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Noch keine Nachrichten empfangen.").assertExists()
    }

    @Test fun antennaEirp() {
        show { com.meshcore.desktop.ui.AntennaScreen(app) }
        rule.onNodeWithText("EIRP / ERP & GRENZWERT").assertExists()
        rule.onNodeWithText("ANTENNE & KABELDÄMPFUNG").assertExists()
    }

    @Test fun configWithReferenceControls() {
        show { RepeaterConfigScreen(app) }
        rule.onNodeWithText("WERT SETZEN").assertExists()
    }

    @Test fun cliConsoleWithHelpAndSystemLog() {
        show { CliScreen(app) }
        rule.onNodeWithText("BEFEHLS-HILFE").assertExists()
        rule.onNodeWithText("System & Funk daneben").assertExists()
    }

    @Test fun systemLogHasCategoryFilter() {
        show { LogScreen(app) }
        rule.onNodeWithText("LoRa-Funk").assertExists()
        rule.onNodeWithText("Alles inkl. CLI").assertExists()
    }
}
