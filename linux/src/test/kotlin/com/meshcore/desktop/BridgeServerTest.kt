package com.meshcore.desktop

import com.meshcore.desktop.mcp.BridgeServer
import com.meshcore.desktop.mcp.ConfirmationPrompt
import com.meshcore.desktop.mcp.McpDispatcher
import com.meshcore.desktop.mcp.McpTools
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.mcp.WritePolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL

/** Echter HTTP-Server auf einem freien Loopback-Port: Token, Host-/Origin-Prüfung, MCP-Aufruf. */
class BridgeServerTest {
    private val token = "t0k3n-fuer-tests-0123456789abcdef"
    private lateinit var server: BridgeServer
    private var port = 0

    @Before fun start() {
        val tools = McpTools(FakeBackend.directRepeater(), WriteGuard({ WritePolicy.READ_ONLY }, ConfirmationPrompt { false }))
        server = BridgeServer(McpDispatcher(tools)) { token }
        server.start(0)
        assertTrue(server.status.value.error ?: "", server.status.value.running)
        port = server.status.value.port
    }

    @After fun stop() = server.stop()

    private fun post(body: String, auth: String? = "Bearer $token", origin: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        auth?.let { c.setRequestProperty("Authorization", it) }
        origin?.let { c.setRequestProperty("Origin", it) }
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        return code to text
    }

    @Test fun rejectsMissingOrWrongToken() {
        assertEquals(401, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", auth = null).first)
        assertEquals(401, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", auth = "Bearer falsch").first)
    }

    /** Roher HTTP-Request (HttpURLConnection verwirft Host/Origin still). Liefert den Statuscode. */
    private fun raw(host: String, origin: String? = null): Int = Socket("127.0.0.1", port).use { s ->
        val body = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
        s.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: $host\r\nAuthorization: Bearer $token\r\n" +
            (origin?.let { "Origin: $it\r\n" } ?: "") +
            "Content-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray())
        s.getInputStream().bufferedReader().readLine().split(' ')[1].toInt()
    }

    @Test fun rejectsForeignOrigin() {
        assertEquals(403, raw("127.0.0.1:$port", origin = "https://evil.example"))
        assertEquals(200, raw("127.0.0.1:$port", origin = "http://localhost:3000"))
        assertEquals(200, raw("localhost:$port"))
    }

    @Test fun rejectsDnsRebindingHost() {
        assertEquals(403, raw("attacker.example:$port"))
    }

    @Test fun answersMcpToolCallAndNotifications() {
        val (code, text) = post("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"get_connection_status","arguments":{}}}""")
        assertEquals(200, code)
        val inner = JSONObject(text).getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals("direct_repeater", JSONObject(inner).getString("role"))
        assertEquals(202, post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").first)
        assertEquals(1L + 1L, server.status.value.requests)
    }

    @Test fun getIsNotAllowed() {
        val c = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        assertEquals(405, c.responseCode)
    }

    @Test fun bindsToLoopbackOnly() {
        val addr = java.net.InetAddress.getLocalHost()
        if (addr.isLoopbackAddress) return   // kein anderes Interface vorhanden
        val reachable = try { Socket(addr, port).use { true } } catch (_: Exception) { false }
        assertTrue("Server darf nur auf 127.0.0.1 lauschen", !reachable)
    }
}
