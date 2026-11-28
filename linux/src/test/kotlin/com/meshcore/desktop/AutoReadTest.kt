package com.meshcore.desktop

import com.meshcore.desktop.session.CliResult
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import com.meshcore.desktop.ReadStep
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoReadTest {
    private val none = SessionState()
    private val companion = SessionState(connected = true, transport = TransportKind.BLE, role = DeviceRole.COMPANION)
    private val direct = SessionState(connected = true, transport = TransportKind.USB_SERIAL, role = DeviceRole.DIRECT_REPEATER)

    // ---------------------------------------------------------------- Regeln

    @Test fun eventsForConnectLoginDisconnect() {
        assertEquals(listOf(AutoEvent.COMPANION_CONNECTED), AutoReadRules.events(none, companion))
        assertEquals(listOf(AutoEvent.DIRECT_REPEATER_DETECTED), AutoReadRules.events(none.copy(connected = true), direct))
        assertEquals(listOf(AutoEvent.REMOTE_LOGIN_SUCCESS), AutoReadRules.events(companion, companion.copy(loggedIn = true)))
        assertEquals(listOf(AutoEvent.DISCONNECTED), AutoReadRules.events(direct, none))
        // keine Wiederholung bei unverändertem Zustand oder bloßen Datenänderungen
        assertTrue(AutoReadRules.events(companion, companion.copy(contactsLoading = true)).isEmpty())
        assertTrue(AutoReadRules.events(direct, direct.copy(board = "RAK 4631")).isEmpty())
        assertTrue(AutoReadRules.events(companion.copy(loggedIn = true), companion.copy(loggedIn = true, firmware = "v1")).isEmpty())
    }

    @Test fun screensAndPlans() {
        assertEquals(Screen.COMPANION_INFO, AutoReadRules.screenFor(AutoEvent.COMPANION_CONNECTED))
        assertEquals(Screen.REPEATER_CONFIG, AutoReadRules.screenFor(AutoEvent.DIRECT_REPEATER_DETECTED))
        assertEquals(Screen.REPEATER_CONFIG, AutoReadRules.screenFor(AutoEvent.REMOTE_LOGIN_SUCCESS))
        val directPlan = AutoReadRules.plan(direct = true).map { it.label }
        val remotePlan = AutoReadRules.plan(direct = false).map { it.label }
        assertEquals(listOf("ver", "board", "power", "clock", "get bootloader.ver"), remotePlan.take(5))
        assertTrue("stats-* nur über USB", "stats-core" in directPlan && "stats-core" !in remotePlan)
        assertEquals("Konfiguration identisch in beiden Modi", directPlan.filter { it.startsWith("get ") && it != "get bootloader.ver" },
            remotePlan.filter { it.startsWith("get ") && it != "get bootloader.ver" })
        for (secret in DeviceSession.SECRET_KEYS) {
            assertFalse(secret, "get $secret" in directPlan || "get $secret" in remotePlan)
        }
        assertFalse("gibt es in MeshCore/ZephCore nicht", "get public.rx" in remotePlan)
    }

    /** Alle Parameter der Android-App (Backup-Variablen + Start-Scan) – auch nach dem Remote-Login. */
    @Test fun remotePlanCoversAllAndroidRepeaterKeys() {
        val keys = AutoReadRules.plan(direct = false).filterIsInstance<ReadStep.Config>().map { it.key }
        assertTrue("mehr als 18 Konfigurationskeys, war ${keys.size}", keys.size > 18)
        val androidBasicSetup = listOf("radio", "tx", "dutycycle", "public.key", "name", "owner.info", "lat", "lon", "repeat",
            "path.hash.mode", "loop.detect", "advert.interval", "flood.advert.interval", "txdelay", "direct.txdelay", "rxdelay",
            "multi.acks", "leds", "flood.max", "flood.max.unscoped", "flood.max.advert", "radio.rxgain", "radio.fem.rxgain", "rxduty")
        val backupVars = com.meshcore.repeater.service.MeshCoreBackup.VARS.map { it.key }.filter { it !in DeviceSession.SECRET_KEYS }
        for (k in androidBasicSetup + backupVars + listOf("allow.read.only", "cad", "int.thresh", "agc.reset.interval", "af", "gps")) {
            assertTrue("fehlt: $k", k in keys)
        }
        assertEquals("keine Doppelabfragen", keys.size, keys.toSet().size)
    }

    // ---------------------------------------------------------------- Ablauf mit Attrappe

    private fun setup(initial: SessionState = none, enabled: Boolean = true): Triple<TestScope, FakeBackend, AutoReadController> {
        val scope = TestScope(StandardTestDispatcher())
        val b = FakeBackend(initial)
        val c = AutoReadController(b, scope) { enabled }
        c.attach()
        scope.runCurrent()
        return Triple(scope, b, c)
    }

    @Test fun companionConnectNavigatesAndRequestsInfo() {
        val (scope, b, c) = setup()
        b.state.value = companion
        scope.runCurrent()
        assertEquals(Screen.COMPANION_INFO, c.navigation.value)
        scope.advanceUntilIdle()
        assertEquals(1, b.companionInfoRefreshes)
        assertTrue("kein Repeater-Einlesen ohne Login", b.sentCommands.isEmpty())
    }

    @Test fun directRepeaterReadsEverythingWithDiagnostics() {
        val (scope, b, c) = setup()
        b.state.value = direct
        scope.advanceUntilIdle()
        assertEquals(Screen.REPEATER_CONFIG, c.navigation.value)
        assertEquals(listOf("ver", "board", "power", "clock", "get bootloader.ver"), b.sentCommands.take(5))
        assertTrue(b.sentCommands.contains("get name"))
        val st = c.state.value
        assertFalse(st.running)
        assertEquals(st.total, st.done)
        assertEquals("OK", st.diagnostics["ver"])
        c.consumeNavigation()
        assertNull(c.navigation.value)
    }

    @Test fun remoteLoginReadsAllParameters() {
        val (scope, b, c) = setup(companion)
        b.state.value = companion.copy(loggedIn = true)
        scope.advanceUntilIdle()
        assertEquals(Screen.REPEATER_CONFIG, c.navigation.value)
        assertEquals(listOf("ver", "board", "power", "clock", "get bootloader.ver"), b.sentCommands.take(5))
        val gets = b.sentCommands.filter { it.startsWith("get ") && it != "get bootloader.ver" }
        assertTrue("nach dem Login mehr als 18 Konfigurationswerte abgefragt, waren ${gets.size}", gets.size > 18)
        for (k in listOf("loop.detect", "path.hash.mode", "cad", "radio.rxgain", "radio.fem.rxgain", "rxduty", "flood.max.unscoped",
            "int.thresh", "allow.read.only", "gps", "multi.acks", "rxdelay", "txdelay", "direct.txdelay")) assertTrue("fehlt: get $k", "get $k" in gets)
        assertTrue("clock" in b.sentCommands)
        assertFalse("stats-* gehen über LoRa nicht", b.sentCommands.any { it.startsWith("stats-") })
        assertFalse("nie Geheimnisse", b.sentCommands.any { it == "get prv.key" || it == "get guest.password" })
        assertEquals(c.state.value.total, c.state.value.done)
    }

    @Test fun cancelStopsReadingImmediately() = runTest {
        val gate = CompletableDeferred<Unit>()
        val b = object : FakeBackend(direct) {
            override suspend fun runCli(command: String, timeoutMs: Long?): CliResult { sentCommands += command; gate.await(); return CliResult(command, "OK") }
        }
        val c = AutoReadController(b, this)
        c.startRepeaterRead(direct = true)
        runCurrent()
        assertTrue(c.state.value.running)
        assertEquals("ver", c.state.value.currentLabel)
        c.cancel()
        advanceUntilIdle()
        assertFalse(c.state.value.running)
        assertTrue(c.state.value.cancelled)
        assertEquals("nach Abbruch nichts mehr gesendet", listOf("ver"), b.sentCommands)
    }

    @Test fun disconnectAbortsAndResets() {
        val (scope, b, c) = setup()
        b.state.value = direct
        scope.runCurrent()
        b.state.value = none
        scope.advanceUntilIdle()
        assertFalse(c.state.value.running)
        assertTrue(c.state.value.diagnostics.isEmpty())
    }

    @Test fun disabledDoesNothing() {
        val (scope, b, c) = setup(enabled = false)
        b.state.value = direct
        scope.advanceUntilIdle()
        assertNull(c.navigation.value)
        assertTrue(b.sentCommands.isEmpty())
    }

    @Test fun parsesCompanionBattery() {
        assertEquals(4073, DeviceSession.parseBatteryMv(byteArrayOf(0x0C, 0xE9.toByte(), 0x0F, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertNull(DeviceSession.parseBatteryMv(byteArrayOf(0x0C, 0, 0)))
        assertNull(DeviceSession.parseBatteryMv(byteArrayOf(0x0D, 1, 2)))
    }
}

class ReadProgressVisibilityTest {
    @org.junit.Test fun barOnlyWhileReading() {
        val running = AutoReadState(running = true, total = 36, done = 5)
        org.junit.Assert.assertTrue(running.showProgressBar)
        org.junit.Assert.assertNull(running.finishedNote)
        val done = AutoReadState(running = false, total = 36, done = 36, finishedAtMs = 1L)
        org.junit.Assert.assertFalse("nach Abschluss kein Balken", done.showProgressBar)
        org.junit.Assert.assertNull("Erfolg: ganz ruhig, kein Text", done.finishedNote)
        val cancelled = AutoReadState(running = false, cancelled = true, total = 36, done = 7)
        org.junit.Assert.assertFalse(cancelled.showProgressBar)
        org.junit.Assert.assertEquals(AutoReadState.FinishedNote.CANCELLED, cancelled.finishedNote)
        val partial = AutoReadState(running = false, total = 36, done = 36, failed = 3, finishedAtMs = 1L)
        org.junit.Assert.assertFalse(partial.showProgressBar)
        org.junit.Assert.assertEquals(AutoReadState.FinishedNote.SOME_FAILED, partial.finishedNote)
        org.junit.Assert.assertFalse("Ausgangszustand", AutoReadState().showProgressBar)
    }
}
