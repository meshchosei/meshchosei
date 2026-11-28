package com.meshcore.desktop

import com.meshcore.desktop.transport.BleTransport
import com.meshcore.desktop.transport.TransportListener
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Nur lesend: Uhr eines echten Companions (CMD_GET_DEVICE_TIME 0x05 → 0x09) – `MESHCHOSEI_BLE_COMPANION=<MAC>`. */
class RealCompanionClockTest {
    @Test fun readClock() {
        val mac = System.getenv("MESHCHOSEI_BLE_COMPANION")
        assumeTrue(!mac.isNullOrBlank())
        val q = LinkedBlockingQueue<ByteArray>()
        val t = BleTransport(mac!!, "clock")
        t.open(object : TransportListener {
            override fun onFrame(payload: ByteArray) { q.put(payload) }
            override fun onLine(line: String) {}
            override fun onLinkLost(reason: String) {}
        })
        t.sendFrame(byteArrayOf(0x05))
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            val f = q.poll(200, TimeUnit.MILLISECONDS) ?: continue
            if (f[0] == 0x09.toByte() && f.size >= 5) {
                val secs = (0..3).fold(0L) { a, k -> a or ((f[1 + k].toLong() and 0xFF) shl (8 * k)) }
                val now = System.currentTimeMillis() / 1000
                println("CLOCK companion=$secs (${Instant.ofEpochSecond(secs)}) pc=$now (${Instant.ofEpochSecond(now)}) diff=${secs - now} s")
                break
            }
        }
        t.close()
    }
}
