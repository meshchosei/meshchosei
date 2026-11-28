package com.meshcore.desktop.session

import com.meshcore.desktop.transport.PortInfo
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.MeshContact
import kotlinx.coroutines.flow.StateFlow

/** Was hängt am anderen Ende der Verbindung? */
enum class DeviceRole { UNKNOWN, DIRECT_REPEATER, COMPANION }

data class LogEntry(val timeMs: Long, val direction: Direction, val text: String, val category: Category = Category.SYSTEM) {
    enum class Direction { OUT, IN, SYSTEM }
    /** Wohin gehört der Eintrag? System-Protokoll (Basis) zeigt SYSTEM + LORA, die CLI-Konsole ihre eigenen Befehle. */
    enum class Category { SYSTEM, LORA, CLI }

    companion object {
        /** Funkverkehr aus Push-Paketen (`[LoRa RX]`, `[Push]`, `[Mesh]`), sonst System. */
        fun categoryOf(text: String): Category =
            if (text.startsWith("[LoRa RX]") || text.startsWith("[Push]") || text.startsWith("[Mesh]")) Category.LORA else Category.SYSTEM
    }
}

/** Wer hat einen CLI-Befehl ausgelöst? Die Konsole zeigt standardmäßig nur ihre eigenen. */
enum class CliSource { CONSOLE, APP }

/** Ein Befehl der CLI-Konsole mit seiner Antwort (Transkript, getrennt vom Funkverkehr). */
data class CliExchange(
    val id: Long,
    val timeMs: Long,
    val command: String,
    val source: CliSource,
    val target: String,
    val reply: String? = null,
    val error: String? = null,
    val done: Boolean = false,
    val durationMs: Long = 0L
)

data class SessionState(
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val transport: TransportKind? = null,
    val portLabel: String? = null,
    val role: DeviceRole = DeviceRole.UNKNOWN,
    val companion: CompanionNodeInfo? = null,
    /** Firmware-Familie des Companions ("ZephCore"/"MeshCore"), null = unbekannt. */
    val companionFirmware: String? = null,
    /** Uhr des Companions minus echte Zeit in Sekunden (nach dem letzten Abgleich), null = unbekannt. */
    val companionClockSkewSecs: Long? = null,
    /** Akkuspannung des Companions (RESP_CODE_BATT_AND_STORAGE), null = unbekannt. */
    val companionBatteryMv: Int? = null,
    val contacts: List<MeshContact> = emptyList(),
    val contactsLoading: Boolean = false,
    val target: MeshContact? = null,
    val loggingIn: Boolean = false,
    val loggedIn: Boolean = false,
    val loginStatus: String = "",
    val firmware: String = "",
    val board: String = "",
    val repeaterConfig: Map<String, String> = emptyMap(),
    val configReadAtMs: Long = 0L,
    val neighbors: List<Neighbor> = emptyList(),
    val lastError: String? = null
) {
    /** Basis / Verbindung & System – immer aktiv. Companion-Bereich – aktiv mit verbundenem Companion. */
    val companionActive: Boolean get() = connected && role == DeviceRole.COMPANION
    /** Repeater-Bereich – aktiv mit direkt per USB verbundenem oder über den Companion eingeloggtem Repeater. */
    val repeaterActive: Boolean get() = connected && (role == DeviceRole.DIRECT_REPEATER || (role == DeviceRole.COMPANION && loggedIn))
    val repeaterName: String get() = repeaterConfig["name"] ?: target?.name ?: if (role == DeviceRole.DIRECT_REPEATER) (portLabel ?: "") else ""
}

/** Eintrag der Nachbarliste (`neighbors`): `<pubkey-prefix>:<sekunden seit gehört>:<snr×4>`. */
data class Neighbor(val keyPrefix: String, val heardSecondsAgo: Long?, val snr: Double?, val raw: String)

/** Ergebnis eines CLI-Befehls. [reply] = Antwort ohne Präfix; [error] gesetzt bei Timeout/Fehlerantwort. */
data class CliResult(val command: String, val reply: String?, val error: String? = null) {
    val ok: Boolean get() = error == null && reply != null
}

/**
 * Fachliche Schnittstelle der Geräte-Sitzung. Die Oberfläche und die KI-Brücke (MCP) sprechen nur hierüber mit der
 * Hardware; Tests ersetzen sie durch eine Attrappe.
 */
interface MeshBackend {
    val state: StateFlow<SessionState>
    fun listPorts(includeBle: Boolean = false, bleScanMs: Int = 4000): List<PortInfo>
    suspend fun connect(kind: TransportKind, id: String, baudRate: Int = 115200, displayName: String? = null): SessionState
    fun disconnect()
    suspend fun refreshContacts(): List<MeshContact>
    /** Companion-Gerätedaten und Akkuspannung erneut anfordern (nach dem Verbinden automatisch). */
    suspend fun refreshCompanionInfo()
    /** Remote-Login über den Companion. [password] null = gespeichertes Passwort verwenden. */
    suspend fun loginRepeater(nameOrKey: String, password: String?, remember: Boolean = false): SessionState
    /** CLI-Befehl an den aktiven Repeater (direkt bzw. remote) – streng sequentiell. */
    suspend fun runCli(command: String, timeoutMs: Long? = null): CliResult
    suspend fun readRepeaterConfig(keys: List<String>? = null): Map<String, String>
    suspend fun readNeighbors(): List<Neighbor>
    suspend fun exportBackupJson(): String
    fun logs(limit: Int = 200): List<LogEntry>
}
