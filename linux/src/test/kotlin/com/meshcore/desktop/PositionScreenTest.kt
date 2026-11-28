package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.PositionScreen
import com.meshcore.desktop.ui.TileCache
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Position & Karte mit einem (simulierten) USB-Repeater: Name, Position und GPS-Statuszeile vom aktiven Repeater. */
class PositionScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun usbRepeater(): DeviceSession {
        var l: TransportListener? = null
        val t = object : Transport {
            override val kind = TransportKind.USB_SERIAL
            override val label = "ttyACM0"
            override fun open(listener: TransportListener) { l = listener }
            override fun sendFrame(payload: ByteArray) {}
            override fun sendLine(text: String) {
                val c = text.trim()
                val r = when (c) {
                    "ver" -> "v1.14.0 (Build: 1-Nov-2026)"; "board" -> "Seeed Wio Tracker L1"; "get name" -> "Le Chemin de Tennis"
                    "get lat" -> "> 46.183850"; "get lon" -> "> 6.142350"; "get gps" -> "on state=standby sats=7 fix=3d hdop=0.9 alt=412m"
                    else -> "OK"
                }
                Thread { Thread.sleep(10); l!!.onLine(c); l!!.onLine("  -> $r") }.start()
            }
            override fun close() {}
        }
        return DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
    }

    @Test fun markerBelongsToActiveRepeaterAndRightColumnFits() {
        TileCache.networkEnabled = false
        val session = usbRepeater()
        runBlocking { session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0") }
        val app = AppController(InMemorySettings(), session)
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1000.dp, 720.dp)) { PositionScreen(app) } } } }
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline && session.state.value.repeaterConfig["gps"] == null) { Thread.sleep(100) }
        rule.waitForIdle()
        assertEquals("Le Chemin de Tennis", session.state.value.repeaterName)
        rule.onNodeWithText("Position speichern").assertExists()
        rule.onNodeWithText("on state=standby sats=7 fix=3d hdop=0.9 alt=412m").assertExists()
        // Statuszeile in voller Breite: höchstens zwei Zeilen, kein Umbruch Buchstabe für Buchstabe
        val h = rule.onNodeWithText("on state=standby", substring = true).fetchSemanticsNode().size.height
        assertTrue("GPS-Status zu hoch ($h px)", h < 50)
        // Knöpfe einzeilig und nicht abgeschnitten (früher „Zurücksetz/en“, „Marker zentrier…“)
        for (t in listOf("Zurücksetzen", "Zentrieren", "Position speichern")) {
            val node = rule.onNodeWithText(t, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals("$t mehrzeilig", 1, layouts.first().lineCount)
            val l = layouts.first()
            // natürliche Textbreite muss in den verfügbaren Platz passen (sonst „Marker zentrier…“)
            assertTrue("$t abgeschnitten", l.multiParagraph.intrinsics.maxIntrinsicWidth <= l.layoutInput.constraints.maxWidth)
        }
        app.shutdown()
    }
}
