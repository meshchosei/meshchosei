package com.meshcore.desktop

import com.meshcore.desktop.session.FirmwareZipInspector
import com.meshcore.desktop.session.NordicSerialDfu
import com.meshcore.desktop.session.NordicSerialDfu.Event
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Nordic Legacy Serial DFU nativ: Rahmenaufbau (wie die Nordic-Referenz) und vollständiger Ablauf gegen einen simulierten Bootloader. */
class NordicSerialDfuTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it) }

    @Test fun crc16MatchesCcittFalse() {
        assertEquals(0x29B1, NordicSerialDfu.crc16("123456789".toByteArray()))
        assertEquals(0xFFFF, NordicSerialDfu.crc16(ByteArray(0)))
    }

    @Test fun headerLikeReference() {
        // seq 1, Länge 20 (START): b0 = 1 | 2<<3 | 1<<6 | 1<<7 = 0xD1; b1 = 14 | (20&0xF)<<4 = 0x4E; b2 = 20>>4 = 1; Summe ≡ 0
        val h = NordicSerialDfu.header(1, 20)
        assertEquals("d1 4e 01 e0", hex(h))
        assertEquals(0, h.sumOf { it.toInt() and 0xFF } and 0xFF)
        // seq 7 → ack 0
        assertEquals(0x80 or 0x40 or 7, NordicSerialDfu.header(7, 0)[0].toInt() and 0xFF)
        // Länge 516 (DATA 512 + Typ): Bits über 4 Bit verteilt
        val h2 = NordicSerialDfu.header(2, 516)
        assertEquals(14 or (4 shl 4), h2[1].toInt() and 0xFF); assertEquals(0x20, h2[2].toInt() and 0xFF)
    }

    @Test fun slipRoundTripAndFrame() {
        val raw = byteArrayOf(0x01, 0xC0.toByte(), 0x02, 0xDB.toByte(), 0x03)
        val enc = NordicSerialDfu.slipEncode(raw)
        assertEquals("01 db dc 02 db dd 03", hex(enc))
        assertArrayEquals(raw, NordicSerialDfu.slipDecode(enc))
        val f = NordicSerialDfu.frame(1, NordicSerialDfu.stopPayload())
        assertEquals(0xC0, f.first().toInt() and 0xFF); assertEquals(0xC0, f.last().toInt() and 0xFF)
        assertTrue("kein C0 im Inneren", f.drop(1).dropLast(1).none { (it.toInt() and 0xFF) == 0xC0 })
        val body = NordicSerialDfu.slipDecode(f.copyOfRange(1, f.size - 1))
        val crc = NordicSerialDfu.crc16(body.copyOfRange(0, body.size - 2))
        assertEquals(crc and 0xFF, body[body.size - 2].toInt() and 0xFF); assertEquals(crc shr 8, body.last().toInt() and 0xFF)
        assertEquals("05 00 00 00", hex(body.copyOfRange(4, 8)))
    }

    /** Byte-genau gegen die Python-Referenz (nordicsemi HciPacket, adafruit-nrfutil 0.5.3) erzeugt. */
    @Test fun framesIdenticalToReferenceImplementation() {
        assertEquals("c0 d1 4e 01 e0 03 00 00 00 04 00 00 00 00 00 00 00 00 00 00 00 78 76 04 00 b1 ce c0",
            hex(NordicSerialDfu.frame(1, NordicSerialDfu.startPayload(4, 0, 0, 292472))))
        val init = ByteArray(14) { it.toByte() } + byteArrayOf(0xC0.toByte(), 0xDB.toByte())
        assertEquals("c0 da 6e 01 b7 01 00 00 00 00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d db dc db dd 00 00 59 b3 c0",
            hex(NordicSerialDfu.frame(2, NordicSerialDfu.initPayload(init))))
    }

    @Test fun payloadsAndWaitTimes() {
        assertEquals("03 00 00 00 04 00 00 00 00 00 00 00 00 00 00 00 10 27 00 00", hex(NordicSerialDfu.startPayload(4, 0, 0, 10000)))
        assertEquals("01 00 00 00 aa bb 00 00", hex(NordicSerialDfu.initPayload(byteArrayOf(0xAA.toByte(), 0xBB.toByte()))))
        assertEquals(500L, NordicSerialDfu.eraseWaitMs(4096))
        assertEquals(6458L, NordicSerialDfu.eraseWaitMs(292472))      // (71 + 1) × 89,7 ms
        assertEquals(192L, NordicSerialDfu.activateWaitMs())   // single bank: Erase + Write einer Seite
    }

    /** Simulierter Adafruit-Bootloader: prüft CRC/Header jedes Rahmens, sammelt Pakete, quittiert mit seq+1. */
    private class FakeBootloader(val ack: Boolean = true) : NordicSerialDfu.Port {
        val packets = mutableListOf<ByteArray>()
        private val rx = ByteArrayOutputStream()
        private val pending = ArrayDeque<Byte>()
        override fun write(data: ByteArray) {
            rx.write(data)
            val all = rx.toByteArray()
            val ends = all.indices.filter { (all[it].toInt() and 0xFF) == 0xC0 }
            if (ends.size < 2) return
            val body = NordicSerialDfu.slipDecode(all.copyOfRange(ends[0] + 1, ends[1]))
            rx.reset(); rx.write(all, ends[1] + 1, all.size - ends[1] - 1)
            val hdr = body.copyOfRange(0, 4)
            assertEquals("Header-Prüfsumme", 0, hdr.sumOf { it.toInt() and 0xFF } and 0xFF)
            val len = ((hdr[1].toInt() and 0xFF) shr 4) or ((hdr[2].toInt() and 0xFF) shl 4)
            assertEquals(body.size - 6, len)
            val crc = NordicSerialDfu.crc16(body.copyOfRange(0, body.size - 2))
            assertEquals(crc, (body[body.size - 2].toInt() and 0xFF) or ((body.last().toInt() and 0xFF) shl 8))
            packets += body.copyOfRange(4, body.size - 2)
            val seq = hdr[0].toInt() and 7
            if (ack) listOf(0xC0, ((seq + 1) % 8) shl 3, 0x00, 0x00, 0x00, 0xC0).forEach { pending.addLast(it.toByte()) }
        }
        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            var n = 0
            while (n < buf.size && pending.isNotEmpty()) buf[n++] = pending.removeFirst()
            if (n == 0) Thread.sleep(minOf(timeoutMs, 5).toLong())
            return n
        }
        override fun close() {}
    }

    @Test fun fullTransferAgainstSimulatedBootloader() = runBlocking {
        val app = ByteArray(512 * 9 + 100) { (it * 7 + 3).toByte() }       // 10 Datenpakete, das letzte kurz
        val dat = ByteArray(14) { it.toByte() }
        val dev = FakeBootloader()
        val waits = mutableListOf<Long>()
        val events = mutableListOf<Event>()
        NordicSerialDfu.flash(dev, NordicSerialDfu.Image(app, dat), onEvent = { events += it }, sleep = { waits += it })

        val types = dev.packets.map { it[0].toInt() }
        assertEquals(listOf(3, 1) + List(10) { 4 } + listOf(5), types)
        // START: Modus Application, nur App-Größe
        assertEquals(hex(NordicSerialDfu.startPayload(4, 0, 0, app.size.toLong())), hex(dev.packets[0]))
        // INIT: .dat + 2 Byte Füllung
        assertArrayEquals(NordicSerialDfu.initPayload(dat), dev.packets[1])
        // DATA ergibt zusammengesetzt genau die Firmware
        val joined = dev.packets.filter { it[0].toInt() == 4 }.fold(ByteArray(0)) { a, p -> a + p.copyOfRange(4, p.size) }
        assertArrayEquals(app, joined)
        // Wartezeiten: Löschen nach START, Seiten-Pausen, Aktivierung
        assertEquals(500L, waits.first())
        assertEquals(192L, waits.last())
        val prog = events.filterIsInstance<Event.Progress>()
        assertEquals(0, prog.first().percent); assertEquals(100, prog.last().percent)
    }

    @Test fun failsClearlyWithoutAcknowledgement() = runBlocking {
        try {
            NordicSerialDfu.flash(FakeBootloader(ack = false), NordicSerialDfu.Image(ByteArray(10), ByteArray(14)), sleep = {}, ackTimeoutMs = 50)
            fail("erwartet: keine Quittung")
        } catch (e: NordicSerialDfu.DfuException) {
            assertTrue(e.message!!.contains("Keine Quittung"))
            assertEquals("Keine Quittung vom Bootloader ({0}) – ist das Board im DFU-Modus?", e.txt.de)
        }
    }

    @Test fun loadsApplicationFromPackage() {
        val f = File(tmp.root, "p.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("""{"manifest":{"application":{"bin_file":"a.bin","dat_file":"a.dat"}}}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("a.bin")); z.write(ByteArray(1000) { 1 }); z.closeEntry()
            z.putNextEntry(ZipEntry("a.dat")); z.write(ByteArray(14) { 2 }); z.closeEntry()
        }
        val i = FirmwareZipInspector.inspect(f)
        val img = NordicSerialDfu.loadApplication(f, i.nrf!!)
        assertEquals(1000, img.bin.size); assertEquals(14, img.dat.size)
    }

    @Test fun bootloaderPortDetection() = runBlocking {
        var n = 0
        assertEquals("/dev/ttyACM1", NordicSerialDfu.waitForBootloaderPort("/dev/ttyACM0", setOf("/dev/ttyACM0"), {
            n++; if (n < 3) emptyList() else listOf("/dev/ttyACM1") }, waitMs = 2000, pollMs = 1, windows = false))
        var m = 0
        assertEquals("/dev/ttyACM0", NordicSerialDfu.waitForBootloaderPort("/dev/ttyACM0", setOf("/dev/ttyACM0"), {
            m++; if (m < 2) emptyList() else listOf("/dev/ttyACM0") }, waitMs = 2000, pollMs = 1, windows = false))
        // Port verschwindet nie (Board steckt schon im Bootloader) → nach noResetMs weiter statt volle Wartezeit
        val t0 = System.currentTimeMillis()
        assertEquals("/dev/ttyACM0", NordicSerialDfu.waitForBootloaderPort("/dev/ttyACM0", setOf("/dev/ttyACM0"), { listOf("/dev/ttyACM0") },
            waitMs = 10_000, pollMs = 5, noResetMs = 50, windows = false))
        assertTrue(System.currentTimeMillis() - t0 < 2000)
    }
}
