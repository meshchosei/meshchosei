package com.meshcore.desktop.transport

import com.meshcore.desktop.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

/** Live-BLE-Suche, wie sie Verbindungsansicht und KI-Brücke nutzen (BlueZ-Implementierung: [BleLiveScanner]). */
interface BleScanner {
    val model: BleScanModel
    val scanning: StateFlow<Boolean>
    val error: StateFlow<String?>
    fun start(maxDurationMs: Long = 30_000L, silent: Boolean = false): Boolean
    fun stop()
}

/**
 * Plattform-Abstraktion für Bluetooth LE. Linux: [BluezBleBackend] (BlueZ über D-Bus). Windows-Debug-Testversion:
 * [UnsupportedBleBackend] – greift nie auf D-Bus zu und verweist klar auf USB.
 */
interface BleBackend {
    /** Anzeigename der Technik („BlueZ“, „Windows“). */
    val name: String
    /** null = BLE grundsätzlich nutzbar; sonst der Grund, warum nicht (wird in der Oberfläche gezeigt). */
    val unsupportedReason: String?
    val liveScan: BleScanner
    fun isAvailable(): Boolean
    /** Statuszeile für Einstellungen und Debug-Bericht. */
    fun statusText(): String
    fun createTransport(address: String, displayName: String): Transport
    fun scan(timeoutMs: Int): List<PortInfo>
    fun removeBond(address: String): Boolean
    fun shutdown()
}

object Ble {
    /** Backend für das laufende Betriebssystem. */
    val backend: BleBackend by lazy { forPlatform(Platform.windows) }

    fun forPlatform(windows: Boolean): BleBackend = if (windows) UnsupportedBleBackend(WINDOWS_REASON) else BluezBleBackend

    const val WINDOWS_REASON = "Bluetooth LE ist in der Windows Debug-Testversion noch nicht verfügbar – bitte per USB (COM-Port) verbinden."
}

/** Linux: BlueZ über D-Bus (bisheriger Code in [BleTransport] / [BleLiveScanner]). */
object BluezBleBackend : BleBackend {
    override val name = "BlueZ"
    override val unsupportedReason: String? = null
    override val liveScan: BleScanner get() = BleTransport.liveScan
    override fun isAvailable() = BleTransport.isAvailable()
    override fun statusText() = if (isAvailable()) "BlueZ erreichbar" else "kein BlueZ-Adapter"
    override fun createTransport(address: String, displayName: String): Transport = BleTransport(address, displayName)
    override fun scan(timeoutMs: Int) = BleTransport.scan(timeoutMs)
    override fun removeBond(address: String) = BleTransport.removeBond(address)
    override fun shutdown() = BleTransport.shutdownPairing()
}

/** Sauberer Fallback ohne BLE-Stack: keine Suche, Verbinden scheitert mit [reason]. */
class UnsupportedBleBackend(override val unsupportedReason: String) : BleBackend {
    override val name = "Windows"
    override val liveScan: BleScanner = UnsupportedScanner(unsupportedReason)
    override fun isAvailable() = false
    override fun statusText() = "nicht verfügbar (Debug-Testversion: nur USB)"
    override fun createTransport(address: String, displayName: String): Transport = UnsupportedBleTransport(address, displayName, unsupportedReason)
    override fun scan(timeoutMs: Int): List<PortInfo> = emptyList()
    override fun removeBond(address: String) = false
    override fun shutdown() {}

    private class UnsupportedScanner(private val reason: String) : BleScanner {
        override val model = BleScanModel()
        private val _error = MutableStateFlow<String?>(null)
        override val scanning: StateFlow<Boolean> = MutableStateFlow(false)
        override val error: StateFlow<String?> = _error
        override fun start(maxDurationMs: Long, silent: Boolean): Boolean { if (!silent) _error.value = reason; return false }
        override fun stop() {}
    }
}

/** Platzhalter-Transport: [open] meldet sofort, dass BLE hier nicht geht. */
class UnsupportedBleTransport(private val address: String, private val displayName: String, private val reason: String) : Transport {
    override val kind = TransportKind.BLE
    override val label: String get() = "$displayName ($address)"
    override fun open(listener: TransportListener) { throw IOException(reason) }
    override fun sendFrame(payload: ByteArray) {}
    override fun sendLine(text: String) {}
    override fun close() {}
}
