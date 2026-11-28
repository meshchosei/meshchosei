package com.meshcore.desktop

import com.meshcore.desktop.mcp.ConfirmationBroker
import com.meshcore.desktop.mcp.GuardDecision
import com.meshcore.desktop.mcp.Risk
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.mcp.WritePolicy
import com.meshcore.desktop.mcp.WriteRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteGuardTest {
    private val normal = WriteRequest("send_advert", "advert", Risk.NORMAL)
    private val critical = WriteRequest("reboot_device", "reboot", Risk.CRITICAL)

    private class CountingPrompt(val answer: Boolean) : com.meshcore.desktop.mcp.ConfirmationPrompt {
        var asked = 0
        override suspend fun confirm(request: WriteRequest): Boolean { asked++; return answer }
    }

    @Test fun readOnlyDeniesEverythingWithoutAsking() = runBlocking {
        val p = CountingPrompt(true)
        val g = WriteGuard({ WritePolicy.READ_ONLY }, p)
        assertTrue(g.authorize(normal) is GuardDecision.Denied)
        assertTrue(g.authorize(critical) is GuardDecision.Denied)
        assertEquals(0, p.asked)
    }

    @Test fun confirmPolicyAsksForNormalActions() = runBlocking {
        val yes = CountingPrompt(true)
        assertEquals(GuardDecision.Allowed, WriteGuard({ WritePolicy.CONFIRM }, yes).authorize(normal))
        assertEquals(1, yes.asked)
        val no = CountingPrompt(false)
        assertTrue(WriteGuard({ WritePolicy.CONFIRM }, no).authorize(normal) is GuardDecision.Denied)
    }

    @Test fun allowPolicySkipsPromptForNormalButNotForCritical() = runBlocking {
        val p = CountingPrompt(false)
        val g = WriteGuard({ WritePolicy.ALLOW }, p)
        assertEquals(GuardDecision.Allowed, g.authorize(normal))
        assertEquals(0, p.asked)
        assertTrue("kritisch braucht immer OK", g.authorize(critical) is GuardDecision.Denied)
        assertEquals(1, p.asked)
    }

    @Test fun forbiddenIsNeverExecutedEvenWhenAllowedAndApproved() = runBlocking {
        val p = CountingPrompt(true)
        val g = WriteGuard({ WritePolicy.ALLOW }, p)
        val req = WriteGuard.classifySetParam("prv.key", "00".repeat(64), remote = true)
        assertEquals(Risk.FORBIDDEN, req.risk)
        assertTrue(g.authorize(req) is GuardDecision.Denied)
        assertEquals(0, p.asked)
        assertTrue("Schlüssel darf nicht in der Anzeige stehen", "00".repeat(64) !in req.summary)
    }

    @Test fun unansweredConfirmationTimesOutAsDenied() = runBlocking {
        val never = com.meshcore.desktop.mcp.ConfirmationPrompt { delay(10_000); true }
        val g = WriteGuard({ WritePolicy.CONFIRM }, never, confirmTimeoutMs = 50)
        val d = g.authorize(normal)
        assertTrue(d is GuardDecision.Denied)
        assertTrue((d as GuardDecision.Denied).reason.contains("Zeitüberschreitung"))
    }

    @Test fun rateLimitStopsRunawayLoops() = runBlocking {
        var now = 0L
        val g = WriteGuard({ WritePolicy.ALLOW }, CountingPrompt(true), maxWritesPerMinute = 3, clock = { now })
        repeat(3) { assertEquals(GuardDecision.Allowed, g.authorize(normal)) }
        assertTrue(g.authorize(normal) is GuardDecision.Denied)
        now += 61_000
        assertEquals(GuardDecision.Allowed, g.authorize(normal))
    }

    @Test fun classifiesRadioOnRemoteAsCriticalWithLockoutWarning() {
        val r = WriteGuard.classifySetParam("radio", "869.618,62.5,8,8", remote = true)
        assertEquals(Risk.CRITICAL, r.risk)
        assertNotNull(r.warning)
        assertTrue(r.warning!!.contains("NICHT mehr erreichbar"))
        assertEquals(Risk.CRITICAL, WriteGuard.classifySetParam("tx", "22", remote = false).risk)
        assertEquals(Risk.CRITICAL, WriteGuard.classifySetParam("repeat", "off", remote = true).risk)
    }

    @Test fun classifiesHarmlessParamsAsNormal() {
        assertEquals(Risk.NORMAL, WriteGuard.classifySetParam("advert.interval", "240", true).risk)
        assertEquals(Risk.NORMAL, WriteGuard.classifySetParam("owner.info", "DL1ABC Funkturm", true).risk)
    }

    @Test fun rejectsInjectionAndInvalidKeys() {
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("name", "x\nreboot", true).risk)
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("name; reboot", "x", true).risk)
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("Name", "", true).risk)
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("password", "geheim", true).risk)
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("owner.info", "x".repeat(200), true).risk)
    }

    @Test fun brokerRoundTripAndDenyAll() = runBlocking {
        val b = ConfirmationBroker()
        val a = async { b.confirm(normal) }
        while (b.pending.value.isEmpty()) yield()
        b.answer(b.pending.value.first().id, true)
        assertTrue(a.await())
        assertTrue(b.pending.value.isEmpty())

        val c = async { b.confirm(critical) }
        while (b.pending.value.isEmpty()) yield()
        b.denyAll()
        assertEquals(false, c.await())
    }
}
