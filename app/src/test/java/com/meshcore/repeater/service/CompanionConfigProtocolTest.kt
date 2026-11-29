package com.meshcore.repeater.service

import com.meshcore.repeater.model.CompanionNodeInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Companion-Konfiguration und entschlüsselte Nachrichten – Formate wörtlich MeshCore companion_radio/MyMesh.cpp (ZephCore gleich). */
class CompanionConfigProtocolTest {
    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it) }
    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    @Test fun setAdvertName() {
        assertEquals("08 54 65 73 74", hex(CompanionProtocol.buildSetAdvertNameFrame("  Test ")))
        // ≤ 31 Byte UTF-8, an einer Zeichengrenze gekürzt (ü = 2 Byte)
        val long = CompanionProtocol.buildSetAdvertNameFrame("ü".repeat(20))
        assertEquals(1 + 30, long.size)
        assertEquals("ü".repeat(15), String(long, 1, long.size - 1, Charsets.UTF_8))
        assertTrue(runCatching { CompanionProtocol.buildSetAdvertNameFrame("  ") }.isFailure)
    }

    @Test fun setRadioParams() {
        // freq MHz×1000 = 869618 = 0x000D44F2, bw kHz×1000 = 62500 = 0x0000F424, SF8, CR8
        assertEquals("0b f2 44 0d 00 24 f4 00 00 08 08", hex(CompanionProtocol.buildSetRadioParamsFrame(869.618, 62.5, 8, 8)))
        assertEquals("0b 95 44 0d 00 90 d0 03 00 0b 05", hex(CompanionProtocol.buildSetRadioParamsFrame(869.525, 250.0, 11, 5)))
        for (bad in listOf({ CompanionProtocol.buildSetRadioParamsFrame(100.0, 62.5, 8, 8) }, { CompanionProtocol.buildSetRadioParamsFrame(869.5, 600.0, 8, 8) },
                { CompanionProtocol.buildSetRadioParamsFrame(869.5, 62.5, 13, 8) }, { CompanionProtocol.buildSetRadioParamsFrame(869.5, 62.5, 8, 4) }))
            assertTrue(runCatching(bad).isFailure)
    }

    @Test fun setTxPower() {
        assertEquals("0c 16", hex(CompanionProtocol.buildSetTxPowerFrame(22, 22)))
        assertEquals("0c f7", hex(CompanionProtocol.buildSetTxPowerFrame(-9)))
        assertTrue(runCatching { CompanionProtocol.buildSetTxPowerFrame(23, 22) }.isFailure)
        assertTrue(runCatching { CompanionProtocol.buildSetTxPowerFrame(-10) }.isFailure)
    }

    @Test fun setAdvertLatLon() {
        // 52.3759 × 1e6 = 52375900 = 0x031F315C; −9.7320 × 1e6 = −9732000 = 0xFF6B8060 (Zweierkomplement, geprüft mit struct.pack)
        assertEquals("0e 5c 31 1f 03 60 80 6b ff", hex(CompanionProtocol.buildSetAdvertLatLonFrame(52.3759, -9.732)))
        assertTrue(runCatching { CompanionProtocol.buildSetAdvertLatLonFrame(91.0, 0.0) }.isFailure)
        assertTrue(runCatching { CompanionProtocol.buildSetAdvertLatLonFrame(0.0, -181.0) }.isFailure)
    }

    @Test fun otherCommands() {
        assertEquals("07 01", hex(CompanionProtocol.buildSendSelfAdvertFrame(true)))
        assertEquals("07 00", hex(CompanionProtocol.buildSendSelfAdvertFrame(false)))
        val key = ByteArray(32) { it.toByte() }
        assertArrayEquals(byteArrayOf(0x0D) + key, CompanionProtocol.buildResetPathFrame(key))
        assertArrayEquals(byteArrayOf(0x0F) + key, CompanionProtocol.buildRemoveContactFrame(key))
        assertTrue(runCatching { CompanionProtocol.buildRemoveContactFrame(ByteArray(6)) }.isFailure)
        assertEquals("26 01 15 02 01", hex(CompanionProtocol.buildSetOtherParamsFrame(true, 0x15, 2, 1)))
        assertEquals("1f 03", hex(CompanionProtocol.buildGetChannelFrame(3)))
    }

    @Test fun selfInfoReadsPositionAndOptions() {
        val f = ByteArray(66)
        f[0] = 0x05; f[1] = 1; f[2] = 20; f[3] = 22
        le32(52_375_900L).copyInto(f, 36); le32(-9_732_000L and 0xFFFFFFFFL).copyInto(f, 40)
        f[44] = 1; f[45] = 2; f[46] = 0x15; f[47] = 1
        le32(869_618L).copyInto(f, 48); le32(62_500L).copyInto(f, 52); f[56] = 8; f[57] = 8
        "Test".toByteArray().copyInto(f, 58)
        val c = CompanionProtocol.parseSelfInfo(f, CompanionNodeInfo())!!
        val (lat, lon) = CompanionProtocol.parseSelfInfoPosition(f)!!
        assertEquals(52.3759, lat, 1e-9); assertEquals(-9.732, lon, 1e-9)
        assertFalse("Position nie in CompanionNodeInfo", c.toString().contains("52.37"))
        assertNull(CompanionProtocol.parseSelfInfoPosition(ByteArray(20).also { it[0] = 0x05 }))
        assertEquals(1, c.multiAcks); assertEquals(2, c.advertLocPolicy); assertEquals(0x15, c.telemetryModes); assertEquals(true, c.manualAddContacts)
        assertEquals(869.618, c.freqMhz!!, 1e-9); assertEquals("Test", c.name); assertEquals(20, c.txPowerDbm)
    }

    @Test fun channelInfoNeverExposesTheSecret() {
        val f = ByteArray(2 + 32 + 16)
        f[0] = 0x12; f[1] = 0; "Public".toByteArray().copyInto(f, 2)
        for (i in 34 until 50) f[i] = 0x5A
        assertEquals(0 to "Public", CompanionProtocol.parseChannelInfo(f))
        assertNull(CompanionProtocol.parseChannelInfo(byteArrayOf(0x12, 1)))
    }

    private fun channelMsgV3(idx: Int, pathLen: Int, text: String, snr4: Int = 26): ByteArray =
        byteArrayOf(0x11, snr4.toByte(), 0, 0, idx.toByte(), pathLen.toByte(), 0) + le32(1_764_400_000L) + text.toByteArray()

    @Test fun parsesChannelMessagesV2AndV3() {
        val m = CompanionProtocol.parseCompanionMessage(channelMsgV3(0, 3, "Anna: Guten Morgen"), receivedAtMs = 5L)!!
        assertTrue(m.channel); assertEquals(0, m.channelIdx); assertEquals(3, m.hops); assertFalse(m.direct)
        assertEquals(6.5, m.snr!!, 1e-9); assertEquals(1_764_400_000L, m.senderTimestamp)
        assertEquals("Anna", m.sender); assertEquals("Guten Morgen", m.body); assertEquals(5L, m.receivedAtMs)
        // V2 (0x08): ohne SNR; path_len 0xFF = direkt; 2-Byte-Pfad-Hashes (Bits 6–7) → Hops = untere 6 Bit
        val v2 = CompanionProtocol.parseCompanionMessage(byteArrayOf(0x08, 1, 0xFF.toByte(), 0) + le32(1L) + "Moin".toByteArray())!!
        assertTrue(v2.direct); assertNull(v2.hops); assertNull(v2.snr); assertNull(v2.sender); assertEquals("Moin", v2.body)
        assertEquals(4, CompanionProtocol.parseCompanionMessage(channelMsgV3(2, 0x44, "x"))!!.hops)
        assertNull(CompanionProtocol.parseCompanionMessage(byteArrayOf(0x11, 1, 0)))
        assertNull(CompanionProtocol.parseCompanionMessage(byteArrayOf(0x05, 1, 2, 3)))
    }

    @Test fun parsesDirectMessagesIncludingSigned() {
        val prefix = byteArrayOf(0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte(), 0xE5.toByte(), 0xF6.toByte())
        val plain = byteArrayOf(0x10, (-8).toByte(), 0, 0) + prefix + byteArrayOf(2, 0) + le32(7L) + "Hallo".toByteArray()
        val m = CompanionProtocol.parseCompanionMessage(plain)!!
        assertFalse(m.channel); assertEquals("a1b2c3d4e5f6", m.senderPrefix); assertEquals(2, m.hops); assertEquals(-2.0, m.snr!!, 1e-9)
        assertEquals("Hallo", m.text); assertNull(m.sender)
        // signiert (txt_type 2): 4 Byte Absender-Präfix vor dem Text werden übersprungen
        val signed = byteArrayOf(0x07) + prefix + byteArrayOf(0xFF.toByte(), 2) + le32(7L) + byteArrayOf(1, 2, 3, 4) + "Signiert".toByteArray()
        assertEquals("Signiert", CompanionProtocol.parseCompanionMessage(signed)!!.text)
        // CLI-Antwort eines Repeaters (txt_type 1) wird erkannt
        val cli = byteArrayOf(0x07) + prefix + byteArrayOf(0, 1) + le32(7L) + "> 869.618".toByteArray()
        assertEquals(CompanionProtocol.TXT_TYPE_CLI_DATA, CompanionProtocol.parseCompanionMessage(cli)!!.txtType)
    }

    // ---------------------------------------------------------------- PIN, Telemetrie, Auto-Add, privater Schlüssel

    @Test fun setDevicePin() {
        // 123456 = 0x0001E240, LE
        assertEquals("25 40 e2 01 00", hex(CompanionProtocol.buildSetDevicePinFrame(123456)))
        assertEquals("25 00 00 00 00", hex(CompanionProtocol.buildSetDevicePinFrame(0)))
        for (bad in listOf(99_999, 1_000_000, -1)) assertTrue("$bad", runCatching { CompanionProtocol.buildSetDevicePinFrame(bad) }.isFailure)
    }

    @Test fun setOtherParamsWithTelemetry() {
        // env << 4 | loc << 2 | base: Akku = alle (2), Standort = Favoriten (1), Sensoren = niemand (0) → 0b00_01_10 = 0x06
        val tel = CompanionProtocol.telemetryByte(base = 2, loc = 1, env = 0)
        assertEquals(0x06, tel)
        assertEquals(Triple(2, 1, 0), CompanionProtocol.telemetryModesOf(tel))
        assertEquals(Triple(1, 2, 2), CompanionProtocol.telemetryModesOf(0x29))
        assertEquals("26 00 06 01 00", hex(CompanionProtocol.buildSetOtherParamsFrame(false, tel, 1, 0)))
        assertTrue(runCatching { CompanionProtocol.telemetryByte(3, 0, 0) }.isFailure)
    }

    @Test fun autoaddConfig() {
        val cfg = CompanionProtocol.AUTO_ADD_REPEATER or CompanionProtocol.AUTO_ADD_OVERWRITE_OLDEST
        assertEquals("3a 05 40", hex(CompanionProtocol.buildSetAutoaddConfigFrame(cfg, 99)))   // max_hops ≤ 64
        assertEquals("3b", hex(CompanionProtocol.buildGetAutoaddConfigFrame()))
        assertEquals(5 to 8, CompanionProtocol.parseAutoaddConfig(byteArrayOf(0x19, 5, 8)))
        assertNull(CompanionProtocol.parseAutoaddConfig(byteArrayOf(0x19, 5)))
        assertTrue(runCatching { CompanionProtocol.buildSetAutoaddConfigFrame(0x40, 0) }.isFailure)
    }

    @Test fun importAndExportPrivateKey() {
        val key = ByteArray(64) { (it * 3 + 1).toByte() }
        val text = key.joinToString("") { "%02x".format(it) }
        assertArrayEquals(key, CompanionProtocol.parsePrivateKeyHex(text))
        assertArrayEquals(key, CompanionProtocol.parsePrivateKeyHex(text.uppercase().chunked(32).joinToString("\n  ")))
        assertArrayEquals(key, CompanionProtocol.parsePrivateKeyHex(text.chunked(2).joinToString(":")))
        assertNull(CompanionProtocol.parsePrivateKeyHex(text.dropLast(2)))
        assertNull(CompanionProtocol.parsePrivateKeyHex(text.dropLast(1) + "g"))
        val f = CompanionProtocol.buildImportPrivateKeyFrame(key)
        assertEquals(65, f.size); assertEquals(0x18, f[0].toInt()); assertArrayEquals(key, f.copyOfRange(1, 65))
        assertTrue(runCatching { CompanionProtocol.buildImportPrivateKeyFrame(ByteArray(32)) }.isFailure)
        assertEquals("17", hex(CompanionProtocol.buildExportPrivateKeyFrame()))
        assertArrayEquals(key, CompanionProtocol.parsePrivateKey(byteArrayOf(0x0E) + key))
        assertNull(CompanionProtocol.parsePrivateKey(byteArrayOf(0x0E) + ByteArray(10)))
        assertNull(CompanionProtocol.parsePrivateKey(byteArrayOf(0x0F)))
    }
}
