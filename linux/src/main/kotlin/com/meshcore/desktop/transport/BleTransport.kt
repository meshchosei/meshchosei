package com.meshcore.desktop.transport

import com.github.hypfvieh.bluetooth.DeviceManager
import com.github.hypfvieh.bluetooth.wrapper.BluetoothDevice
import com.github.hypfvieh.bluetooth.wrapper.BluetoothGattCharacteristic
import org.freedesktop.dbus.handlers.AbstractPropertiesChangedHandler
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy unter Linux über BlueZ (D-Bus, Systembus) – Nordic UART Service wie die Android-App:
 * RX `6E400002…` (App schreibt), TX `6E400003…` (Notifications vom Node). Jede Notification ist ein vollständiger
 * Companion-Frame; Nicht-Frame-Daten werden zeilenweise als Text gewertet (Fallback wie Android).
 *
 * Voraussetzungen: `bluetoothd` läuft, Adapter eingeschaltet. PIN-geschützte Nodes koppelt die App selbst: Sie
 * registriert einen eigenen BlueZ-Agenten ([BluezPairingAgent]); die PIN fragt der Bauhaus-PIN-Dialog ab.
 */
class BleTransport(private val address: String, private val displayName: String = address) : Transport {
    override val kind = TransportKind.BLE
    override val label: String get() = "$displayName ($address)"

    @Volatile private var running = false
    private var device: BluetoothDevice? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var handler: AbstractPropertiesChangedHandler? = null
    private var writer: Thread? = null
    private val writes = LinkedBlockingQueue<Write>()
    private val lineBuffer = StringBuilder()
    /** Write-Typ der RX-Charakteristik ("command" wie Android WRITE_TYPE_NO_RESPONSE, sonst "request"). */
    @Volatile private var writeType = BleGattRules.REQUEST
    private var rxFlags: List<String> = emptyList()
    @Volatile private var notifyCount = 0
    @Volatile private var notifying = false
    /** Von BlueZ ausgehandelte ATT-MTU (Property `MTU` auf GattCharacteristic1), null = unbekannt. */
    @Volatile private var mtu: Int? = null
    private class Write(val data: ByteArray, val isFrame: Boolean)

    override val info: String get() =
        "BLE: MTU ${mtu ?: "unbekannt"} (max. ${BleGattRules.maxPayload(mtu)} B je Write, Frames ungeteilt), RX-Write \"$writeType\" (Flags ${rxFlags.joinToString(",").ifEmpty { "?" }}), TX-Notify ${if (notifying) "aktiv" else "aus"}, $notifyCount Notifications"

    override fun fallbackWrites(): String? {
        val next = BleGattRules.fallback(writeType, rxFlags)
        if (next == writeType) return null
        writeType = next
        return "BLE: keine Antwort auf Write-Command – wechsle auf Write-Request (BlueZ hebt dabei die Sicherheit an)"
    }

    override fun open(listener: TransportListener) {
        liveScan.stop()   // laufende Live-Suche beenden: Discovery stört den Verbindungsaufbau
        val mgr = manager()
        val dev = mgr.getDevices(true).firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?: mgr.scanForBluetoothDevices(4000).firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?: throw IOException("BLE-Gerät $address nicht gefunden – eingeschaltet und in Reichweite?")
        try {
            openOn(mgr, dev, listener)
        } catch (e: Throwable) {
            // Jeder Fehlschlag: Versuch sofort sauber beenden (kein hängendes „Verbinde…“)
            cleanup()
            pairing.cancel("Verbindung fehlgeschlagen")   // offenen PIN-Dialog schließen
            runCatching { dev.rawDevice.CancelPairing() }
            runCatching { dev.disconnect() }
            val ble = BleErrors.toException(e)
            if (ble != null) {
                if (ble.kind == BleFailureKind.AUTH && dev.isPaired == true) {
                    // Gespeicherte Kopplung passt nicht mehr (z. B. PIN am Node geändert) → entfernen, nächster Versuch fragt die PIN neu ab
                    runCatching { dev.adapter.removeDevice(dev.rawDevice) }
                }
                throw ble
            }
            throw e as? IOException ?: IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun openOn(mgr: DeviceManager, dev: BluetoothDevice, listener: TransportListener) {
        if (dev.isConnected != true) {
            val err = connectRaw(dev)
            if (err != null) {
                val kind = BleErrors.classify(BleErrors.errorName(err), err.message)
                when {
                    // schon gekoppelt: Fehler melden (AUTH → open() entfernt die veraltete Kopplung)
                    dev.isPaired == true -> throw mapped(err)
                    // ungekoppelt + Auth-Fehler bzw. Abbruch durch den Node: erst koppeln (PIN-Dialog), dann erneut verbinden
                    kind == BleFailureKind.AUTH || looksLikeAuthNeeded(err) -> {
                        pair(dev)
                        connectRaw(dev)?.let { throw mapped(it) }
                    }
                    else -> throw mapped(err)   // außer Reichweite o. Ä.: nicht koppeln, sofort melden
                }
            }
        }
        val deadline = System.currentTimeMillis() + 15_000L
        while (dev.isServicesResolved != true && System.currentTimeMillis() < deadline) {
            if (dev.isConnected != true) throw BleConnectException(BleFailureKind.CONNECT, "disconnected while resolving", BleErrors.MSG_CONNECT)
            Thread.sleep(150)
        }
        if (dev.isServicesResolved != true) throw IOException("GATT-Dienste von $address nicht aufgelöst (Timeout)")
        dev.refreshGattServices()
        val svc = dev.getGattServiceByUuid(NUS_SERVICE)
            ?: throw IOException("Gerät bietet keinen Nordic-UART-Dienst (kein MeshCore-Companion?)")
        val rxC = svc.getGattCharacteristicByUuid(NUS_RX) ?: throw IOException("NUS-RX-Charakteristik fehlt")
        val txC = svc.getGattCharacteristicByUuid(NUS_TX) ?: throw IOException("NUS-TX-Charakteristik fehlt")

        rxFlags = runCatching { rxC.flags.orEmpty() }.getOrDefault(emptyList())
        writeType = BleGattRules.writeType(rxFlags)
        mtu = readMtu(mgr, rxC.dbusPath)
        notifyCount = 0; notifying = false

        // Reihenfolge wichtig: Signal-Handler für PropertiesChanged ZUERST registrieren, erst danach StartNotify() –
        // sonst kann das erste Antwortpaket (z. B. SELF_INFO) zwischen Abo und Handler verloren gehen.
        val txPath = txC.dbusPath
        val devPath = dev.dbusPath
        val h = object : AbstractPropertiesChangedHandler() {
            override fun handle(s: Properties.PropertiesChanged) {
                if (!running) return
                val props = s.propertiesChanged
                when {
                    s.path == txPath && props.containsKey("Value") -> BleGattRules.toBytes(props["Value"]?.value)?.let { notifyCount++; onNotify(it, listener) }
                    s.path == txPath && props.containsKey("Notifying") -> notifying = props["Notifying"]?.value == true
                    s.path == devPath && props["Connected"]?.value == false -> lost(listener, "BLE-Verbindung getrennt (Reichweite oder Node aus)")
                }
            }
        }
        mgr.registerPropertyHandler(h)
        handler = h
        device = dev; rx = rxC; tx = txC
        running = true
        try {
            txC.startNotify()
        } catch (e: Exception) {
            // Geschützter Node: Notifications erst nach Kopplung (Insufficient Authentication) → PIN-Dialog, dann erneut.
            // Ist das Gerät schon gekoppelt, passt die gespeicherte Kopplung nicht → Auth-Fehler (open() entfernt sie).
            if (dev.isPaired == true) throw BleErrors.toException(e) ?: BleConnectException(BleFailureKind.AUTH, BleErrors.errorName(e) ?: e.message, BleErrors.MSG_AUTH)
            pair(dev)
            try { txC.startNotify() } catch (e2: Exception) {
                throw BleErrors.toException(e2) ?: BleConnectException(BleFailureKind.AUTH, BleErrors.errorName(e2) ?: e2.message, BleErrors.MSG_AUTH)
            }
        }
        notifying = notifying || runCatching { txC.isNotifying == true }.getOrDefault(false)
        writes.clear()
        writer = Thread({ writeLoop(listener) }, "ble-write-$address").apply { isDaemon = true; start() }
    }

    private fun mapped(e: Throwable): BleConnectException =
        BleErrors.toException(e) ?: BleConnectException(BleFailureKind.CONNECT, BleErrors.errorName(e) ?: e.message, BleErrors.MSG_CONNECT)

    /** `Device1.Connect()` direkt (der bluez-dbus-Wrapper verschluckt den Fehlernamen). null = verbunden. */
    private fun connectRaw(dev: BluetoothDevice): Throwable? = try {
        dev.rawDevice.Connect(); null
    } catch (e: Throwable) {
        if (BleErrors.isHarmless(e) || dev.isConnected == true) null else e
    }

    /** Verbindungsfehler, hinter denen meist fehlende Kopplung steckt (Node trennt ungekoppelte Verbindungen). */
    private fun looksLikeAuthNeeded(e: Throwable): Boolean =
        (e.message ?: "").contains("abort", true) || BleErrors.errorName(e) == "Failed"

    /**
     * Koppelt mit [dev] über `Device1.Pair()`; BlueZ ruft dabei unseren Agenten (PIN-Dialog). Falsche PIN oder
     * Ablehnung brechen sofort ab ([PairFlow]).
     */
    private fun pair(dev: BluetoothDevice) {
        manager()   // stellt sicher, dass der Agent registriert ist
        pairing.resetOutcome()
        PairFlow(
            pairCall = { dev.rawDevice.Pair() },
            isPaired = { dev.isPaired == true },
            outcome = { pairing.lastOutcome },
            promptOpen = { pairing.current.value != null }
        ).run()
        try { dev.setTrusted(true) } catch (_: Exception) {}
    }

    private fun onNotify(data: ByteArray, listener: TransportListener) {
        if (data.isEmpty()) return
        val op = data[0].toInt() and 0xFF
        if (op < 0x20 || op >= 0x80) { listener.onFrame(data); return }
        synchronized(lineBuffer) {
            lineBuffer.append(String(data, Charsets.UTF_8))
            while (true) {
                val nl = lineBuffer.indexOf("\n"); if (nl < 0) break
                val line = lineBuffer.substring(0, nl).trimEnd('\r')
                lineBuffer.delete(0, nl + 1)
                if (line.isNotEmpty()) listener.onLine(line)
            }
        }
    }

    private fun writeLoop(listener: TransportListener) {
        while (running) {
            val w = try { writes.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break } ?: continue
            val parts = when {
                !w.isFrame -> BleGattRules.textChunks(w.data, mtu)
                BleGattRules.frameFits(w.data.size, mtu) -> listOf(w.data)
                else -> {
                    // wie Android: Frame nie zerteilen (Companion liest jeden Write als eigenes Frame), klar melden
                    listener.onLine("[BLE] Frame 0x%02X mit %d B passt nicht in MTU %s (max. %d B) – nicht gesendet"
                        .format(w.data[0].toInt() and 0xFF, w.data.size, mtu ?: "unbekannt", BleGattRules.maxPayload(mtu)))
                    continue
                }
            }
            for (chunk in parts) {
                // direkt GattCharacteristic1.WriteValue mit ausdrücklichem Typ (wie Android WRITE_TYPE_NO_RESPONSE)
                try { rx?.rawGattCharacteristic?.WriteValue(chunk, mapOf("type" to Variant(writeType))) } catch (e: Exception) {
                    if (running) { lost(listener, "BLE-Schreibfehler (${e.message ?: e.javaClass.simpleName})"); return }
                }
                if (writeType == BleGattRules.COMMAND) Thread.sleep(BleGattRules.GAP_BETWEEN_WRITES_MS)
            }
        }
    }

    /** `MTU`-Property der Charakteristik (BlueZ ≥ 5.62) über org.freedesktop.DBus.Properties lesen. */
    private fun readMtu(mgr: DeviceManager, charPath: String): Int? = runCatching {
        val props = mgr.dbusConnection.getRemoteObject("org.bluez", charPath, Properties::class.java, false)
        (props.Get<Any>("org.bluez.GattCharacteristic1", "MTU") as? Number)?.toInt()
    }.getOrNull()

    private fun lost(listener: TransportListener, reason: String) {
        if (!running) return
        cleanup()
        listener.onLinkLost(reason)
    }

    override fun sendFrame(payload: ByteArray) { if (running) writes.offer(Write(payload, isFrame = true)) }
    override fun sendLine(text: String) { if (running) writes.offer(Write((if (text.endsWith("\n")) text else "$text\r\n").toByteArray(Charsets.UTF_8), isFrame = false)) }

    override fun close() = cleanup()

    private fun cleanup() {
        running = false
        writes.clear()
        writer?.interrupt()
        try { tx?.stopNotify() } catch (_: Exception) {}
        try { handler?.let { manager().unRegisterPropertyHandler(it) } } catch (_: Exception) {}
        try { device?.disconnect() } catch (_: Exception) {}
        handler = null; device = null; rx = null; tx = null
    }

    companion object {
        const val NUS_SERVICE = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
        const val NUS_RX = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
        const val NUS_TX = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

        /** PIN-Dialog-Brücke für den BlueZ-Agenten (die Oberfläche beobachtet [PairingBroker.current]). */
        val pairing = PairingBroker()

        /** App-Ende: offene PIN-Abfrage abbrechen und Agenten bei BlueZ abmelden (Standard-Agent geht zurück ans System). */
        fun shutdownPairing() {
            pairing.cancel("App wird beendet")
            try { BluezPairingAgent.unregister(DeviceManager.getInstance().dbusConnection) } catch (_: Throwable) {}
        }

        @Synchronized
        internal fun manager(): DeviceManager {
            val m = try { DeviceManager.getInstance() } catch (_: Exception) { DeviceManager.createInstance(false) }
            BluezPairingAgent.register(m.dbusConnection, PairingAgentLogic(pairing) { addr ->
                try { m.getDevices(true).firstOrNull { it.address.equals(addr, true) }?.name } catch (_: Exception) { null }
            })
            return m
        }

        /** Ist ein BlueZ-Adapter erreichbar? (für die Statusanzeige) */
        fun isAvailable(): Boolean = try { manager().adapter != null } catch (_: Throwable) { false }

        /**
         * Gespeicherte Kopplung (und damit BlueZ' GATT-Cache) eines Geräts entfernen. Hilft, wenn nach einem
         * Firmware-Update veraltete Handles im Cache liegen und Abo/Writes ins Leere gehen. Beim nächsten Verbinden
         * fragt die App die PIN neu ab. true = entfernt.
         */
        fun removeBond(address: String): Boolean {
            return try {
                val dev = manager().getDevices(true).firstOrNull { it.address.equals(address, true) } ?: return false
                runCatching { dev.disconnect() }
                dev.adapter.removeDevice(dev.rawDevice)
                true
            } catch (_: Exception) { false }
        }

        /** Live-Suche (Signale InterfacesAdded/PropertiesChanged) – Oberfläche und KI-Brücke teilen sich diese Instanz. */
        val liveScan: BleLiveScanner by lazy { BleLiveScanner(::manager) }

        /** Blockierende Kurzsuche für die KI-Brücke (`list_ports`): Live-Suche [timeoutMs] laufen lassen, dann Liste. */
        fun scan(timeoutMs: Int = 5000): List<PortInfo> {
            val wasRunning = liveScan.scanning.value
            if (!wasRunning) liveScan.start(maxDurationMs = timeoutMs.toLong() + 1000)
            liveScan.error.value?.let { throw IllegalStateException(it) }
            Thread.sleep(timeoutMs.toLong())
            if (!wasRunning) liveScan.stop()
            return liveScan.model.snapshot(allDevices = true).map { it.toPortInfo() }
        }

        fun looksLikeMeshNode(name: String?): Boolean {
            val n = name?.lowercase() ?: return false
            return n.startsWith("meshcore") || n.startsWith("zephcore") || n.contains("mesh")
        }
    }
}
