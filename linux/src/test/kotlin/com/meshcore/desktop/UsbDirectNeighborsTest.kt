package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.NeighborsParser
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.LogView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** USB-Direkt-Repeater: `neighbors` als Konsolentext, Verbindungs-Spinner, Hinweis im LoRa-Funk-Tab. */
class UsbDirectNeighborsTest {

    @Test fun parsesSerialConsoleOutput() {
        // MeshCore/ZephCore über USB: Pfeil nur vor der ersten Zeile, CRLF
        val n = NeighborsParser.parse("  -> a1b2c3d4:42:30\r\n0F0E0D0C:3600:-22\r\n")
        assertEquals(listOf("a1b2c3d4", "0f0e0d0c"), n.map { it.keyPrefix })
        assertEquals(listOf(42L, 3600L), n.map { it.heardSecondsAgo })
        assertEquals(7.5, n[0].snr!!, 1e-9); assertEquals(-5.5, n[1].snr!!, 1e-9)
        assertEquals("a1b2c3d4:42:30", n[0].raw)
    }

    @Test fun ignoresEchoPromptLogLinesAndNone() {
        val text = "neighbors\n> a1b2c3d4:5:0\n[00:01:02.123,000] <inf> zephcore: CLI cmd len=9: neighbors\n" +
            "Repeater ID: abcdef\n0f0e0d0c:17:-4\n\n"
        assertEquals(listOf("a1b2c3d4", "0f0e0d0c"), NeighborsParser.parse(text).map { it.keyPrefix })
        assertTrue(NeighborsParser.parse("  -> -none-").isEmpty())
        assertTrue(NeighborsParser.parse("-none-").isEmpty())
        assertTrue(NeighborsParser.parse("").isEmpty())
        // doppelte Zeilen (Echo eines Wiederholversuchs) nur einmal
        assertEquals(1, NeighborsParser.parse("a1b2c3d4:5:0\na1b2c3d4:5:0").size)
    }

    /** Simulierter MeshCore-Repeater an /dev/ttyACM0 (Echo + "  -> …" + Folgezeilen ohne Pfeil). */
    private class DirectRepeater : Transport {
        var listener: TransportListener? = null
        override val kind = TransportKind.USB_SERIAL
        override val label = "ttyACM0"
        override fun open(l: TransportListener) { listener = l }
        override fun sendFrame(payload: ByteArray) {}
        override fun sendLine(text: String) {
            val cmd = text.trim()
            Thread {
                Thread.sleep(15)
                val l = listener!!
                l.onLine(cmd)
                when (cmd) {
                    "ver" -> l.onLine("  -> v1.14.0 (Build: 1-Nov-2026)")
                    "board" -> l.onLine("  -> Seeed Wio Tracker L1")
                    "neighbors" -> { l.onLine("  -> a1b2c3d4:42:30"); Thread.sleep(5); l.onLine("0f0e0d0c:3600:-22"); l.onLine("deadbeef:7:12") }
                    else -> l.onLine("  -> OK")
                }
            }.start()
        }
        override fun close() {}
    }

    @Test fun directRepeaterNeighborsReachTheTableAndSpinnerStops() = runBlocking {
        val t = DirectRepeater()
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        val st = session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0")
        assertEquals(DeviceRole.DIRECT_REPEATER, st.role)
        assertFalse("Spinner aus, sobald verbunden", session.state.value.connecting)
        val list = session.readNeighbors()
        assertEquals(listOf("a1b2c3d4", "0f0e0d0c", "deadbeef"), list.map { it.keyPrefix })
        assertEquals(list, session.state.value.neighbors)
        assertEquals(3.0, list[2].snr!!, 1e-9)
        session.close()
    }

    @Test fun loraTabShowsHintOnlyForDirectRepeater() {
        assertTrue(LogView.showDirectRadioHint(LogView.RADIO, DeviceRole.DIRECT_REPEATER))
        assertFalse(LogView.showDirectRadioHint(LogView.RADIO, DeviceRole.COMPANION))
        assertFalse(LogView.showDirectRadioHint(LogView.SYSTEM, DeviceRole.DIRECT_REPEATER))
        assertTrue(LogView.DIRECT_RADIO_HINT.contains("Companion"))
    }
}
