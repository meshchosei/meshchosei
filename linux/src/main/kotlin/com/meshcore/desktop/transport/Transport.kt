package com.meshcore.desktop.transport

/** Art der physischen Verbindung zum Node. */
enum class TransportKind { USB_SERIAL, BLE }

/** Ein auswählbares Gerät (USB-Port oder BLE-Gerät) für Dropdown und MCP-Tool `list_ports`. */
data class PortInfo(
    val kind: TransportKind,
    /** USB: Systempfad (/dev/ttyUSB0), BLE: MAC-Adresse */
    val id: String,
    val label: String,
    val description: String = "",
    val vendorId: Int? = null,
    val productId: Int? = null,
    val rssi: Int? = null
)

/** Ereignisse eines offenen Transports. Aufrufe kommen aus Lese-Threads – Empfänger muss selbst synchronisieren. */
interface TransportListener {
    /** Companion-Binärframe (ohne `>`-Längenpräfix bei USB). */
    fun onFrame(payload: ByteArray)
    /** CLI-Textzeile (USB-Direkt-Repeater). */
    fun onLine(line: String)
    /** Unerwarteter Abbruch (Kabel gezogen, BLE getrennt). Nicht bei regulärem [Transport.close]. */
    fun onLinkLost(reason: String)
}

/**
 * Physische Verbindung. USB: Frames werden mit `<` + Länge (LE16) umhüllt, Text als Zeile mit CRLF gesendet.
 * BLE (Nordic UART Service): jeder Write ist genau ein Frame, jede Notification genau ein Frame.
 */
interface Transport {
    val kind: TransportKind
    val label: String
    fun open(listener: TransportListener)
    fun sendFrame(payload: ByteArray)
    fun sendLine(text: String)
    fun close()
    /**
     * Sitzung am Gerät neu beginnen, ohne den Port zu schließen. USB: DTR kurz fallen lassen – ZephCore beendet damit
     * eine versehentlich als Text-CLI begonnene Sitzung (ZephyrCompanionUSB.cpp `on_dtr_change`). Standard: nichts.
     */
    fun resetSession() {}
    /** Kurzinfo für das Protokoll (z. B. BLE-Write-Typ, Notify-Status), leer = nichts zu melden. */
    val info: String get() = ""
    /** Antwortet die Gegenseite nicht: robusteren Schreibmodus wählen. Rückgabe = Protokolltext, null = keine Änderung. */
    fun fallbackWrites(): String? = null
}
