package com.meshcore.desktop

import com.meshcore.desktop.transport.BleLiveScanner
import com.meshcore.desktop.transport.BleScanModel
import com.meshcore.desktop.transport.BleTransport
import org.freedesktop.dbus.types.UInt16
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Live-Suche: Geräte erscheinen und ändern sich sofort mit jedem BlueZ-Signal – nicht erst am Scan-Ende. */
class BleScanModelTest {
    private var now = 1_000L
    private val m = BleScanModel { now }
    private val p1 = "/org/bluez/hci0/dev_C4_DE_E2_11_22_33"
    private val p2 = "/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF"

    @Test fun deviceAppearsImmediatelyOnInterfacesAdded() {
        assertTrue(m.snapshot().isEmpty())
        m.onInterfacesAdded(p1, mapOf(BleScanModel.DEVICE_IFACE to mapOf("Address" to "C4:DE:E2:11:22:33", "Name" to "MeshCore-Funkturm", "RSSI" to (-71).toShort())))
        val d = m.snapshot().single()
        assertEquals("C4:DE:E2:11:22:33", d.address)
        assertEquals("MeshCore-Funkturm", d.name)
        assertEquals(-71, d.rssi)
        assertTrue(d.meshNode)
    }

    @Test fun rssiAndNameUpdateLiveViaPropertiesChanged() {
        m.onInterfacesAdded(p1, mapOf(BleScanModel.DEVICE_IFACE to mapOf("RSSI" to (-90).toShort(), "UUIDs" to arrayOf(BleTransport.NUS_SERVICE.uppercase()))))
        assertNull("noch ohne Namen", m.snapshot().single().name)
        assertTrue("über NUS-UUID als MeshCore erkannt", m.snapshot().single().meshNode)
        now = 2_000
        m.onPropertiesChanged(p1, BleScanModel.DEVICE_IFACE, mapOf("RSSI" to (-58).toShort()))
        assertEquals(-58, m.snapshot().single().rssi)
        assertEquals(2_000, m.snapshot().single().lastSeenMs)
        m.onPropertiesChanged(p1, BleScanModel.DEVICE_IFACE, mapOf("Name" to "Wio-L1"))
        assertEquals("Wio-L1", m.snapshot().single().name)
        assertEquals(-58, m.snapshot().single().rssi)
    }

    @Test fun sortsMeshFirstThenBySignalAndFiltersNonMesh() {
        m.onInterfacesAdded(p1, mapOf(BleScanModel.DEVICE_IFACE to mapOf("Name" to "MeshCore-A", "RSSI" to (-85).toShort())))
        m.onInterfacesAdded(p2, mapOf(BleScanModel.DEVICE_IFACE to mapOf("Name" to "Kopfhörer", "RSSI" to (-40).toShort())))
        assertEquals(listOf("MeshCore-A"), m.snapshot().map { it.name })
        assertEquals(listOf("MeshCore-A", "Kopfhörer"), m.snapshot(allDevices = true).map { it.name })
        m.onPropertiesChanged(p2, BleScanModel.DEVICE_IFACE, mapOf("UUIDs" to listOf(BleTransport.NUS_SERVICE)))
        assertEquals("stärkeres Signal zuerst", listOf("Kopfhörer", "MeshCore-A"), m.snapshot().map { it.name })
    }

    @Test fun seedKeepsKnownDevicesButIgnoresIrrelevantSignals() {
        m.seed(p1, mapOf("Name" to "MeshCore-Alt", "Alias" to "MeshCore-Alt"))
        assertNull(m.snapshot().single().rssi)
        m.onPropertiesChanged(p1, "org.bluez.Battery1", mapOf("Percentage" to 50))
        m.onPropertiesChanged(p1, BleScanModel.DEVICE_IFACE, mapOf("Connected" to false))
        assertEquals(1_000, m.snapshot().single().lastSeenMs)
        m.onPropertiesChanged("/org/bluez/hci0/dev_C4_DE_E2_11_22_33/service0010", BleScanModel.DEVICE_IFACE, mapOf("RSSI" to (-1).toShort()))
        assertNull("Dienst-Unterpfade sind keine Geräte", m.snapshot().single().rssi)
        // Alias, der nur die Adresse ist, ersetzt keinen Namen
        m.onInterfacesAdded(p2, mapOf(BleScanModel.DEVICE_IFACE to mapOf("Alias" to "AA-BB-CC-DD-EE-FF", "UUIDs" to arrayOf(BleTransport.NUS_SERVICE))))
        assertNull(m.snapshot().first { it.address == "AA:BB:CC:DD:EE:FF" }.name)
        m.clear(); assertTrue(m.snapshot(true).isEmpty())
    }

    @Test fun unwrapsDbusVariants() {
        assertEquals(mapOf("RSSI" to (-60).toShort(), "Name" to "MeshCore-X"),
            BleScanModel.unwrapMap(mapOf("RSSI" to Variant((-60).toShort()), "Name" to Variant(Variant("MeshCore-X")))))
        assertEquals(setOf("abc"), BleScanModel.toUuids(arrayOf("ABC")))
        assertNull(BleScanModel.toUuids(UInt16(1)))
        assertFalse(BleScanModel.isDevicePath("/org/bluez/hci0"))
    }

    /** Echtes BlueZ: `MESHCHOSEI_BLUEZ_IT=1` – startet 6 s Live-Suche und gibt die Treffer aus. */
    @Test fun realLiveScan() {
        assumeTrue(System.getenv("MESHCHOSEI_BLUEZ_IT") == "1")
        val s = BleTransport.liveScan
        val seen = mutableListOf<Int>()
        s.start(maxDurationMs = 8_000)
        assertNull(s.error.value)
        assertTrue(s.scanning.value)
        repeat(6) { Thread.sleep(1000); seen += s.model.devices.value.size }
        s.stop()
        assertFalse(s.scanning.value)
        println("BLE-Live (Geräte je Sekunde): $seen")
        println("BLE-Live Treffer: " + s.model.snapshot(true).joinToString { "${it.name}/${it.address}/${it.rssi}${if (it.meshNode) "/MESH" else ""}" })
        @Suppress("UNUSED_VARIABLE") val unused: BleLiveScanner = s
    }
}
