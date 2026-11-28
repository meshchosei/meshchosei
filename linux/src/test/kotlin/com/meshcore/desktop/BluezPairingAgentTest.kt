package com.meshcore.desktop

import com.meshcore.desktop.transport.BluezPairingAgent
import com.meshcore.desktop.transport.PairingAgentLogic
import com.meshcore.desktop.transport.PairingAnswer
import com.meshcore.desktop.transport.PairingBroker
import com.meshcore.desktop.transport.PairingCanceled
import com.meshcore.desktop.transport.PairingKind
import com.meshcore.desktop.transport.PairingRejected
import org.bluez.exceptions.BluezCanceledException
import org.bluez.exceptions.BluezRejectedException
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.UInt16
import org.freedesktop.dbus.types.UInt32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * BlueZ ruft den Agenten auf einem D-Bus-Thread auf und wartet blockierend. Die Tests spielen das nach:
 * Aufruf im Hintergrund-Thread, „Mensch“ antwortet über den Broker wie der PIN-Dialog.
 */
class BluezPairingAgentTest {
    private val path = "/org/bluez/hci0/dev_AA_BB_CC_DD_EE_01"
    private val pool = Executors.newSingleThreadExecutor()

    private fun <T> onDbusThread(block: () -> T): Future<T> = pool.submit<T> { block() }

    /** Wartet, bis der Dialog eine Anfrage zeigt. */
    private fun awaitRequest(b: PairingBroker) = run {
        val t0 = System.currentTimeMillis()
        while (b.current.value == null) { if (System.currentTimeMillis() - t0 > 3000) fail("keine Anfrage"); Thread.sleep(5) }
        b.current.value!!
    }

    private fun logic(b: PairingBroker) = PairingAgentLogic(b) { addr -> if (addr == "AA:BB:CC:DD:EE:01") "MeshCore-Testberg" else null }

    @Test fun passkeyFlowReturnsEnteredPin() {
        val b = PairingBroker()
        val f = onDbusThread { logic(b).requestPasskey(path) }
        val req = awaitRequest(b)
        assertEquals(PairingKind.PASSKEY, req.kind)
        assertEquals("AA:BB:CC:DD:EE:01", req.deviceAddress)
        assertEquals("MeshCore-Testberg", req.deviceName)
        b.answer(req.id, PairingAnswer.Secret("012345"))
        assertEquals(12345L, f.get(2, TimeUnit.SECONDS))
        assertNull("Dialog schließt nach Antwort", b.current.value)
    }

    @Test fun dbusAdapterReturnsUInt32Passkey() {
        val b = PairingBroker()
        val agent = BluezPairingAgent(logic(b))
        val f = onDbusThread { agent.RequestPasskey(DBusPath(path)) }
        b.answer(awaitRequest(b).id, PairingAnswer.Secret("123456"))
        assertEquals(UInt32(123456), f.get(2, TimeUnit.SECONDS))
    }

    @Test fun userCancelMapsToBluezCanceled() {
        val b = PairingBroker()
        val agent = BluezPairingAgent(logic(b))
        val f = onDbusThread { runCatching { agent.RequestPasskey(DBusPath(path)) } }
        b.answer(awaitRequest(b).id, PairingAnswer.Cancelled("vom Benutzer abgebrochen"))
        val r = f.get(2, TimeUnit.SECONDS)
        assertTrue(r.exceptionOrNull().toString(), r.exceptionOrNull() is BluezCanceledException)
        assertTrue(b.lastOutcome is PairingAnswer.Cancelled)
        assertNull(b.current.value)
    }

    @Test fun invalidPasskeyMapsToBluezRejected() {
        val b = PairingBroker()
        val agent = BluezPairingAgent(logic(b))
        val f = onDbusThread { runCatching { agent.RequestPasskey(DBusPath(path)) } }
        b.answer(awaitRequest(b).id, PairingAnswer.Secret("12a4"))
        assertTrue(f.get(2, TimeUnit.SECONDS).exceptionOrNull() is BluezRejectedException)
    }

    @Test fun bluezCancelUnblocksPendingDialog() {
        val b = PairingBroker()
        val agent = BluezPairingAgent(logic(b))
        val f = onDbusThread { runCatching { agent.RequestPinCode(DBusPath(path)) } }
        assertEquals(PairingKind.PIN_CODE, awaitRequest(b).kind)
        agent.Cancel()   // BlueZ bricht ab (z. B. Node außer Reichweite)
        assertTrue(f.get(2, TimeUnit.SECONDS).exceptionOrNull() is BluezCanceledException)
        assertNull("Dialog verschwindet", b.current.value)
    }

    @Test fun timeoutCountsAsCancel() {
        val b = PairingBroker(timeoutMs = 100)
        try { logic(b).requestPasskey(path); fail("erwartet Abbruch") } catch (e: PairingCanceled) {
            assertTrue(e.message!!.contains("Zeitüberschreitung"))
        }
        assertNull(b.current.value)
    }

    @Test fun pinCodeFlowAndValidation() {
        val b = PairingBroker()
        val f = onDbusThread { logic(b).requestPinCode(path) }
        b.answer(awaitRequest(b).id, PairingAnswer.Secret("0000"))
        assertEquals("0000", f.get(2, TimeUnit.SECONDS))
        val g = onDbusThread { runCatching { logic(b).requestPinCode(path) } }
        b.answer(awaitRequest(b).id, PairingAnswer.Secret("mit leerzeichen"))
        assertTrue(g.get(2, TimeUnit.SECONDS).exceptionOrNull() is PairingRejected)
    }

    @Test fun confirmationAcceptAndReject() {
        val b = PairingBroker()
        val ok = onDbusThread { runCatching { logic(b).requestConfirmation(path, 4711) } }
        val req = awaitRequest(b)
        assertEquals(PairingKind.CONFIRM, req.kind)
        assertEquals("004711", req.code)
        b.answer(req.id, PairingAnswer.Confirmed)
        assertTrue(ok.get(2, TimeUnit.SECONDS).isSuccess)

        val agent = BluezPairingAgent(logic(b))
        val no = onDbusThread { runCatching { agent.RequestConfirmation(DBusPath(path), UInt32(4711)) } }
        b.answer(awaitRequest(b).id, PairingAnswer.Cancelled("vom Benutzer abgebrochen"))
        assertTrue("abgelehnter Zahlenvergleich = Rejected", no.get(2, TimeUnit.SECONDS).exceptionOrNull() is BluezRejectedException)
    }

    @Test fun displayPasskeyDoesNotBlockAndCanBeDismissed() {
        val b = PairingBroker()
        BluezPairingAgent(logic(b)).DisplayPasskey(DBusPath(path), UInt32(42), UInt16(0))
        val req = b.current.value!!
        assertEquals(PairingKind.DISPLAY, req.kind)
        assertEquals("000042", req.code)
        b.dismiss()
        assertNull(b.current.value)
    }

    @Test fun newRequestReplacesStaleOne() {
        val b = PairingBroker()
        val first = onDbusThread { runCatching { logic(b).requestPasskey(path) } }
        val r1 = awaitRequest(b)
        val second = Executors.newSingleThreadExecutor().submit<Long> { logic(b).requestPasskey(path) }
        val t0 = System.currentTimeMillis()
        while (b.current.value?.id == r1.id) { if (System.currentTimeMillis() - t0 > 3000) fail(); Thread.sleep(5) }
        assertTrue(first.get(2, TimeUnit.SECONDS).exceptionOrNull() is PairingCanceled)
        b.answer(b.current.value!!.id, PairingAnswer.Secret("654321"))
        assertEquals(654321L, second.get(2, TimeUnit.SECONDS))
    }

    @Test fun helperFunctions() {
        assertEquals("AA:BB:CC:DD:EE:01", PairingAgentLogic.addressFromPath(path))
        assertEquals(123456L, PairingAgentLogic.parsePasskey(" 123456 "))
        assertNull(PairingAgentLogic.parsePasskey("12345"))
        assertNull(PairingAgentLogic.parsePasskey("1234567"))
        assertEquals("000007", PairingAgentLogic.formatPasskey(7))
        assertEquals("/com/meshcore/meshchosei/agent", BluezPairingAgent(logic(PairingBroker())).objectPath)
        assertEquals("KeyboardOnly", BluezPairingAgent.CAPABILITY)
    }
}
