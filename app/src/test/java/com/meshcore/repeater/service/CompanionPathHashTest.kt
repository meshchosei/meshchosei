package com.meshcore.repeater.service

import com.meshcore.repeater.model.CompanionNodeInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.29: Pfad-Hash-Modus aus DEVICE_INFO (Byte 81) – real gelesen am ThinkNode M1 / ZephCore 1.18.2: Modus 1. */
class CompanionPathHashTest {
    private fun deviceInfo(size: Int, mode: Int = 0): ByteArray = ByteArray(size).also { f ->
        f[0] = 0x0D; f[1] = 14
        "ThinkNode M1".toByteArray().copyInto(f, 20)
        "1.18.2-zephcore".toByteArray().copyInto(f, 60)
        if (size >= 82) f[81] = mode.toByte()
    }

    @Test fun readsPathHashModeFromDeviceInfo() {
        val c = CompanionProtocol.parseDeviceInfo(deviceInfo(82, 1))!!
        assertEquals(1, c.pathHashMode)
        assertEquals("ThinkNode M1", c.model)
        assertNull("ältere Firmware ohne Byte 81", CompanionProtocol.parseDeviceInfo(deviceInfo(80))!!.pathHashMode)
        assertNull(CompanionNodeInfo().pathHashMode)
    }

    @Test fun setFrameMatchesMeshCoreAndZephCore() {
        assertArrayEquals(byteArrayOf(0x3D, 0, 0), CompanionProtocol.buildSetPathHashModeFrame(0))
        assertArrayEquals(byteArrayOf(0x3D, 0, 2), CompanionProtocol.buildSetPathHashModeFrame(2))
        assertEquals("SET_PATH_HASH_MODE", CompanionProtocol.commandName(0x3D))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsModeThree() { CompanionProtocol.buildSetPathHashModeFrame(3) }
}
