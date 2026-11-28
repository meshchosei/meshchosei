package com.meshcore.desktop

import com.meshcore.desktop.transport.BleGattRules
import com.meshcore.repeater.service.RepeaterProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MTU-Regeln für den BLE-Rückkanal. Companion-Frames werden NIE zerteilt (MeshCore/ZephCore: 1 Write = 1 Frame,
 * Android BleConnectionManager genauso); nur Klartext wird in MTU-Stücke geteilt.
 */
class BleMtuRulesTest {
    /** Echtes CMD_SEND_LOGIN: [0x1A][pub_key 32][Passwort][NUL] – mit 14-Zeichen-Passwort genau 48 Byte. */
    private val login = RepeaterProtocol.buildLoginFrame(ByteArray(32) { (0xA0 + it).toByte() }, "geheim-1234567")

    @Test fun loginFrameIs48Bytes() {
        assertEquals(48, login.size)
        assertEquals(0x1A.toByte(), login[0])
    }

    @Test fun maxPayloadFromMtu() {
        assertEquals(20, BleGattRules.maxPayload(null))
        assertEquals(20, BleGattRules.maxPayload(23))
        assertEquals(20, BleGattRules.maxPayload(10))
        assertEquals(61, BleGattRules.maxPayload(64))
        assertEquals(244, BleGattRules.maxPayload(247))
    }

    @Test fun loginFrameIsSentWholeNeverSplit() {
        // MTU ≥ 64 (BlueZ handelt mit ZephCore 247 aus): ungeteilt senden
        assertTrue(BleGattRules.frameFits(login.size, 64))
        assertTrue(BleGattRules.frameFits(login.size, 247))
        // MTU unbekannt: nicht blockieren (real gemessen: 48 B gehen in einem Write durch)
        assertTrue(BleGattRules.frameFits(login.size, null))
        // MTU bekannt 23: passt nicht → wird abgelehnt und gemeldet, NICHT in 20-Byte-Stücke geteilt –
        // drei Writes wären beim Companion drei kaputte Befehle (0x1A…, Key-Rest, Passwort-Rest)
        assertFalse(BleGattRules.frameFits(login.size, 23))
    }

    @Test fun onlyTextIsChunkedInto20ByteParts() {
        val text = "get flood.advert.interval\r\n".toByteArray() + "x".repeat(21).toByteArray()   // 48 Byte Klartext
        assertEquals(48, text.size)
        val parts = BleGattRules.textChunks(text, 23)
        assertEquals(listOf(20, 20, 8), parts.map { it.size })
        assertArrayEquals(text, parts.reduce { a, b -> a + b })
        assertEquals(listOf(48), BleGattRules.textChunks(text, 64).map { it.size })
    }
}
