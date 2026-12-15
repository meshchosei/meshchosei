package com.meshcore.repeater.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.0: MCP-Werkzeuge der Android-Brücke gegen einen Fake-Companion. */
class CompanionMcpToolsTest {
    private val backend = FakeCompanionBackend()
    private var writes = false
    private val prompts = mutableListOf<McpWriteRequest>()
    private var answer = true
    private val guard = McpWriteGuard({ writes }, { prompts += it; answer })
    private val tools = CompanionMcpTools({ backend }, guard)

    private fun call(name: String, args: String = "{}") = runBlocking { tools.call(name, JSONObject(args)) }
    private fun obj(r: ToolResult) = r.payload as JSONObject

    @Test fun offersTheFourCompanionToolsWithReadOnlyAnnotations() {
        val names = tools.tools.map { it.name }
        listOf("get_companion_config", "set_companion_config", "get_companion_contacts", "get_companion_messages", "get_connection_status").forEach { assertTrue(it, it in names) }
        val access = tools.tools.associate { it.name to it.access }
        assertEquals(ToolAccess.READ, access["get_companion_config"])
        assertEquals(ToolAccess.WRITE, access["set_companion_config"])
        assertTrue(tools.find("get_companion_messages")!!.descriptor().getJSONObject("annotations").getBoolean("readOnlyHint"))
        // Strukturell kein Weg an Schlüssel oder PIN
        assertTrue(names.none { "key" in it || "pin" in it || "password" in it })
    }

    @Test fun configNeverContainsSecrets() {
        val r = call("get_companion_config")
        assertFalse(r.isError)
        val o = obj(r)
        assertEquals("Handy-Node", o.getString("name"))
        assertEquals(869.618, o.getJSONObject("radio").getDouble("freq_mhz"), 1e-9)
        assertEquals(4012, o.getInt("battery_mv"))
        assertEquals("favourites", o.getJSONObject("telemetry").getString("location"))   // 0x06 = loc 1, base 2
        assertEquals("all", o.getJSONObject("telemetry").getString("base"))
        val text = r.text().lowercase()
        listOf("private", "prv", "pin", "secret").forEach { assertFalse("„$it“ im Ergebnis", it in text) }
    }

    @Test fun noCompanionOrNoAppGivesClearErrors() {
        backend.snap = backend.snap.copy(isCompanion = false, isDirectRepeater = true)
        assertTrue(call("get_companion_config").isError)
        val none = CompanionMcpTools({ null }, guard)
        val r = runBlocking { none.call("get_connection_status", JSONObject()) }
        assertTrue(r.isError); assertTrue(r.text().contains("nicht aktiv"))
    }

    @Test fun writesAreDeniedByDefaultWithoutPromptingOrTouchingTheNode() {
        val r = call("set_companion_config", """{"name":"Neu"}""")
        assertTrue(r.isError); assertTrue(r.denied)
        assertTrue(obj(r).getBoolean("denied"))
        assertTrue(prompts.isEmpty()); assertTrue(backend.written.isEmpty())
    }

    @Test fun enabledWritesNeedConfirmationOnThePhone() {
        writes = true
        val r = call("set_companion_config", """{"name":"Neu","tx_power_dbm":10}""")
        assertFalse(r.text(), r.isError)
        assertEquals(1, prompts.size)
        assertTrue(prompts[0].critical)                    // Sendeleistung ist kritisch
        assertTrue(prompts[0].summary.contains("Name „Neu“"))
        assertEquals("Neu", backend.written.single().name)
        assertEquals(10, backend.written.single().txPowerDbm)

        answer = false
        val denied = call("set_companion_config", """{"name":"Nochmal"}""")
        assertTrue(denied.denied); assertEquals(1, backend.written.size)
    }

    @Test fun invalidArgumentsFailBeforeAnyPrompt() {
        writes = true
        assertTrue(call("set_companion_config", """{"freq_mhz":869.5}""").text().contains("vollständig"))
        assertTrue(call("set_companion_config", """{"tx_power_dbm":40}""").text().contains("Sendeleistung"))
        assertTrue(call("set_companion_config", """{"lat":51.0}""").text().contains("zusammen"))
        assertTrue(call("set_companion_config", "{}").text().contains("Keine Änderung"))
        assertTrue(prompts.isEmpty())
    }

    @Test fun contactsCanBeFilteredAndRefreshed() {
        val r = obj(call("get_companion_contacts", """{"type":"repeater"}"""))
        assertEquals(2, r.getInt("total")); assertEquals(1, r.getInt("matching"))
        val c = r.getJSONArray("contacts").getJSONObject(0)
        assertEquals("Brocken-RPT", c.getString("name")); assertEquals("direkt", c.getString("path")); assertEquals("a1b2c3d4e5f6", c.getString("key_prefix"))
        assertEquals("Flood", obj(call("get_companion_contacts", """{"query":"ann"}""")).getJSONArray("contacts").getJSONObject(0).getString("path"))
        call("get_companion_contacts", """{"refresh":true}""")
        assertEquals(1, backend.refreshCalls)
    }

    @Test fun messagesCarryChannelNamesAndSenderNames() {
        val all = obj(call("get_companion_messages")).getJSONArray("messages")
        assertEquals(2, all.length())
        val ch = all.getJSONObject(0)
        assertEquals("Public", ch.getString("channel_name")); assertEquals("Anna", ch.getString("sender")); assertEquals("Guten Morgen", ch.getString("text"))
        val dm = obj(call("get_companion_messages", """{"kind":"direct"}""")).getJSONArray("messages")
        assertEquals(1, dm.length()); assertEquals("Anna", dm.getJSONObject(0).getString("sender_name")); assertEquals("direct", dm.getJSONObject(0).getString("route"))
        assertEquals(0, obj(call("get_companion_messages", """{"channel":1}""")).getJSONArray("messages").length())
    }

    @Test fun messagesAreGuardedAndLengthChecked() {
        val ok = """{"text":"Hallo","channel":"Harz"}"""
        assertTrue(call("send_companion_message", ok).denied)
        writes = true
        assertTrue(call("send_companion_message", """{"text":"${"x".repeat(121)}","channel":"Harz"}""").isError)
        assertTrue(call("send_companion_message", """{"text":"Hallo"}""").isError)
        assertTrue(prompts.isEmpty())
        assertFalse(call("send_companion_message", ok).isError)
        assertFalse(call("send_companion_message", """{"text":"Hi","recipient":"Anna"}""").isError)
        assertEquals(listOf("Hallo", "Hi"), backend.messagesSent.map { it.second })
        assertTrue(prompts[0].summary.contains("Harz") && prompts[0].summary.contains("Hallo"))
        answer = false
        assertTrue(call("send_companion_message", ok).denied)
        assertEquals(2, backend.messagesSent.size)
    }

    @Test fun advertIsAWriteTool() {
        assertTrue(call("send_companion_advert").denied)
        writes = true
        assertFalse(call("send_companion_advert", """{"mode":"flood"}""").isError)
        assertEquals(listOf(true), backend.adverts)
        assertNull(prompts.firstOrNull { it.critical })
    }
}
