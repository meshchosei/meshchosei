package com.meshcore.desktop

import com.meshcore.desktop.transport.BleLiveScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Stiller Auto-Scan beim Öffnen der Verbindungsansicht: ohne Adapter keine Meldung; manuell schon. */
class BleAutoScanTest {
    private fun scannerWithoutBluetooth() = BleLiveScanner { throw IllegalStateException("Kein Bluetooth-Adapter gefunden") }

    @Test fun silentStartFailsQuietly() {
        val s = scannerWithoutBluetooth()
        assertFalse(s.start(silent = true))
        assertNull(s.error.value)
        assertFalse(s.scanning.value)
    }

    @Test fun manualStartShowsError() {
        val s = scannerWithoutBluetooth()
        assertFalse(s.start(silent = false))
        assertEquals("Kein Bluetooth-Adapter gefunden", s.error.value)
        // ein späterer stiller Start räumt die alte Meldung weg und bleibt selbst still
        assertFalse(s.start(silent = true))
        assertNull(s.error.value)
    }
}
