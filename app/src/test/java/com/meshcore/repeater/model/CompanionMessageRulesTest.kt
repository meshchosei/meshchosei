package com.meshcore.repeater.model

import com.meshcore.repeater.service.CompanionProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.0: Nachrichtenverlauf der Node-Konfiguration (CMD_SYNC_NEXT_MESSAGE 0x07/0x08/0x10/0x11). */
class CompanionMessageRulesTest {
    private fun channelFrame(v3: Boolean, idx: Int, text: String): ByteArray {
        val head = if (v3) byteArrayOf(CompanionProtocol.RESP_CHANNEL_MSG_V3, 26, 0, 0) else byteArrayOf(CompanionProtocol.RESP_CHANNEL_MSG)
        return head + byteArrayOf(idx.toByte(), 2, 0, 0x10, 0x20, 0x30, 0x40) + text.toByteArray()
    }

    private fun directFrame(txtType: Int, text: String): ByteArray =
        byteArrayOf(CompanionProtocol.RESP_CONTACT_MSG_V3, 24, 0, 0, 1, 2, 3, 4, 5, 6, 0xFF.toByte(), txtType.toByte(), 0, 0, 0, 0) + text.toByteArray()

    @Test fun channelMessagesOfBothVersionsAreStored() {
        val m2 = CompanionProtocol.parseCompanionMessage(channelFrame(false, 0, "Anna: Hallo"))!!
        val m3 = CompanionProtocol.parseCompanionMessage(channelFrame(true, 1, "Bob: Moin"))!!
        var l = CompanionMessageRules.append(emptyList(), m2)
        l = CompanionMessageRules.append(l, m3)
        assertEquals(2, l.size)
        assertEquals("Anna", l[0].sender); assertEquals("Hallo", l[0].body); assertEquals(2, l[0].hops)
        assertEquals(6.5, l[1].snr!!, 1e-9)
        assertEquals("#1 Harz · Bob", CompanionMessageRules.header(l[1], mapOf(1 to "Harz")) { null })
    }

    @Test fun cliRepliesFromRepeatersAreNotStored() {
        val cli = CompanionProtocol.parseCompanionMessage(directFrame(CompanionProtocol.TXT_TYPE_CLI_DATA, "-> 869.618,62.5,8,8"))!!
        assertFalse(CompanionMessageRules.shouldStore(cli))
        assertTrue(CompanionMessageRules.append(emptyList(), cli).isEmpty())
        val text = CompanionProtocol.parseCompanionMessage(directFrame(CompanionProtocol.TXT_TYPE_PLAIN, "Hi"))!!
        assertEquals(1, CompanionMessageRules.append(emptyList(), text).size)
        assertEquals("Direkt · Anna (010203040506)", CompanionMessageRules.header(text, emptyMap()) { "Anna" })
        assertEquals("direkt · SNR +6.0 dB", CompanionMessageRules.routeText(text))
    }

    @Test fun historyIsCapped() {
        val m = CompanionMessage(channel = true, channelIdx = 0, text = "x")
        var l = emptyList<CompanionMessage>()
        repeat(5) { l = CompanionMessageRules.append(l, m.copy(text = "$it"), max = 3) }
        assertEquals(listOf("2", "3", "4"), l.map { it.text })
    }

    @Test fun filterByKindAndChannel() {
        val l = listOf(CompanionMessage(channel = true, channelIdx = 0, text = "a"), CompanionMessage(channel = true, channelIdx = 1, text = "b"), CompanionMessage(channel = false, text = "c"))
        assertEquals(3, CompanionMessageRules.filter(l, CompanionMessageRules.Filter.ALL).size)
        assertEquals(listOf("c"), CompanionMessageRules.filter(l, CompanionMessageRules.Filter.DIRECT).map { it.text })
        assertEquals(listOf("b"), CompanionMessageRules.filter(l, CompanionMessageRules.Filter.CHANNEL, channelIdx = 1).map { it.text })
    }
}
