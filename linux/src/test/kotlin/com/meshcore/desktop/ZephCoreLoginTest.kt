package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.service.RepeaterProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/**
 * Remote-Login über einen Companion ohne GPS-Zeit (ThinkNode M1 / ZephCore 1.18.2, real gemessen: Uhr 1970) an einem
 * Repeater, der den M1 schon kennt. Nachgebildet nach Firmware-Quelle:
 *  - ZephCore BaseChatMesh::sendLogin: Login-Zeitstempel = Companion-Uhr (getCurrentTimeUnique)
 *  - Repeater handleLoginReq: `sender_timestamp <= client->last_timestamp` → still verworfen (kein Push)
 *  - CompanionMesh::handleCmdSetDeviceTime: nur vorwärts; mit GPS-Zeit ignoriert (OK)
 */
class ZephCoreLoginTest {
    private val repeaterKey = ByteArray(32) { (0xA0 + it).toByte() }
    private val realNow = 1_795_861_897L
    /** Beim Repeater gespeicherter Zeitstempel eines früheren Logins dieser Companion-Identität. */
    private val repeaterLastTimestamp = 1_790_000_000L

    private inner class FakeCompanion(var clock: Long, val hasGpsTime: Boolean, kind0: TransportKind) : Transport {
        override val kind = kind0
        override val label = "Companion"
        val sent = mutableListOf<ByteArray>()
        private val io = Executors.newSingleThreadExecutor()
        private lateinit var l: TransportListener
        override fun open(listener: TransportListener) { l = listener }
        override fun sendLine(text: String) {}
        override fun close() { io.shutdownNow() }
        private fun contact() = ByteArray(1 + 32 + 3 + 64 + 32 + 16).also { f ->
            f[0] = 0x03; repeaterKey.copyInto(f, 1); f[33] = 2; f[35] = 0xFF.toByte(); "Funkturm-Nord".toByteArray().copyInto(f, 100)
        }
        override fun sendFrame(payload: ByteArray) {
            sent += payload.copyOf()
            when (payload[0].toInt() and 0xFF) {
                0x01 -> io.submit { l.onFrame(ByteArray(66).also { it[0] = 0x05 }) }
                0x04 -> io.submit { l.onFrame(byteArrayOf(0x02, 0, 0, 0, 0)); l.onFrame(contact()); l.onFrame(byteArrayOf(0x04, 0, 0, 0, 0)) }
                0x05 -> io.submit { l.onFrame(ByteArray(5).also { RepeaterProtocol.putLe32(it, 1, clock); it[0] = 0x09 }) }
                0x06 -> io.submit {
                    val secs = RepeaterProtocol.getLe32(payload, 1)
                    when { hasGpsTime -> l.onFrame(byteArrayOf(0x00)); secs >= clock -> { clock = secs; l.onFrame(byteArrayOf(0x00)) }; else -> l.onFrame(byteArrayOf(0x01, 6)) }
                }
                0x1A -> io.submit {
                    l.onFrame(byteArrayOf(0x06, 1, 1, 2, 3, 4, 0xD0.toByte(), 0x07, 0, 0))
                    if (clock > repeaterLastTimestamp) { Thread.sleep(30); l.onFrame(byteArrayOf(0x85.toByte(), 1) + repeaterKey.copyOfRange(0, 6)) }
                    // sonst: Repeater meldet "Possible login replay attack!" und antwortet nicht
                }
            }
        }
    }

    private suspend fun session(t: FakeCompanion): DeviceSession {
        val s = DeviceSession(InMemorySettings(), handshakeWaitMs = 200L, loginMinTimeoutMs = 300L, transportFactory = { _, _, _, _ -> t })
        s.connect(t.kind, "X")
        val t0 = System.currentTimeMillis()
        while (s.state.value.contacts.isEmpty() && System.currentTimeMillis() - t0 < 3000) delay(20)
        return s
    }

    private suspend fun m1Login(kind: TransportKind) {
        val m1 = FakeCompanion(clock = 9_618L, hasGpsTime = false, kind0 = kind)
        val s = session(m1)
        val r = s.loginRepeater("Funkturm-Nord", "geheim")
        assertTrue(r.lastError ?: "", r.loggedIn)
        // Uhr wurde vor dem Login gestellt
        val setIdx = m1.sent.indexOfFirst { it[0] == 0x06.toByte() }
        val loginIdx = m1.sent.indexOfFirst { it[0] == 0x1A.toByte() }
        assertTrue("SET_DEVICE_TIME vor CMD_SEND_LOGIN", setIdx in 0 until loginIdx)
        assertTrue(m1.clock > repeaterLastTimestamp)
        val log = s.logs(200).map { it.text }
        assertTrue(log.toString(), log.any { it.startsWith("Uhr des Companions gestellt: 1970-01-01T02:40:18Z") })
        s.close()
    }

    @Test fun zephCoreM1LoginOverUsb() = runBlocking { m1Login(TransportKind.USB_SERIAL) }
    @Test fun zephCoreM1LoginOverBle() = runBlocking { m1Login(TransportKind.BLE) }

    @Test fun loginWithOldClockIsSilentlyDroppedByRepeater() = runBlocking {
        // Gegenprobe ohne Abgleich (Uhr bleibt 1970, z. B. App ohne Zeit-Sync): Timeout
        val fake = FakeCompanion(clock = 9_618L, hasGpsTime = true, kind0 = TransportKind.BLE)   // ignoriert SET (wie mit „GPS“-Flag)
        val s = session(fake)
        val r = s.loginRepeater("Funkturm-Nord", "geheim")
        assertFalse(r.loggedIn)
        assertEquals("Login-Timeout", r.loginStatus)
        s.close()
    }

    @Test fun meshCoreL1WithGpsTimeNeedsNoSync() = runBlocking {
        val l1 = FakeCompanion(clock = System.currentTimeMillis() / 1000, hasGpsTime = true, kind0 = TransportKind.USB_SERIAL)
        val s = session(l1)
        assertTrue(s.loginRepeater("Funkturm-Nord", "geheim").loggedIn)
        assertTrue("Uhr stimmt → kein SET_DEVICE_TIME", l1.sent.none { it[0] == 0x06.toByte() })
        s.close()
    }
}
