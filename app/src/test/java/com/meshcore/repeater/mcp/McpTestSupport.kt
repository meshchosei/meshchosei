package com.meshcore.repeater.mcp

import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionMessage
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.CompanionWriteResult
import com.meshcore.repeater.model.MeshContact

/** Companion wie nach dem Handshake: SELF_INFO, DEVICE_INFO, zwei Kontakte, zwei Nachrichten. */
class FakeCompanionBackend(var snap: CompanionSnapshot = defaultSnapshot()) : CompanionMcpBackend {
    val written = mutableListOf<CompanionConfigChange>()
    val adverts = mutableListOf<Boolean>()
    var refreshCalls = 0

    override fun snapshot() = snap
    override suspend fun refreshContacts(): List<MeshContact> { refreshCalls++; return snap.contacts }
    override suspend fun setCompanionConfig(change: CompanionConfigChange): CompanionWriteResult {
        written += change
        return CompanionWriteResult(listOfNotNull(change.name?.let { "Name" to null }, change.radio?.let { "Funkprofil" to null }, change.txPowerDbm?.let { "Sendeleistung" to null }))
    }
    override suspend fun sendCompanionAdvert(flood: Boolean): CompanionWriteResult { adverts += flood; return CompanionWriteResult(listOf("Advert" to null)) }
    val messagesSent = mutableListOf<Pair<com.meshcore.repeater.model.CompanionSendRules.Target, String>>()
    override suspend fun sendCompanionMessage(target: com.meshcore.repeater.model.CompanionSendRules.Target, text: String): CompanionWriteResult {
        messagesSent += target to text
        return CompanionWriteResult(listOf("Nachricht" to null))
    }

    companion object {
        fun contact(name: String, type: Int, hex: String, outPathLen: Int = 0) =
            MeshContact(pubKey = ByteArray(32) { hex.substring(0, 2).toInt(16).toByte() }, pubKeyHex = hex, keyPrefix = hex.take(12), type = type, outPathLen = outPathLen, name = name, lastAdvertTimestamp = 1_700_000_000L)

        fun defaultSnapshot() = CompanionSnapshot(
            connected = true, transport = "ble", deviceLabel = "MeshCore-Test", isCompanion = true,
            info = CompanionNodeInfo(name = "Handy-Node", publicKeyHex = "ab".repeat(32), txPowerDbm = 20, maxTxPowerDbm = 22,
                freqMhz = 869.618, bwKhz = 62.5, sf = 8, cr = 8, telemetryModes = 0x06, manualAddContacts = false, pathHashMode = 0, maxContacts = 350),
            position = 51.88 to 10.56, batteryMv = 4012,
            contacts = listOf(contact("Brocken-RPT", 2, "a1b2c3d4e5f6" + "00".repeat(26)), contact("Anna", 1, "0102030405ff" + "00".repeat(26), outPathLen = -1)),
            channelNames = mapOf(0 to "Public", 1 to "Harz"),
            messages = listOf(
                CompanionMessage(channel = true, channelIdx = 0, hops = 2, text = "Anna: Guten Morgen", senderTimestamp = 1_700_000_100L, receivedAtMs = 1_700_000_100_000L),
                CompanionMessage(channel = false, senderPrefix = "0102030405ff", direct = true, text = "Hallo direkt", snr = 6.5, receivedAtMs = 1_700_000_200_000L),
            )
        )
    }
}
