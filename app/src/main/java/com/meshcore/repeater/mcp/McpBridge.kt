package com.meshcore.repeater.mcp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom

/** Zustand des HTTP-MCP-Servers auf dem Smartphone. */
data class McpBridgeStatus(
    val running: Boolean = false,
    val port: Int = McpBridgeRules.DEFAULT_PORT,
    val requests: Long = 0,
    val lastClient: String? = null,
    val lastRequestAtMs: Long = 0L,
    val error: String? = null,
)

/** Reine Regeln der Brücke (Token, URL, `claude mcp add`, WLAN-Adresse) – JVM-getestet. */
object McpBridgeRules {
    const val DEFAULT_PORT = 47913
    const val SERVER_NAME = "meshchosei-android"
    /** Höchstens so viele Einträge in „Letzte MCP-Aufrufe“. */
    const val MAX_CALLS = 50

    private val rng = SecureRandom()

    /** 32 Zufallsbytes als Hex (64 Zeichen) – nur [0-9a-f], damit Shell-Kopien ohne Quoting-Probleme funktionieren. */
    fun newToken(random: java.util.Random = rng): String = ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun isValidToken(t: String): Boolean = t.length >= 32 && t.all { it in '0'..'9' || it in 'a'..'f' }

    fun url(host: String?, port: Int): String = "http://${host?.let { if (':' in it) "[$it]" else it } ?: "<WLAN-IP>"}:$port/mcp"

    /** Befehl für Claude Code (Transport HTTP, Bearer-Token im Header). */
    fun claudeAddCommand(url: String, token: String): String =
        "claude mcp add --transport http $SERVER_NAME $url --header \"Authorization: Bearer $token\""

    /**
     * Beste lokale Adresse fürs WLAN: bevorzugt IPv4 auf `wlan*`, dann andere private IPv4 (Hotspot `ap*`/`swlan*`,
     * Ethernet), nie Loopback oder Mobilfunk (`rmnet*`, `ccmni*`). [candidates] = (Schnittstellenname, Adresse).
     */
    fun pickLanAddress(candidates: List<Pair<String, InetAddress>>): String? {
        val usable = candidates.filter { (iface, a) ->
            a is Inet4Address && !a.isLoopbackAddress && (a.isSiteLocalAddress || a.isLinkLocalAddress) &&
                MOBILE_PREFIXES.none { iface.startsWith(it) }
        }
        fun rank(iface: String) = when {
            iface.startsWith("wlan") -> 0
            iface.startsWith("swlan") || iface.startsWith("ap") -> 1
            iface.startsWith("eth") -> 2
            else -> 3
        }
        return usable.sortedWith(compareBy({ rank(it.first) }, { if (it.second.isLinkLocalAddress) 1 else 0 })).firstOrNull()?.second?.hostAddress
    }

    private val MOBILE_PREFIXES = listOf("rmnet", "ccmni", "pdp", "v4-rmnet", "dummy", "tun", "lo")

    /** Kurzer Text für „Letzte MCP-Aufrufe“, z. B. „get_companion_config · 192.168.1.20 · OK · 12 ms“. */
    fun describe(c: McpCallRecord): String =
        "${c.tool} · ${c.client} · ${when (c.outcome) { McpCallRecord.Outcome.OK -> "OK"; McpCallRecord.Outcome.ERROR -> "Fehler"; McpCallRecord.Outcome.DENIED -> "abgelehnt" }} · ${c.durationMs} ms"
}

/**
 * Prozessweiter Kern der Brücke: hält Server, Schreibschutz, Bestätigungen und Aufrufprotokoll. Das ViewModel meldet
 * sich als [backend] an (solange die App läuft); der Foreground-Service startet/stoppt nur den Server.
 */
class McpBridgeCore(
    serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile var backend: CompanionMcpBackend? = null
    @Volatile var token: String = ""

    val writesEnabled = MutableStateFlow(false)
    val broker = McpConfirmationBroker()

    private val _status = MutableStateFlow(McpBridgeStatus())
    val status: StateFlow<McpBridgeStatus> = _status
    private val _calls = MutableStateFlow<List<McpCallRecord>>(emptyList())
    val calls: StateFlow<List<McpCallRecord>> = _calls

    val guard = McpWriteGuard(writesEnabled = { writesEnabled.value }, confirm = { broker.confirm(it) })
    val tools = CompanionMcpTools({ backend }, guard)
    private val dispatcher = McpDispatcher(tools, serverVersion, onCall = { rec -> _calls.update { (listOf(rec) + it).take(McpBridgeRules.MAX_CALLS) } }, clock = clock)
    private val server = McpHttpServer(dispatcher, { token }, onRequest = { client ->
        _status.update { it.copy(requests = it.requests + 1, lastClient = client, lastRequestAtMs = clock()) }
    })

    @Synchronized
    fun start(port: Int = McpBridgeRules.DEFAULT_PORT, bindAddress: InetAddress? = null): Boolean = try {
        if (!McpBridgeRules.isValidToken(token)) throw IllegalStateException("Kein gültiges Token")
        server.start(port, bindAddress)
        _status.value = McpBridgeStatus(running = true, port = server.port)
        true
    } catch (e: Exception) {
        _status.value = McpBridgeStatus(running = false, port = port, error = "Start fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
        false
    }

    @Synchronized
    fun stop() {
        server.stop()
        broker.denyAll()
        _status.update { it.copy(running = false) }
    }

    fun clearCalls() { _calls.value = emptyList() }
}

/** Die eine Brücke dieses App-Prozesses (Service und ViewModel teilen sie). */
object McpBridge {
    val core: McpBridgeCore by lazy { McpBridgeCore(com.meshcore.repeater.BuildConfig.VERSION_NAME) }
}
