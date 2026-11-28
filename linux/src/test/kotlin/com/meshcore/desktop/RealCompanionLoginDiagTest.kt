package com.meshcore.desktop

import com.meshcore.desktop.transport.BleTransport
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.service.RepeaterProtocol
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Nur lesend: Login-relevante Einstellungen eines echten Companions (`MESHCHOSEI_BLE_COMPANION=<MAC>`):
 * Funkparameter, Offgrid, path_hash_mode, Standard-Region und gespeicherte Pfade der Repeater-Kontakte.
 */
class RealCompanionLoginDiagTest {
    @Test fun diagnose() {
        val mac = System.getenv("MESHCHOSEI_BLE_COMPANION")
        assumeTrue(!mac.isNullOrBlank())
        val q = LinkedBlockingQueue<ByteArray>()
        val t = BleTransport(mac!!, "diag")
        t.open(object : TransportListener {
            override fun onFrame(payload: ByteArray) { q.put(payload) }
            override fun onLine(line: String) {}
            override fun onLinkLost(reason: String) { println("DIAG lost $reason") }
        })
        fun next(code: Int, ms: Long = 6000): ByteArray? {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { val f = q.poll(200, TimeUnit.MILLISECONDS) ?: continue; if ((f[0].toInt() and 0xFF) == code) return f }
            return null
        }
        fun le32(b: ByteArray, o: Int) = (0..3).fold(0L) { a, k -> a or ((b[o + k].toLong() and 0xFF) shl (8 * k)) }
        fun cstr(b: ByteArray, o: Int, n: Int): String { var z = o; val e = minOf(b.size, o + n); while (z < e && b[z] != 0.toByte()) z++; return String(b, o, z - o) }

        t.sendFrame(RepeaterProtocol.buildDeviceQueryFrame())
        next(0x0D)?.let { d -> println("DIAG DEVICE_INFO size=${d.size} fwcode=${d[1]} model=${cstr(d, 20, 40)} ver=${cstr(d, 60, 20)} offgrid=${d.getOrNull(80)} path_hash_mode=${d.getOrNull(81)}") }
        t.sendFrame(RepeaterProtocol.buildAppStartFrame())
        next(0x05)?.let { s -> println("DIAG SELF_INFO name=${cstr(s, 58, 32)} tx=${s[2]} freq=${le32(s, 48) / 1000.0} bw=${le32(s, 52) / 1000.0} sf=${s[56]} cr=${s[57]}") }
        t.sendFrame(byteArrayOf(0x40))
        val sc = q.poll(4, TimeUnit.SECONDS)
        println("DIAG DEFAULT_FLOOD_SCOPE resp=" + (sc?.let { "0x%02x size=%d name='%s'".format(it[0], it.size, if (it.size > 1) cstr(it, 1, 31) else "") } ?: "keine"))
        q.clear()
        t.sendFrame(RepeaterProtocol.buildGetContactsFrame())
        val rep = mutableListOf<String>()
        val end = System.currentTimeMillis() + 20000
        while (System.currentTimeMillis() < end) {
            val f = q.poll(500, TimeUnit.MILLISECONDS) ?: continue
            if (f[0] == 0x04.toByte()) break
            if (f[0] != 0x03.toByte() || f.size < 100) continue
            if ((f[33].toInt() and 0x0F) != 2) continue
            val pl = f[35].toInt() and 0xFF
            val path = if (pl == 0xFF) "UNBEKANNT(flood)" else "hops=${pl and 63} hash=${(pl shr 6) + 1}B"
            rep += "${cstr(f, 100, 32)} ${"%02x%02x%02x".format(f[1], f[2], f[3])} $path"
        }
        println("DIAG Repeater-Kontakte: ${rep.size}, davon Pfad unbekannt: ${rep.count { "UNBEKANNT" in it }}")
        rep.take(60).forEach { println("DIAG  $it") }
        t.close()
        Locale.ROOT
    }
}
