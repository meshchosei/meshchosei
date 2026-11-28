package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.MenuSection
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/**
 * Nachbildung des ZephCore-USB-Companions (zephcore/adapters/usb/ZephyrCompanionUSB.cpp):
 *  - Die erste Textzeile nach dem Öffnen startet eine **Text-CLI-Sitzung** (Banner "=== ZephCore Companion ===");
 *    in ihr gehen keine Binärantworten raus (`is_connected() == false`).
 *  - Erst ein DTR-Abfall beendet die Sitzung; das nächste Binärpaket startet eine Binär-Sitzung.
 * Varianten: APP_START wird erst beim zweiten Versuch beantwortet; optional gar kein SELF_INFO; ein unbekanntes Paket.
 */
class FakeZephCoreUsb(private val answerAppStartOnAttempt: Int = 2, private val sendSelfInfo: Boolean = true) : Transport {
    override val kind = TransportKind.USB_SERIAL
    override val label = "/dev/ttyACM0"
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var l: TransportListener
    private var sessionActive = false
    private var textSession = false
    private var appStarts = 0
    var resets = 0
    val ignoredFrames = mutableListOf<Int>()

    override fun open(listener: TransportListener) { l = listener }
    private fun emit(f: () -> Unit) { io.submit(f) }

    override fun sendLine(text: String) {
        if (sessionActive && !textSession) return            // Text in einer Binär-Sitzung: ignoriert
        if (!sessionActive) { emit { l.onLine(""); l.onLine("=== ZephCore Companion ===") } }
        sessionActive = true; textSession = true
        emit { l.onLine(text.trim()); l.onLine("  -> v1.18.2-zephcore (Build: 2026-11-01)") }
    }

    override fun sendFrame(payload: ByteArray) {
        val cmd = payload[0].toInt() and 0xFF
        if (textSession) { ignoredFrames += cmd; return }      // Text-Sitzung: keine Binärantwort
        sessionActive = true
        when (cmd) {
            0x16 -> emit { l.onFrame(deviceInfo()) }
            0x01 -> { appStarts++
                emit { l.onFrame(byteArrayOf(0x15, 1, 2, 3)) }  // unbekanntes Paket (wird roh geloggt)
                if (appStarts >= answerAppStartOnAttempt && sendSelfInfo) emit { l.onFrame(selfInfo()) } }
            0x04 -> emit { l.onFrame(byteArrayOf(0x02, 0, 0, 0, 0)); l.onFrame(byteArrayOf(0x04, 0, 0, 0, 0)) }
            0x14 -> emit { l.onFrame(byteArrayOf(0x0C, 0xE9.toByte(), 0x0F, 0, 0, 0, 0, 0, 0, 0, 0)) }
        }
    }

    override fun resetSession() { resets++; sessionActive = false; textSession = false }
    override fun close() { io.shutdownNow() }

    private fun field(b: ByteArray, off: Int, s: String) { s.toByteArray().copyInto(b, off) }
    fun deviceInfo() = ByteArray(80).also { b -> b[0] = 0x0D; b[1] = 8; b[2] = 50; b[3] = 8
        field(b, 8, "01 Nov 2026"); field(b, 20, "Elecrow ThinkNode-M1"); field(b, 60, "v1.18.2-zephcore") }
    fun selfInfo() = ByteArray(66).also { b -> b[0] = 0x05; b[1] = 1; b[2] = 20; b[3] = 22
        for (i in 4 until 36) b[i] = 0x7A
        val f = 869_525_000L / 1000; val bw = 250_000L
        for (i in 0..3) { b[48 + i] = (f shr (8 * i)).toByte(); b[52 + i] = (bw shr (8 * i)).toByte() }
        b[56] = 11; b[57] = 5; field(b, 58, "M1-Zeph") }
}

class ZephCoreHandshakeTest {
    private suspend fun waitFor(timeoutMs: Long = 5000, cond: () -> Boolean) {
        val t0 = System.currentTimeMillis(); while (!cond() && System.currentTimeMillis() - t0 < timeoutMs) delay(20)
    }

    @Test fun zephCoreTextBannerSwitchesToBinaryAndCompletes() = runBlocking {
        val usb = FakeZephCoreUsb(answerAppStartOnAttempt = 2)
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 300L, transportFactory = { _, _, _, _ -> usb })
        session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0")
        waitFor { session.state.value.loginStatus == "Verbunden (ZephCore)" && session.state.value.companion?.name == "M1-Zeph" }
        val s = session.state.value
        val log = session.logs(500).joinToString("\n") { it.text }

        assertEquals(log, DeviceRole.COMPANION, s.role)                 // nicht als Direkt-Repeater verkannt (ver-Antwort im Text-Modus)
        assertEquals("ZephCore", s.companionFirmware)
        assertEquals(log, "Verbunden (ZephCore)", s.loginStatus)
        assertTrue("Companion-Bereich frei", MenuSection.COMPANION.isActive(s))
        assertEquals(1, usb.resets)                                     // DTR-Reset beendet die Text-Sitzung
        assertEquals("Elecrow ThinkNode-M1", s.companion?.model)
        assertEquals("M1-Zeph", s.companion?.name)
        assertEquals(869.525, s.companion?.freqMhz!!, 0.0001)
        assertTrue(log, log.contains("=== ZephCore Companion ==="))     // Banner im Protokoll
        assertTrue(log, log.contains("Text-Modus"))
        assertTrue(log, log.contains("Versuch 2"))                      // SELF_INFO erst nach zweitem Versuch
        assertTrue(log, log.contains("unbekanntes Paket 0x15: 15 01 02 03"))
        session.close()
    }

    @Test fun completesEvenWithoutSelfInfo() = runBlocking {
        val usb = FakeZephCoreUsb(sendSelfInfo = false)
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 200L, transportFactory = { _, _, _, _ -> usb })
        session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0")
        waitFor { session.state.value.loginStatus == "Verbunden (ZephCore)" }
        val s = session.state.value
        val log = session.logs(500).joinToString("\n") { it.text }
        assertEquals(log, "Verbunden (ZephCore)", s.loginStatus)
        assertTrue(s.companionActive)
        assertTrue(log, log.contains("ohne SELF_INFO"))
        assertEquals("Elecrow ThinkNode-M1", s.companion?.model)
        assertEquals(4073, s.companionBatteryMv)
        session.close()
    }

    @Test fun firmwareFamilyAndRawHex() {
        assertEquals("ZephCore", DeviceSession.firmwareFamily("=== ZephCore Companion ==="))
        assertEquals("ZephCore", DeviceSession.firmwareFamily("v1.18.2-zephcore"))
        assertEquals("MeshCore", DeviceSession.firmwareFamily(null, "MeshCore v1.9"))
        assertEquals(null, DeviceSession.firmwareFamily("Heltec V3"))
        assertEquals("0c e9 0f (3 Byte)", DeviceSession.rawHex(byteArrayOf(0x0C, 0xE9.toByte(), 0x0F)))
    }
}
