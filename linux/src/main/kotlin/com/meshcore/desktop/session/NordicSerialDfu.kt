package com.meshcore.desktop.session

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * Nordic **Legacy Serial DFU** (HCI/SLIP) nativ in Kotlin – das Protokoll, das der Adafruit-nRF52-Bootloader über USB-CDC
 * spricht (wie `adafruit-nrfutil dfu serial --singlebank`, nordicsemi/dfu/dfu_transport_serial.py 0.5.3), ohne externe Programme.
 *
 * Ablauf je Image: START (Modus + Größen) → Löschzeit abwarten → INIT (.dat) → DATA in 512-Byte-Stücken (nach jeder
 * 4-KiB-Seite kurze Schreibpause) → STOP → Aktivierungszeit abwarten. Jedes Paket wird vom Bootloader mit einem
 * 4-Byte-SLIP-Header quittiert.
 */
object NordicSerialDfu {

    // ------------------------------------------------------------------ Protokoll-Konstanten (dfu_transport_serial.py)

    const val DFU_INIT_PACKET = 1
    const val DFU_START_PACKET = 3
    const val DFU_DATA_PACKET = 4
    const val DFU_STOP_DATA_PACKET = 5
    /** Nur Anwendungs-Images (Bootloader/SoftDevice flasht meshchōsei bewusst nicht, siehe [FirmwareZipInspector]). */
    const val MODE_APPLICATION = 4

    private const val DATA_INTEGRITY_CHECK_PRESENT = 1
    private const val RELIABLE_PACKET = 1
    private const val HCI_PACKET_TYPE = 14

    const val PACKET_MAX = 512
    const val FLASH_PAGE_SIZE = 4096
    const val FLASH_PAGE_ERASE_MS = 89.7
    const val FLASH_PAGE_WRITE_MS = (FLASH_PAGE_SIZE / 4) * 0.1      // 102,4 ms
    const val ACK_TIMEOUT_MS = 1000L
    const val SLIP_END = 0xC0
    const val SLIP_ESC = 0xDB

    // ------------------------------------------------------------------ Bausteine (rein, unit-getestet)

    /** CRC-16/CCITT (Start 0xFFFF) wie `crc16.calc_crc16`. */
    fun crc16(data: ByteArray, start: Int = 0xFFFF): Int {
        var crc = start
        for (b in data) {
            crc = ((crc ushr 8) and 0x00FF) or ((crc shl 8) and 0xFF00)
            crc = crc xor (b.toInt() and 0xFF)
            crc = crc xor ((crc and 0x00FF) ushr 4)
            crc = crc xor ((crc shl 12) and 0xFFFF)
            crc = crc xor (((crc and 0x00FF) shl 5) and 0xFFFF)
        }
        return crc and 0xFFFF
    }

    /** 4-Byte-SLIP-Header: seq, ack=seq+1, Integritätsprüfung, zuverlässig, Typ 14, Länge, Prüfsumme. */
    fun header(seq: Int, length: Int): ByteArray {
        val b0 = seq or (((seq + 1) % 8) shl 3) or (DATA_INTEGRITY_CHECK_PRESENT shl 6) or (RELIABLE_PACKET shl 7)
        val b1 = HCI_PACKET_TYPE or ((length and 0x000F) shl 4)
        val b2 = (length and 0x0FF0) shr 4
        val b3 = (-(b0 + b1 + b2)) and 0xFF
        return byteArrayOf(b0.toByte(), b1.toByte(), b2.toByte(), b3.toByte())
    }

    fun slipEncode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 8)
        for (b in data) when (b.toInt() and 0xFF) {
            SLIP_END -> { out.write(SLIP_ESC); out.write(0xDC) }
            SLIP_ESC -> { out.write(SLIP_ESC); out.write(0xDD) }
            else -> out.write(b.toInt() and 0xFF)
        }
        return out.toByteArray()
    }

    fun slipDecode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var i = 0
        while (i < data.size) {
            val c = data[i].toInt() and 0xFF
            if (c == SLIP_ESC) {
                val n = data.getOrNull(i + 1)?.toInt()?.and(0xFF) ?: throw DfuException("SLIP: 0xDB am Ende")
                out.write(when (n) { 0xDC -> SLIP_END; 0xDD -> SLIP_ESC; else -> throw DfuException("SLIP: 0xDB ohne 0xDC/0xDD") })
                i += 2
            } else { out.write(c); i++ }
        }
        return out.toByteArray()
    }

    /** Vollständiger HCI-Rahmen: `C0 · SLIP(header + payload + crc16 LE) · C0`. */
    fun frame(seq: Int, payload: ByteArray): ByteArray {
        val body = header(seq, payload.size) + payload
        val crc = crc16(body)
        val enc = slipEncode(body + byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte()))
        return byteArrayOf(SLIP_END.toByte()) + enc + byteArrayOf(SLIP_END.toByte())
    }

    fun le32(v: Long): ByteArray = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    fun startPayload(mode: Int, sdSize: Long, blSize: Long, appSize: Long) =
        le32(DFU_START_PACKET.toLong()) + le32(mode.toLong()) + le32(sdSize) + le32(blSize) + le32(appSize)
    fun initPayload(dat: ByteArray) = le32(DFU_INIT_PACKET.toLong()) + dat + byteArrayOf(0, 0)
    fun dataPayload(chunk: ByteArray) = le32(DFU_DATA_PACKET.toLong()) + chunk
    fun stopPayload() = le32(DFU_STOP_DATA_PACKET.toLong())

    fun eraseWaitMs(totalSize: Long): Long = maxOf(500.0, ((totalSize / FLASH_PAGE_SIZE) + 1) * FLASH_PAGE_ERASE_MS).toLong()
    /** Single-Bank-Anwendung (wie `--singlebank`): eine Seite löschen + schreiben. */
    fun activateWaitMs(): Long = (FLASH_PAGE_ERASE_MS + FLASH_PAGE_WRITE_MS).toLong()

    /** Ack-Nummer aus einem empfangenen Rahmen (`C0 … C0`). */
    fun ackOf(raw: ByteArray): Int {
        val ends = raw.indices.filter { (raw[it].toInt() and 0xFF) == SLIP_END }
        if (ends.size < 2) throw DfuException("Unvollständige Quittung")
        val body = slipDecode(raw.copyOfRange(ends[0] + 1, ends[1]))
        if (body.isEmpty()) throw DfuException("Leere Quittung")
        return ((body[0].toInt() and 0xFF) shr 3) and 0x07
    }

    // ------------------------------------------------------------------ Ablauf

    class DfuException(val txt: Txt) : Exception(txt.plain()) {
        constructor(de: String, vararg args: Any?) : this(Txt(de, args.toList()))
    }

    /** Serielle Schnittstelle (jSerialComm; in Tests ein simulierter Bootloader). */
    interface Port {
        fun write(data: ByteArray)
        /** Liest bis zu [buf].size Bytes, wartet höchstens [timeoutMs]; 0 = nichts gekommen. */
        fun read(buf: ByteArray, timeoutMs: Int): Int
        fun close()
    }

    /** Anwendungs-Image aus dem DFU-Paket. */
    class Image(val bin: ByteArray, val dat: ByteArray) {
        val size: Long get() = bin.size.toLong()
    }

    sealed class Event {
        data class Log(val txt: Txt) : Event()
        /** [sent] / [total] Datenpakete. */
        data class Progress(val sent: Int, val total: Int) : Event() {
            val percent: Int get() = if (total == 0) 100 else sent * 100 / total
        }
    }

    /** Liest das Application-Image (bin + dat) aus einem von [FirmwareZipInspector] geprüften Paket. */
    fun loadApplication(zip: File, nrf: FirmwareZipInspector.NrfInfo): Image = ZipFile(zip).use { z ->
        fun entry(n: String) = z.getEntry(n) ?: z.entries().asSequence().firstOrNull { it.name.substringAfterLast('/') == n }
            ?: throw DfuException("{0} fehlt im ZIP", n)
        val bin = z.getInputStream(entry(nrf.binFile)).use { it.readBytes() }
        val dat = z.getInputStream(entry(nrf.datFile)).use { it.readBytes() }
        if (bin.isEmpty()) throw DfuException("„{0}“ ist leer", nrf.binFile)
        Image(bin, dat)
    }

    /**
     * Überträgt [img] über [port]. [sleep] ist austauschbar (Tests ohne Wartezeiten).
     * Wirft [DfuException], wenn der Bootloader nicht quittiert.
     */
    suspend fun flash(
        port: Port, img: Image,
        onEvent: (Event) -> Unit = {},
        sleep: suspend (Long) -> Unit = { delay(it) },
        ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    ) {
        var seq = 0
        fun log(de: String, vararg a: Any?) = onEvent(Event.Log(Txt(de, a.toList())))
        suspend fun send(payload: ByteArray, what: String) {
            coroutineContext.ensureActive()
            seq = (seq + 1) % 8
            val f = frame(seq, payload)
            withContext(Dispatchers.IO) { port.write(f) }
            val ack = withContext(Dispatchers.IO) { readAck(port, ackTimeoutMs) }
            if (ack == null) { seq = 0; throw DfuException("Keine Quittung vom Bootloader ({0}) – ist das Board im DFU-Modus?", what) }
            if (ack != (seq + 1) % 8) log("Hinweis: Quittung {0} statt {1} ({2})", ack, (seq + 1) % 8, what)
        }

        log("START: Anwendung {0} B", img.size)
        send(startPayload(MODE_APPLICATION, 0, 0, img.size), "START")
        val erase = eraseWaitMs(img.size)
        log("Flash wird gelöscht ({0} ms)…", erase)
        sleep(erase)

        log("INIT: {0} B Init-Paket", img.dat.size)
        send(initPayload(img.dat), "INIT")

        val chunks = (img.bin.indices step PACKET_MAX).map { img.bin.copyOfRange(it, minOf(it + PACKET_MAX, img.bin.size)) }
        log("DATA: {0} B in {1} Paketen", img.bin.size, chunks.size)
        onEvent(Event.Progress(0, chunks.size))
        chunks.forEachIndexed { i, c ->
            send(dataPayload(c), "DATA ${i + 1}/${chunks.size}")
            onEvent(Event.Progress(i + 1, chunks.size))
            if (i % 8 == 0) sleep(FLASH_PAGE_WRITE_MS.toLong())
        }
        sleep(FLASH_PAGE_WRITE_MS.toLong())
        send(stopPayload(), "STOP")
        log("STOP quittiert – Firmware wird aktiviert")
        sleep(activateWaitMs())
    }

    /** Liest bis zwei 0xC0 gesehen wurden (höchstens [timeoutMs]); null = nichts empfangen. */
    private fun readAck(port: Port, timeoutMs: Long): Int? {
        val buf = ByteArrayOutputStream()
        val tmp = ByteArray(64)
        val until = System.currentTimeMillis() + timeoutMs
        var ends = 0
        while (ends < 2 && System.currentTimeMillis() < until) {
            val n = port.read(tmp, (until - System.currentTimeMillis()).coerceIn(1, 200).toInt())
            for (k in 0 until n) {
                val c = tmp[k].toInt() and 0xFF
                if (c == SLIP_END) {
                    // Zwei aufeinanderfolgende C0 sind Rahmengrenze + Start des nächsten – leere Rahmen ignorieren
                    if (ends == 1 && buf.size() == 1) continue
                    ends++
                }
                if (ends > 0) buf.write(c)
                if (ends == 2) break
            }
        }
        val raw = buf.toByteArray()
        return if (ends < 2) null else runCatching { ackOf(raw) }.getOrNull()
    }

    // ------------------------------------------------------------------ jSerialComm & Bootloader-Start

    /** USB-CDC-Port des Bootloaders (115200 Bd, ohne Flusskontrolle, DTR an). */
    class JSerialPort(path: String, baud: Int = 115200) : Port {
        private val sp = SerialPort.getCommPort(path).apply {
            setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
            setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
        }
        init {
            if (!sp.openPort()) throw DfuException(if (com.meshcore.desktop.Platform.windows) "Port {0} lässt sich nicht öffnen (von einem anderen Programm belegt?)"
                else "Port {0} lässt sich nicht öffnen (belegt oder keine Rechte – Gruppe „dialout“?)", path)
            sp.setDTR()
            Thread.sleep(100)
        }
        override fun write(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                val n = sp.writeBytes(data, data.size - off, off)
                if (n < 0) throw DfuException("Schreibfehler auf {0}", sp.systemPortPath)
                off += n
            }
        }
        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            sp.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, timeoutMs, 0)
            return sp.readBytes(buf, buf.size).coerceAtLeast(0)
        }
        override fun close() { sp.closePort() }
    }

    /**
     * 1200-bps-Touch: Port kurz mit 1200 Bd öffnen und schließen – Arduino/TinyUSB-Firmware (MeshCore nRF52) springt dann
     * in den Serial-DFU-Bootloader. Danach erscheint der Port (ggf. unter anderem Namen) neu; der neue Pfad wird geliefert.
     */
    suspend fun touch1200(port: String, listPorts: () -> List<String> = ::systemPorts, waitMs: Long = 10_000): String {
        val before = listPorts().toSet()
        withContext(Dispatchers.IO) {
            val sp = SerialPort.getCommPort(port)
            sp.baudRate = 1200
            if (sp.openPort()) { Thread.sleep(100); sp.closePort() }
        }
        return waitForBootloaderPort(port, before, listPorts, waitMs)
    }

    /** Port-Kennungen wie in der Verbindungsansicht (Linux `/dev/tty…`, Windows `COMn`). */
    fun systemPorts(): List<String> = runCatching {
        SerialPort.getCommPorts().map { com.meshcore.desktop.transport.SerialTransport.portId(it.systemPortPath, it.systemPortName) }
    }.getOrDefault(emptyList())

    /**
     * Nach dem Bootloader-Sprung: neuer Port, der vorher nicht da war, sonst der alte, sobald er wieder da ist.
     * Verschwindet der Port binnen [noResetMs] gar nicht, läuft dort vermutlich schon der Bootloader – dann sofort weiter
     * (statt die volle [waitMs] zu warten).
     */
    suspend fun waitForBootloaderPort(
        port: String, before: Set<String>, listPorts: () -> List<String>,
        waitMs: Long = 10_000, pollMs: Long = 250, noResetMs: Long = 3_000,
        windows: Boolean = com.meshcore.desktop.Platform.windows,
    ): String {
        var waited = 0L
        var vanished = false
        delay(pollMs)
        while (waited < waitMs) {
            val now = listPorts()
            (now.toSet() - before).firstOrNull { isBootloaderCandidate(it, windows) }?.let { return it }
            if (port !in now) vanished = true else if (vanished || waited >= noResetMs) return port
            delay(pollMs); waited += pollMs
        }
        return port
    }

    /** Neu aufgetauchter Port, der der Bootloader sein kann: Linux `/dev/ttyACM*`/`/dev/ttyUSB*`, Windows `COMn`. */
    fun isBootloaderCandidate(id: String, windows: Boolean = com.meshcore.desktop.Platform.windows): Boolean =
        if (windows) com.meshcore.desktop.transport.SerialTransport.comNumber(id) != null
        else id.startsWith("/dev/ttyACM") || id.startsWith("/dev/ttyUSB")
}
