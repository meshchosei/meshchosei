package com.meshcore.desktop.session

import com.meshcore.repeater.model.LiveRepeater
import com.meshcore.repeater.model.LiveScanRules
import com.meshcore.repeater.service.RepeaterProtocol

/**
 * „Repeater in der Nähe“ (wie Android v1.24, LiveScanRules) – zwei Quellen, beide direkt (0 Hops) gehört:
 *  1. **Aktive Suche**: CMD_SEND_CONTROL_DATA mit NODE_DISCOVER_REQ (Zero-Hop) → Antworten als PUSH_CODE_CONTROL_DATA
 *     (0x8E) mit SNR/RSSI beim Companion und dem SNR, mit dem der Repeater unsere Anfrage gehört hat.
 *  2. **Passiv in Echtzeit**: PUSH_CODE_LOG_RX_DATA (0x88) mit einem ADVERT eines Repeaters ohne Hops – Name aus dem
 *     Advert, SNR/RSSI des Empfangs; die Gegenrichtung ist dabei unbekannt ([LiveRepeater.remoteSnr] = NaN).
 * Rein und unit-getestet (NearbyRepeatersTest).
 */
object NearbyRepeaters {
    const val PUSH_LOG_RX_DATA: Byte = 0x88.toByte()
    private const val KEY_SIZE = 32

    /** 0x88-Frame `[0x88][SNR×4][RSSI][LoRa-Paket…]` mit Zero-Hop-ADVERT eines Repeaters → Treffer, sonst null. */
    fun fromRxLog(f: ByteArray, nowMs: Long = System.currentTimeMillis()): LiveRepeater? {
        if (f.size < 4 || f[0] != PUSH_LOG_RX_DATA) return null
        val raw = f.copyOfRange(3, f.size)
        val p = CompanionPushDecoder.decodeLoraPacket(raw) ?: return null
        val a = p.advert ?: return null
        if (p.payloadType != "ADVERT" || p.hops != 0 || a.nodeType != "Repeater") return null
        val off = raw.size - p.payloadLen
        if (off < 0 || off + KEY_SIZE > raw.size) return null
        val key = raw.copyOfRange(off, off + KEY_SIZE)
        return LiveRepeater(
            pubKey = key, pubKeyHex = RepeaterProtocol.bytesToHex(key),
            snr = f[1] / 4f, rssi = f[2].toInt(), remoteSnr = Float.NaN, pathLen = 0, seenAtMs = nowMs,
            name = a.name?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * Treffer einsortieren (je Repeater ein Eintrag, stärkstes Signal zuerst). Ein passiver Treffer ohne Gegenrichtung
     * überschreibt den gemessenen [LiveRepeater.remoteSnr] einer früheren Suchantwort nicht.
     */
    fun merge(current: List<LiveRepeater>, incoming: LiveRepeater): List<LiveRepeater> {
        val old = current.firstOrNull { LiveScanRules.sameKey(it.pubKeyHex, incoming.pubKeyHex) }
        var inc = incoming
        if (old != null && inc.remoteSnr.isNaN() && !old.remoteSnr.isNaN()) inc = inc.copy(remoteSnr = old.remoteSnr)
        return LiveScanRules.merge(current, inc)
    }

    /** „vor 12 s“-Anzeige: Sekunden seit dem letzten Empfang. */
    fun ageSecs(r: LiveRepeater, nowMs: Long = System.currentTimeMillis()): Long = ((nowMs - r.seenAtMs) / 1000L).coerceAtLeast(0L)
}

/** Gemeinsames Suchfeld im Repeater-Login: filtert „in der Nähe“ und „im Companion“ gleich (Name enthält / Key beginnt mit). */
object NearbyFilter {
    fun matches(filter: String, name: String, pubKeyHex: String): Boolean {
        val f = filter.trim()
        return f.isEmpty() || name.contains(f, ignoreCase = true) || pubKeyHex.startsWith(f, ignoreCase = true)
    }
}
