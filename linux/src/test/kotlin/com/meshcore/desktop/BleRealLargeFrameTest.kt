package com.meshcore.desktop

import com.meshcore.desktop.transport.BleTransport
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.service.RepeaterProtocol
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Echter BLE-Companion, nur lesend: `MESHCHOSEI_BLE_COMPANION=<MAC>`. Prüft die ausgehandelte MTU und ob Frames
 * > 20 Byte (33 und 48 Byte = Größe eines CMD_SEND_LOGIN) in EINEM Write ankommen und beantwortet werden.
 */
class BleRealLargeFrameTest {
    @Test fun largeFramesInSingleWrite() {
        val mac = System.getenv("MESHCHOSEI_BLE_COMPANION")
        assumeTrue(!mac.isNullOrBlank())
        val frames = LinkedBlockingQueue<ByteArray>()
        val t = BleTransport(mac!!, "test")
        t.open(object : TransportListener {
            override fun onFrame(payload: ByteArray) { frames.put(payload) }
            override fun onLine(line: String) {}
            override fun onLinkLost(reason: String) { println("REAL-MTU lost: $reason") }
        })
        println("REAL-MTU ${t.info}")
        fun waitFor(code: Int, ms: Long = 5000): ByteArray? {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { val f = frames.poll(200, TimeUnit.MILLISECONDS) ?: continue; if ((f[0].toInt() and 0xFF) == code) return f }
            return null
        }
        t.sendFrame(RepeaterProtocol.buildAppStartFrame())
        println("REAL-MTU SELF_INFO: ${waitFor(0x05)?.size} B")
        t.sendFrame(RepeaterProtocol.buildGetContactsFrame())
        val contact = waitFor(0x03, 15000)
        println("REAL-MTU erster Kontakt: ${contact?.size} B (Notification > 20 B: ${contact != null && contact.size > 20})")
        if (contact != null) {
            val key = contact.copyOfRange(1, 33)
            while (waitFor(0x04, 20000) == null && frames.isNotEmpty()) {}   // Kontaktliste zu Ende abwarten
            frames.clear()
            for (size in listOf(33, 48)) {
                val f = ByteArray(size); f[0] = 0x1E; key.copyInto(f, 1)
                t.sendFrame(f)
                val r = waitFor(0x03)
                println("REAL-MTU Write $size B in einem Stück → Antwort: ${r?.let { "${it.size} B, Key passt=${it.copyOfRange(1, 33).contentEquals(key)}" } ?: "KEINE"}")
                frames.clear()
            }
        }
        println("REAL-MTU ${t.info}")
        t.close()
    }
}
