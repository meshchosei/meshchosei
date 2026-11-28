package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.BleGattRules
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleGattRulesTest {

    @Test fun writeTypeFromRxFlags() {
        // MeshCore/ZephCore NUS-RX: write + write-without-response → "command" (wie Android WRITE_TYPE_NO_RESPONSE)
        assertEquals("command", BleGattRules.writeType(listOf("write-without-response", "write")))
        assertEquals("command", BleGattRules.writeType(listOf("Write-Without-Response")))
        assertEquals("command", BleGattRules.writeType(listOf("write-without-response", "encrypt-authenticated-write")))
        // nur Write-Request möglich bzw. Flags unbekannt → "request"
        assertEquals("request", BleGattRules.writeType(listOf("write")))
        assertEquals("request", BleGattRules.writeType(listOf("write", "encrypt-write")))
        assertEquals("request", BleGattRules.writeType(emptyList()))
        assertEquals("request", BleGattRules.writeType(null))
    }

    @Test fun fallbackToRequestOnlyWhenPossible() {
        assertEquals("request", BleGattRules.fallback("command", listOf("write", "write-without-response")))
        assertEquals("command", BleGattRules.fallback("command", listOf("write-without-response")))   // kein Write-Request möglich
        assertEquals("request", BleGattRules.fallback("request", listOf("write", "write-without-response")))
    }

    @Test fun notificationValueToBytes() {
        assertArrayEquals(byteArrayOf(5, 1), BleGattRules.toBytes(byteArrayOf(5, 1)))
        assertArrayEquals(byteArrayOf(5, 1), BleGattRules.toBytes(arrayOf<Byte>(5, 1)))
        assertArrayEquals(byteArrayOf(5, -1), BleGattRules.toBytes(listOf(5.toByte(), 0xFF.toByte())))
        assertNull(BleGattRules.toBytes("nicht"))
        assertNull(BleGattRules.toBytes(listOf("a", 1)))
    }

    /** Companion schweigt: ab Versuch 2 Rückfall auf Write-Request, Diagnose + BLE-spezifischer Hinweis im Protokoll. */
    @Test fun sessionFallsBackAndReportsBleDiagnostics() = runBlocking {
        val t = object : Transport {
            override val kind = TransportKind.BLE
            override val label = "MeshCore-Test (DF:79:2A:33:EB:CF)"
            var type = "command"
            var fallbacks = 0
            override val info get() = "BLE: RX-Write \"$type\" (Flags write-without-response,write), TX-Notify aktiv, 0 Notifications"
            override fun open(listener: TransportListener) {}
            override fun sendFrame(payload: ByteArray) {}
            override fun sendLine(text: String) {}
            override fun close() {}
            override fun fallbackWrites(): String? { if (type == "request") return null; type = "request"; fallbacks++; return "BLE: Wechsel auf Write-Request" }
        }
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 30L, transportFactory = { _, _, _, _ -> t })
        session.connect(TransportKind.BLE, "DF:79:2A:33:EB:CF", displayName = "MeshCore-Test")
        val t0 = System.currentTimeMillis()
        while (session.state.value.loginStatus != "Companion antwortet nicht" && System.currentTimeMillis() - t0 < 3000) delay(20)
        val log = session.logs(50).map { it.text }
        assertEquals(1, t.fallbacks)
        assertTrue(log.toString(), log.contains("BLE: Wechsel auf Write-Request"))
        assertTrue(log.any { it.startsWith("BLE: RX-Write \"command\"") })          // direkt nach dem Verbinden
        assertTrue(log.any { it.startsWith("BLE: RX-Write \"request\"") })          // Diagnose beim Scheitern
        assertTrue(log.contains("Companion-Handshake: Versuch 2/3"))
        assertEquals(DeviceSession.MSG_BLE_NO_REPLY, session.state.value.lastError)
        session.close()
    }
}
