package com.meshcore.desktop.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.Executors

data class BridgeStatus(
    val running: Boolean = false,
    val port: Int = 0,
    val requests: Long = 0,
    val lastClient: String? = null,
    val lastTool: String? = null,
    val lastRequestAtMs: Long = 0L,
    val error: String? = null
) {
    val url: String get() = "http://127.0.0.1:$port/mcp"
}

/**
 * Lokaler KI-Brücken-Server: MCP „Streamable HTTP“ (JSON-Antworten, kein SSE) + einfaches JSON-RPC auf demselben
 * Endpunkt `/mcp` (Alias `/rpc`).
 *
 * Sicherheit:
 *  - Bindung ausschließlich an die Loopback-Adresse 127.0.0.1 – von außen nicht erreichbar (nicht konfigurierbar).
 *  - Bearer-Token Pflicht (`Authorization: Bearer <token>`), Vergleich in konstanter Zeit.
 *  - Schutz gegen DNS-Rebinding: `Host` muss 127.0.0.1/localhost sein; ein gesetzter `Origin` muss lokal sein.
 *  - Request-Größe begrenzt (256 KiB).
 */
class BridgeServer(
    private val dispatcher: McpDispatcher,
    private val token: () -> String
) {
    private val _status = MutableStateFlow(BridgeStatus())
    val status: StateFlow<BridgeStatus> = _status
    private var server: HttpServer? = null

    @Synchronized
    fun start(port: Int) {
        stop()
        try {
            val s = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16)
            s.executor = Executors.newFixedThreadPool(4) { r -> Thread(r, "mcp-bridge").apply { isDaemon = true } }
            s.createContext("/mcp") { handleRpc(it) }
            s.createContext("/rpc") { handleRpc(it) }
            s.createContext("/health") { ex ->
                if (!hostAllowed(ex)) return@createContext send(ex, 403, """{"error":"forbidden"}""")
                send(ex, 200, """{"ok":true,"name":"meshchosei"}""")
            }
            s.start()
            server = s
            _status.value = BridgeStatus(running = true, port = s.address.port)
        } catch (e: Exception) {
            _status.value = BridgeStatus(running = false, port = port, error = "Start fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun stop() {
        server?.stop(0)
        (server?.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
        server = null
        _status.update { it.copy(running = false) }
    }

    private fun handleRpc(ex: HttpExchange) {
        try {
            if (!hostAllowed(ex)) return send(ex, 403, """{"error":"Host/Origin nicht erlaubt"}""")
            when (ex.requestMethod) {
                "POST" -> Unit
                "GET" -> { ex.responseHeaders.add("Allow", "POST"); return send(ex, 405, """{"error":"Nur POST (kein SSE-Stream)"}""") }
                "DELETE" -> return send(ex, 405, """{"error":"Keine Sitzungen"}""")
                else -> return send(ex, 405, """{"error":"Methode nicht erlaubt"}""")
            }
            if (!authorized(ex.requestHeaders.getFirst("Authorization"))) {
                ex.responseHeaders.add("WWW-Authenticate", "Bearer realm=\"meshchosei\"")
                return send(ex, 401, """{"error":"Token fehlt oder falsch"}""")
            }
            val bytes = ex.requestBody.readNBytes(MAX_BODY + 1)
            if (bytes.size > MAX_BODY) return send(ex, 413, """{"error":"Anfrage zu groß"}""")
            val body = String(bytes, Charsets.UTF_8)
            val toolName = Regex("\"name\"\\s*:\\s*\"([a-z_]+)\"").find(body)?.groupValues?.get(1)
                ?: Regex("\"method\"\\s*:\\s*\"([a-z_/]+)\"").find(body)?.groupValues?.get(1)
            _status.update { it.copy(requests = it.requests + 1, lastClient = ex.requestHeaders.getFirst("User-Agent")?.take(60), lastTool = toolName, lastRequestAtMs = System.currentTimeMillis()) }
            val response = runBlocking { dispatcher.handle(body) }
            if (response == null) send(ex, 202, "") else send(ex, 200, response)
        } catch (e: Exception) {
            try { send(ex, 500, """{"error":"intern"}""") } catch (_: Exception) {}
        }
    }

    private fun hostAllowed(ex: HttpExchange): Boolean {
        val host = ex.requestHeaders.getFirst("Host")?.substringBeforeLast(':')?.trim('[', ']')?.lowercase()
        if (host != null && host !in LOCAL_HOSTS) return false
        val origin = ex.requestHeaders.getFirst("Origin") ?: return true
        val oHost = try { java.net.URI(origin).host?.lowercase() } catch (_: Exception) { null }
        return oHost in LOCAL_HOSTS
    }

    fun authorized(header: String?): Boolean = isAuthorized(header, token())

    private fun send(ex: HttpExchange, code: Int, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        if (b.isNotEmpty()) ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.responseHeaders.add("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, if (b.isEmpty()) -1 else b.size.toLong())
        if (b.isNotEmpty()) ex.responseBody.use { it.write(b) } else ex.close()
    }

    companion object {
        const val MAX_BODY = 256 * 1024
        val LOCAL_HOSTS = setOf("127.0.0.1", "localhost", "::1")

        fun isAuthorized(header: String?, expected: String): Boolean {
            val given = header?.trim()?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: return false
            return expected.isNotEmpty() && MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
        }
    }
}
