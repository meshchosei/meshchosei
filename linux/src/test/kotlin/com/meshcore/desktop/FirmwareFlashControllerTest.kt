package com.meshcore.desktop

import com.meshcore.desktop.session.CliResult
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.FirmwareFlashController
import com.meshcore.desktop.session.FirmwareFlashController.Kind
import com.meshcore.desktop.session.FirmwareZipInspector
import com.meshcore.desktop.session.NordicSerialDfu
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.session.Uf2Flasher
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Flash im App-Scope: überlebt die Ansicht, sperrt Navigation, sucht UF2-Laufwerke nie parallel. */
class FirmwareFlashControllerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() { appScope.cancel() }

    private suspend fun waitUntil(cond: () -> Boolean) = withTimeout(5000) { while (!cond()) delay(5) }
    private val drive = Uf2Flasher.Uf2Drive(File("/media/u/WIO"), "Wio", "nRF52840-WioL1-v1", null)

    @Test fun uf2FlashRunsInAppScopeEvenWhenTheViewScopeDies() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val c = FirmwareFlashController(FakeBackend(), appScope, autoMount = { emptyList() }, uf2Flash = { _, _, p -> p(Uf2Flasher.Progress.Copying(50, 100)); gate.await(); Uf2Flasher.Result.Done })
        // „Ansicht“: eigener Scope, der beim Seitenwechsel stirbt
        val viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        c.flashUf2(File("fw.uf2"), drive)
        assertTrue(c.running.value)
        assertEquals(Kind.UF2, c.state.value.running)
        viewScope.cancel()                                  // Seitenwechsel
        waitUntil { c.state.value.uf2Progress != null }
        assertTrue("läuft weiter", c.running.value)
        // Navigation während des Flashs: fest auf der Firmware-Ansicht
        assertEquals(Screen.OTA, Screen.effective(Screen.NEIGHBORS, SessionState(), flashing = c.running.value))
        gate.complete(Unit)
        waitUntil { !c.running.value }
        assertFalse(c.state.value.uf2Result!!.second)
        assertTrue(c.state.value.uf2Result!!.first.plain().startsWith("Fertig"))
        assertTrue(c.rebooting.value!!.plain().contains("neu"))
        assertNull(c.drive.value)
        assertEquals(Screen.CONNECTION, Screen.effective(Screen.NEIGHBORS, SessionState(), flashing = c.running.value))
    }

    @Test fun secondFlashIsRejectedWhileOneRuns() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val c = FirmwareFlashController(FakeBackend(), appScope, autoMount = { emptyList() }, uf2Flash = { _, _, _ -> calls.incrementAndGet(); gate.await(); Uf2Flasher.Result.Done })
        c.flashUf2(File("a.uf2"), drive); c.flashUf2(File("b.uf2"), drive)
        waitUntil { calls.get() == 1 }
        delay(50); assertEquals(1, calls.get())
        gate.complete(Unit); waitUntil { !c.running.value }
    }

    @Test fun cancelReportsAbortAndUnlocks() = runBlocking {
        val c = FirmwareFlashController(FakeBackend(), appScope, autoMount = { emptyList() }, uf2Flash = { _, _, _ -> delay(60_000); Uf2Flasher.Result.Done })
        c.flashUf2(File("a.uf2"), drive)
        waitUntil { c.running.value }
        c.cancel()
        waitUntil { !c.running.value }
        assertTrue(c.state.value.uf2Result!!.second)
    }

    @Test fun rescanNeverRunsInParallel() = runBlocking {
        val active = AtomicInteger(); val maxActive = AtomicInteger(); val scans = AtomicInteger()
        val c = FirmwareFlashController(FakeBackend(), appScope, autoMount = { emptyList() }, scanDrives = {
            val n = active.incrementAndGet(); maxActive.accumulateAndGet(n, ::maxOf); scans.incrementAndGet()
            Thread.sleep(50); active.decrementAndGet(); listOf(drive)
        })
        (1..6).map { async(Dispatchers.Default) { c.rescan() } }.awaitAll()
        assertEquals(1, maxActive.get())
        assertTrue("gleichzeitige Aufrufe teilen eine Suche", scans.get() < 6)
        assertEquals(drive, c.drive.value)
        assertFalse(c.scanning.value)
    }

    @Test fun dfuFlowTouchesOpensFlashesAndClosesThePort() = runBlocking {
        val zip = File(tmp.root, "fw.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("""{"manifest":{"application":{"bin_file":"a.bin","dat_file":"a.dat"}}}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("a.bin")); z.write(ByteArray(2000) { 1 }); z.closeEntry()
            z.putNextEntry(ZipEntry("a.dat")); z.write(ByteArray(14)); z.closeEntry()
        }
        val nrf = FirmwareZipInspector.inspect(zip).nrf!!
        val backend = FakeBackend(SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER, transport = TransportKind.USB_SERIAL, portLabel = "/dev/ttyACM0", firmware = "v1.14 MeshCore"))
        var touched: String? = null; var opened: String? = null; var closed = false; var flashedBytes = 0
        val port = object : NordicSerialDfu.Port {
            override fun write(data: ByteArray) {}
            override fun read(buf: ByteArray, timeoutMs: Int) = 0
            override fun close() { closed = true }
        }
        val c = FirmwareFlashController(backend, appScope, autoMount = { emptyList() }, listPorts = { listOf("/dev/ttyACM0") }, settleMs = 1,
            touch1200 = { p, _ -> touched = p; "/dev/ttyACM1" },
            openDfuPort = { opened = it; port },
            dfuFlash = { _, img, ev -> flashedBytes = img.bin.size; ev(NordicSerialDfu.Event.Progress(10, 10)) })
        c.flashDfu(zip, nrf, "/dev/ttyACM0")
        waitUntil { !c.running.value }
        assertEquals("MeshCore: 1200-bps-Touch", "/dev/ttyACM0", touched)
        assertEquals("/dev/ttyACM1", opened)
        assertEquals(2000, flashedBytes)
        assertTrue("Port immer geschlossen", closed)
        assertFalse("Sitzung vorher getrennt", backend.state.value.connected)
        assertEquals(100, c.state.value.percent)
        assertFalse(c.state.value.dfuResult!!.second)
        assertTrue(c.state.value.log.any { it.contains("/dev/ttyACM1") })
    }

    @Test fun dfuErrorIsTranslatableAndPortClosed() = runBlocking {
        val zip = File(tmp.root, "fw.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("""{"manifest":{"application":{"bin_file":"a.bin","dat_file":"a.dat"}}}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("a.bin")); z.write(ByteArray(10) { 1 }); z.closeEntry()
            z.putNextEntry(ZipEntry("a.dat")); z.write(ByteArray(14)); z.closeEntry()
        }
        var closed = false
        val port = object : NordicSerialDfu.Port {
            override fun write(data: ByteArray) {}
            override fun read(buf: ByteArray, timeoutMs: Int) = 0
            override fun close() { closed = true }
        }
        val c = FirmwareFlashController(FakeBackend(), appScope, autoMount = { emptyList() }, listPorts = { emptyList() }, settleMs = 1,
            touch1200 = { p, _ -> p }, openDfuPort = { port },
            dfuFlash = { _, _, _ -> throw NordicSerialDfu.DfuException("Keine Quittung vom Bootloader ({0}) – ist das Board im DFU-Modus?", "START") })
        c.flashDfu(zip, FirmwareZipInspector.inspect(zip).nrf!!, "/dev/ttyACM0")
        waitUntil { !c.running.value }
        val (msg, err) = c.state.value.dfuResult!!
        assertTrue(err); assertTrue(msg.plain().contains("Keine Quittung vom Bootloader (START)"))
        assertTrue(closed)
        assertNull(c.rebooting.value)
    }

    @Test fun startUf2BootloaderWaitsForDriveAndReportsRejection() = runBlocking {
        val rejecting = object : FakeBackend() {
            override suspend fun runCli(command: String, timeoutMs: Long?) = CliResult(command, "Unknown command")
        }
        val c = FirmwareFlashController(rejecting, appScope, autoMount = { emptyList() }, scanDrives = { emptyList() })
        c.startUf2Bootloader()
        waitUntil { !c.state.value.waitingForDrive && c.state.value.uf2Result != null }
        assertTrue(c.state.value.uf2Result!!.first.plain().contains("Doppel-Reset"))
        // MeshCore/ZephCore „OK - rebooting to UF2 DFU“ → Laufwerk erscheint
        val ok = object : FakeBackend() {
            override suspend fun runCli(command: String, timeoutMs: Long?) = CliResult(command, "OK - rebooting to UF2 DFU")
        }
        var n = 0
        val c2 = FirmwareFlashController(ok, appScope, autoMount = { emptyList() }, scanDrives = { if (++n < 2) emptyList() else listOf(drive) })
        c2.startUf2Bootloader()
        waitUntil { !c2.state.value.waitingForDrive && c2.drive.value != null }
        assertEquals(drive, c2.drive.value)
        assertNull(c2.state.value.uf2Result)
    }

    @Test fun rescanMountsAnUnmountedBootloaderDriveItself() = runBlocking {
        var mounted = false
        val calls = AtomicInteger()
        val c = FirmwareFlashController(FakeBackend(), appScope,
            scanDrives = { if (mounted) listOf(drive) else emptyList() },
            autoMount = { calls.incrementAndGet(); mounted = true; listOf(drive.root) })
        assertEquals(drive, c.rescan())
        assertEquals(1, calls.get())
        assertEquals(drive.root.path, c.autoMounted.value)
        // schon eingehängt → kein weiterer Einhängeversuch
        c.rescan(); assertEquals(1, calls.get())
    }
}
