package com.meshcore.desktop

import com.meshcore.desktop.session.CompanionPushDecoder
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Byte-Beispiele nach MeshCore companion_radio/MyMesh.cpp (PUSH_CODE_*) und src/Packet.cpp (readFrom). */
class CompanionPushDecoderTest {
    private fun hex(s: String) = s.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    @Test fun logRxDataExampleFromReport() {
        // 88 · SNR 0x34 (=52/4 = +13.0 dB) · RSSI 0xca (= -54 dBm) · Header 0x14 = Route 0 (TransportFlood), Typ 5 (GRP_TXT)
        // · Transport-Codes a1 b2 c3 d4 · path_len 02 (2 Hops à 1 Byte) · Pfad 5e 7f · Payload 6 Byte
        val f = hex("88 34 ca 14 a1 b2 c3 d4 02 5e 7f 11 22 33 44 55 66")
        val line = CompanionPushDecoder.describe(f)!!
        assertTrue(line, line.startsWith("[LoRa RX] SNR +13.0 dB · RSSI -54 dBm · TransportFlood · GRP_TXT · 2 Hops (14 B)"))
        assertTrue("Hex-Vorschau", line.endsWith("· 14 a1 b2 c3 d4 02 5e 7f 11 22 33 44 …"))
        val p = CompanionPushDecoder.decodeLoraPacket(f.copyOfRange(3, f.size))!!
        assertEquals(0xb2a1 to 0xd4c3, p.transportCodes)
        assertEquals("5e,7f", p.pathHex)
        assertEquals(6, p.payloadLen)
    }

    private fun advertPayload(name: String, flags: Int, lat: Int? = null, lon: Int? = null): ByteArray {
        val key = ByteArray(32) { (0xA0 + it).toByte() }
        val ts = byteArrayOf(0x00, 0x10, 0x5f, 0x69)              // LE-Zeitstempel
        val sig = ByteArray(64) { 0x55 }
        val ll = if (lat != null && lon != null) le32(lat) + le32(lon) else ByteArray(0)
        return key + ts + sig + byteArrayOf(flags.toByte()) + ll + name.toByteArray()
    }
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    @Test fun floodAdvertWithNameAndPosition() {
        // Header 0x11 = Flood (1) + ADVERT (4<<2); path_len 01 (1 Hop), Pfad 3c; Flags 0x92 = Name + LatLon + Repeater
        val raw = byteArrayOf(0x11, 0x01, 0x3c) + advertPayload("Funkturm-Nord", 0x92, 52_520_008, 13_404_954)
        val f = byteArrayOf(0x88.toByte(), (-22).toByte(), (-97).toByte()) + raw
        val line = CompanionPushDecoder.describe(f, hexPreview = 0)!!
        assertEquals("[LoRa RX] SNR -5.5 dB · RSSI -97 dBm · Flood · ADVERT · 1 Hop · Repeater „Funkturm-Nord“ a0a1a2a3 (${raw.size} B)", line)
        val a = CompanionPushDecoder.decodeLoraPacket(raw)!!.advert!!
        assertEquals(52.520008, a.lat!!, 1e-6)
        assertEquals(13.404954, a.lon!!, 1e-6)
        assertEquals("a0a1a2a3a4a5", a.pubKeyPrefix)
    }

    @Test fun directTextMessageWithTwoByteHashes() {
        // Header 0x0A = Direct (2) + TXT_MSG (2<<2); path_len 0x43 = Hash-Größe 2, 3 Hops → 6 Pfad-Bytes
        val raw = hex("0a 43 11 11 22 22 33 33 aa bb cc dd ee")
        val p = CompanionPushDecoder.decodeLoraPacket(raw)!!
        assertEquals("Direct", p.route); assertEquals("TXT_MSG", p.payloadType)
        assertEquals(3, p.hops); assertEquals(2, p.hashSize)
        assertEquals("1111,2222,3333", p.pathHex)
        assertNull(p.transportCodes)
        assertEquals(5, p.payloadLen)
    }

    @Test fun allPayloadTypesAndInvalidPackets() {
        val expected = listOf("REQ", "RESPONSE", "TXT_MSG", "ACK", "ADVERT", "GRP_TXT", "GRP_DATA", "ANON_REQ", "PATH", "TRACE", "MULTIPART", "CONTROL")
        expected.forEachIndexed { t, name -> assertEquals(name, CompanionPushDecoder.decodeLoraPacket(byteArrayOf(((t shl 2) or 1).toByte(), 0, 0x42))!!.payloadType) }
        assertEquals("TransportDirect", CompanionPushDecoder.decodeLoraPacket(hex("0f 01 00 02 00 00 42"))!!.route)
        assertNull("Pfad länger als Paket", CompanionPushDecoder.decodeLoraPacket(hex("11 05 01 02")))
        assertNull("ohne Payload", CompanionPushDecoder.decodeLoraPacket(hex("11 00")))
        assertNull("Hash-Größe 4 ist ungültig", CompanionPushDecoder.decodeLoraPacket(hex("11 c1 01 02 03 04 05")))
        val bad = CompanionPushDecoder.describe(hex("88 08 c4 11 05 01"))!!
        assertTrue(bad, bad.contains("nicht dekodierbar") && bad.contains("SNR +2.0 dB · RSSI -60 dBm"))
    }

    @Test fun otherPushCodesAreNamedNotUnknown() {
        val key = "a1b2c3d4e5f6" + "00".repeat(26)
        val keyBytes = hex(key.chunked(2).joinToString(" "))
        val names = { p: String -> if (p.startsWith("a1b2c3")) "Funkturm-Nord" else null }
        assertEquals("[Push] ADVERT von Funkturm-Nord (a1b2c3d4)", CompanionPushDecoder.describe(byteArrayOf(0x80.toByte()) + keyBytes, names))
        assertEquals("[Push] Pfad aktualisiert: Funkturm-Nord (a1b2c3d4)", CompanionPushDecoder.describe(byteArrayOf(0x81.toByte()) + keyBytes, names))
        assertEquals("[Push] Zustellung bestätigt · ACK de ad be ef · 1234 ms", CompanionPushDecoder.describe(hex("82 de ad be ef d2 04 00 00")))
        assertEquals("[Push] Nachricht(en) warten im Companion", CompanionPushDecoder.describe(hex("83")))
        assertEquals("[Push] Rohdaten · SNR +6.0 dB · RSSI -70 dBm (3 B)", CompanionPushDecoder.describe(hex("84 18 ba ff 01 02 03")))
        assertEquals("[Push] Login erfolgreich · Funkturm-Nord (a1b2c3d4)", CompanionPushDecoder.describe(hex("85 00 a1 b2 c3 d4 e5 f6"), names))
        assertEquals("[Push] Status-Antwort von Funkturm-Nord (a1b2c3d4) (4 B)", CompanionPushDecoder.describe(hex("87 00 a1 b2 c3 d4 e5 f6 01 02 03 04"), names))
        // Trace: path_len 2, path_sz 0 → 2 SNR-Werte + letzter
        assertEquals("[Push] Trace #12345678 · 2 Hops · SNR je Hop: +5.0 / -2.5 · zuletzt +8.0 dB",
            CompanionPushDecoder.describe(hex("89 00 02 00 78 56 34 12 00 00 00 00 aa bb 14 f6 20")))
        assertEquals("[Push] Kontaktspeicher voll", CompanionPushDecoder.describe(hex("90")))
        assertNotNull(CompanionPushDecoder.describe(hex("8f") + keyBytes))
        assertNull("kein Push-Code", CompanionPushDecoder.describe(hex("05 00")))
    }

    private fun newAdvertFrame(name: String): ByteArray {
        val f = ByteArray(1 + 32 + 3 + 64 + 32 + 16)
        f[0] = 0x8A.toByte()
        for (i in 0 until 32) f[1 + i] = (0xC0 + i).toByte()
        f[33] = 2                                   // Repeater
        f[35] = 0xFF.toByte()                       // Pfad unbekannt
        name.toByteArray().copyInto(f, 1 + 32 + 3 + 64)
        return f
    }

    @Test fun newAdvertIsDecoded() {
        assertEquals("[Push] Neuer Kontakt: Berg-Süd · Repeater · c0c1c2c3c4c5", CompanionPushDecoder.describe(newAdvertFrame("Berg-Süd")))
    }

    /** Ende-zu-Ende: Push-Pakete landen dekodiert im Protokoll (Tab und get_logs), NEW_ADVERT in der Kontaktliste. */
    @Test fun sessionLogsDecodedPushesAndAddsNewContact() = runBlocking {
        var listener: TransportListener? = null
        val t = object : Transport {
            override val kind = TransportKind.BLE
            override val label = "Test-Companion"
            override fun open(l: TransportListener) { listener = l }
            override fun sendFrame(payload: ByteArray) {}
            override fun sendLine(text: String) {}
            override fun close() {}
        }
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        session.connect(TransportKind.BLE, "AA:BB:CC:DD:EE:FF")
        listener!!.onFrame(hex("88 34 ca 14 a1 b2 c3 d4 02 5e 7f 11 22 33 44 55 66"))
        listener!!.onFrame(newAdvertFrame("Berg-Süd"))
        listener!!.onFrame(hex("82 de ad be ef d2 04 00 00"))
        delay(50)
        val log = session.logs(50).map { it.text }
        assertTrue(log.toString(), log.any { it.startsWith("[LoRa RX] SNR +13.0 dB · RSSI -54 dBm · TransportFlood · GRP_TXT") })
        assertTrue(log.any { it.startsWith("[Push] Neuer Kontakt: Berg-Süd") })
        assertTrue(log.any { it.startsWith("[Push] Zustellung bestätigt") })
        assertFalse(log.toString(), log.any { it.contains("unbekanntes Paket 0x88") || it.contains("unbekanntes Paket 0x8A") })
        assertEquals("Berg-Süd", session.state.value.contacts.single().name)
        assertTrue(session.state.value.contacts.single().isRepeater)
        session.close()
    }
}
