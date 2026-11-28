package com.meshcore.desktop.transport

/**
 * Reine Regeln für den Nordic-UART-Rückkanal unter BlueZ (Unit-getestet).
 *
 * Write-Typ der RX-Charakteristik (6e400002…): Android schreibt mit `WRITE_TYPE_NO_RESPONSE`
 * (BleConnectionManager.writeChunk) – unter BlueZ ist das `WriteValue(…, {"type": "command"})`. MeshCore und ZephCore
 * melden für RX `write` + `write-without-response` (ZephCore ZephyrBLE.cpp: `BT_GATT_CHRC_WRITE |
 * BT_GATT_CHRC_WRITE_WITHOUT_RESP`). Ohne Angabe würde BlueZ bei vorhandenem `write`-Flag „request“ wählen.
 *
 * Achtung: Ein Write-*Command* auf eine (noch) nicht ausreichend gesicherte Verbindung verwirft die Firmware ohne
 * Fehlermeldung (ZephCore: `BT_GATT_PERM_WRITE_AUTHEN`); ein Write-*Request* bekommt dagegen einen ATT-Fehler, und
 * BlueZ hebt daraufhin die Sicherheit an (Kopplung). Deshalb [fallback]: kommt auf „command“ keine Antwort, wird auf
 * „request“ umgeschaltet.
 */
object BleGattRules {
    const val COMMAND = "command"
    const val REQUEST = "request"

    /** BlueZ-`Flags` der RX-Charakteristik → Write-Typ (wie Android: ohne Antwort, wenn möglich). */
    fun writeType(flags: Collection<String>?): String {
        val f = flags.orEmpty().map { it.trim().lowercase() }.toSet()
        return when {
            "write-without-response" in f -> COMMAND
            else -> REQUEST
        }
    }

    /** Rückfallstufe, wenn der Companion auf „command“-Writes nicht antwortet. */
    fun fallback(current: String, flags: Collection<String>?): String {
        val f = flags.orEmpty().map { it.trim().lowercase() }.toSet()
        return if (current == COMMAND && ("write" in f || f.isEmpty())) REQUEST else current
    }

    /** Kleinste ATT-MTU (BLE 4.0) und ihr Nutzlastanteil. */
    const val DEFAULT_ATT_MTU = 23
    const val MIN_PAYLOAD = 20

    /** Maximale Nutzlast eines Writes: MTU − 3 Byte ATT-Header; unbekannt oder ≤ 23 → sicher 20 Byte. */
    fun maxPayload(mtu: Int?): Int = if (mtu == null || mtu <= DEFAULT_ATT_MTU) MIN_PAYLOAD else mtu - 3

    /**
     * Companion-Frames werden über BLE **nie** zerteilt: MeshCore und ZephCore lesen jeden Write als eigenes,
     * vollständiges Frame (ZephCore `secure_nus_rx_write`: `f.len = len`); Android verfährt genauso
     * (BleConnectionManager: „1 Frame pro Write … verworfen statt abgeschnitten“). Passt ein Frame nicht, ist das ein
     * Fehler mit klarer Meldung – ein in Stücke geteiltes CMD_SEND_LOGIN käme als mehrere kaputte Befehle an.
     */
    fun frameFits(frameSize: Int, mtu: Int?): Boolean =
        // MTU unbekannt (BlueZ < 5.62 ohne `MTU`-Property): nicht blockieren – BlueZ meldet selbst, wenn es nicht passt.
        // Real gemessen (ThinkNode M1/ZephCore): 48-Byte-Frames gehen in einem Write durch.
        mtu == null || frameSize <= maxPayload(mtu)

    /** Nur Klartext (CLI-Zeilen) darf in MTU-Stücke geteilt werden. */
    fun textChunks(data: ByteArray, mtu: Int?): List<ByteArray> {
        val max = maxPayload(mtu)
        return (data.indices step max).map { data.copyOfRange(it, minOf(it + max, data.size)) }
    }

    /** Abstand zwischen zwei Writes ohne Antwort („command“), damit der Companion Frames nacheinander abarbeitet. */
    const val GAP_BETWEEN_WRITES_MS = 15L

    /**
     * BlueZ-`Value` aus einem PropertiesChanged-Signal → Bytes. dbus-java liefert für `ay` normalerweise `byte[]`;
     * `Byte[]`/Listen werden zur Sicherheit ebenfalls angenommen, damit keine Notification stillschweigend verloren geht.
     */
    fun toBytes(v: Any?): ByteArray? = when (v) {
        is ByteArray -> v
        is Array<*> -> v.mapNotNull { (it as? Number)?.toByte() }.toByteArray().takeIf { it.size == v.size }
        is Collection<*> -> v.mapNotNull { (it as? Number)?.toByte() }.toByteArray().takeIf { it.size == v.size }
        else -> null
    }
}
