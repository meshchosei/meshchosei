package com.meshcore.repeater.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** v2.0: Token, URL, `claude mcp add` und Wahl der WLAN-Adresse. */
class McpBridgeRulesTest {
    private fun a(s: String) = InetAddress.getByName(s)

    @Test fun tokensAreLongHexAndUnique() {
        val t = McpBridgeRules.newToken()
        assertEquals(64, t.length)
        assertTrue(McpBridgeRules.isValidToken(t))
        assertNotEquals(t, McpBridgeRules.newToken())
        assertFalse(McpBridgeRules.isValidToken("ABCDEF".repeat(10)))   // nur Kleinbuchstaben-Hex
        assertFalse(McpBridgeRules.isValidToken("abc"))
    }

    @Test fun urlAndClaudeCommand() {
        assertEquals("http://192.168.178.42:47913/mcp", McpBridgeRules.url("192.168.178.42", McpBridgeRules.DEFAULT_PORT))
        assertEquals("http://<WLAN-IP>:47913/mcp", McpBridgeRules.url(null, 47913))
        assertEquals("http://[fe80::1]:47913/mcp", McpBridgeRules.url("fe80::1", 47913))
        assertEquals(
            "claude mcp add --transport http meshchosei-android http://192.168.178.42:47913/mcp --header \"Authorization: Bearer abc\"",
            McpBridgeRules.claudeAddCommand("http://192.168.178.42:47913/mcp", "abc")
        )
    }

    @Test fun prefersWlanOverHotspotAndNeverMobileOrLoopback() {
        val c = listOf("lo" to a("127.0.0.1"), "rmnet_data0" to a("10.84.1.7"), "swlan0" to a("192.168.43.1"), "wlan0" to a("fe80::1"), "wlan0" to a("192.168.178.42"))
        assertEquals("192.168.178.42", McpBridgeRules.pickLanAddress(c))
        assertEquals("192.168.43.1", McpBridgeRules.pickLanAddress(c.filterNot { it.second.hostAddress == "192.168.178.42" }))
        assertNull(McpBridgeRules.pickLanAddress(listOf("rmnet_data0" to a("10.84.1.7"), "lo" to a("127.0.0.1"))))
        assertNull("öffentliche Adresse ist kein LAN", McpBridgeRules.pickLanAddress(listOf("wlan0" to a("8.8.8.8"))))
    }

    @Test fun callDescription() {
        val r = McpCallRecord(0L, "get_companion_config", "192.168.1.5", McpCallRecord.Outcome.DENIED, 12)
        assertEquals("get_companion_config · 192.168.1.5 · abgelehnt · 12 ms", McpBridgeRules.describe(r))
    }
}
