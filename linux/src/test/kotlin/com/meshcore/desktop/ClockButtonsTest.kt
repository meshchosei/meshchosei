package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.ClockButtons
import com.meshcore.desktop.ui.RepeaterClockScreen
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Uhrzeit: Spinner nur am ausgelösten Knopf, „Jetzt synchronisieren“ während des Lesens gesperrt. */
class ClockButtonsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun onlyTriggeredButtonSpinsAndSyncIsLockedWhileBusy() {
        assertEquals(ClockButtons(readBusy = false, readEnabled = true, syncBusy = false, syncEnabled = true), ClockButtons.of(true, false, false))
        // Lesen läuft: nur „Lesen“ dreht, Synchronisieren gesperrt und ohne Spinner
        assertEquals(ClockButtons(readBusy = true, readEnabled = true, syncBusy = false, syncEnabled = false), ClockButtons.of(true, true, false))
        // Synchronisieren läuft: nur dieser Knopf dreht, Lesen gesperrt
        assertEquals(ClockButtons(readBusy = false, readEnabled = false, syncBusy = true, syncEnabled = false), ClockButtons.of(true, false, true))
        // ohne Repeater: beides gesperrt
        val off = ClockButtons.of(false, false, false)
        assertTrue(!off.readEnabled && !off.syncEnabled && !off.readBusy && !off.syncBusy)
    }

    /** Simulierter USB-Repeater, dessen `clock`-Antwort 1,5 s dauert. */
    private class SlowClock : Transport {
        var l: TransportListener? = null
        override val kind = TransportKind.USB_SERIAL
        override val label = "ttyACM0"
        override fun open(listener: TransportListener) { l = listener }
        override fun sendFrame(payload: ByteArray) {}
        override fun sendLine(text: String) {
            val c = text.trim()
            val (delay, reply) = when (c) {
                "ver" -> 10L to "v1.14.0 (Build: 1-Nov-2026)"; "board" -> 10L to "Seeed Wio Tracker L1"
                "clock" -> 1500L to "14:05 - 28/11/2026 UTC"; else -> 10L to "OK"
            }
            Thread { Thread.sleep(delay); l!!.onLine(c); l!!.onLine("  -> $reply") }.start()
        }
        override fun close() {}
    }

    @Test fun syncButtonDisabledDuringAutomaticRead() {
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> SlowClock() })
        runBlocking { session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0") }
        val app = AppController(InMemorySettings(), session)
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Surface { Box(Modifier.size(1100.dp, 700.dp)) { RepeaterClockScreen(app) } } } }
        rule.mainClock.advanceTimeBy(300); Thread.sleep(300); rule.mainClock.advanceTimeBy(100)
        // Das automatische „clock“ beim Öffnen läuft noch → Synchronisieren gesperrt
        rule.onNodeWithTag("clock-sync").assertIsNotEnabled()
        // Antwort abwarten → Synchronisieren wieder frei
        val deadline = System.currentTimeMillis() + 6000
        var enabled = false
        while (System.currentTimeMillis() < deadline && !enabled) {
            Thread.sleep(100); rule.mainClock.advanceTimeBy(100)
            enabled = runCatching { rule.onNodeWithTag("clock-sync").assertIsEnabled() }.isSuccess
        }
        assertTrue("nach dem Lesen wieder aktiv", enabled)
        rule.onNodeWithTag("clock-read").assertIsEnabled()
        app.shutdown()
    }
}
