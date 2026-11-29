package com.meshcore.desktop

import com.meshcore.desktop.session.FirmwareZipInspector
import com.meshcore.desktop.session.FirmwareZipInspector.HwCheck
import com.meshcore.desktop.session.FirmwareZipInspector.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Firmware-ZIP vor dem nativen USB-Flash: nur nRF52-DFU-Pakete (manifest.json + .dat + .bin), alles andere klar abgelehnt. */
class FirmwareZipInspectorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(name: String, vararg entries: Pair<String, ByteArray>): File {
        val f = File(tmp.root, name)
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return f
    }
    private fun s(t: String) = t.toByteArray()
    private fun bin(n: Int) = ByteArray(n) { 0xE9.toByte() }

    /** Genau so liefert ZephCore das OTA-/DFU-Paket (wio_tracker_l1_repeater_1.18.2-zephcore-BW1_ota.zip). */
    private val nrfManifest = """{"manifest":{"application":{"bin_file":"zephyr.bin","dat_file":"zephyr.dat",
        "init_packet_data":{"application_version":4294967295,"device_revision":65535,"device_type":82,"firmware_crc16":63693,"softdevice_req":[291]}},
        "dfu_version":0.5}}"""

    @Test fun acceptsNrf52DfuPackage() {
        val f = zip("wio_tracker_l1_repeater_1.18.2-zephcore-BW1_ota.zip",
            "manifest.json" to s(nrfManifest), "zephyr.dat" to bin(14), "zephyr.bin" to bin(4096))
        val i = FirmwareZipInspector.inspect(f)
        assertEquals(Kind.NRF52_DFU, i.kind)
        assertEquals("nRF52 USB-DFU", i.kind.label)
        assertTrue(i.problems.toString(), i.ok)
        val n = i.nrf!!
        assertEquals("application", n.image)
        assertEquals("zephyr.bin", n.binFile); assertEquals("zephyr.dat", n.datFile); assertEquals(4096L, n.binBytes)
        assertEquals(listOf(291), n.softdeviceReq); assertEquals(82, n.deviceType); assertEquals(0.5, n.dfuVersion!!, 1e-9)
        assertNull("0xFFFFFFFF = keine Version", n.versionText)
        assertEquals("1.18.2", i.firmwareVersion)
        assertEquals("wio_tracker_l1_repeater_1.18.2-zephcore-BW1", i.firmwareName)
    }

    @Test fun realZephCorePackageFromWorkspaceIfPresent() {
        val f = File(System.getProperty("user.home"), "meshcore-dev/wio_tracker_l1_repeater_1.18.2-zephcore-BW1_ota.zip")
        org.junit.Assume.assumeTrue(f.isFile)
        val i = FirmwareZipInspector.inspect(f)
        assertTrue(i.problems.toString(), i.ok)
        assertEquals(292472L, i.nrf!!.binBytes)
    }

    @Test fun manifestVersionMissingFilesAndBootloaderPackages() {
        val m = """{"manifest":{"application":{"bin_file":"app.bin","dat_file":"app.dat","init_packet_data":{"application_version":11402}}}}"""
        val ok = FirmwareZipInspector.inspect(zip("x.zip", "manifest.json" to s(m), "app.dat" to bin(14), "app.bin" to bin(100)))
        assertEquals("11402", ok.firmwareVersion); assertTrue(ok.ok)
        val missing = FirmwareZipInspector.inspect(zip("y.zip", "manifest.json" to s(m), "app.bin" to bin(100)))
        assertFalse(missing.ok)
        assertTrue(missing.problems.single().plain().contains("app.dat"))
        // Bootloader/SoftDevice-Pakete flasht die App nicht (Gefahr, das Board unbrauchbar zu machen)
        val bl = """{"manifest":{"softdevice_bootloader":{"bin_file":"sd_bl.bin","dat_file":"sd_bl.dat"}}}"""
        val b = FirmwareZipInspector.inspect(zip("bl.zip", "manifest.json" to s(bl), "sd_bl.bin" to bin(10), "sd_bl.dat" to bin(10)))
        assertEquals("softdevice_bootloader", b.nrf!!.image)
        assertFalse(b.ok)
    }

    @Test fun rejectsZipsWithoutManifestClearly() {
        val esp = FirmwareZipInspector.inspect(zip("heltec_v3_repeater-esp32s3.zip",
            "bootloader.bin" to bin(10), "partitions.bin" to bin(10), "firmware.bin" to bin(10), "flash_args" to s("0x0 bootloader.bin")))
        assertEquals(Kind.UNSUPPORTED, esp.kind)
        assertFalse(esp.ok)
        assertEquals(listOf("Nur nRF52-DFU-Pakete (mit manifest.json) und .uf2-Dateien werden direkt unterstützt."), esp.problems.map { it.plain() })
        // .dat/.bin ohne manifest.json, fremdes JSON-Manifest, Text, kaputtes ZIP
        assertEquals(Kind.UNSUPPORTED, FirmwareZipInspector.inspect(zip("a.zip", "app.dat" to bin(14), "app.bin" to bin(10))).kind)
        assertEquals(Kind.UNSUPPORTED, FirmwareZipInspector.inspect(zip("b.zip", "manifest.json" to s("""{"builds":[]}"""), "fw.bin" to bin(10))).kind)
        assertFalse(FirmwareZipInspector.inspect(zip("doc.zip", "README.txt" to s("hi"))).ok)
        val broken = File(tmp.root, "kaputt.zip").also { it.writeText("kein zip") }
        assertFalse(FirmwareZipInspector.inspect(broken).ok)
    }

    @Test fun hardwareCheck() {
        val nrf = FirmwareZipInspector.inspect(zip("n.zip", "manifest.json" to s(nrfManifest), "zephyr.dat" to bin(14), "zephyr.bin" to bin(10)))
        assertEquals(HwCheck.Match, FirmwareZipInspector.hardwareCheck(nrf, "nRF52840"))
        val m = FirmwareZipInspector.hardwareCheck(nrf, "ESP32-S3")
        assertTrue(m is HwCheck.Mismatch && m.message.plain().contains("nRF52") && m.message.plain().contains("ESP32-S3"))
        assertEquals(HwCheck.Unknown, FirmwareZipInspector.hardwareCheck(nrf, null))
        assertEquals(HwCheck.Unknown, FirmwareZipInspector.hardwareCheck(nrf, "—"))
    }
}
