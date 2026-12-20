package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.CliConsoleRules
import com.meshcore.desktop.session.CliHistory
import com.meshcore.desktop.session.CliSource
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.CliHelpPanel
import com.meshcore.desktop.ui.LogView
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** CLI-Konsole getrennt vom System-/Funkprotokoll; Befehls-Hilfe aus der Android-CLI-Referenz. */
class CliConsoleTest {
    @get:Rule val rule = createComposeRule()

    // ---------------------------------------------------------------- Hilfe & Vorschläge

    @Test fun helpListIsCompactAndCoversCommonCommands() {
        val all = CliConsoleRules.helpList("", usbDirect = true)
        val syntaxes = all.map { it.syntax }
        for (k in listOf("get <variable>", "set <variable> <wert>", "ver", "clock", "clock sync", "neighbors", "advert", "stats-core", "reboot")) assertTrue(k, k in syntaxes)
        assertEquals("jede Syntax nur einmal", syntaxes.size, syntaxes.toSet().size)
        assertTrue(all.first { it.syntax == "reboot" }.dangerous)
        // stats-* nur seriell: remote nicht angeboten
        assertFalse(CliConsoleRules.helpList("", usbDirect = false).any { it.syntax.startsWith("stats-") })
    }

    @Test fun suggestionsAndExplanationWhileTyping() {
        val s = CliConsoleRules.suggest("clo", usbDirect = true).map { it.insertText.trim() }
        assertEquals("clock", s.first()); assertTrue("clock sync" in s)
        assertEquals("set advert.interval <min>", CliConsoleRules.explain("set advert.interval 120")!!.syntax)
        assertEquals("clock sync", CliConsoleRules.explain("clock sync")!!.syntax)
        assertNull(CliConsoleRules.explain("frobnicate"))
        assertTrue(CliConsoleRules.explain("get radio")!!.description.isNotBlank())
    }

    @Test fun dangerousCommandsNeedConfirmation() {
        for (c in listOf("reboot", "erase", "start ota", "set prv.key abc")) assertTrue(c, CliConsoleRules.isDangerous(c))
        for (c in listOf("ver", "get name", "clock sync", "neighbors")) assertFalse(c, CliConsoleRules.isDangerous(c))
    }

    @Test fun dmcFirmwareSuggestsDmcCommands() {
        val dmc = com.meshcore.repeater.model.FilterDialect.DMC
        val list = CliConsoleRules.helpList("", usbDirect = true, dialect = dmc).map { it.syntax }
        assertTrue("dmc hash <1-3>" in list)
        assertTrue("dmc types" in list)
        assertTrue("filter add <bed>=<wert> …" in list)   // jhuebert-Regeln bleiben "filter"
        assertFalse("filter on" in list)
        assertTrue(CliConsoleRules.suggest("dmc wl", usbDirect = true, dialect = dmc).isNotEmpty())
        assertTrue(CliConsoleRules.suggest("dmc wl", usbDirect = true).isEmpty())
        assertTrue(CliConsoleRules.isDangerous("dmc RESET"))
    }

    @Test fun helpListIsSearchable() {
        assertTrue("neighbors" in CliConsoleRules.helpList("neighbors", true).map { it.syntax })
        // Suche auch in der (übersetzten) Beschreibung
        assertTrue(CliConsoleRules.helpList("Uhrzeit", true).any { it.syntax == "clock sync" })
        assertTrue(CliConsoleRules.helpList("zzzz-nichts", true).isEmpty())
    }

    @Test fun historyUpDownKeepsDraft() {
        val h = CliHistory()
        assertNull(h.up("x"))
        h.add("ver"); h.add("clock"); h.add("ver")      // Duplikat rückt nach hinten
        assertEquals(listOf("clock", "ver"), h.entries)
        assertEquals("ver", h.up("get na"))
        assertEquals("clock", h.up("ver"))
        assertEquals("clock", h.up("clock"))            // oberster bleibt
        assertEquals("ver", h.down())
        assertEquals("get na", h.down())                // zurück zur angefangenen Eingabe
        assertNull(h.down())
    }

    // ---------------------------------------------------------------- Trennung in der Sitzung

    /** USB-direkt-Repeater: CLI-Zeilen landen als CLI im Protokoll und im Konsolen-Transkript, Funk/System nicht. */
    @Test fun cliTrafficIsSeparatedFromSystemAndRadio() = runBlocking {
        var listener: TransportListener? = null
        val t = object : Transport {
            override val kind = TransportKind.USB_SERIAL
            override val label = "ttyACM0"
            override fun open(l: TransportListener) { listener = l }
            override fun sendFrame(payload: ByteArray) {}
            override fun sendLine(text: String) {
                val reply = when (text.trim()) { "ver" -> "v1.14.0 (Build: 1-Nov-2026)"; "board" -> "Seeed Wio Tracker L1"; "get name" -> "Berg-Süd"; else -> "OK" }
                Thread { Thread.sleep(20); listener!!.onLine(text.trim()); listener!!.onLine("  -> $reply") }.start()
            }
            override fun close() {}
        }
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0")
        assertTrue(session.state.value.repeaterActive)

        val r = session.runConsoleCommand("get name")
        assertEquals("Berg-Süd", r.reply)
        session.runCli("board")                                     // App-Abfrage (z. B. Auto-Lesen)
        session.runConsoleCommand("password geheim1")

        val tr = session.cliTranscript.value
        val console = tr.filter { it.source == CliSource.CONSOLE }
        assertEquals(listOf("get name", "password •••"), console.map { it.command })
        assertEquals("Berg-Süd", console[0].reply)
        assertTrue(console.all { it.done })
        assertTrue(tr.any { it.source == CliSource.APP && it.command == "board" })
        assertFalse("Passwort nie im Transkript", tr.any { (it.reply ?: "").contains("geheim1") || it.command.contains("geheim1") })

        val logs = session.logs(500)
        assertTrue(logs.any { it.category == LogEntry.Category.CLI && it.text == "get name" })
        assertTrue(logs.any { it.category == LogEntry.Category.SYSTEM && it.text.startsWith("Direkt per USB") })
        assertFalse(logs.any { it.text.contains("geheim1") })
        // System-Protokoll (Standardansicht) enthält keine CLI-Zeilen
        assertFalse(logs.filter { LogView.SYSTEM_AND_RADIO.accepts(it) }.any { it.category == LogEntry.Category.CLI })
        session.clearCliTranscript()
        assertTrue(session.cliTranscript.value.isEmpty())
        session.close()
    }

    @Test fun pushPacketsAreRadioCategory() {
        assertEquals(LogEntry.Category.LORA, LogEntry.categoryOf("[LoRa RX] SNR +13.0 dB · RSSI -54 dBm"))
        assertEquals(LogEntry.Category.LORA, LogEntry.categoryOf("[Push] Neuer Kontakt: Berg-Süd"))
        assertEquals(LogEntry.Category.LORA, LogEntry.categoryOf("[Mesh] Repeater in Reichweite: Berg"))
        assertEquals(LogEntry.Category.SYSTEM, LogEntry.categoryOf("[Companion] SELF_INFO M1"))
        assertTrue(LogView.RADIO.accepts(LogEntry(0, LogEntry.Direction.IN, "[LoRa RX] x", LogEntry.Category.LORA)))
        assertFalse(LogView.SYSTEM.accepts(LogEntry(0, LogEntry.Direction.IN, "[LoRa RX] x", LogEntry.Category.LORA)))
        assertTrue(LogView.ALL.accepts(LogEntry(0, LogEntry.Direction.OUT, "ver", LogEntry.Category.CLI)))
    }

    // ---------------------------------------------------------------- Oberfläche

    @Test fun helpPanelChipPutsCommandIntoInput() {
        var picked: String? = null
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Box(Modifier.size(600.dp, 700.dp)) { CliHelpPanel(usbDirect = true, Modifier) { picked = it } } } }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("BEFEHLS-HILFE").assertIsDisplayed()
        rule.onNodeWithText("Befehl oder Stichwort suchen").assertExists()
        rule.onAllNodesWithText("clock sync")[0].performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals("clock sync", picked)
    }
}
