package com.meshcore.repeater.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.0: JSON-RPC/MCP-Kern der Android-Brücke (gleiches Protokoll wie Desktop). */
class McpDispatcherTest {
    private val backend = FakeCompanionBackend()
    private val calls = mutableListOf<McpCallRecord>()
    private val tools = CompanionMcpTools({ backend }, McpWriteGuard({ false }, { true }))
    private var t = 1000L
    private val d = McpDispatcher(tools, "2.0", onCall = { calls += it }, clock = { t.also { t += 5 } })

    private fun rpc(body: String, client: String = "192.168.1.20") = runBlocking { d.handle(body, client) }

    @Test fun initializeNegotiatesVersionAndNamesTheServer() {
        val r = JSONObject(rpc("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""")!!).getJSONObject("result")
        assertEquals("2025-03-26", r.getString("protocolVersion"))
        assertEquals("meshchosei-android", r.getJSONObject("serverInfo").getString("name"))
        assertEquals("2.0", r.getJSONObject("serverInfo").getString("version"))
        val unknown = JSONObject(rpc("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""")!!)
        assertEquals(McpDispatcher.SUPPORTED_VERSIONS.first(), unknown.getJSONObject("result").getString("protocolVersion"))
    }

    @Test fun toolsListAndCallRecordTheCall() {
        val list = JSONObject(rpc("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")!!).getJSONObject("result").getJSONArray("tools")
        assertEquals(tools.tools.size, list.length())
        val r = JSONObject(rpc("""{"jsonrpc":"2.0","id":"a","method":"tools/call","params":{"name":"get_companion_config","arguments":{}}}""")!!).getJSONObject("result")
        assertFalse(r.getBoolean("isError"))
        assertTrue(r.getJSONArray("content").getJSONObject(0).getString("text").contains("Handy-Node"))
        assertEquals(1, calls.size)
        assertEquals("get_companion_config", calls[0].tool); assertEquals("192.168.1.20", calls[0].client)
        assertEquals(McpCallRecord.Outcome.OK, calls[0].outcome); assertEquals(5L, calls[0].durationMs)
    }

    @Test fun deniedWriteIsRecordedAsDenied() {
        val r = JSONObject(rpc("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"set_companion_config","arguments":{"name":"X"}}}""")!!).getJSONObject("result")
        assertTrue(r.getBoolean("isError"))
        assertEquals(McpCallRecord.Outcome.DENIED, calls.single().outcome)
    }

    @Test fun simpleJsonRpcUsesToolNameAsMethod() {
        val ok = JSONObject(rpc("""{"jsonrpc":"2.0","id":7,"method":"get_connection_status"}""")!!)
        assertEquals("companion", ok.getJSONObject("result").getString("role"))
        val err = JSONObject(rpc("""{"jsonrpc":"2.0","id":8,"method":"set_companion_config","params":{"name":"X"}}""")!!)
        assertEquals(McpDispatcher.TOOL_ERROR, err.getJSONObject("error").getInt("code"))
        val missing = JSONObject(rpc("""{"jsonrpc":"2.0","id":9,"method":"nope"}""")!!)
        assertEquals(McpDispatcher.METHOD_NOT_FOUND, missing.getJSONObject("error").getInt("code"))
    }

    @Test fun protocolErrorsAndNotifications() {
        assertEquals(McpDispatcher.PARSE_ERROR, JSONObject(rpc("{kaputt")!!).getJSONObject("error").getInt("code"))
        assertEquals(McpDispatcher.INVALID_REQUEST, JSONObject(rpc("""{"id":1,"method":"ping"}""")!!).getJSONObject("error").getInt("code"))
        assertNull(rpc("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        val unknownTool = JSONObject(rpc("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_private_key"}}""")!!)
        assertEquals(McpDispatcher.INVALID_PARAMS, unknownTool.getJSONObject("error").getInt("code"))
        val batch = JSONArray(rpc("""[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"}]"""))
        assertEquals(1, batch.length())
    }
}
