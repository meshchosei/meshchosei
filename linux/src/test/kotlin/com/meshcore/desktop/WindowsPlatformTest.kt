package com.meshcore.desktop

import com.meshcore.desktop.session.NordicSerialDfu
import com.meshcore.desktop.session.Uf2Flasher
import com.meshcore.desktop.transport.Ble
import com.meshcore.desktop.transport.BluezBleBackend
import com.meshcore.desktop.transport.SerialTransport
import com.meshcore.desktop.transport.SerialTransport.Companion.RawPort
import com.meshcore.desktop.transport.TransportListener
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Windows-Debug-Testversion: Plattformweiche, COM-Ports, UF2-Laufwerksbuchstaben, BLE-Fallback (läuft auf jedem OS). */
class WindowsPlatformTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun osDetection() {
        assertTrue(Platform.isWindows("Windows 11"))
        assertTrue(Platform.isWindows("Windows Server 2022"))
        assertFalse(Platform.isWindows("Linux"))
        assertFalse(Platform.isWindows(null))
        assertEquals(System.getProperty("os.name").lowercase().contains("win"), Platform.windows)
    }

    @Test fun windowTitleCarriesDebugNoteOnlyOnWindows() {
        assertEquals("meshchōsei 2.0 – Windows Debug-Testversion", Platform.windowTitle("2.0", windows = true))
        assertEquals("meshchōsei 2.0", Platform.windowTitle("2.0", windows = false))
    }

    @Test fun windowsComPortsWithUsbDescriptions() {
        val raw = listOf(
            RawPort("\\\\.\\COM10", "COM10", "USB Serial Device", "USB Serial Device (COM10)", 0x239a, 0x8029),
            RawPort("\\\\.\\COM3", "COM3", "Silicon Labs CP210x USB to UART Bridge", "Silicon Labs CP210x USB to UART Bridge (COM3)", 0x10c4, 0xea60),
            RawPort("\\\\.\\COM1", "COM1", "Kommunikationsanschluss", "Kommunikationsanschluss (COM1)"),
            RawPort("/dev/ttyS0", "ttyS0"),   // auf Windows nie relevant
        )
        val l = SerialTransport.toPortInfos(raw, windows = true)
        assertEquals(listOf("COM1", "COM3", "COM10"), l.map { it.id })   // numerisch sortiert, ohne \\.\
        val cp = l.first { it.id == "COM3" }
        assertEquals("COM3", cp.label)
        assertEquals("Silicon Labs CP210x USB to UART Bridge · Silicon Labs CP210x USB to UART Bridge (COM3)", cp.description)
        assertEquals(0x10c4, cp.vendorId)
        assertNull(l.first { it.id == "COM1" }.vendorId)
    }

    @Test fun linuxPortsUnchanged() {
        val raw = listOf(RawPort("/dev/ttyUSB0", "ttyUSB0", "CP2102"), RawPort("/dev/ttyACM0", "ttyACM0", "nRF52"), RawPort("/dev/ttyS0", "ttyS0"), RawPort("COM3", "COM3"))
        assertEquals(listOf("/dev/ttyACM0", "/dev/ttyUSB0"), SerialTransport.toPortInfos(raw, windows = false).map { it.id })
    }

    @Test fun portValidationAndHintsPerPlatform() {
        assertTrue(SerialTransport.isValidPortId("COM7", windows = true))
        assertFalse(SerialTransport.isValidPortId("/dev/ttyACM0", windows = true))
        assertTrue(SerialTransport.isValidPortId("/dev/ttyACM0", windows = false))
        assertFalse(SerialTransport.isValidPortId("COM7", windows = false))
        assertFalse(SerialTransport.permissionHint(windows = true).contains("dialout"))
        assertTrue(SerialTransport.permissionHint(windows = false).contains("dialout"))
        assertFalse(SerialTransport.noPortsText(windows = true).contains("/dev/"))
        assertTrue(SerialTransport.openHint(5, windows = true).contains("anderen Programm"))
        assertEquals("", SerialTransport.openHint(13, windows = true))
        assertTrue(SerialTransport.openHint(13, windows = false).contains("dialout"))
    }

    @Test fun dfuFindsNewComPortAfterTouch() = runBlocking {
        assertTrue(NordicSerialDfu.isBootloaderCandidate("COM9", windows = true))
        assertFalse(NordicSerialDfu.isBootloaderCandidate("/dev/ttyACM1", windows = true))
        var calls = 0
        val port = NordicSerialDfu.waitForBootloaderPort("COM5", setOf("COM1", "COM5"),
            { calls++; if (calls < 2) listOf("COM1") else listOf("COM1", "COM6") }, waitMs = 2_000, pollMs = 10, windows = true)
        assertEquals("COM6", port)
    }

    @Test fun uf2DriveLettersDtoZOnly() {
        val roots = listOf("A:\\", "C:\\", "D:\\", "E:\\", "Z:\\", "/").map(::File)
        assertEquals(listOf("D:\\", "E:\\", "Z:\\"), Uf2Flasher.windowsDriveRoots(roots).map { it.path })
    }

    @Test fun uf2ScanWindowsProbesInfoFile() {
        // Echte Laufwerksbuchstaben gibt es im Test nicht: scanWindows prüft nur Buchstaben-Wurzeln, probe() die Datei.
        val d = tmp.newFolder("NRF52BOOT")
        File(d, "INFO_UF2.TXT").writeText("UF2 Bootloader 0.9.2\nModel: Seeed XIAO nRF52840\nBoard-ID: nRF52840-XIAO\n")
        assertEquals("Seeed XIAO nRF52840", Uf2Flasher.probe(d)?.model)
        assertEquals(emptyList<Uf2Flasher.Uf2Drive>(), Uf2Flasher.scanWindows(listOf(d)))   // kein Laufwerksbuchstabe
        assertEquals("E:\\", Uf2Flasher.Uf2Drive(File("E:\\"), null, null, null).label)
    }

    @Test fun windowsNeverAutoMounts() {
        assertEquals(emptyList<File>(), Uf2Flasher.autoMountSystem(mutableSetOf(), windows = true))
    }

    @Test fun windowsBleFallbackPointsToUsb() {
        val b = Ble.forPlatform(windows = true)
        assertFalse(b.isAvailable())
        assertTrue(b.unsupportedReason!!.contains("USB"))
        assertEquals(emptyList<Any>(), b.scan(100))
        assertFalse(b.liveScan.start(silent = true))
        assertNull(b.liveScan.error.value)                  // stiller Auto-Scan: keine Meldung
        assertFalse(b.liveScan.start(silent = false))
        assertEquals(b.unsupportedReason, b.liveScan.error.value)
        val t = b.createTransport("AA:BB:CC:DD:EE:FF", "Test")
        try {
            t.open(object : TransportListener {
                override fun onFrame(payload: ByteArray) {}
                override fun onLine(line: String) {}
                override fun onLinkLost(reason: String) {}
            })
            fail("BLE darf unter Windows nicht öffnen")
        } catch (e: IOException) { assertTrue(e.message!!.contains("USB")) }
        assertTrue(Ble.forPlatform(windows = false) === BluezBleBackend)
    }
}
