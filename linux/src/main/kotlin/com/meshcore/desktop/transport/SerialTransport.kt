package com.meshcore.desktop.transport

import com.fazecast.jSerialComm.SerialPort
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * USB-Seriell unter Linux über jSerialComm (`/dev/ttyUSB*`, `/dev/ttyACM*`, Standard 115200 Baud, 8N1, DTR/RTS an –
 * wie die Android-App). Ein Lese-Thread zerlegt den Strom mit [SerialStreamDecoder]; alle Schreibvorgänge laufen
 * über genau einen Schreib-Thread, damit sich Frames und Textzeilen nie überholen oder verschachteln.
 *
 * Linux-Rechte: Der Benutzer muss Mitglied der Gruppe `dialout` sein (Arch: `uucp`), sonst schlägt das Öffnen fehl.
 */
class SerialTransport(private val portPath: String, private val baudRate: Int = DEFAULT_BAUD) : Transport {
    override val kind = TransportKind.USB_SERIAL
    override val label: String get() = portPath

    @Volatile private var port: SerialPort? = null
    @Volatile private var running = false
    private var reader: Thread? = null
    private var writer: Thread? = null
    private val writes = LinkedBlockingQueue<ByteArray>()

    override fun open(listener: TransportListener) {
        val p = SerialPort.getCommPort(portPath)
        p.setComPortParameters(baudRate, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
        p.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
        p.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING or SerialPort.TIMEOUT_WRITE_BLOCKING, 100, 2000)
        if (!p.openPort()) {
            val hint = if (p.lastErrorCode == 13) " – keine Berechtigung (Benutzer in Gruppe 'dialout'?)" else ""
            throw IOException("Port $portPath konnte nicht geöffnet werden (Fehler ${p.lastErrorCode})$hint")
        }
        p.setDTR(); p.setRTS()
        port = p
        running = true
        writes.clear()
        reader = Thread({ readLoop(p, listener) }, "serial-read-$portPath").apply { isDaemon = true; start() }
        writer = Thread({ writeLoop(p, listener) }, "serial-write-$portPath").apply { isDaemon = true; start() }
    }

    private fun readLoop(p: SerialPort, listener: TransportListener) {
        val decoder = SerialStreamDecoder()
        val buf = ByteArray(2048)
        while (running) {
            val n = try { p.readBytes(buf, buf.size) } catch (e: Exception) { -1 }
            if (!running) break
            if (n < 0) { lost(listener, "USB-Gerät getrennt (Kabel abgezogen oder Node aus)"); break }
            val events = if (n > 0) decoder.feed(buf, n) else decoder.flushIdle()
            for (e in events) when (e) {
                is SerialStreamDecoder.Event.Frame -> listener.onFrame(e.payload)
                is SerialStreamDecoder.Event.Line -> listener.onLine(e.text)
            }
        }
    }

    private fun writeLoop(p: SerialPort, listener: TransportListener) {
        while (running) {
            val data = try { writes.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break } ?: continue
            val n = try { p.writeBytes(data, data.size) } catch (_: Exception) { -1 }
            if (n < 0 && running) { lost(listener, "USB-Schreibfehler – Gerät antwortet nicht mehr"); break }
        }
    }

    private fun lost(listener: TransportListener, reason: String) {
        if (!running) return
        running = false
        try { port?.closePort() } catch (_: Exception) {}
        port = null
        listener.onLinkLost(reason)
    }

    override fun sendFrame(payload: ByteArray) { if (running) writes.offer(SerialStreamDecoder.wrapFrame(payload)) }

    override fun sendLine(text: String) {
        if (!running) return
        val t = if (text.endsWith("\n")) text else "$text\r\n"
        writes.offer(t.toByteArray(Charsets.UTF_8))
    }

    override fun resetSession() {
        val p = port ?: return
        p.clearDTR()
        Thread.sleep(300)
        p.setDTR()
        Thread.sleep(400)   // Firmware: Sitzung beendet, wartet auf erstes Paket
    }

    override fun close() {
        running = false
        writes.clear()
        try { port?.closePort() } catch (_: Exception) {}
        port = null
        reader?.interrupt(); writer?.interrupt()
        // Auf das Ende von Lese-/Schreib-Thread warten (Lese-Timeout 100 ms), damit der Port danach sofort wieder
        // geöffnet werden kann – z. B. für den 1200-bps-Touch des DFU-Flashs. Nie aus einem der eigenen Threads heraus.
        val me = Thread.currentThread()
        listOfNotNull(reader, writer).filter { it !== me }.forEach { runCatching { it.join(JOIN_MS) } }
        reader = null; writer = null
    }

    companion object {
        const val DEFAULT_BAUD = 115200
        /** Höchstens so lange wartet [close] auf jeden der beiden Threads. */
        const val JOIN_MS = 500L

        /** Serielle Ports, `/dev/ttyUSB*` und `/dev/ttyACM*` zuerst (typische MeshCore-Boards: CP210x, CH340, nRF52 CDC). */
        fun listPorts(): List<PortInfo> = SerialPort.getCommPorts()
            .filter { isRelevant(it.systemPortPath) }
            .map {
                PortInfo(
                    kind = TransportKind.USB_SERIAL,
                    id = it.systemPortPath,
                    label = it.systemPortPath,
                    description = listOf(it.portDescription, it.descriptivePortName).filter { s -> !s.isNullOrBlank() }.distinct().joinToString(" · "),
                    vendorId = it.vendorID.takeIf { v -> v > 0 },
                    productId = it.productID.takeIf { v -> v > 0 }
                )
            }
            .sortedWith(compareBy<PortInfo> { portRank(it.id) }.thenBy { it.id })

        fun isRelevant(path: String): Boolean = path.startsWith("/dev/ttyUSB") || path.startsWith("/dev/ttyACM") ||
            path.startsWith("/dev/rfcomm") || path.startsWith("/dev/serial/")

        private fun portRank(path: String) = when {
            path.startsWith("/dev/ttyACM") -> 0
            path.startsWith("/dev/ttyUSB") -> 1
            else -> 2
        }
    }
}
