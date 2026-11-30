package com.meshcore.repeater.mcp

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/** v2.0: HTTP-Server der Android-Brücke über echte Sockets (127.0.0.1, freier Port). */
class McpHttpServerTest {
    private val token = McpBridgeRules.newToken()
    private lateinit var core: McpBridgeCore
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Before fun start() {
        core = McpBridgeCore("2.0")
        core.backend = FakeCompanionBackend()
        core.token = token
        assertTrue(core.status.value.error, core.start(0, loopback))
    }

    @After fun stop() { core.stop() }

    private data class Resp(val code: Int, val headers: String, val body: String)

    private fun http(method: String, path: String, body: String? = null, headers: Map<String, String> = emptyMap()): Resp {
        Socket(loopback, core.status.value.port).use { s ->
            s.soTimeout = 5000
            val b = body?.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder("$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\n")
            headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            if (b != null) sb.append("Content-Type: application/json\r\nContent-Length: ${b.size}\r\n")
            sb.append("\r\n")
            s.getOutputStream().write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            if (b != null) s.getOutputStream().write(b)
            s.getOutputStream().flush()
            val raw = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            val head = raw.substringBefore("\r\n\r\n")
            return Resp(head.lines().first().split(' ')[1].toInt(), head, raw.substringAfter("\r\n\r\n"))
        }
    }

    private val auth get() = mapOf("Authorization" to "Bearer $token")
    private val list = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""

    @Test fun healthNeedsNoToken() {
        val r = http("GET", "/health")
        assertEquals(200, r.code); assertTrue(r.body.contains("meshchosei-android"))
    }

    @Test fun tokenIsRequired() {
        val r = http("POST", "/mcp", list)
        assertEquals(401, r.code); assertTrue(r.headers.contains("WWW-Authenticate"))
        assertEquals(401, http("POST", "/mcp", list, mapOf("Authorization" to "Bearer falsch")).code)
        assertEquals(0L, core.status.value.requests)
    }

    @Test fun authorizedCallWorksAndIsCounted() {
        val r = http("POST", "/mcp", list, auth)
        assertEquals(200, r.code)
        assertTrue(JSONObject(r.body).getJSONObject("result").getJSONArray("tools").length() >= 5)
        val c = http("POST", "/rpc", """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_companion_messages"}}""", auth)
        assertEquals(200, c.code)
        assertEquals(2L, core.status.value.requests)
        assertEquals("127.0.0.1", core.status.value.lastClient)
        assertEquals("get_companion_messages", core.calls.value.first().tool)
    }

    @Test fun browserOriginIsRejected() {
        assertEquals(403, http("POST", "/mcp", list, auth + ("Origin" to "http://evil.example")).code)
    }

    @Test fun methodsPathsAndSizes() {
        assertEquals(405, http("GET", "/mcp", headers = auth).code)
        assertEquals(404, http("POST", "/other", list, auth).code)
        assertEquals(202, http("POST", "/mcp", """{"jsonrpc":"2.0","method":"notifications/initialized"}""", auth).code)
        assertEquals(413, http("POST", "/mcp", "x".repeat(McpHttpServer.MAX_BODY + 1), auth).code)
    }

    @Test fun regeneratedTokenLocksOutOldClients() {
        core.token = McpBridgeRules.newToken()
        assertEquals(401, http("POST", "/mcp", list, auth).code)
    }

    @Test fun stopClosesThePort() {
        core.stop()
        assertFalse(core.status.value.running)
    }

    @Test fun onlyPrivateNetworksAreAccepted() {
        fun a(s: String) = InetAddress.getByName(s)
        listOf("127.0.0.1", "192.168.178.20", "10.1.2.3", "172.16.0.9", "169.254.1.1", "::1", "fe80::1", "fd12:3456::1").forEach {
            assertTrue(it, McpHttpServer.isPrivateAddress(a(it)))
        }
        listOf("8.8.8.8", "100.64.0.1", "2a00:1450::1").forEach { assertFalse(it, McpHttpServer.isPrivateAddress(a(it))) }
    }

    @Test fun bearerComparison() {
        assertTrue(McpHttpServer.isAuthorized("Bearer abc", "abc"))
        assertTrue(McpHttpServer.isAuthorized("bearer  abc ", "abc"))
        assertFalse(McpHttpServer.isAuthorized("abc", "abc"))
        assertFalse(McpHttpServer.isAuthorized("Bearer ", ""))
        assertFalse(McpHttpServer.isAuthorized(null, "abc"))
    }

    @Test fun startFailsWithoutValidToken() {
        val c = McpBridgeCore("2.0")
        c.token = "kurz"
        assertFalse(c.start(0, loopback))
        assertTrue(c.status.value.error!!.contains("Token"))
    }
}
