package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.transport.SerialStreamDecoder
import com.meshcore.desktop.transport.SerialStreamDecoder.Event
import com.meshcore.desktop.ui.MenuSection
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.SessionState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SerialStreamDecoderTest {
    private fun frame(vararg payload: Int) = byteArrayOf(0x3E, payload.size.toByte(), 0) + payload.map { it.toByte() }.toByteArray()

    @Test fun splitsFramesAndTextLines() {
        val d = SerialStreamDecoder()
        val data = "get name\r\n  -> > Testberg\r\n".toByteArray() + frame(0x05, 1, 2)
        val ev = d.feed(data, nowMs = 1000)
        assertEquals(Event.Line("get name"), ev[0])
        assertEquals(Event.Line("  -> > Testberg"), ev[1])
        assertArrayEquals(byteArrayOf(5, 1, 2), (ev[2] as Event.Frame).payload)
    }

    @Test fun arrowInReplyIsNotAFrameStart() {
        // "> T" -> 0x3E 0x20 0x54 0x65: Länge 0x5420 > 1024 -> Text
        val ev = SerialStreamDecoder().feed("-> > Testberg\n".toByteArray(), nowMs = 0)
        assertEquals(listOf(Event.Line("-> > Testberg")), ev)
    }

    @Test fun waitsForIncompleteFrameThenCompletes() {
        val d = SerialStreamDecoder()
        val f = frame(0x83, 9, 9, 9)
        assertTrue(d.feed(f.copyOfRange(0, 4), nowMs = 0).isEmpty())
        val ev = d.feed(f.copyOfRange(4, f.size), nowMs = 50)
        assertEquals(1, ev.size)
        assertArrayEquals(byteArrayOf(0x83.toByte(), 9, 9, 9), (ev[0] as Event.Frame).payload)
    }

    @Test fun flushesPromptWithoutNewlineAfterIdle() {
        val d = SerialStreamDecoder()
        assertTrue(d.feed("-> OK".toByteArray(), nowMs = 0).isEmpty())
        assertTrue(d.flushIdle(nowMs = 100).isEmpty())
        assertEquals(listOf(Event.Line("-> OK")), d.flushIdle(nowMs = 1000))
    }

    @Test fun wrapFrameMatchesUsbFormat() {
        assertArrayEquals(byteArrayOf(0x3C, 2, 0, 0x16, 3), SerialStreamDecoder.wrapFrame(byteArrayOf(0x16, 3)))
    }

    @Test fun parsesNeighborsLikeMeshCore() {
        val n = DeviceSession.parseNeighbors("a1b2c3d4:42:30\n0f0e0d0c:3600:-22")
        assertEquals(2, n.size)
        assertEquals("a1b2c3d4", n[0].keyPrefix)
        assertEquals(42L, n[0].heardSecondsAgo)
        assertEquals(7.5, n[0].snr!!, 0.001)
        assertEquals(-5.5, n[1].snr!!, 0.001)
        assertTrue(DeviceSession.parseNeighbors("-none-").isEmpty())
    }

    @Test fun menuSectionsFollowConnectionState() {
        val none = SessionState()
        assertTrue(MenuSection.BASIS.isActive(none))
        assertFalse(MenuSection.COMPANION.isActive(none))
        assertFalse(MenuSection.REPEATER.isActive(none))
        val companion = SessionState(connected = true, role = DeviceRole.COMPANION)
        assertTrue(MenuSection.COMPANION.isActive(companion))
        assertFalse(MenuSection.REPEATER.isActive(companion))
        assertTrue(MenuSection.REPEATER.isActive(companion.copy(loggedIn = true)))
        val direct = SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER)
        assertFalse(MenuSection.COMPANION.isActive(direct))
        assertTrue(MenuSection.REPEATER.isActive(direct))
        // gesperrter Screen fällt auf Verbindung zurück
        assertEquals(Screen.CONNECTION, Screen.effective(Screen.CLI, companion))
        assertEquals(Screen.CLI, Screen.effective(Screen.CLI, direct))
    }
}
