package com.meshcore.desktop.transport

import com.github.hypfvieh.bluetooth.DeviceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.interfaces.ObjectManager
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import java.util.Timer
import kotlin.concurrent.schedule

/** Ein während der Live-Suche gesehenes BLE-Gerät. */
data class BleSeen(
    val address: String,
    val name: String?,
    val rssi: Int?,
    val uuids: Set<String>,
    val lastSeenMs: Long
) {
    /** MeshCore-/ZephCore-Node: Nordic-UART-Dienst in der Werbung oder passender Name. */
    val meshNode: Boolean get() = BleTransport.NUS_SERVICE in uuids || BleTransport.looksLikeMeshNode(name)

    fun toPortInfo() = PortInfo(TransportKind.BLE, address, name ?: address, if (meshNode) "MeshCore-Node" else "BLE-Gerät", rssi = rssi)
}

/**
 * Reine Geräteliste der Live-Suche (ohne D-Bus, Unit-getestet). Wird von BlueZ-Ereignissen gefüttert:
 *  - [onInterfacesAdded]: `org.freedesktop.DBus.ObjectManager.InterfacesAdded` mit `org.bluez.Device1`
 *  - [onPropertiesChanged]: `PropertiesChanged` auf `org.bluez.Device1` (RSSI, Name/Alias, UUIDs)
 *  - [seed]: bereits bekannte BlueZ-Objekte (`GetManagedObjects`) beim Start.
 * Werte kommen als einfache Kotlin-Werte (Variants hat der D-Bus-Adapter bereits ausgepackt).
 */
class BleScanModel(private val clock: () -> Long = System::currentTimeMillis) {
    private val _devices = MutableStateFlow<Map<String, BleSeen>>(emptyMap())
    val devices: StateFlow<Map<String, BleSeen>> = _devices

    fun clear() { _devices.value = emptyMap() }

    fun seed(path: String, deviceProps: Map<String, Any?>) = merge(path, deviceProps, live = false)

    fun onInterfacesAdded(path: String, interfaces: Map<String, Map<String, Any?>>) {
        interfaces[DEVICE_IFACE]?.let { merge(path, it, live = true) }
    }

    fun onPropertiesChanged(path: String, iface: String, changed: Map<String, Any?>) {
        if (iface != DEVICE_IFACE) return
        if (changed.keys.none { it in RELEVANT }) return
        merge(path, changed, live = true)
    }

    private fun merge(path: String, props: Map<String, Any?>, live: Boolean) {
        if (!isDevicePath(path)) return
        val addr = (props["Address"] as? String)?.uppercase() ?: addressFromPath(path)
        _devices.update { map ->
            val old = map[addr]
            val name = (props["Name"] as? String)?.takeIf { it.isNotBlank() }
                ?: (props["Alias"] as? String)?.takeIf { it.isNotBlank() && !it.replace('-', ':').equals(addr, true) }
                ?: old?.name
            val rssi = (props["RSSI"] as? Number)?.toInt() ?: old?.rssi
            val uuids = toUuids(props["UUIDs"])?.let { (old?.uuids ?: emptySet()) + it } ?: old?.uuids ?: emptySet()
            val seenAt = if (live || old == null) clock() else old.lastSeenMs
            map + (addr to BleSeen(addr, name, rssi, uuids, seenAt))
        }
    }

    /** Anzeige: MeshCore-Nodes (oder alle benannten Geräte), Mesh zuerst, dann nach Signal. */
    fun snapshot(allDevices: Boolean = false): List<BleSeen> = _devices.value.values
        .filter { if (allDevices) it.name != null || it.meshNode else it.meshNode }
        .sortedWith(compareByDescending<BleSeen> { it.meshNode }.thenByDescending { it.rssi ?: -200 }.thenBy { it.name ?: it.address })

    companion object {
        const val DEVICE_IFACE = "org.bluez.Device1"
        private val RELEVANT = setOf("RSSI", "Name", "Alias", "UUIDs", "Address")
        private val DEVICE_PATH = Regex("^/org/bluez/hci\\d+/dev_([0-9A-Fa-f]{2}_){5}[0-9A-Fa-f]{2}$")

        fun isDevicePath(p: String) = DEVICE_PATH.matches(p)
        fun addressFromPath(p: String) = PairingAgentLogic.addressFromPath(p)

        @Suppress("UNCHECKED_CAST")
        fun toUuids(v: Any?): Set<String>? = when (v) {
            null -> null
            is Array<*> -> v.mapNotNull { (it as? String)?.lowercase() }.toSet()
            is Collection<*> -> v.mapNotNull { (it as? String)?.lowercase() }.toSet()
            else -> null
        }

        /** dbus-java-Variants (auch verschachtelt) auspacken. */
        fun unwrap(v: Any?): Any? = if (v is Variant<*>) unwrap(v.value) else v
        fun unwrapMap(m: Map<String, Variant<*>>?): Map<String, Any?> = m?.mapValues { unwrap(it.value) } ?: emptyMap()
    }
}

/**
 * Live-BLE-Suche über BlueZ: abonniert `InterfacesAdded` und `PropertiesChanged`, liest die bekannten Objekte,
 * startet `StartDiscovery` (nur LE) und stoppt nach [maxDurationMs] oder per [stop]. Die Geräteliste ([model])
 * aktualisiert sich sofort bei jedem Signal – nicht erst am Ende der Suche.
 */
class BleLiveScanner(private val managerProvider: () -> DeviceManager) : BleScanner {
    override val model = BleScanModel()
    private val _scanning = MutableStateFlow(false)
    override val scanning: StateFlow<Boolean> = _scanning
    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error

    private val handles = mutableListOf<AutoCloseable>()
    private var timer: Timer? = null
    private var mgr: DeviceManager? = null

    /**
     * [silent] = automatischer Start beim Öffnen der Verbindungsansicht: kein Fehlertext (z. B. kein/ausgeschalteter
     * Adapter) und der Adapter wird nicht eingeschaltet – das passiert nur bei einem manuellen Scan.
     * Rückgabe: true = Suche läuft.
     */
    @Synchronized
    override fun start(maxDurationMs: Long, silent: Boolean): Boolean {
        if (_scanning.value) return true
        _error.value = null
        model.clear()
        try {
            val m = managerProvider().also { mgr = it }
            val conn: DBusConnection = m.dbusConnection
            handles += conn.addSigHandler(ObjectManager.InterfacesAdded::class.java, DBusSigHandler { s ->
                val path = listOfNotNull(s.signalSource?.path, s.objectPath).firstOrNull { BleScanModel.isDevicePath(it) } ?: return@DBusSigHandler
                model.onInterfacesAdded(path, s.interfaces.mapValues { BleScanModel.unwrapMap(it.value) })
            })
            handles += conn.addSigHandler(Properties.PropertiesChanged::class.java, DBusSigHandler { s ->
                model.onPropertiesChanged(s.path, s.interfaceName, BleScanModel.unwrapMap(s.propertiesChanged))
            })
            // bereits bekannte Geräte (BlueZ-Cache) sofort anzeigen
            runCatching {
                val om = conn.getRemoteObject("org.bluez", "/", ObjectManager::class.java, false)
                for ((path, ifaces) in om.GetManagedObjects()) ifaces[BleScanModel.DEVICE_IFACE]?.let { model.seed(path.path, BleScanModel.unwrapMap(it)) }
            }
            val adapter = m.adapter ?: throw IllegalStateException("Kein Bluetooth-Adapter gefunden")
            if (!adapter.isPowered) { if (silent) throw IllegalStateException("Bluetooth-Adapter aus"); adapter.setPowered(true) }
            runCatching { adapter.setDiscoveryFilter(mapOf("Transport" to Variant("le"), "DuplicateData" to Variant(true))) }
            if (!adapter.startDiscovery() && adapter.isDiscovering != true) throw IllegalStateException("BlueZ-Suche konnte nicht gestartet werden")
            _scanning.value = true
            timer = Timer("ble-scan-stop", true).also { it.schedule(maxDurationMs) { stop() } }
            return true
        } catch (e: Throwable) {
            if (!silent) _error.value = e.message ?: e.javaClass.simpleName
            cleanup()
            return false
        }
    }

    @Synchronized
    override fun stop() {
        if (!_scanning.value && handles.isEmpty()) return
        runCatching { mgr?.adapter?.stopDiscovery() }
        cleanup()
    }

    private fun cleanup() {
        timer?.cancel(); timer = null
        handles.forEach { runCatching { it.close() } }
        handles.clear()
        _scanning.value = false
    }
}
