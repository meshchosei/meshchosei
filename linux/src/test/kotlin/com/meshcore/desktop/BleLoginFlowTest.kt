package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/** Remote-Login über einen BLE-Companion: Login-Frame geht ungeteilt raus, jeder Schritt steht im Protokoll. */
class BleLoginFlowTest {
    private val repeaterKey = ByteArray(32) { (0xA0 + it).toByte() }

    private fun contactFrame(): ByteArray {
        val f = ByteArray(1 + 32 + 3 + 64 + 32 + 16); f[0] = 0x03
        repeaterKey.copyInto(f, 1); f[33] = 2; f[35] = 0xFF.toByte()
        "Funkturm-Nord".toByteArray().copyInto(f, 1 + 32 + 3 + 64)
        return f
    }

    private inner class FakeBleCompanion(val answerLogin: Boolean) : Transport {
        override val kind = TransportKind.BLE
        override val label = "M1 (DF:79:2A:33:EB:CF)"
        override val info = "BLE: MTU 247 (max. 244 B je Write, Frames ungeteilt), RX-Write \"command\""
        val sent = mutableListOf<ByteArray>()
        private val io = Executors.newSingleThreadExecutor()
        private lateinit var l: TransportListener
        override fun open(listener: TransportListener) { l = listener }
        override fun sendLine(text: String) {}
        override fun close() { io.shutdownNow() }
        override fun sendFrame(payload: ByteArray) {
            sent += payload
            when (payload[0].toInt() and 0xFF) {
                0x01 -> io.submit { l.onFrame(ByteArray(66).also { it[0] = 0x05 }) }
                0x04 -> io.submit { l.onFrame(byteArrayOf(0x02, 0, 0, 0, 0)); l.onFrame(contactFrame()); l.onFrame(byteArrayOf(0x04, 0, 0, 0, 0)) }
                0x1A -> io.submit {
                    // RESP_CODE_SENT: [0x06][flood][tag 4][est_timeout 4]
                    l.onFrame(byteArrayOf(0x06, 1, 1, 2, 3, 4, 0xB8.toByte(), 0x0B, 0, 0))
                    if (answerLogin) { Thread.sleep(50); l.onFrame(byteArrayOf(0x85.toByte(), 1) + repeaterKey.copyOfRange(0, 6)) }
                }
            }
        }
    }

    private suspend fun session(t: Transport): DeviceSession {
        val s = DeviceSession(InMemorySettings(), handshakeWaitMs = 200L, transportFactory = { _, _, _, _ -> t })
        s.connect(TransportKind.BLE, "DF:79:2A:33:EB:CF")
        val t0 = System.currentTimeMillis()
        while (s.state.value.contacts.isEmpty() && System.currentTimeMillis() - t0 < 3000) delay(20)
        return s
    }

    @Test fun loginOverBleSucceedsAndIsLogged() = runBlocking {
        val t = FakeBleCompanion(answerLogin = true)
        val s = session(t)
        val r = s.loginRepeater("Funkturm-Nord", "geheim-1234567")
        assertTrue(r.loggedIn)
        val login = t.sent.single { it[0] == 0x1A.toByte() }
        assertEquals("ungeteilt in einem Frame", 48, login.size)
        val log = s.logs(100).map { it.text }
        assertTrue(log.toString(), log.any { it.startsWith("BLE: MTU 247") })
        assertTrue(log.any { it == "[Login → Funkturm-Nord] CMD_SEND_LOGIN gesendet (48 B, ungeteilt, über BLE)" })
        assertTrue(log.any { it.startsWith("[Login] vom Companion gesendet (Flood), geschätzt 3000 ms") })
        assertTrue(log.any { it.startsWith("[Push] Login erfolgreich") })
        s.close()
    }

    @Test fun loginTimeoutIsLogged() = runBlocking {
        val t = FakeBleCompanion(answerLogin = false)
        val s = session(t)
        val r = s.loginRepeater("Funkturm-Nord", "x")
        assertEquals("Login-Timeout", r.loginStatus)
        assertTrue(s.logs(100).any { it.text.startsWith("Login-Timeout nach") })
        s.close()
    }
}
