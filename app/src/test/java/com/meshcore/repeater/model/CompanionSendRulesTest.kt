package com.meshcore.repeater.model

import com.meshcore.repeater.service.CompanionProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionSendRulesTest {
    private fun contact(name: String, type: Int, hex: String) =
        MeshContact(pubKey = ByteArray(32), pubKeyHex = hex, keyPrefix = hex.take(12), type = type, name = name)

    private val channels = mapOf(0 to "Public", 2 to "#test")
    private val contacts = listOf(contact("Anna", 1, "aaaa11" + "0".repeat(58)), contact("Anna", 1, "aaaa22" + "0".repeat(58)),
        contact("Brocken", 2, "bbbb" + "0".repeat(60)), contact("Harz-Room", 3, "cccc" + "0".repeat(60)))

    @Test fun lengthIsLimitedByCharactersAndBytes() {
        assertNull(CompanionSendRules.textProblem("x".repeat(120), false, null))
        assertTrue(CompanionSendRules.textProblem("x".repeat(121), false, null)!!.contains("121 Zeichen"))
        // Emoji: ein Zeichen, vier Byte
        assertNull(CompanionSendRules.textProblem("😀".repeat(40), false, null))
        assertTrue(CompanionSendRules.textProblem("😀".repeat(41), false, null)!!.contains("164 Byte"))
        // Kanal: „Name: “ zählt mit (160 − 10 − 2 = 148 Byte)
        assertNull(CompanionSendRules.textProblem("ä".repeat(74), true, "0123456789"))
        assertTrue(CompanionSendRules.textProblem("ä".repeat(75), true, "0123456789")!!.contains("148 Byte"))
        assertTrue(CompanionSendRules.textProblem("  ", false, null) != null)
        assertTrue(CompanionSendRules.textProblem("a\nb", false, null) != null)
    }

    @Test fun resolvesChannelsAndContactsWithoutGuessing() {
        fun r(ch: String?, to: String?) = CompanionSendRules.resolve(ch, to, channels, contacts)
        assertEquals(CompanionSendRules.Target.Channel(2, "#test"), r("#TEST", null))
        assertEquals(CompanionSendRules.Target.Channel(0, "Public"), r("0", ""))
        listOf(r("test", null), r("7", null), r(null, null), r("#test", "Anna"), r(null, "Anna"), r(null, "Brocken"), r(null, "Niemand"))
            .forEach { assertTrue(it.toString(), it is CompanionSendRules.Target.Invalid) }
        assertEquals("aaaa22", (r(null, "aaaa22") as CompanionSendRules.Target.Direct).contact.pubKeyHex.take(6))
        assertEquals("Harz-Room", (r(null, "harz-room") as CompanionSendRules.Target.Direct).contact.name)
    }

    @Test fun framesFollowTheFirmwareLayout() {
        assertEquals(listOf(3, 0, 2, 4, 3, 2, 1, 'H'.code, 'i'.code),
            CompanionProtocol.buildChannelTextFrame(2, "Hi", 0x01020304L).map { it.toInt() })
        assertEquals(listOf(2, 0, 0, 4, 3, 2, 1, 9, 9, 9, 9, 9, 9, 'H'.code, 'i'.code),
            CompanionProtocol.buildDirectTextFrame(ByteArray(32) { 9 }, "Hi", 0x01020304L).map { it.toInt() })
    }

    @Test fun oldRepeaterRepliesAreNotRoutedDuringBacklog() {
        assertFalse(CompanionMessageRules.routeToCli(true, null, "> alt"))
        assertFalse(CompanionMessageRules.routeToCli(true, "ab", "cd|> alt"))
        assertTrue(CompanionMessageRules.routeToCli(true, "ab", "ab|> neu"))
        assertTrue(CompanionMessageRules.routeToCli(false, null, "> live"))
    }
}
