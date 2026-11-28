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
import com.meshcore.desktop.ui.NeighborsScreen
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** „Nachbarn“: Beim Öffnen wird `neighbors` automatisch gesendet und die Liste gefüllt – ohne Klick. */
class NeighborsAutoReadTest {
    @get:Rule val rule = createComposeRule()

    private class FakeRepeater : Transport {
        val sent = mutableListOf<String>()
        var l: TransportListener? = null
        override val kind = TransportKind.USB_SERIAL
        override val label = "ttyACM0"
        override fun open(listener: TransportListener) { l = listener }
        override fun sendFrame(payload: ByteArray) {}
        override fun sendLine(text: String) {
            val c = text.trim(); synchronized(sent) { sent += c }
            val lines = when (c) {
                "ver" -> listOf("v1.14.0 (Build: 1-Nov-2026)"); "board" -> listOf("Seeed Wio Tracker L1")
                "neighbors" -> listOf("a1b2c3d4:35:48", "5e6f7a8b:600:-12")
                else -> listOf("OK")
            }
            Thread { Thread.sleep(10); l!!.onLine(c); lines.forEach { l!!.onLine("  -> $it") } }.start()
        }
        override fun close() {}
    }

    @Test fun openingNeighborsReadsThemAutomatically() {
        val t = FakeRepeater()
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        runBlocking { session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0") }
        assertTrue(session.state.value.repeaterActive)
        assertTrue("vor dem Öffnen noch nicht gelesen", synchronized(t.sent) { "neighbors" !in t.sent })
        val app = AppController(InMemorySettings(), session)

        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1000.dp, 600.dp)) { NeighborsScreen(app) } } } }
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline && session.state.value.neighbors.size < 2) Thread.sleep(50)
        rule.waitForIdle()

        assertEquals("genau ein automatisches Einlesen", 1, synchronized(t.sent) { t.sent.count { it == "neighbors" } })
        assertEquals(listOf("a1b2c3d4", "5e6f7a8b"), session.state.value.neighbors.map { it.keyPrefix })
        rule.onNodeWithText("a1b2c3d4").assertExists()
        rule.onNodeWithText("Einlesen").assertExists()   // manuelles Aktualisieren bleibt
        app.shutdown()
    }

    @Test fun nothingIsSentWithoutActiveRepeater() {
        val app = AppController(InMemorySettings())
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1000.dp, 600.dp)) { NeighborsScreen(app) } } } }
        rule.waitForIdle()
        assertTrue(app.session.state.value.neighbors.isEmpty())
        assertTrue(app.session.logs(50).none { it.text == "neighbors" })
        app.shutdown()
    }
}
