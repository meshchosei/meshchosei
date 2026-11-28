package com.meshcore.desktop.session

import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Menschenlesbare Dekodierung der Companion-Push-Pakete (0x80–0x90) und des darin enthaltenen MeshCore-LoRa-Pakets.
 * Quelle (verbindlich): MeshCore `examples/companion_radio/MyMesh.cpp` (PUSH_CODE_*), `src/Packet.h/.cpp`
 * (Header, Pfad), `src/helpers/AdvertDataHelpers.h` (Advert-Flags); ZephCore `app/CompanionMesh.h` nutzt dieselben Codes.
 */
object CompanionPushDecoder {

    /** PUSH_CODE_* laut MeshCore/ZephCore. */
    val PUSH_NAMES = mapOf(
        0x80 to "ADVERT", 0x81 to "PATH_UPDATED", 0x82 to "SEND_CONFIRMED", 0x83 to "MSG_WAITING",
        0x84 to "RAW_DATA", 0x85 to "LOGIN_SUCCESS", 0x86 to "LOGIN_FAIL", 0x87 to "STATUS_RESPONSE",
        0x88 to "LOG_RX_DATA", 0x89 to "TRACE_DATA", 0x8A to "NEW_ADVERT", 0x8B to "TELEMETRY_RESPONSE",
        0x8C to "BINARY_RESPONSE", 0x8D to "PATH_DISCOVERY_RESPONSE", 0x8E to "CONTROL_DATA",
        0x8F to "CONTACT_DELETED", 0x90 to "CONTACTS_FULL"
    )

    /** Packet.h: ROUTE_TYPE_* (Header-Bits 0–1). */
    val ROUTE_NAMES = listOf("TransportFlood", "Flood", "Direct", "TransportDirect")

    /** Packet.h: PAYLOAD_TYPE_* (Header-Bits 2–5). */
    val PAYLOAD_NAMES = mapOf(
        0x00 to "REQ", 0x01 to "RESPONSE", 0x02 to "TXT_MSG", 0x03 to "ACK", 0x04 to "ADVERT", 0x05 to "GRP_TXT",
        0x06 to "GRP_DATA", 0x07 to "ANON_REQ", 0x08 to "PATH", 0x09 to "TRACE", 0x0A to "MULTIPART",
        0x0B to "CONTROL", 0x0F to "RAW_CUSTOM"
    )

    /** AdvertDataHelpers.h: ADV_TYPE_* (untere 4 Bit der Advert-Flags). */
    val NODE_TYPES = mapOf(0 to "—", 1 to "Chat", 2 to "Repeater", 3 to "Room", 4 to "Sensor")

    data class AdvertInfo(val pubKeyPrefix: String, val timestamp: Long, val nodeType: String, val name: String?, val lat: Double?, val lon: Double?)

    data class LoraPacket(
        val route: String,
        val payloadType: String,
        val payloadVersion: Int,
        val hops: Int,
        val hashSize: Int,
        val transportCodes: Pair<Int, Int>?,
        val pathHex: String,
        val payloadLen: Int,
        val totalLen: Int,
        val advert: AdvertInfo?
    )

    // ------------------------------------------------------------------ LoRa-Paket (Packet::readFrom)

    fun decodeLoraPacket(raw: ByteArray, off: Int = 0): LoraPacket? {
        if (raw.size - off < 2) return null
        var i = off
        val header = raw[i++].toInt() and 0xFF
        val route = header and 0x03
        val type = (header shr 2) and 0x0F
        val ver = (header shr 6) and 0x03
        var tc: Pair<Int, Int>? = null
        if (route == 0x00 || route == 0x03) {
            if (raw.size - i < 4) return null
            tc = le16(raw, i) to le16(raw, i + 2); i += 4
        }
        if (i >= raw.size) return null
        val pathLen = raw[i++].toInt() and 0xFF
        val hashSize = (pathLen shr 6) + 1
        val hops = pathLen and 63
        val pathBytes = hops * hashSize
        if (hashSize == 4 || i + pathBytes > raw.size) return null   // ungültige Kodierung (Packet::isValidPathLen)
        val pathHex = (0 until hops).joinToString(",") { h -> (0 until hashSize).joinToString("") { b -> "%02x".format(raw[i + h * hashSize + b]) } }
        i += pathBytes
        val payloadLen = raw.size - i
        if (payloadLen <= 0) return null
        val advert = if (type == 0x04) decodeAdvert(raw, i) else null
        return LoraPacket(ROUTE_NAMES[route], PAYLOAD_NAMES[type] ?: "TYPE_0x%X".format(type), ver, hops, hashSize, tc, pathHex, payloadLen, raw.size - off, advert)
    }

    /** ADVERT-Payload: pub_key(32) · timestamp(4) · signature(64) · app_data: flags · [lat/lon 8] · [feat1 2] · [feat2 2] · [name]. */
    fun decodeAdvert(p: ByteArray, off: Int): AdvertInfo? {
        val base = off + 32 + 4 + 64
        if (p.size < base + 1) return null
        val key = (0 until 6).joinToString("") { "%02x".format(p[off + it]) }
        val ts = le32(p, off + 32)
        val flags = p[base].toInt() and 0xFF
        var i = base + 1
        var lat: Double? = null; var lon: Double? = null
        if (flags and 0x10 != 0 && i + 8 <= p.size) { lat = le32s(p, i) / 1e6; lon = le32s(p, i + 4) / 1e6; i += 8 }
        if (flags and 0x20 != 0) i += 2
        if (flags and 0x40 != 0) i += 2
        val name = if (flags and 0x80 != 0 && i < p.size) cString(p, i, p.size - i).takeIf { it.isNotEmpty() } else null
        return AdvertInfo(key, ts, NODE_TYPES[flags and 0x0F] ?: "Typ ${flags and 0x0F}", name, lat, lon)
    }

    // ------------------------------------------------------------------ Push-Pakete → Protokollzeile

    /**
     * Protokollzeile für ein Push-Paket, z. B. `[LoRa RX] SNR +13.0 dB · RSSI -54 dBm · TransportFlood · GRP_TXT · 0 Hops (12 B) · 14 01 00 …`.
     * [nameOf] löst ein Public-Key-Präfix (hex) in einen Kontaktnamen auf. null = kein Push-Paket.
     */
    fun describe(f: ByteArray, nameOf: (String) -> String? = { null }, hexPreview: Int = 12): String? {
        if (f.isEmpty()) return null
        val code = f[0].toInt() and 0xFF
        val name = PUSH_NAMES[code] ?: return null
        fun keyName(off: Int, len: Int = 32): String {
            if (f.size < off + 6) return "?"
            val hex = (0 until minOf(len, f.size - off)).joinToString("") { "%02x".format(f[off + it]) }
            return nameOf(hex)?.let { "$it (${hex.take(8)})" } ?: hex.take(12)
        }
        return when (code) {
            0x88 -> {
                if (f.size < 4) return "[LoRa RX] zu kurz ${hex(f, f.size)}"
                val snr = f[1] / 4.0; val rssi = f[2].toInt()
                val raw = f.copyOfRange(3, f.size)
                val p = decodeLoraPacket(raw)
                val head = "[LoRa RX] SNR ${fmtSnr(snr)} dB · RSSI $rssi dBm"
                if (p == null) "$head · nicht dekodierbar (${raw.size} B) · ${hex(raw, hexPreview)}"
                else buildString {
                    append(head).append(" · ").append(p.route).append(" · ").append(p.payloadType)
                    append(" · ").append(p.hops).append(if (p.hops == 1) " Hop" else " Hops")
                    p.advert?.let { a ->
                        append(" · ").append(a.nodeType)
                        a.name?.let { append(" „").append(it).append("“") }
                        append(" ").append(a.pubKeyPrefix.take(8))
                    }
                    append(" (").append(p.totalLen).append(" B)")
                    if (hexPreview > 0) append(" · ").append(hex(raw, hexPreview))
                }
            }
            0x80 -> "[Push] ADVERT von ${keyName(1)}"
            0x81 -> "[Push] Pfad aktualisiert: ${keyName(1)}"
            0x82 -> if (f.size >= 9) "[Push] Zustellung bestätigt · ACK ${hex(f.copyOfRange(1, 5), 4).trim()} · ${le32(f, 5)} ms" else "[Push] SEND_CONFIRMED"
            0x83 -> "[Push] Nachricht(en) warten im Companion"
            0x84 -> if (f.size >= 4) "[Push] Rohdaten · SNR ${fmtSnr(f[1] / 4.0)} dB · RSSI ${f[2].toInt()} dBm (${f.size - 4} B)" else "[Push] RAW_DATA"
            0x85 -> "[Push] Login erfolgreich${if (f.size >= 8) " · " + keyName(2, 6) else ""}"
            0x86 -> "[Push] Login abgelehnt${if (f.size >= 8) " · " + keyName(2, 6) else ""}"
            0x87 -> "[Push] Status-Antwort von ${keyName(2, 6)} (${maxOf(0, f.size - 8)} B)"
            0x89 -> describeTrace(f)
            0x8A -> describeNewAdvert(f)
            0x8E -> "[Push] Steuerdaten · SNR ${if (f.size > 1) fmtSnr(f[1] / 4.0) else "?"} dB (${f.size} B)"
            0x8F -> "[Push] Kontakt gelöscht (Speicher voll): ${keyName(1)}"
            0x90 -> "[Push] Kontaktspeicher voll"
            else -> "[Push] $name (${f.size} B)"
        }
    }

    /** TRACE_DATA: [0x89][res][path_len][flags][tag 4][auth 4][path_hashes][path_snrs (path_len >> path_sz)][final snr]. */
    private fun describeTrace(f: ByteArray): String {
        if (f.size < 12) return "[Push] Trace (${f.size} B)"
        val pathLen = f[2].toInt() and 0xFF
        val pathSz = f[3].toInt() and 0x03
        val tag = le32(f, 4)
        val snrOff = 12 + pathLen
        val n = pathLen shr pathSz
        val snrs = (0 until n).mapNotNull { k -> f.getOrNull(snrOff + k)?.let { fmtSnr(it / 4.0) } }
        val last = f.getOrNull(snrOff + n)?.let { fmtSnr(it / 4.0) }
        return "[Push] Trace #%08x · %d Hops · SNR je Hop: %s%s".format(tag, n, snrs.joinToString(" / ").ifEmpty { "—" }, last?.let { " · zuletzt $it dB" } ?: "")
    }

    /** NEW_ADVERT = Kontakt-Frame: [0x8A][pub_key 32][type][flags][out_path_len][out_path 64][name 32]… */
    private fun describeNewAdvert(f: ByteArray): String {
        if (f.size < 1 + 32 + 3 + 64 + 1) return "[Push] Neuer Kontakt (${f.size} B)"
        val key = hex(f.copyOfRange(1, 7), 6).replace(" ", "").take(12)
        val type = NODE_TYPES[f[33].toInt() and 0x0F] ?: "?"
        val name = cString(f, 1 + 32 + 3 + 64, 32)
        return "[Push] Neuer Kontakt: ${name.ifEmpty { "?" }} · $type · $key"
    }

    // ------------------------------------------------------------------ Hilfen

    fun fmtSnr(v: Double): String = String.format(Locale.US, "%+.1f", v)
    fun hex(b: ByteArray, max: Int): String = b.take(max).joinToString(" ") { "%02x".format(it) } + if (b.size > max) " …" else ""
    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, o: Int): Long = (0..3).fold(0L) { acc, k -> acc or ((b[o + k].toLong() and 0xFF) shl (8 * k)) }
    private fun le32s(b: ByteArray, o: Int): Int = le32(b, o).toInt()
    private fun cString(b: ByteArray, off: Int, len: Int): String {
        val end = minOf(b.size, off + len); var z = off
        while (z < end && b[z] != 0.toByte()) z++
        return String(b, off, z - off, StandardCharsets.UTF_8).trim()
    }
}
