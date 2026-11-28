package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.LogEntry
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.BleConnectException
import com.meshcore.desktop.transport.BleErrors
import com.meshcore.desktop.transport.BleFailureKind
import com.meshcore.desktop.transport.PairFlow
import com.meshcore.desktop.transport.PairingAnswer
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import kotlinx.coroutines.runBlocking
import org.bluez.exceptions.BluezAuthenticationFailedException
import org.bluez.exceptions.BluezAuthenticationRejectedException
import org.bluez.exceptions.BluezConnectionAttemptFailedException
import org.bluez.exceptions.BluezFailedException
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BleConnectErrorTest {

    // ---------------------------------------------------------------- Klassifizierung

    @Test fun classifiesBluezErrors() {
        assertEquals("AuthenticationFailed", BleErrors.errorName(BluezAuthenticationFailedException("x")))
        assertEquals(BleFailureKind.AUTH, BleErrors.toException(BluezAuthenticationFailedException("x"))!!.kind)
        assertEquals(BleFailureKind.AUTH, BleErrors.toException(BluezAuthenticationRejectedException("x"))!!.kind)
        assertEquals(BleFailureKind.CONNECT, BleErrors.toException(BluezConnectionAttemptFailedException("Page Timeout"))!!.kind)
        // als generische D-Bus-Fehler (Typ bzw. Text)
        val typed = DBusExecutionException("Authentication Timeout").apply { type = "org.bluez.Error.AuthenticationTimeout" }
        assertEquals(BleFailureKind.AUTH, BleErrors.toException(typed)!!.kind)
        assertEquals(BleFailureKind.AUTH, BleErrors.toException(RuntimeException("wrap", DBusExecutionException("org.bluez.Error.AuthenticationCanceled")))!!.kind)
        assertEquals(BleErrors.MSG_CANCELED, BleErrors.toException(DBusExecutionException("org.bluez.Error.AuthenticationCanceled"))!!.message)
        // GATT-Zugriff ohne Kopplung meldet BlueZ als Failed mit Text
        assertEquals(BleFailureKind.AUTH, BleErrors.toException(BluezFailedException("Not paired: insufficient authentication"))!!.kind)
        assertEquals(BleFailureKind.CONNECT, BleErrors.toException(BluezFailedException("le-connection-abort-by-local"))!!.kind)
        assertTrue(BleErrors.isHarmless(DBusExecutionException("org.bluez.Error.AlreadyExists")))
        assertTrue(BleErrors.isNoReply(DBusExecutionException("No reply within specified time").apply { type = "org.freedesktop.DBus.Error.NoReply" }))
        assertNull(BleErrors.toException(IllegalStateException("etwas anderes")))
    }

    // ---------------------------------------------------------------- Kopplungsablauf

    private var now = 0L
    private val clock = { now }
    private val sleep: (Long) -> Unit = { now += it }

    @Test fun wrongPinAbortsImmediatelyWithoutWaiting() {
        var sleeps = 0
        val flow = PairFlow(
            pairCall = { throw BluezAuthenticationFailedException("Authentication Failed") },
            isPaired = { false }, outcome = { PairingAnswer.Secret("000000") }, promptOpen = { false },
            sleep = { sleeps++; sleep(it) }, clock = clock
        )
        try { flow.run(); fail("erwartet Abbruch") } catch (e: BleConnectException) {
            assertEquals(BleFailureKind.AUTH, e.kind)
            assertEquals(BleErrors.MSG_AUTH, e.message)
            assertEquals("AuthenticationFailed", e.bluezError)
        }
        assertEquals("kein Warten nach AuthenticationFailed", 0, sleeps)
    }

    @Test fun noReplyWhileTypingThenWrongPinFailsAfterGraceNotAfter95s() {
        var promptOpen = true
        var answer: PairingAnswer? = null
        val flow = PairFlow(
            pairCall = { throw DBusExecutionException("No reply").apply { type = "org.freedesktop.DBus.Error.NoReply" } },
            isPaired = { false }, outcome = { answer }, promptOpen = { promptOpen },
            sleep = { ms -> sleep(ms); if (now == 4_000L) { promptOpen = false; answer = PairingAnswer.Secret("111111") } }, clock = clock
        )
        try { flow.run(); fail() } catch (e: BleConnectException) { assertEquals(BleFailureKind.AUTH, e.kind) }
        assertTrue("Abbruch kurz nach der Eingabe (war $now ms)", now in 12_000L..13_000L)
    }

    @Test fun userCancelInPinDialogAbortsImmediately() {
        val flow = PairFlow(
            pairCall = { throw DBusExecutionException("No reply").apply { type = "org.freedesktop.DBus.Error.NoReply" } },
            isPaired = { false }, outcome = { PairingAnswer.Cancelled("vom Benutzer abgebrochen") }, promptOpen = { false },
            sleep = sleep, clock = clock
        )
        try { flow.run(); fail() } catch (e: BleConnectException) { assertEquals(BleErrors.MSG_CANCELED, e.message) }
        assertEquals(0L, now)
    }

    @Test fun correctPinPairs() {
        var paired = false
        PairFlow(pairCall = { paired = true }, isPaired = { paired }, outcome = { PairingAnswer.Secret("123456") }, promptOpen = { false }, sleep = sleep, clock = clock).run()
        assertTrue(paired)
    }

    @Test fun pairReturnsWithoutPromptButNotPairedDoesNotHang() {
        try {
            PairFlow(pairCall = {}, isPaired = { false }, outcome = { null }, promptOpen = { false }, sleep = sleep, clock = clock).run(); fail()
        } catch (e: BleConnectException) { assertEquals(BleFailureKind.AUTH, e.kind) }
        assertTrue(now in 5_000L..6_000L)
    }

    // ---------------------------------------------------------------- Status-Reset in der Sitzung

    /** Transport, der wie BleTransport bei falscher PIN mit AuthenticationFailed scheitert. */
    private class FailingBle : Transport {
        override val kind = TransportKind.BLE
        override val label = "MeshCore-Test (DF:79:2A:33:EB:CF)"
        var closed = false
        override fun open(listener: TransportListener) {
            throw BleErrors.toException(BluezAuthenticationFailedException("Authentication Failed"))!!
        }
        override fun sendFrame(payload: ByteArray) = fail("darf nach Fehlschlag nichts senden")
        override fun sendLine(text: String) = fail("darf nach Fehlschlag nichts senden")
        override fun close() { closed = true }
    }

    @Test fun authenticationFailedResetsStatusToDisconnectedWithClearMessage() = runBlocking {
        val t = FailingBle()
        val session = DeviceSession(InMemorySettings(), transportFactory = { _, _, _, _ -> t })
        val s = session.connect(TransportKind.BLE, "DF:79:2A:33:EB:CF", displayName = "MeshCore-Test")
        assertFalse("nicht verbunden", s.connected)
        assertFalse("kein hängendes Verbinde…", s.connecting)
        assertNull(s.transport)
        assertEquals(BleErrors.MSG_AUTH, s.lastError)
        assertEquals(s, session.state.value)
        assertTrue("Transport aufgeräumt", t.closed)
        val log = session.logs(10).last()
        assertEquals(LogEntry.Direction.SYSTEM, log.direction)
        assertTrue(log.text, log.text.contains("BlueZ: AuthenticationFailed"))
        // nächster Versuch möglich (Verbinden-Button wieder frei)
        val again = session.connect(TransportKind.BLE, "DF:79:2A:33:EB:CF")
        assertFalse(again.connecting)
    }
}
