package com.meshcore.desktop

import com.meshcore.desktop.session.CliResult
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.session.MeshBackend
import com.meshcore.desktop.session.Neighbor
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.PortInfo
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.MeshContact
import kotlinx.coroutines.flow.MutableStateFlow

/** Attrappe der Geräte-Sitzung: zeichnet gesendete CLI-Befehle auf, liefert feste Antworten. */
open class FakeBackend(initial: SessionState = SessionState()) : MeshBackend {
    override val state = MutableStateFlow(initial)
    val sentCommands = mutableListOf<String>()
    val connectCalls = mutableListOf<Pair<TransportKind, String>>()
    val loginCalls = mutableListOf<Pair<String, String?>>()
    var config = linkedMapOf("name" to "Testberg", "radio" to "869.618,62.5,8,8", "tx" to "14")

    override fun listPorts(includeBle: Boolean, bleScanMs: Int) = listOf(
        PortInfo(TransportKind.USB_SERIAL, "/dev/ttyACM0", "/dev/ttyACM0", "RAK4631", 0x239a, 0x8029)
    ) + if (includeBle) listOf(PortInfo(TransportKind.BLE, "AA:BB:CC:DD:EE:FF", "MeshCore-Test", "MeshCore-Node", rssi = -60)) else emptyList()

    override suspend fun connect(kind: TransportKind, id: String, baudRate: Int, displayName: String?): SessionState {
        connectCalls += kind to id
        state.value = SessionState(connected = true, transport = kind, portLabel = id, role = DeviceRole.DIRECT_REPEATER)
        return state.value
    }

    override fun disconnect() { state.value = SessionState() }
    override suspend fun refreshContacts(): List<MeshContact> = state.value.contacts
    var companionInfoRefreshes = 0
    override suspend fun refreshCompanionInfo() { companionInfoRefreshes++ }

    override suspend fun loginRepeater(nameOrKey: String, password: String?, remember: Boolean): SessionState {
        loginCalls += nameOrKey to password
        state.value = state.value.copy(loggedIn = true, loginStatus = "Eingeloggt", target = state.value.contacts.firstOrNull())
        return state.value
    }

    override suspend fun runCli(command: String, timeoutMs: Long?): CliResult {
        sentCommands += command
        return CliResult(command, "OK")
    }

    override suspend fun readRepeaterConfig(keys: List<String>?): Map<String, String> {
        val k = keys ?: config.keys.toList()
        k.forEach { sentCommands += "get $it" }
        return config.filterKeys { it in k }
    }

    override suspend fun readNeighbors() = listOf(Neighbor("a1b2c3d4", 42, 7.5, "a1b2c3d4:42:30"))
    override suspend fun exportBackupJson() = """{"vars":{"name":"Testberg"}}"""
    override fun logs(limit: Int) = listOf(LogEntry(0L, LogEntry.Direction.OUT, "get name"), LogEntry(1L, LogEntry.Direction.IN, "-> > Testberg")).takeLast(limit)

    companion object {
        fun contact(name: String, hexPrefix: String = "a1b2c3d4e5f6"): MeshContact {
            val hex = (hexPrefix + "0".repeat(64)).take(64)
            val key = ByteArray(32) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            return MeshContact(pubKey = key, pubKeyHex = hex, keyPrefix = hex.take(12), type = 2, name = name)
        }

        fun directRepeater() = FakeBackend(SessionState(connected = true, transport = TransportKind.USB_SERIAL, portLabel = "/dev/ttyACM0", role = DeviceRole.DIRECT_REPEATER))
        fun companionLoggedIn() = FakeBackend(SessionState(connected = true, transport = TransportKind.BLE, role = DeviceRole.COMPANION,
            companion = CompanionNodeInfo(name = "MeinCompanion", publicKeyHex = "ff".repeat(32)), contacts = listOf(contact("Testberg")),
            target = contact("Testberg"), loggedIn = true))
        fun companionOnly() = FakeBackend(SessionState(connected = true, transport = TransportKind.BLE, role = DeviceRole.COMPANION,
            companion = CompanionNodeInfo(name = "MeinCompanion"), contacts = listOf(contact("Testberg"))))
    }
}
