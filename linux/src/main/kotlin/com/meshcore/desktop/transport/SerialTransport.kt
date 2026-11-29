package com.meshcore.desktop.transport

import com.fazecast.jSerialComm.SerialPort
import com.meshcore.desktop.Platform
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * USB-Seriell unter Linux über jSerialComm (`/dev/ttyUSB*`, `/dev/ttyACM*`, Standard 115200 Baud, 8N1, DTR/RTS an –
 * wie die Android-App). Ein Lese-Thread zerlegt den Strom mit [SerialStreamDecoder]; alle Schreibvorgänge laufen
 * über genau einen Schreib-Thread, damit sich Frames und Textzeilen nie überholen oder verschachteln.
 *
 * Linux-Rechte: Der Benutzer muss Mitglied der Gruppe `dialout` sein (Arch: `uucp`), sonst schlägt das Öffnen fehl.
 * Windows (Debug-Testversion): Ports heißen `COM3` usw.; jSerialComm öffnet sie über `\\.\COMn`.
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
            val hint = openHint(p.lastErrorCode)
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

        /** Rohdaten eines jSerialComm-Ports (testbar ohne Hardware). */
        data class RawPort(val path: String, val name: String, val description: String? = null, val descriptive: String? = null,
                           val vendorId: Int = -1, val productId: Int = -1)

        /**
         * Serielle Ports. Linux: `/dev/ttyACM*` und `/dev/ttyUSB*` zuerst (CP210x, CH340, nRF52 CDC).
         * Windows: alle `COMn` mit USB-Beschreibung (z. B. „USB Serial Device (COM3)“), nach Nummer sortiert.
         */
        fun listPorts(windows: Boolean = Platform.windows): List<PortInfo> = toPortInfos(
            SerialPort.getCommPorts().map { RawPort(it.systemPortPath, it.systemPortName, it.portDescription, it.descriptivePortName, it.vendorID, it.productID) },
            windows
        )

        fun toPortInfos(raw: List<RawPort>, windows: Boolean = Platform.windows): List<PortInfo> = raw
            .map { r -> portId(r.path, r.name, windows) to r }
            .filter { (id, _) -> isRelevant(id, windows) }
            .distinctBy { it.first.uppercase() }
            .map { (id, r) ->
                PortInfo(
                    kind = TransportKind.USB_SERIAL,
                    id = id,
                    label = id,
                    description = listOf(r.description, r.descriptive).filter { s -> !s.isNullOrBlank() }.map { it!!.trim() }.distinct().joinToString(" · "),
                    vendorId = r.vendorId.takeIf { v -> v > 0 },
                    productId = r.productId.takeIf { v -> v > 0 }
                )
            }
            .sortedWith(compareBy<PortInfo> { portRank(it.id, windows) }.thenBy { comNumber(it.id) ?: Int.MAX_VALUE }.thenBy { it.id })

        /** Kennung, unter der der Port angezeigt und geöffnet wird: Windows `COM3` (ohne `\\.\`), Linux der Gerätepfad. */
        fun portId(path: String, name: String, windows: Boolean = Platform.windows): String =
            if (windows) (name.ifBlank { path }).removePrefix("\\\\.\\").removePrefix("\\\\?\\").trim() else path

        private val COM_RE = Regex("^COM(\\d+)$", RegexOption.IGNORE_CASE)
        fun comNumber(id: String): Int? = COM_RE.find(id)?.groupValues?.get(1)?.toIntOrNull()

        fun isRelevant(path: String, windows: Boolean = Platform.windows): Boolean =
            if (windows) comNumber(path) != null
            else path.startsWith("/dev/ttyUSB") || path.startsWith("/dev/ttyACM") || path.startsWith("/dev/rfcomm") || path.startsWith("/dev/serial/")

        /** Plausibler USB-Port für MCP `connect_device` (Windows `COMn`, Linux `/dev/…`). */
        fun isValidPortId(id: String, windows: Boolean = Platform.windows): Boolean =
            if (windows) comNumber(id) != null else id.startsWith("/dev/")

        private fun portRank(path: String, windows: Boolean) = when {
            windows -> 0
            path.startsWith("/dev/ttyACM") -> 0
            path.startsWith("/dev/ttyUSB") -> 1
            else -> 2
        }

        /** Zusatz zur Fehlermeldung beim Öffnen: Linux EACCES (13) → Gruppe dialout; Windows 5 (Zugriff verweigert) → Port belegt. */
        fun openHint(errorCode: Int, windows: Boolean = Platform.windows): String = when {
            windows && (errorCode == 5 || errorCode == 32) -> " – Zugriff verweigert: Port wird von einem anderen Programm benutzt (z. B. Arduino, Flasher, Terminal)?"
            windows && errorCode == 2 -> " – Port nicht gefunden (Gerät abgezogen oder Treiber fehlt?)"
            !windows && errorCode == 13 -> " – keine Berechtigung (Benutzer in Gruppe 'dialout'?)"
            else -> ""
        }

        /** Hinweis unter der USB-Auswahl, passend zum Betriebssystem. */
        fun permissionHint(windows: Boolean = Platform.windows): String =
            if (windows) "Windows: Der Node erscheint als COM-Port (Geräte-Manager → Anschlüsse). Fehlt er, den USB-Treiber des Boards (CP210x/CH340) installieren."
            else "Linux: Der Benutzer braucht Zugriff auf den Port (Gruppe „dialout“, unter Arch „uucp“). Danach einmal ab- und wieder anmelden."

        /** Text, wenn kein Port gefunden wurde. */
        fun noPortsText(windows: Boolean = Platform.windows): String =
            if (windows) "Keine COM-Ports gefunden" else "Keine /dev/ttyUSB* oder /dev/ttyACM* gefunden"
    }
}
