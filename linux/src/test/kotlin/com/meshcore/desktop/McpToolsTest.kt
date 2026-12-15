package com.meshcore.desktop

import com.meshcore.desktop.mcp.ConfirmationPrompt
import com.meshcore.desktop.mcp.McpDispatcher
import com.meshcore.desktop.mcp.McpTools
import com.meshcore.desktop.mcp.ToolAccess
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.mcp.WritePolicy
import com.meshcore.desktop.mcp.WriteRequest
import com.meshcore.desktop.transport.TransportKind
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolsTest {
    private val asked = mutableListOf<WriteRequest>()
    private fun tools(b: FakeBackend, policy: WritePolicy = WritePolicy.CONFIRM, approve: Boolean = true) =
        McpTools(b, WriteGuard({ policy }, ConfirmationPrompt { asked += it; approve }))

    private fun call(t: McpTools, name: String, args: JSONObject = JSONObject()) = runBlocking { t.call(name, args) }
    private fun json(r: com.meshcore.desktop.mcp.ToolResult) = JSONObject(r.text())

    @Test fun exposesAllRequiredToolsWithCorrectAccess() {
        val t = tools(FakeBackend())
        val read = setOf("list_ports", "get_connection_status", "get_repeater_config", "get_companion_info", "get_neighbors", "get_logs", "export_backup_json",
            "get_companion_config", "get_companion_contacts", "get_companion_messages")
        val write = setOf("connect_device", "login_repeater", "set_repeater_param", "send_advert", "reboot_device", "set_companion_config", "send_companion_message")
        assertEquals(read + write, t.tools.map { it.name }.toSet())
        t.tools.forEach { assertEquals(it.name, if (it.name in read) ToolAccess.READ else ToolAccess.WRITE, it.access) }
        t.tools.forEach { assertEquals("object", it.inputSchema.getString("type")) }
    }

    @Test fun readToolsRunWithoutConfirmationEvenInReadOnly() {
        val b = FakeBackend.directRepeater()
        val t = tools(b, WritePolicy.READ_ONLY)
        assertFalse(call(t, "get_connection_status").isError)
        assertFalse(call(t, "list_ports", JSONObject().put("include_ble", true)).isError)
        assertFalse(call(t, "get_repeater_config", JSONObject().put("keys", JSONArray(listOf("name")))).isError)
        assertFalse(call(t, "get_neighbors").isError)
        assertFalse(call(t, "get_logs").isError)
        assertFalse(call(t, "export_backup_json").isError)
        assertTrue(asked.isEmpty())
    }

    @Test fun listPortsReportsUsbAndBle() {
        val r = json(call(tools(FakeBackend()), "list_ports", JSONObject().put("include_ble", true)))
        val ports = r.getJSONArray("ports")
        assertEquals(2, ports.length())
        assertEquals("usb", ports.getJSONObject(0).getString("transport"))
        assertEquals("239a", ports.getJSONObject(0).getString("vendor_id"))
        assertEquals("ble", ports.getJSONObject(1).getString("transport"))
    }

    @Test fun connectionStatusShowsRoleAndAreas() {
        val r = json(call(tools(FakeBackend.companionLoggedIn()), "get_connection_status"))
        assertEquals("companion", r.getString("role"))
        assertTrue(r.getBoolean("companion_active"))
        assertTrue(r.getBoolean("repeater_active"))
        assertEquals("Testberg", r.getJSONObject("target_repeater").getString("name"))
    }

    @Test fun repeaterConfigRequiresActiveRepeaterAndNeverReadsSecrets() {
        assertTrue(call(tools(FakeBackend()), "get_repeater_config").isError)
        val b = FakeBackend.directRepeater()
        val r = json(call(tools(b), "get_repeater_config", JSONObject().put("keys", JSONArray(listOf("name", "tx")))))
        assertEquals("Testberg", r.getJSONObject("values").getString("name"))
        assertEquals(listOf("get name", "get tx"), b.sentCommands)
    }

    @Test fun companionInfoListsRepeatersWithoutPasswords() {
        val r = json(call(tools(FakeBackend.companionOnly()), "get_companion_info"))
        assertEquals("MeinCompanion", r.getJSONObject("companion").getString("name"))
        assertEquals("Testberg", r.getJSONArray("repeaters").getJSONObject(0).getString("name"))
        assertFalse(r.toString().contains("password"))
        assertTrue(call(tools(FakeBackend.directRepeater()), "get_companion_info").isError)
    }

    @Test fun setParamGoesThroughGuardAndSendsCommand() {
        val b = FakeBackend.directRepeater()
        val r = call(tools(b, WritePolicy.CONFIRM, approve = true), "set_repeater_param", JSONObject().put("key", "advert.interval").put("value", "240"))
        assertFalse(r.text(), r.isError)
        assertEquals(1, asked.size)
        assertEquals(listOf("set advert.interval 240"), b.sentCommands)
    }

    @Test fun deniedWriteSendsNothing() {
        val b = FakeBackend.directRepeater()
        val r = call(tools(b, WritePolicy.CONFIRM, approve = false), "set_repeater_param", JSONObject().put("key", "name").put("value", "Neu"))
        assertTrue(r.isError)
        assertTrue(json(r).getBoolean("denied"))
        assertTrue(b.sentCommands.isEmpty())
    }

    @Test fun readOnlyBlocksAllWriteToolsWithoutSideEffects() {
        val b = FakeBackend.companionOnly()
        val t = tools(b, WritePolicy.READ_ONLY)
        assertTrue(call(t, "connect_device", JSONObject().put("port", "/dev/ttyACM0")).isError)
        assertTrue(call(t, "login_repeater", JSONObject().put("repeater", "Testberg")).isError)
        assertTrue(b.connectCalls.isEmpty())
        assertTrue(b.loginCalls.isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test fun forbiddenParamIsRejectedEvenWhenAllowed() {
        val b = FakeBackend.companionLoggedIn()
        val r = call(tools(b, WritePolicy.ALLOW), "set_repeater_param", JSONObject().put("key", "prv.key").put("value", "ab".repeat(32)))
        assertTrue(r.isError)
        assertTrue(b.sentCommands.isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test fun remoteRadioChangeAlwaysAsksEvenInAllowMode() {
        val b = FakeBackend.companionLoggedIn()
        call(tools(b, WritePolicy.ALLOW, approve = false), "set_repeater_param", JSONObject().put("key", "radio").put("value", "869.618,62.5,8,8"))
        assertEquals(1, asked.size)
        assertTrue(asked[0].remote)
        assertTrue(b.sentCommands.isEmpty())
    }

    @Test fun rebootIsCriticalAndAdvertNormal() {
        val b = FakeBackend.directRepeater()
        val t = tools(b, WritePolicy.ALLOW, approve = true)
        assertFalse(call(t, "send_advert", JSONObject().put("mode", "zerohop")).isError)
        assertEquals(0, asked.size)
        assertFalse(call(t, "reboot_device").isError)
        assertEquals(1, asked.size)
        assertEquals(listOf("advert.zerohop", "reboot"), b.sentCommands)
    }

    @Test fun connectValidatesPortBeforeAsking() {
        val b = FakeBackend()
        val t = tools(b, WritePolicy.ALLOW)
        assertTrue(call(t, "connect_device", JSONObject().put("port", "; rm -rf /")).isError)
        assertTrue(call(t, "connect_device", JSONObject().put("port", "zz").put("transport", "ble")).isError)
        val usb = if (Platform.windows) "COM3" else "/dev/ttyACM0"   // Portname je Betriebssystem
        assertTrue(call(t, "connect_device", JSONObject().put("port", if (Platform.windows) "/dev/ttyACM0" else "COM3")).isError)
        assertFalse(call(t, "connect_device", JSONObject().put("port", usb)).isError)
        assertEquals(listOf(TransportKind.USB_SERIAL to usb), b.connectCalls)
    }

    @Test fun loginUsesSavedPasswordWhenOmitted() {
        val b = FakeBackend.companionOnly()
        assertFalse(call(tools(b, WritePolicy.ALLOW), "login_repeater", JSONObject().put("repeater", "Testberg")).isError)
        assertEquals(listOf("Testberg" to null), b.loginCalls)
    }

    @Test fun unknownToolIsAnError() {
        assertTrue(call(tools(FakeBackend()), "format_disk").isError)
    }

    // ------------------------------------------------------------------ JSON-RPC / MCP

    private fun rpc(d: McpDispatcher, body: String) = runBlocking { d.handle(body) }

    @Test fun mcpInitializeAndToolsList() {
        val d = McpDispatcher(tools(FakeBackend()))
        val init = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""))
        assertEquals("2025-03-26", init.getJSONObject("result").getString("protocolVersion"))
        assertEquals("meshchosei", init.getJSONObject("result").getJSONObject("serverInfo").getString("name"))
        assertNull(rpc(d, """{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        val list = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""))
        assertEquals(17, list.getJSONObject("result").getJSONArray("tools").length())   // 12 + 5 Companion-Werkzeuge
        val tool = list.getJSONObject("result").getJSONArray("tools").getJSONObject(0)
        assertTrue(tool.has("inputSchema"))
        assertTrue(tool.getJSONObject("annotations").has("readOnlyHint"))
    }

    @Test fun mcpUnknownProtocolVersionFallsBackToLatest() {
        val d = McpDispatcher(tools(FakeBackend()))
        val r = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}"""))
        assertEquals(McpDispatcher.SUPPORTED_VERSIONS.first(), r.getJSONObject("result").getString("protocolVersion"))
    }

    @Test fun mcpToolsCallWrapsResultAsTextContent() {
        val d = McpDispatcher(tools(FakeBackend.directRepeater()))
        val r = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":"a","method":"tools/call","params":{"name":"get_connection_status","arguments":{}}}"""))
        val res = r.getJSONObject("result")
        assertFalse(res.getBoolean("isError"))
        val text = res.getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals("direct_repeater", JSONObject(text).getString("role"))
        assertEquals("a", r.getString("id"))
    }

    @Test fun mcpToolErrorIsReportedInResultNotAsProtocolError() {
        val d = McpDispatcher(tools(FakeBackend()))
        val r = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_neighbors"}}"""))
        assertTrue(r.getJSONObject("result").getBoolean("isError"))
        val unknown = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"nope"}}"""))
        assertEquals(McpDispatcher.INVALID_PARAMS, unknown.getJSONObject("error").getInt("code"))
    }

    @Test fun plainJsonRpcCallsToolByMethodName() {
        val d = McpDispatcher(tools(FakeBackend.directRepeater()))
        val r = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":7,"method":"get_repeater_config","params":{"keys":["name"]}}"""))
        assertEquals("Testberg", r.getJSONObject("result").getJSONObject("values").getString("name"))
        val err = JSONObject(rpc(d, """{"jsonrpc":"2.0","id":8,"method":"does_not_exist"}"""))
        assertEquals(McpDispatcher.METHOD_NOT_FOUND, err.getJSONObject("error").getInt("code"))
    }

    @Test fun parseErrorsAndBatches() {
        val d = McpDispatcher(tools(FakeBackend()))
        assertEquals(McpDispatcher.PARSE_ERROR, JSONObject(rpc(d, "{kaputt")).getJSONObject("error").getInt("code"))
        assertEquals(McpDispatcher.INVALID_REQUEST, JSONObject(rpc(d, """{"id":1,"method":"ping"}""")).getJSONObject("error").getInt("code"))
        val batch = JSONArray(rpc(d, """[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"},{"jsonrpc":"2.0","id":2,"method":"get_connection_status"}]"""))
        assertEquals(2, batch.length())
    }

    @Test fun bearerTokenCheck() {
        val ok = com.meshcore.desktop.mcp.BridgeServer.isAuthorized("Bearer abc123", "abc123")
        assertTrue(ok)
        assertFalse(com.meshcore.desktop.mcp.BridgeServer.isAuthorized("Bearer abc124", "abc123"))
        assertFalse(com.meshcore.desktop.mcp.BridgeServer.isAuthorized(null, "abc123"))
        assertFalse(com.meshcore.desktop.mcp.BridgeServer.isAuthorized("abc123", "abc123"))
        assertFalse(com.meshcore.desktop.mcp.BridgeServer.isAuthorized("Bearer ", ""))
    }

    // ---------------------------------------------------------------- Companion-Node

    private class CompanionBackend : FakeBackend(com.meshcore.desktop.session.SessionState(connected = true, transport = com.meshcore.desktop.transport.TransportKind.BLE,
        role = com.meshcore.desktop.session.DeviceRole.COMPANION,
        companion = com.meshcore.repeater.model.CompanionNodeInfo(name = "Test", publicKeyHex = "7a".repeat(32), txPowerDbm = 14, maxTxPowerDbm = 22,
            freqMhz = 869.618, bwKhz = 62.5, sf = 8, cr = 8, pathHashMode = 1, manualAddContacts = false, telemetryModes = 0),
        companionPosition = 52.37 to 9.73,
        companionBatteryMv = 4073, contacts = listOf(contact("Funkturm"), contact("Anna", "0102030405").copy(type = 1)),
        channelNames = mapOf(0 to "Public"),
        messages = listOf(com.meshcore.repeater.model.CompanionMessage(channel = true, channelIdx = 0, hops = 3, text = "Anna: Guten Morgen", snr = 6.5, receivedAtMs = 0L),
            com.meshcore.repeater.model.CompanionMessage(channel = false, senderPrefix = "010203040500", direct = true, text = "Hallo", receivedAtMs = 1L)))) {
        val changes = mutableListOf<com.meshcore.repeater.model.CompanionConfigChange>()
        override suspend fun setCompanionConfig(change: com.meshcore.repeater.model.CompanionConfigChange): com.meshcore.repeater.model.CompanionWriteResult {
            changes += change
            return com.meshcore.repeater.model.CompanionWriteResult(listOf("Name" to null))
        }
    }

    @Test fun companionConfigIsReadableWithoutSecrets() {
        val r = json(call(tools(CompanionBackend(), WritePolicy.READ_ONLY), "get_companion_config"))
        assertEquals("Test", r.getString("name"))
        assertEquals(869.618, r.getJSONObject("radio").getDouble("freq_mhz"), 1e-9)
        assertTrue(r.getJSONObject("radio").getString("preset").startsWith("EU 869.618"))
        assertEquals(14, r.getInt("tx_power_dbm")); assertEquals(1, r.getInt("path_hash_mode")); assertEquals(4073, r.getInt("battery_mv"))
        assertEquals(52.37, r.getDouble("lat"), 1e-9); assertEquals(2, r.getInt("contacts"))
        assertEquals("Public", r.getJSONArray("channels").getJSONObject(0).getString("name"))
        val text = r.toString()
        for (secret in listOf("secret", "pin", "prv")) assertFalse(secret, text.contains(secret, ignoreCase = true))
        assertTrue(asked.isEmpty())
        assertTrue(call(tools(FakeBackend()), "get_companion_config").isError)   // kein Companion
    }

    @Test fun setCompanionConfigIsGuardedAndRadioIsCritical() {
        val b = CompanionBackend()
        // nur lesen: abgelehnt, nichts gesendet
        assertTrue(call(tools(b, WritePolicy.READ_ONLY), "set_companion_config", JSONObject().put("name", "Neu")).isError)
        assertTrue(b.changes.isEmpty())
        // ALLOW: Name läuft ohne Rückfrage …
        assertFalse(call(tools(b, WritePolicy.ALLOW), "set_companion_config", JSONObject().put("name", "Neu")).isError)
        assertEquals("Neu", b.changes.single().name); assertTrue(asked.isEmpty())
        // … Funkprofil ist kritisch: Bestätigung trotz ALLOW
        assertFalse(call(tools(b, WritePolicy.ALLOW), "set_companion_config",
            JSONObject().put("freq_mhz", 869.525).put("bw_khz", 250).put("sf", 11).put("cr", 5)).isError)
        assertEquals(com.meshcore.desktop.mcp.Risk.CRITICAL, asked.single().risk)
        assertTrue(asked.single().summary.contains("869.525 MHz / 250 kHz / SF11 / CR5"))
        assertEquals(com.meshcore.repeater.model.RadioParams(869.525, 250.0, 11, 5), b.changes.last().radio)
        // abgelehnte Bestätigung: nicht gesetzt
        val n = b.changes.size
        assertTrue(call(tools(b, approve = false), "set_companion_config", JSONObject().put("tx_power_dbm", 20)).isError)
        assertEquals(n, b.changes.size)
    }

    @Test fun setCompanionConfigValidatesInput() {
        val b = CompanionBackend()
        val t = tools(b, WritePolicy.ALLOW)
        assertTrue(json(call(t, "set_companion_config", JSONObject().put("freq_mhz", 869.5))).getString("error").contains("vollständig"))
        assertTrue(json(call(t, "set_companion_config", JSONObject().put("tx_power_dbm", 30))).getString("error").contains("22 dBm"))
        assertTrue(json(call(t, "set_companion_config", JSONObject().put("lat", 52.0))).getString("error").contains("zusammen"))
        assertTrue(json(call(t, "set_companion_config", JSONObject().put("path_hash_mode", 3))).getString("error").contains("0, 1 oder 2"))
        assertTrue(call(t, "set_companion_config", JSONObject()).isError)
        assertTrue(b.changes.isEmpty()); assertTrue(asked.isEmpty())
    }

    @Test fun companionContactsAndMessages() {
        val t = tools(CompanionBackend(), WritePolicy.READ_ONLY)
        val all = json(call(t, "get_companion_contacts"))
        assertEquals(2, all.getInt("total"))
        val rep = json(call(t, "get_companion_contacts", JSONObject().put("type", "repeater")))
        assertEquals(1, rep.getInt("matching")); assertEquals("Funkturm", rep.getJSONArray("contacts").getJSONObject(0).getString("name"))
        assertEquals("repeater", rep.getJSONArray("contacts").getJSONObject(0).getString("type"))
        assertEquals(1, json(call(t, "get_companion_contacts", JSONObject().put("query", "ann"))).getInt("matching"))

        val msgs = json(call(t, "get_companion_messages")).getJSONArray("messages")
        assertEquals(2, msgs.length())
        val ch = msgs.getJSONObject(0)
        assertEquals("channel", ch.getString("kind")); assertEquals("Public", ch.getString("channel_name")); assertEquals("Anna", ch.getString("sender"))
        assertEquals("Guten Morgen", ch.getString("text")); assertEquals(3, ch.getInt("hops"))
        val dm = msgs.getJSONObject(1)
        assertEquals("direct", dm.getString("kind")); assertEquals("Anna", dm.getString("sender_name")); assertEquals("direct", dm.getString("route"))
        assertEquals(1, json(call(t, "get_companion_messages", JSONObject().put("kind", "direct"))).getJSONArray("messages").length())
        assertTrue(asked.isEmpty())
    }
}
