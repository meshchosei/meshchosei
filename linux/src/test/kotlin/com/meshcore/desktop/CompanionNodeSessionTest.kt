package com.meshcore.desktop

import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionSendRules
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.LogEntry
import com.meshcore.repeater.model.RadioParams
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.service.CompanionProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Simulierter Companion (BLE): Handshake, Kanalnamen, Offline-Queue mit Kanal-/Direkt-/CLI-Nachrichten und die
 * Einstellungs-Kommandos mit OK/ERR – Antworten im Format von MeshCore companion_radio.
 */
class FakeCompanionNode : Transport {
    override val kind = TransportKind.BLE
    override val label = "AA:BB:CC:DD:EE:FF"
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var l: TransportListener
    val sent = CopyOnWriteArrayList<ByteArray>()
    var name = "Test"; var freq = 869_618L; var bw = 62_500L; var sf = 8; var cr = 8; var tx = 14
    var lat = 0L; var lon = 0L; var manualAdd = 0; var phm = 0
    var telemetry = 0; var pin = 0; var autoadd = 0x04; var autoaddHops = 8
    var exportEnabled = true; var pubByte: Byte = 0x7A
    val privateKey = ByteArray(64) { (0xC0 + it).toByte() }
    val contactKey = ByteArray(32) { (0xA1 + it).toByte() }
    var hasContact = true
    private val queue = ArrayDeque<ByteArray>()

    override fun open(listener: TransportListener) { l = listener }
    private fun emit(f: ByteArray) { io.submit { l.onFrame(f) } }
    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun ok() = emit(byteArrayOf(0x00))
    private fun err(code: Int) = emit(byteArrayOf(0x01, code.toByte()))

    fun queueMessages(push: Boolean = true) {
        // Kanal 0 „Public“: „Anna: Guten Morgen“, 3 Hops, SNR +6.5 dB
        queue += byteArrayOf(0x11, 26, 0, 0, 0, 3, 0) + le32(1_764_400_000L) + "Anna: Guten Morgen".toByteArray()
        // Direktnachricht (Text) vom Kontakt, direkt geroutet
        queue += byteArrayOf(0x10, 40, 0, 0) + contactKey.copyOf(6) + byteArrayOf(0xFF.toByte(), 0) + le32(1L) + "Hallo direkt".toByteArray()
        // CLI-Antwort eines Repeaters (txt_type 1) – kein Chat, wird nicht gespeichert
        queue += byteArrayOf(0x10, 40, 0, 0) + contactKey.copyOf(6) + byteArrayOf(0xFF.toByte(), 1) + le32(1L) + "> 869.618".toByteArray()
        if (push) emit(byteArrayOf(0x83.toByte()))
    }

    override fun sendFrame(payload: ByteArray) {
        sent += payload
        when (payload[0].toInt() and 0xFF) {
            0x16 -> emit(deviceInfo())
            0x01 -> emit(selfInfo())
            0x04 -> { emit(byteArrayOf(0x02, 0, 0, 0, 0)); if (hasContact) emit(contactFrame()); emit(byteArrayOf(0x04, 0, 0, 0, 0)) }
            0x14 -> emit(byteArrayOf(0x0C, 0xE9.toByte(), 0x0F, 0, 0, 0, 0, 0, 0, 0, 0))
            0x05 -> emit(byteArrayOf(0x09) + le32(System.currentTimeMillis() / 1000))
            0x06 -> ok()
            0x1F -> { val idx = payload[1].toInt()
                val n = when (idx) { 0 -> "Public"; 1 -> "Hamburg"; else -> "" }
                emit(byteArrayOf(0x12, idx.toByte()) + n.toByteArray().copyOf(32) + ByteArray(16) { 0x5A }) }
            0x0A -> emit(queue.removeFirstOrNull() ?: byteArrayOf(0x0A))
            0x08 -> { name = String(payload, 1, payload.size - 1); ok() }
            0x0B -> { val f = le(payload, 1); if (f < 400_000) err(6) else { freq = f; bw = le(payload, 5); sf = payload[9].toInt(); cr = payload[10].toInt(); ok() } }
            0x0C -> { tx = payload[1].toInt(); ok() }
            0x0E -> { lat = le(payload, 1); lon = le(payload, 5); ok() }
            0x26 -> { manualAdd = payload[1].toInt(); telemetry = payload[2].toInt(); ok() }
            0x3D -> { phm = payload[2].toInt(); ok() }
            0x07 -> ok()
            0x03 -> if (payload[2].toInt() < 2) ok() else err(2)
            0x02 -> emit(byteArrayOf(0x06, 1, 0, 0, 0, 0, 0x10, 0x27, 0, 0))
            0x25 -> { pin = le(payload, 1).toInt(); ok() }
            0x17 -> emit(if (exportEnabled) byteArrayOf(0x0E) + privateKey else byteArrayOf(0x0F))
            0x18 -> { pubByte = payload[1]; ok() }
            0x3B -> emit(byteArrayOf(0x19, autoadd.toByte(), autoaddHops.toByte()))
            0x3A -> { autoadd = payload[1].toInt(); ok() }
            0x0D, 0x0F -> if (hasContact && payload.copyOfRange(1, 33).contentEquals(contactKey)) { if (payload[0].toInt() == 0x0F) hasContact = false; ok() } else err(2)
        }
    }
    private fun le(b: ByteArray, o: Int) = (0..3).fold(0L) { a, k -> a or ((b[o + k].toLong() and 0xFF) shl (8 * k)) }

    override fun sendLine(text: String) {}
    override fun close() { io.shutdownNow() }

    private fun deviceInfo() = ByteArray(82).also { b -> b[0] = 0x0D; b[1] = 10; b[2] = 50; b[3] = 3
        "ThinkNode M1".toByteArray().copyInto(b, 20); "1.18.2-zephcore".toByteArray().copyInto(b, 60); b[81] = phm.toByte() }
    private fun selfInfo(): ByteArray {
        val b = ByteArray(58)
        b[0] = 0x05; b[1] = 1; b[2] = tx.toByte(); b[3] = 22
        for (i in 4 until 36) b[i] = pubByte
        le32(lat).copyInto(b, 36); le32(lon).copyInto(b, 40); b[44] = 0; b[45] = 1; b[46] = telemetry.toByte(); b[47] = manualAdd.toByte()
        le32(freq).copyInto(b, 48); le32(bw).copyInto(b, 52); b[56] = sf.toByte(); b[57] = cr.toByte()
        return b + name.toByteArray()
    }
    private fun contactFrame() = CompanionProtocol.buildAddRepeaterContactFrame(contactKey, "Funkturm", outPathLen = 2).also { it[0] = 0x03 }
}

class CompanionNodeSessionTest {
    private suspend fun waitFor(timeoutMs: Long = 5000, cond: () -> Boolean) {
        val t0 = System.currentTimeMillis(); while (!cond() && System.currentTimeMillis() - t0 < timeoutMs) delay(20)
        assertTrue("Bedingung nicht erreicht", cond())
    }

    private suspend fun connected(node: FakeCompanionNode): DeviceSession {
        val s = DeviceSession(InMemorySettings(), handshakeWaitMs = 300L, transportFactory = { _, _, _, _ -> node })
        s.connect(TransportKind.BLE, node.label)
        waitFor { s.state.value.contacts.isNotEmpty() && s.state.value.channelNames.size == 2 }
        return s
    }

    @Test fun decryptedChannelAndDirectMessagesAreStoredAndLogged() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        assertEquals(mapOf(0 to "Public", 1 to "Hamburg"), s.state.value.channelNames)
        node.queueMessages()
        waitFor { s.state.value.messages.size == 2 }
        delay(200)   // Queue ist leer (NO_MORE) – die CLI-Antwort zählt nicht
        val (ch, dm) = s.state.value.messages
        assertTrue(ch.channel); assertEquals(0, ch.channelIdx); assertEquals("Anna", ch.sender); assertEquals("Guten Morgen", ch.body); assertEquals(3, ch.hops)
        assertFalse(dm.channel); assertEquals("Hallo direkt", dm.text); assertTrue(dm.direct)
        assertEquals(2, s.state.value.messages.size)
        val logs = s.logs(500).filter { it.category == LogEntry.Category.LORA }.map { it.text }
        assertTrue(logs.toString(), logs.any { it == "[Kanal 0 · Public] Anna: Guten Morgen · 3 Hops · SNR +6.5 dB" })
        assertTrue(logs.toString(), logs.any { it.startsWith("[Direkt von Funkturm (a1a2a3a4a5a6)] Hallo direkt · direkt") })
        // Kanal-Schlüssel landet nirgends
        assertFalse(s.logs(500).any { it.text.contains("5a5a5a") || it.text.contains("ZZZZ") })
        s.clearCompanionMessages()
        assertTrue(s.state.value.messages.isEmpty())
        s.close()
    }

    @Test fun fetchesMessagesBufferedBeforeConnecting() = runBlocking {
        val node = FakeCompanionNode()
        node.queueMessages(push = false)
        val s = connected(node)
        waitFor { s.state.value.messages.size == 2 }
        // Die alte CLI-Antwort aus dem Puffer löst nichts aus
        assertFalse(s.logs(500).any { it.text.contains("869.618") && it.category == LogEntry.Category.CLI })
        s.close()
    }

    @Test fun sendsChannelAndDirectMessages() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        val contact = s.state.value.contacts.single()
        assertTrue(s.sendCompanionMessage(CompanionSendRules.Target.Channel(1, "Hamburg"), "Moin").ok)
        assertTrue(s.sendCompanionMessage(CompanionSendRules.Target.Direct(contact), "Moin direkt").ok)
        assertFalse(s.sendCompanionMessage(CompanionSendRules.Target.Channel(5, "weg"), "Moin").ok)
        assertEquals(1, node.sent.first { it[0].toInt() == 0x03 }[2].toInt())
        assertTrue(node.sent.first { it[0].toInt() == 0x02 }.copyOfRange(7, 13).contentEquals(node.contactKey.copyOf(6)))
        s.close()
    }

    @Test fun writesSettingsAndRereadsSelfInfoWithoutReloadingContacts() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        val contactRequests = node.sent.count { it[0].toInt() == 0x04 }
        val r = s.setCompanionConfig(CompanionConfigChange(name = "Neuer Name", radio = RadioParams(869.525, 250.0, 11, 5), txPowerDbm = 20,
            lat = 52.3759, lon = 9.732, manualAddContacts = true, pathHashMode = 1))
        assertTrue(r.errors.toString(), r.ok)
        assertEquals(listOf("Name", "Funkprofil", "Sendeleistung", "Position", "Kontakt-Verhalten", "Pfad-Hash-Modus"), r.results.map { it.first })
        val c = s.state.value.companion!!
        assertEquals("Neuer Name", c.name); assertEquals(869.525, c.freqMhz!!, 1e-9); assertEquals(250.0, c.bwKhz!!, 1e-9)
        assertEquals(11, c.sf); assertEquals(5, c.cr); assertEquals(20, c.txPowerDbm)
        val (lat, lon) = s.state.value.companionPosition!!
        assertEquals(52.3759, lat, 1e-9); assertEquals(9.732, lon, 1e-9); assertEquals(true, c.manualAddContacts); assertEquals(1, c.pathHashMode)
        // SET_OTHER_PARAMS behält die übrigen Felder (advert_loc_policy = 1 aus SELF_INFO)
        val other = node.sent.last { it[0].toInt() == 0x26 }
        assertEquals(listOf(1, 0, 1, 0), other.drop(1).map { it.toInt() })
        assertEquals("Kontaktliste nicht erneut geladen", contactRequests, node.sent.count { it[0].toInt() == 0x04 })
        // Die Position steht im Protokoll – der Debug-Bericht schwärzt sie
        val posLine = s.logs(500).first { it.text.contains("Position →") }.text
        assertTrue(posLine.contains("52.375900"))
        val anon = com.meshcore.desktop.session.DesktopDebugReport.anonymize(posLine, emptyList(), null)
        assertFalse(anon, anon.contains("52.37") || anon.contains("9.732"))
        s.close()
    }

    @Test fun reportsFirmwareErrorsAndValidatesBeforeSending() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        // Firmware lehnt ab (ERR_CODE_ILLEGAL_ARG = 6)
        val r = s.setCompanionConfig(CompanionConfigChange(radio = RadioParams(169.4, 62.5, 8, 8)))
        assertFalse(r.ok); assertTrue(r.errors.single(), r.errors.single().contains("Code 6"))
        // Ungültig: wird gar nicht erst gesendet
        val before = node.sent.size
        val bad = s.setCompanionConfig(CompanionConfigChange(txPowerDbm = 30, lat = 10.0))
        assertFalse(bad.ok)
        assertEquals(before, node.sent.size)
        assertTrue(bad.errors.any { it.contains("22 dBm") }); assertTrue(bad.errors.any { it.contains("zusammen") })
        s.close()
    }

    @Test fun resetPathRemoveContactAndAdvert() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        val hex = s.state.value.contacts.single().pubKeyHex
        assertEquals(2, s.state.value.contacts.single().outPathLen)
        assertTrue(s.resetContactPath(hex).ok)
        assertEquals(-1, s.state.value.contacts.single().outPathLen)
        assertTrue(s.sendCompanionAdvert(flood = false).ok)
        assertEquals(listOf(0x07, 0x00), node.sent.last { it[0].toInt() == 0x07 }.map { it.toInt() })
        assertTrue(s.removeContact(hex).ok)
        assertTrue(s.state.value.contacts.isEmpty())
        assertFalse(s.removeContact(hex).ok)   // nicht mehr bekannt
        s.close()
    }

    @Test fun nothingWorksWithoutCompanion() = runBlocking {
        val s = DeviceSession(InMemorySettings())
        assertFalse(s.setCompanionConfig(CompanionConfigChange(name = "x")).ok)
        assertFalse(s.sendCompanionAdvert(true).ok)
        assertNull(s.state.value.companion)
    }

    // ---------------------------------------------------------------- PIN, Telemetrie, Auto-Add, privater Schlüssel

    private fun DeviceSession.allLogText() = logs(2000).joinToString("\n") { it.text }

    @Test fun telemetryAutoaddAndPinWithoutLeakingThePin() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        waitFor { s.state.value.companion?.autoaddConfig == 0x04 }
        assertEquals(8, s.state.value.companion?.autoaddMaxHops)
        // Telemetrie: nur Standort ändern → übrige Felder (Akku, Sensoren, manual_add, loc_policy) bleiben
        node.telemetry = 0x22; s.refreshCompanionSettings()               // Akku 2, Standort 0, Sensoren 2
        waitFor { s.state.value.companion?.telemetryModes == 0x22 }
        assertTrue(s.setCompanionConfig(CompanionConfigChange(telemetryLoc = 1)).ok)
        val other = node.sent.last { it[0].toInt() == 0x26 }
        assertEquals(listOf(0, 0x26, 1, 0), other.drop(1).map { it.toInt() })
        assertEquals(0x26, s.state.value.companion?.telemetryModes)
        // Auto-Add-Typen: max_hops wird beibehalten
        assertTrue(s.setCompanionConfig(CompanionConfigChange(autoaddConfig = 0x0E)).ok)
        assertEquals(listOf(0x3A, 0x0E, 8), node.sent.last { it[0].toInt() == 0x3A }.map { it.toInt() })
        assertEquals(0x0E, s.state.value.companion?.autoaddConfig)
        // PIN: gesetzt, aber nirgends im Protokoll
        assertTrue(s.setCompanionConfig(CompanionConfigChange(devicePin = 482913)).ok)
        assertEquals(482913, node.pin)
        assertFalse(s.allLogText().contains("482913"))
        assertEquals("BLE-PIN ändern", CompanionConfigChange(devicePin = 482913).summary())
        assertFalse(s.setCompanionConfig(CompanionConfigChange(devicePin = 12345)).ok)   // nicht sechsstellig
        s.close()
    }

    @Test fun privateKeyExportIsNeverLoggedOrStored() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        val r = s.exportCompanionPrivateKey()
        assertTrue(r is DeviceSession.KeyExport.Key)
        val key = (r as DeviceSession.KeyExport.Key).bytes
        org.junit.Assert.assertArrayEquals(node.privateKey, key)
        val hex = key.joinToString("") { "%02x".format(it) }
        val logs = s.allLogText()
        assertFalse("Schlüssel nicht im Protokoll", logs.contains(hex.take(16)) || logs.contains("c0 c1 c2"))
        assertFalse(s.state.value.toString().contains(hex.take(16)))
        // Firmware ohne ENABLE_PRIVATE_KEY_EXPORT → RESP_CODE_DISABLED
        node.exportEnabled = false
        assertTrue(s.exportCompanionPrivateKey() === DeviceSession.KeyExport.Disabled)
        s.close()
    }

    @Test fun privateKeyImportChangesIdentityAndRereads() = runBlocking {
        val node = FakeCompanionNode()
        val s = connected(node)
        assertTrue(s.state.value.companion!!.publicKeyHex.startsWith("7a7a"))
        val key = ByteArray(64) { 0x3C }
        val r = s.importCompanionPrivateKey(key)
        assertTrue(r.errors.toString(), r.ok)
        assertEquals(65, node.sent.last { it[0].toInt() == 0x18 }.size)
        waitFor { s.state.value.companion!!.publicKeyHex.startsWith("3c3c") }
        assertFalse(s.allLogText().contains("3c3c3c3c"))
        assertFalse(s.importCompanionPrivateKey(ByteArray(10)).ok)
        s.close()
    }

    /** Export/Import gehören nicht zur MCP-Schnittstelle – die KI-Brücke kann den Schlüssel strukturell nicht abrufen. */
    @Test fun privateKeyIsNotReachableViaMcp() {
        val names = com.meshcore.desktop.session.MeshBackend::class.java.methods.map { it.name.lowercase() }
        assertFalse(names.toString(), names.any { "privatekey" in it || "pin" in it })
        val tools = com.meshcore.desktop.mcp.McpTools(FakeBackend(), com.meshcore.desktop.mcp.WriteGuard({ com.meshcore.desktop.mcp.WritePolicy.ALLOW },
            com.meshcore.desktop.mcp.ConfirmationPrompt { true })).tools
        assertFalse(tools.any { "key" in it.name || "pin" in it.name })
        val schema = tools.first { it.name == "set_companion_config" }.inputSchema.getJSONObject("properties").keySet()
        assertFalse(schema.toString(), schema.any { "pin" in it || "key" in it })
    }
}
