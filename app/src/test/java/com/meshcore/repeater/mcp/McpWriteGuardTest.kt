package com.meshcore.repeater.mcp

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.0: Schreibschutz der Android-Brücke – Standard nur lesen, sonst immer Bestätigung auf dem Smartphone. */
class McpWriteGuardTest {
    private val req = McpWriteRequest("set_companion_config", "Name „X“")

    @Test fun readOnlyByDefault() = runBlocking {
        var asked = false
        val g = McpWriteGuard({ false }, { asked = true; true })
        assertTrue(g.authorize(req)!!.contains("nicht freigegeben"))
        assertTrue(!asked)
    }

    @Test fun everyWriteIsConfirmedEvenWhenEnabled() = runBlocking {
        var asked = 0
        var ok = true
        val g = McpWriteGuard({ true }, { asked++; ok })
        assertNull(g.authorize(req)); assertNull(g.authorize(req))
        assertEquals(2, asked)
        ok = false
        assertTrue(g.authorize(req)!!.contains("abgelehnt"))
    }

    @Test fun unansweredPromptTimesOut() = runBlocking {
        val g = McpWriteGuard({ true }, { delay(10_000); true }, confirmTimeoutMs = 50)
        assertTrue(g.authorize(req)!!.contains("Zeitüberschreitung"))
    }

    @Test fun rateLimitStopsRunawayAgents() = runBlocking {
        var now = 0L
        val g = McpWriteGuard({ true }, { true }, maxWritesPerMinute = 3, clock = { now })
        repeat(3) { assertNull(g.authorize(req)) }
        assertNotNull(g.authorize(req))
        now = 61_000L
        assertNull(g.authorize(req))
    }

    @Test fun brokerConnectsGuardAndDialog() = runBlocking {
        val broker = McpConfirmationBroker()
        val g = McpWriteGuard({ true }, { broker.confirm(it) })
        val pending = async { g.authorize(req) }
        while (broker.pending.value.isEmpty()) delay(5)
        assertEquals("Name „X“", broker.pending.value.single().request.summary)
        broker.answer(broker.pending.value.single().id, true)
        assertNull(pending.await())
        assertTrue(broker.pending.value.isEmpty())

        val second = async { g.authorize(req) }
        while (broker.pending.value.isEmpty()) delay(5)
        broker.denyAll()
        assertNotNull(second.await())
    }
}
