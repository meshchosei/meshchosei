package com.meshcore.repeater.service

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.29: Uhr des Companions. Real gemessen am ThinkNode M1 / ZephCore 1.18.2 ohne App-Zeitabgleich:
 * CMD_GET_DEVICE_TIME → 9618 s = 1970-01-01T02:40:18Z. Logins mit so altem Zeitstempel verwirft der Repeater still.
 */
class CompanionClockTest {
    @Test fun framesMatchMeshCoreAndZephCore() {
        assertArrayEquals(byteArrayOf(0x05), CompanionProtocol.buildGetDeviceTimeFrame())
        // 2026-11-28T10:31:37Z = 1795861897 = 0x6B0A_AD89 → LE
        assertArrayEquals(byteArrayOf(0x06, 0x89.toByte(), 0xAD.toByte(), 0x0A, 0x6B), CompanionProtocol.buildSetDeviceTimeFrame(1_795_861_897L))
        assertEquals("SET_DEVICE_TIME", CompanionProtocol.commandName(0x06))
    }

    @Test fun parsesCurrentTime() {
        assertEquals(9618L, CompanionProtocol.parseCurrTime(byteArrayOf(0x09, 0x92.toByte(), 0x25, 0, 0)))
        assertNull(CompanionProtocol.parseCurrTime(byteArrayOf(0x09, 1)))
        assertNull(CompanionProtocol.parseCurrTime(byteArrayOf(0x0A, 0, 0, 0, 0)))
    }

    @Test fun syncOnlyWhenCompanionClockLags() {
        val now = 1_795_861_897L
        assertTrue("M1 auf 1970", CompanionProtocol.clockNeedsSync(9618L, now))
        assertTrue("unbekannt", CompanionProtocol.clockNeedsSync(null, now))
        assertFalse("GPS-Zeit (L1) passt", CompanionProtocol.clockNeedsSync(now - 3, now))
        assertFalse("Companion etwas vor: nicht zurückstellen (Firmware stellt nur vorwärts)", CompanionProtocol.clockNeedsSync(now + 40, now))
    }
}
