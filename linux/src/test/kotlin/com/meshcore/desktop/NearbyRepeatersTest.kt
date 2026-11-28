package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.NearbyRepeaters
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.model.LiveRepeater
import com.meshcore.repeater.service.CompanionProtocol
import com.meshcore.repeater.service.RepeaterProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Repeater in der Nähe“: Zero-Hop-Adverts (0x88) und Suchantworten (0x8E) wie Android v1.24. */
class NearbyRepeatersTest {
    private val key = ByteArray(32) { (0xC0 + it).toByte() }
    private val keyHex = key.joinToString("") { "%02x".format(it) }

    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** ADVERT-Payload: key · ts · sig · flags (0x82 = Name + Repeater) · Name. */
    private fun advert(flags: Int = 0x82, name: String = "Berg-Süd") =
        key + le32(1_790_000_000L) + ByteArray(64) { 0x55 } + byteArrayOf(flags.toByte()) + name.toByteArray()

    /** 0x88-Frame: SNR×4, RSSI, LoRa-Header (Route/Typ ADVERT), path_len, Pfad, Payload. */
    private fun rxLog(header: Int, pathLen: Int, path: ByteArray = ByteArray(0), payload: ByteArray = advert(), snr4: Int = 46, rssi: Int = -61) =
        byteArrayOf(0x88.toByte(), snr4.toByte(), rssi.toByte(), header.toByte(), pathLen.toByte()) + path + payload

    @Test fun zeroHopRepeaterAdvertIsANearbyRepeater() {
        // 0x12 = Direct (2) + ADVERT (4<<2) – „advert.zerohop“
        val r = NearbyRepeaters.fromRxLog(rxLog(0x12, 0), nowMs = 1000L)!!
        assertEquals(keyHex, r.pubKeyHex)
        assertEquals("Berg-Süd", r.name)
        assertEquals(11.5f, r.snr, 0.001f)
        assertEquals(-61, r.rssi)
        assertTrue(r.remoteSnr.isNaN())
        // Flood-Advert direkt vom Absender (0 Hops) zählt ebenfalls
        assertNotNull(NearbyRepeaters.fromRxLog(rxLog(0x11, 0)))
    }

    @Test fun relayedAdvertsOtherNodesAndOtherPacketsAreIgnored() {
        assertNull("1 Hop = nicht direkt", NearbyRepeaters.fromRxLog(rxLog(0x11, 1, byteArrayOf(0x3c))))
        assertNull("Chat-Node", NearbyRepeaters.fromRxLog(rxLog(0x12, 0, payload = advert(flags = 0x81))))
        assertNull("kein ADVERT (TXT_MSG)", NearbyRepeaters.fromRxLog(rxLog(0x0A, 0, payload = ByteArray(20))))
        assertNull("anderer Push", NearbyRepeaters.fromRxLog(byteArrayOf(0x83.toByte())))
        assertNull("abgeschnitten", NearbyRepeaters.fromRxLog(rxLog(0x12, 0).copyOf(40)))
    }

    @Test fun passiveHitKeepsMeasuredReverseSnr() {
        val fromScan = LiveRepeater(key, keyHex, snr = 5f, rssi = -80, remoteSnr = 7.25f, seenAtMs = 1)
        val passive = NearbyRepeaters.fromRxLog(rxLog(0x12, 0, snr4 = 40), nowMs = 2)!!
        val merged = NearbyRepeaters.merge(listOf(fromScan), passive)
        assertEquals(1, merged.size)
        assertEquals(7.25f, merged[0].remoteSnr, 0.001f)
        assertEquals(10f, merged[0].snr, 0.001f)
        assertEquals("Berg-Süd", merged[0].name)
    }

    /** Ende-zu-Ende: Suche senden, Antwort + Advert übernehmen, unbekannten Repeater im Companion anlegen und wählen. */
    @Test fun sessionScanSelectAndAddContact() = runBlocking {
        var listener: TransportListener? = null
        val sent = mutableListOf<ByteArray>()
        val t = object : Transport {
            override val kind = TransportKind.BLE
            override val label = "Test-Companion"
            override fun open(l: TransportListener) { listener = l }
            override fun sendFrame(payload: ByteArray) { synchronized(sent) { sent += payload } }
            override fun sendLine(text: String) {}
            override fun close() {}
        }
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        session.connect(TransportKind.BLE, "AA:BB:CC:DD:EE:FF")
        assertTrue(session.state.value.companionActive)

        // Passiv: Zero-Hop-Advert erscheint ohne Suche in Echtzeit
        listener!!.onFrame(rxLog(0x12, 0))
        assertEquals(listOf(keyHex), session.liveScan.value.results.map { it.pubKeyHex })

        // Aktiv: Suche → CMD_SEND_CONTROL_DATA mit Tag, Antwort eines zweiten Repeaters
        assertTrue(session.startLiveScan())
        val req = synchronized(sent) { sent.last { it[0] == CompanionProtocol.CMD_SEND_CONTROL_DATA } }
        val tag = RepeaterProtocol.getLe32(req, 3)
        val key2 = ByteArray(32) { (0x10 + it).toByte() }
        val resp = byteArrayOf(0x8E.toByte(), 48, (-55).toByte(), 0, (0x90 or 2).toByte(), 36) + le32(tag) + key2
        listener!!.onFrame(resp)
        assertTrue(session.liveScan.value.scanning)
        val res = session.liveScan.value.results
        assertEquals(2, res.size)
        assertEquals("stärkstes Signal zuerst", "10111213", res[0].pubKeyHex.take(8))
        assertEquals(9f, res[0].remoteSnr, 0.001f)
        // fremder Tag wird verworfen
        listener!!.onFrame(byteArrayOf(0x8E.toByte(), 48, (-55).toByte(), 0, (0x90 or 2).toByte(), 36) + le32(tag + 1) + ByteArray(32) { 0x77 })
        assertEquals(2, session.liveScan.value.results.size)

        // Übernehmen: unbekannt → CMD_ADD_UPDATE_CONTACT (Pfad unbekannt) und als Login-Ziel gewählt
        val c = session.selectLiveRepeater(res.first { it.pubKeyHex == keyHex })
        val add = synchronized(sent) { sent.last() }
        assertEquals(0x09.toByte(), add[0])
        assertTrue(add.copyOfRange(1, 33).contentEquals(key))
        assertEquals(0xFF.toByte(), add[35])
        assertEquals("Berg-Süd", c.name)
        assertEquals(keyHex, session.state.value.target?.pubKeyHex)
        assertTrue(session.state.value.contacts.any { it.pubKeyHex == keyHex })
        val log = session.logs(100).map { it.text }
        assertTrue(log.toString(), log.any { it.startsWith("[Mesh] Repeater in Reichweite: Berg-Süd") })

        // Bekannter Repeater: kein zweites Anlegen
        val before = synchronized(sent) { sent.size }
        session.selectLiveRepeater(session.liveScan.value.results.first { it.pubKeyHex == keyHex })
        assertEquals(before, synchronized(sent) { sent.size })

        session.clearLiveScan()
        assertTrue(session.liveScan.value.results.isEmpty())
        delay(10)
        session.close()
        assertFalse(session.liveScan.value.scanning)
    }
}
