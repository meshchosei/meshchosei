package com.meshcore.repeater.service

import com.meshcore.repeater.model.CompanionMessage
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.LiveRepeater
import java.nio.charset.StandardCharsets

/**
 * Companion-Binärprotokoll für die Live-Umgebungssuche (v1.24). Quellen:
 * MeshCore `examples/companion_radio/MyMesh.cpp` (CMD_SEND_CONTROL_DATA, onControlDataRecv, CMD_ADD_UPDATE_CONTACT),
 * `examples/simple_repeater/MyMesh.cpp` (CTL_TYPE_NODE_DISCOVER_REQ/RESP), ZephCore `app/CompanionMesh.cpp` /
 * `app/RepeaterMesh.cpp` (gleiches Format).
 *
 * Ablauf:
 *  1. App -> Companion: `[0x37][0x80][filter = 1<<ADV_TYPE_REPEATER][tag(4, LE)][since(4, LE) = 0]`.
 *     Der Companion sendet das als PAYLOAD_TYPE_CONTROL **Zero-Hop** (nur direkt erreichbare Knoten) und antwortet OK.
 *  2. Jeder Repeater in direkter Reichweite antwortet nach zufälliger Verzögerung (Zero-Hop) mit
 *     `[0x90 | ADV_TYPE_REPEATER][seine Empfangs-SNR×4][tag(4)][pub_key(32)]`.
 *  3. Companion -> App: `PUSH_CODE_CONTROL_DATA [0x8E][SNR×4 (int8)][RSSI (int8)][path_len][payload…]` – SNR/RSSI
 *     sind die beim Companion gemessenen Werte dieser Antwort.
 * Repeater mit `disable_fwd`, versteckte Knoten und ein voller Discover-Limiter antworten nicht.
 */
object CompanionProtocol {
    const val CMD_ADD_UPDATE_CONTACT = 0x09.toByte()
    const val CMD_SEND_CONTROL_DATA = 0x37.toByte()
    const val PUSH_CODE_CONTROL_DATA = 0x8E.toByte()

    const val CTL_TYPE_NODE_DISCOVER_REQ = 0x80
    const val CTL_TYPE_NODE_DISCOVER_RESP = 0x90
    const val ADV_TYPE_REPEATER = 2
    /** MeshCore/ZephCore `OUT_PATH_UNKNOWN`: kein bekannter Pfad -> Flood. */
    const val OUT_PATH_UNKNOWN = 0xFF

    private const val PUB_KEY_SIZE = 32
    private const val MAX_PATH_SIZE = 64
    private const val NAME_SIZE = 32

    /** Suchanfrage nur nach Repeatern, mit vollem Public-Key in der Antwort (prefix_only = 0), ohne „since“-Grenze. */
    fun buildDiscoverRepeatersFrame(tag: Long): ByteArray {
        val f = ByteArray(1 + 1 + 1 + 4 + 4)
        f[0] = CMD_SEND_CONTROL_DATA
        f[1] = CTL_TYPE_NODE_DISCOVER_REQ.toByte()
        f[2] = (1 shl ADV_TYPE_REPEATER).toByte()
        RepeaterProtocol.putLe32(f, 3, tag)
        RepeaterProtocol.putLe32(f, 7, 0L)
        return f
    }

    /**
     * Wertet `PUSH_CODE_CONTROL_DATA` aus. Liefert nur eine Antwort eines **Repeaters** auf genau unsere Suche
     * ([expectedTag]) mit vollem Public-Key – alles andere (andere Knotentypen, fremde/alte Suche, Anfragen,
     * gekürzte Frames) ist null.
     */
    fun parseDiscoverResponse(frame: ByteArray, expectedTag: Long, nowMs: Long = System.currentTimeMillis()): LiveRepeater? {
        if (frame.size < 4 + 6 + PUB_KEY_SIZE || frame[0] != PUSH_CODE_CONTROL_DATA) return null
        val p = 4
        val head = frame[p].toInt() and 0xFF
        if ((head and 0xF0) != CTL_TYPE_NODE_DISCOVER_RESP) return null
        if ((head and 0x0F) != ADV_TYPE_REPEATER) return null
        if (RepeaterProtocol.getLe32(frame, p + 2) != (expectedTag and 0xFFFFFFFFL)) return null
        val key = frame.copyOfRange(p + 6, p + 6 + PUB_KEY_SIZE)
        return LiveRepeater(
            pubKey = key,
            pubKeyHex = RepeaterProtocol.bytesToHex(key),
            snr = frame[1] / 4f,
            rssi = frame[2].toInt(),
            remoteSnr = frame[p + 1] / 4f,
            pathLen = frame[3].toInt() and 0xFF,
            seenAtMs = nowMs
        )
    }

    /**
     * Kontakt im Companion anlegen/aktualisieren, damit `CMD_SEND_LOGIN` ihn findet (der Companion sucht den Login-
     * Empfänger per `lookupContactByPubKey`). Format: `[0x09][pub_key(32)][type][flags][out_path_len][out_path(64)]
     * [name(32)][last_advert(4)]`. `out_path_len = OUT_PATH_UNKNOWN` (0xFF): Mit „direkt“ (0) würde MeshCore den Login nur
     * als Zero-Hop senden (`sendLogin` flutet nur bei OUT_PATH_UNKNOWN); hört der Repeater ihn nicht, gäbe es keinen
     * Flood-Versuch. Der Companion lernt den echten Pfad aus der Antwort selbst.
     */
    fun buildAddRepeaterContactFrame(pubKey: ByteArray, name: String, lastAdvertSecs: Long = 0L, outPathLen: Int = OUT_PATH_UNKNOWN): ByteArray {
        val f = ByteArray(1 + PUB_KEY_SIZE + 3 + MAX_PATH_SIZE + NAME_SIZE + 4)
        var i = 0
        f[i++] = CMD_ADD_UPDATE_CONTACT
        System.arraycopy(pubKey, 0, f, i, minOf(pubKey.size, PUB_KEY_SIZE)); i += PUB_KEY_SIZE
        f[i++] = ADV_TYPE_REPEATER.toByte()
        f[i++] = 0             // flags
        f[i++] = outPathLen.toByte()   // OUT_PATH_UNKNOWN (0xFF): Pfad unbekannt -> der Companion darf fluten
        i += MAX_PATH_SIZE     // out_path leer
        val nb = truncateUtf8(name, NAME_SIZE - 1)
        System.arraycopy(nb, 0, f, i, nb.size); i += NAME_SIZE
        RepeaterProtocol.putLe32(f, i, lastAdvertSecs)
        return f
    }

    /** UTF-8 auf höchstens [max] Bytes kürzen, ohne ein Zeichen zu zerschneiden. */
    private fun truncateUtf8(s: String, max: Int): ByteArray {
        var b = s.toByteArray(StandardCharsets.UTF_8)
        var t = s
        while (b.size > max && t.isNotEmpty()) { t = t.dropLast(1); b = t.toByteArray(StandardCharsets.UTF_8) }
        return b
    }

    // ---- Gerätedaten des Companion-Nodes (v1.25, für den Debug-Bericht) ----
    const val RESP_SELF_INFO = 0x05.toByte()
    const val RESP_DEVICE_INFO = 0x0D.toByte()

    /**
     * `RESP_SELF_INFO`: `[0x05][adv_type][tx_power][max_tx][pub_key(32)][lat(4)][lon(4)][multi_acks][loc_policy]
     * [telemetry][manual_add][freq×1000(4)][bw×1000(4)][sf][cr][name…]`. lat/lon werden übersprungen (siehe
     * [parseSelfInfoPosition]).
     */
    fun parseSelfInfo(f: ByteArray, current: CompanionNodeInfo = CompanionNodeInfo()): CompanionNodeInfo? {
        if (f.size < 4 + PUB_KEY_SIZE || f[0] != RESP_SELF_INFO) return null
        val key = RepeaterProtocol.bytesToHex(f.copyOfRange(4, 4 + PUB_KEY_SIZE))
        var c = current.copy(txPowerDbm = f[2].toInt(), maxTxPowerDbm = f[3].toInt(), publicKeyHex = key)
        if (f.size >= 48) {
            c = c.copy(
                multiAcks = f[44].toInt() and 0xFF, advertLocPolicy = f[45].toInt() and 0xFF,
                telemetryModes = f[46].toInt() and 0xFF, manualAddContacts = f[47].toInt() != 0
            )
        }
        if (f.size >= 58) {
            c = c.copy(
                freqMhz = RepeaterProtocol.getLe32(f, 48) / 1000.0,
                bwKhz = RepeaterProtocol.getLe32(f, 52) / 1000.0,
                sf = f[56].toInt() and 0xFF, cr = f[57].toInt() and 0xFF,
                name = cString(f, 58, f.size - 58)
            )
        }
        return c
    }

    /**
     * Advert-Position aus `RESP_SELF_INFO` (Byte 36–43, int32 ×1e6, vorzeichenbehaftet) → (lat, lon), null bei zu kurzem
     * Frame. Getrennt von [parseSelfInfo], damit der Standort nie in [CompanionNodeInfo] (Debug-Bericht, Protokoll) landet.
     */
    fun parseSelfInfoPosition(f: ByteArray): Pair<Double, Double>? {
        if (f.size < 44 || f[0] != RESP_SELF_INFO) return null
        return RepeaterProtocol.getLe32(f, 36).toInt() / 1_000_000.0 to RepeaterProtocol.getLe32(f, 40).toInt() / 1_000_000.0
    }

    /**
     * `RESP_DEVICE_INFO`: `[0x0D][fw_ver_code][max_contacts/2][max_channels][ble_pin(4)][build_date(12)][model(40)]
     * [version(20)]…`. Die BLE-PIN wird übersprungen.
     */
    fun parseDeviceInfo(f: ByteArray, current: CompanionNodeInfo = CompanionNodeInfo()): CompanionNodeInfo? {
        if (f.size < 4 || f[0] != RESP_DEVICE_INFO) return null
        var c = current.copy(protocolVersion = f[1].toInt() and 0xFF)
        if (f.size >= 4) c = c.copy(maxContacts = (f[2].toInt() and 0xFF) * 2, maxChannels = f[3].toInt() and 0xFF)
        if (f.size >= 20) c = c.copy(buildDate = cString(f, 8, 12))
        if (f.size >= 60) c = c.copy(model = cString(f, 20, 40))
        if (f.size >= 80) c = c.copy(firmwareVersion = cString(f, 60, 20))
        // Byte 80: MeshCore "repeat", ZephCore "offgrid" (v9+); Byte 81: path_hash_mode (v10+, beide Firmwares)
        if (f.size >= 82) c = c.copy(pathHashMode = f[81].toInt() and 0xFF)
        return c
    }

    /** Nullterminierter UTF-8-Text aus einem festen Feld. */
    private fun cString(f: ByteArray, off: Int, len: Int): String {
        if (off >= f.size) return ""
        val end = minOf(f.size, off + len)
        var z = off
        while (z < end && f[z] != 0.toByte()) z++
        return String(f, off, z - off, StandardCharsets.UTF_8).trim()
    }

    // ---- Uhr des Companions (v1.29 Android / v2.0 Linux) ----
    /**
     * Ein Remote-Login trägt die Uhrzeit des Companions als Zeitstempel. Der Repeater verwirft ihn **ohne Antwort**,
     * wenn er nicht neuer ist als der für diese Companion-Identität gespeicherte (MeshCore simple_repeater /
     * ZephCore RepeaterMesh `handleLoginReq`: `sender_timestamp <= client->last_timestamp` → "replay attack").
     * Companions ohne GPS (z. B. ThinkNode M1/ZephCore, real gemessen: 1970-01-01 nach Neustart) kennen die Zeit nur,
     * wenn die App sie setzt – die offizielle MeshCore-App tut das beim Verbinden. CMD_SET_DEVICE_TIME stellt die Uhr
     * nur vorwärts; mit GPS-Zeit ignoriert ZephCore den Wert (antwortet trotzdem OK).
     */
    const val CMD_GET_DEVICE_TIME = 0x05.toByte()
    const val CMD_SET_DEVICE_TIME = 0x06.toByte()
    const val RESP_CURR_TIME = 0x09.toByte()

    fun buildGetDeviceTimeFrame(): ByteArray = byteArrayOf(CMD_GET_DEVICE_TIME)

    /** `[0x06][epoch seconds uint32 LE]` */
    fun buildSetDeviceTimeFrame(epochSecs: Long): ByteArray = ByteArray(5).also {
        it[0] = CMD_SET_DEVICE_TIME
        RepeaterProtocol.putLe32(it, 1, epochSecs)
    }

    /** `RESP_CODE_CURR_TIME [0x09][epoch seconds uint32 LE]` → Sekunden, sonst null. */
    fun parseCurrTime(f: ByteArray): Long? = if (f.size >= 5 && f[0] == RESP_CURR_TIME) RepeaterProtocol.getLe32(f, 1) else null

    /** Uhr des Companions nachstellen? (mehr als [toleranceSecs] hinter der echten Zeit; vorstellen geht nicht) */
    fun clockNeedsSync(companionSecs: Long?, nowSecs: Long, toleranceSecs: Long = 30): Boolean =
        companionSecs == null || companionSecs < nowSecs - toleranceSecs

    // ---- Pfad-Hash-Modus (Companion-Einstellung, v1.29 Android / v2.0 Linux) ----
    /** CMD_SET_PATH_HASH_MODE (61): `[0x3D][0x00][Modus 0..2]` – MeshCore MyMesh.cpp und ZephCore CompanionMesh.cpp gleich. */
    const val CMD_SET_PATH_HASH_MODE = 0x3D.toByte()

    fun buildSetPathHashModeFrame(mode: Int): ByteArray {
        require(mode in 0..2) { "Pfad-Hash-Modus muss 0, 1 oder 2 sein" }
        return byteArrayOf(CMD_SET_PATH_HASH_MODE, 0, mode.toByte())
    }


    // ---- Companion-Konfiguration (v2.0 Linux) – Formate wörtlich MeshCore companion_radio/MyMesh.cpp, ZephCore gleich ----
    const val CMD_SEND_SELF_ADVERT = 0x07.toByte()
    const val CMD_SET_ADVERT_NAME = 0x08.toByte()
    const val CMD_SET_RADIO_PARAMS = 0x0B.toByte()
    const val CMD_SET_RADIO_TX_POWER = 0x0C.toByte()
    const val CMD_RESET_PATH = 0x0D.toByte()
    const val CMD_SET_ADVERT_LATLON = 0x0E.toByte()
    const val CMD_REMOVE_CONTACT = 0x0F.toByte()
    const val CMD_GET_CHANNEL = 0x1F.toByte()
    const val CMD_SET_OTHER_PARAMS = 0x26.toByte()
    const val RESP_CHANNEL_INFO = 0x12.toByte()
    /** Firmware kürzt den Namen auf `node_name[32]` inkl. Nullbyte. */
    const val MAX_NAME_BYTES = 31

    /** `[0x08][Name UTF-8, ≤ 31 Byte]` – an einer Zeichengrenze gekürzt. */
    fun buildSetAdvertNameFrame(name: String): ByteArray {
        val n = name.trim()
        require(n.isNotEmpty()) { "Name darf nicht leer sein" }
        return byteArrayOf(CMD_SET_ADVERT_NAME) + truncateUtf8(n, MAX_NAME_BYTES)
    }

    /**
     * `[0x0B][freq MHz×1000 uint32][bw kHz×1000 uint32][sf][cr]` – Grenzen wie die Firmware: 150–2500 MHz, 7–500 kHz,
     * SF 5–12, CR 5–8. Das optionale „repeat“-Byte (Client-Repeat, v9+) wird nicht gesendet (= aus).
     */
    fun buildSetRadioParamsFrame(freqMhz: Double, bwKhz: Double, sf: Int, cr: Int): ByteArray {
        require(freqMhz in 150.0..2500.0) { "Frequenz muss zwischen 150 und 2500 MHz liegen" }
        require(bwKhz in 7.0..500.0) { "Bandbreite muss zwischen 7 und 500 kHz liegen" }
        require(sf in 5..12) { "Spreading Factor muss 5–12 sein" }
        require(cr in 5..8) { "Coding Rate muss 5–8 sein (4/5 … 4/8)" }
        val f = ByteArray(11)
        f[0] = CMD_SET_RADIO_PARAMS
        RepeaterProtocol.putLe32(f, 1, Math.round(freqMhz * 1000.0))
        RepeaterProtocol.putLe32(f, 5, Math.round(bwKhz * 1000.0))
        f[9] = sf.toByte(); f[10] = cr.toByte()
        return f
    }

    /** `[0x0C][dBm int8]` – Firmware erlaubt −9 … MAX_LORA_TX_POWER (aus SELF_INFO). */
    fun buildSetTxPowerFrame(dbm: Int, maxDbm: Int? = null): ByteArray {
        require(dbm >= -9) { "Sendeleistung muss mindestens −9 dBm sein" }
        require(dbm <= (maxDbm ?: 30)) { "Sendeleistung über dem Maximum des Nodes (${maxDbm ?: 30} dBm)" }
        return byteArrayOf(CMD_SET_RADIO_TX_POWER, dbm.toByte())
    }

    /** `[0x0E][lat×1e6 int32][lon×1e6 int32]` (vorzeichenbehaftet, LE). */
    fun buildSetAdvertLatLonFrame(lat: Double, lon: Double): ByteArray {
        require(lat in -90.0..90.0) { "Breitengrad muss zwischen −90 und 90 liegen" }
        require(lon in -180.0..180.0) { "Längengrad muss zwischen −180 und 180 liegen" }
        val f = ByteArray(9)
        f[0] = CMD_SET_ADVERT_LATLON
        RepeaterProtocol.putLe32(f, 1, Math.round(lat * 1_000_000.0).toInt().toLong() and 0xFFFFFFFFL)
        RepeaterProtocol.putLe32(f, 5, Math.round(lon * 1_000_000.0).toInt().toLong() and 0xFFFFFFFFL)
        return f
    }

    /** `[0x07][1 = Flood, 0 = Zero-Hop]` */
    fun buildSendSelfAdvertFrame(flood: Boolean): ByteArray = byteArrayOf(CMD_SEND_SELF_ADVERT, if (flood) 1 else 0)

    /** `[0x0D][pub_key(32)]` – Pfad des Kontakts vergessen (nächste Nachricht geht per Flood). */
    fun buildResetPathFrame(pubKey: ByteArray): ByteArray {
        require(pubKey.size == PUB_KEY_SIZE) { "Public Key muss 32 Byte lang sein" }
        return byteArrayOf(CMD_RESET_PATH) + pubKey
    }

    /** `[0x0F][pub_key(32)]` – Kontakt im Companion löschen. */
    fun buildRemoveContactFrame(pubKey: ByteArray): ByteArray {
        require(pubKey.size == PUB_KEY_SIZE) { "Public Key muss 32 Byte lang sein" }
        return byteArrayOf(CMD_REMOVE_CONTACT) + pubKey
    }

    /**
     * `[0x26][manual_add][telemetry][advert_loc_policy][multi_acks]` – setzt immer alle vier Felder, daher die
     * übrigen aus SELF_INFO übernehmen (sonst würden Telemetrie/Standort-Policy überschrieben).
     */
    fun buildSetOtherParamsFrame(manualAddContacts: Boolean, telemetryModes: Int, advertLocPolicy: Int, multiAcks: Int): ByteArray =
        byteArrayOf(CMD_SET_OTHER_PARAMS, if (manualAddContacts) 1 else 0, telemetryModes.toByte(), advertLocPolicy.toByte(), multiAcks.toByte())

    /** `[0x1F][Kanal-Index]` */
    fun buildGetChannelFrame(idx: Int): ByteArray = byteArrayOf(CMD_GET_CHANNEL, idx.toByte())

    /**
     * `RESP_CODE_CHANNEL_INFO [0x12][idx][name(32)][secret(16)]` → Index und Name. Der Kanal-Schlüssel wird bewusst
     * nie gelesen oder zurückgegeben. Leerer Name = unbenutzter Kanal-Platz.
     */
    fun parseChannelInfo(f: ByteArray): Pair<Int, String>? {
        if (f.size < 2 + 32 || f[0] != RESP_CHANNEL_INFO) return null
        return (f[1].toInt() and 0xFF) to cString(f, 2, 32)
    }

    // ---- BLE-PIN, Telemetrie, Auto-Add, privater Schlüssel (v2.0 Linux, Formate wie MyMesh.cpp / ZephCore) ----
    const val CMD_EXPORT_PRIVATE_KEY = 0x17.toByte()
    const val CMD_IMPORT_PRIVATE_KEY = 0x18.toByte()
    const val CMD_SET_DEVICE_PIN = 0x25.toByte()
    const val CMD_SET_AUTOADD_CONFIG = 0x3A.toByte()
    const val CMD_GET_AUTOADD_CONFIG = 0x3B.toByte()
    const val RESP_PRIVATE_KEY = 0x0E.toByte()
    const val RESP_DISABLED = 0x0F.toByte()
    const val RESP_AUTOADD_CONFIG = 0x19.toByte()
    const val PRV_KEY_SIZE = 64

    /** Telemetrie-Freigabe je Kategorie (TELEM_MODE_*): 0 = niemand, 1 = nur Favoriten (Kontakt-Flags), 2 = alle. */
    const val TELEM_DENY = 0
    const val TELEM_FAVOURITES = 1
    const val TELEM_ALL = 2

    /** Auto-Add-Bits (CMD_SET_AUTOADD_CONFIG): gelten, wenn „Kontakte manuell hinzufügen“ an ist. */
    const val AUTO_ADD_OVERWRITE_OLDEST = 0x01
    const val AUTO_ADD_CHAT = 0x02
    const val AUTO_ADD_REPEATER = 0x04
    const val AUTO_ADD_ROOM = 0x08
    const val AUTO_ADD_SENSOR = 0x10

    /** `[0x25][PIN uint32 LE]` – 0 (= Firmware-Standard) oder genau sechsstellig 100000–999999. */
    fun buildSetDevicePinFrame(pin: Int): ByteArray {
        require(pin == 0 || pin in 100_000..999_999) { "PIN muss sechsstellig sein (100000–999999) oder 0" }
        val f = ByteArray(5); f[0] = CMD_SET_DEVICE_PIN
        RepeaterProtocol.putLe32(f, 1, pin.toLong())
        return f
    }

    /** Telemetrie-Byte für CMD_SET_OTHER_PARAMS / SELF_INFO: `env << 4 | loc << 2 | base`. */
    fun telemetryByte(base: Int, loc: Int, env: Int): Int {
        require(listOf(base, loc, env).all { it in 0..2 }) { "Telemetrie-Modus muss 0, 1 oder 2 sein" }
        return (env shl 4) or (loc shl 2) or base
    }

    /** Telemetrie-Byte → (Akku & Status, Standort, Sensoren). */
    fun telemetryModesOf(b: Int): Triple<Int, Int, Int> = Triple(b and 0x03, (b shr 2) and 0x03, (b shr 4) and 0x03)

    /** `[0x3A][autoadd_config][max_hops]` (max_hops ≤ 64). */
    fun buildSetAutoaddConfigFrame(config: Int, maxHops: Int): ByteArray {
        require(config in 0..0x1F) { "Auto-Add-Konfiguration ungültig" }
        return byteArrayOf(CMD_SET_AUTOADD_CONFIG, config.toByte(), maxHops.coerceIn(0, 64).toByte())
    }

    fun buildGetAutoaddConfigFrame(): ByteArray = byteArrayOf(CMD_GET_AUTOADD_CONFIG)

    /** `RESP_CODE_AUTOADD_CONFIG [0x19][config][max_hops]` → (config, max_hops). */
    fun parseAutoaddConfig(f: ByteArray): Pair<Int, Int>? =
        if (f.size >= 3 && f[0] == RESP_AUTOADD_CONFIG) (f[1].toInt() and 0xFF) to (f[2].toInt() and 0xFF) else null

    fun buildExportPrivateKeyFrame(): ByteArray = byteArrayOf(CMD_EXPORT_PRIVATE_KEY)

    /** `[0x18][64 Byte Schlüssel]` – die Firmware prüft den Schlüssel (validatePrivateKey) und antwortet OK/ERR. */
    fun buildImportPrivateKeyFrame(key: ByteArray): ByteArray {
        require(key.size == PRV_KEY_SIZE) { "Privater Schlüssel muss 64 Byte (128 Hex-Zeichen) lang sein" }
        return byteArrayOf(CMD_IMPORT_PRIVATE_KEY) + key
    }

    /** `RESP_CODE_PRIVATE_KEY [0x0E][64 Byte]` → Schlüssel, sonst null. Nie protokollieren! */
    fun parsePrivateKey(f: ByteArray): ByteArray? =
        if (f.size >= 1 + PRV_KEY_SIZE && f[0] == RESP_PRIVATE_KEY) f.copyOfRange(1, 1 + PRV_KEY_SIZE) else null

    /** 128 Hex-Zeichen (Leerzeichen, `:` und Zeilenumbrüche erlaubt) → 64 Byte, sonst null. */
    fun parsePrivateKeyHex(text: String): ByteArray? {
        val h = text.filterNot { it.isWhitespace() || it == ':' }
        if (h.length != PRV_KEY_SIZE * 2 || !h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(PRV_KEY_SIZE) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    // ---- Nachrichten senden (Formate wie MeshCore companion_radio/MyMesh.cpp) ----
    const val CMD_SEND_CHANNEL_TXT_MSG = 0x03.toByte()

    /** `[0x03][txt_type=0][Kanal-Index][Zeit(4)][Text]` → RESP_OK bzw. RESP_ERR. */
    fun buildChannelTextFrame(channelIdx: Int, text: String, timestampSecs: Long): ByteArray {
        val head = ByteArray(7)
        head[0] = CMD_SEND_CHANNEL_TXT_MSG
        head[2] = channelIdx.toByte()
        RepeaterProtocol.putLe32(head, 3, timestampSecs)
        return head + text.toByteArray(StandardCharsets.UTF_8)
    }

    /** `[0x02][txt_type=0][Versuch=0][Zeit(4)][Key-Präfix(6)][Text]` → RESP_SENT bzw. RESP_ERR. */
    fun buildDirectTextFrame(pubKey: ByteArray, text: String, timestampSecs: Long): ByteArray {
        require(pubKey.size >= 6) { "Public Key zu kurz" }
        val head = ByteArray(7)
        head[0] = RepeaterProtocol.CMD_SEND_TXT_MSG
        RepeaterProtocol.putLe32(head, 3, timestampSecs)
        return head + pubKey.copyOfRange(0, 6) + text.toByteArray(StandardCharsets.UTF_8)
    }

    // ---- Vom Companion entschlüsselte Nachrichten (Antworten auf CMD_SYNC_NEXT_MESSAGE) ----
    const val RESP_CONTACT_MSG = 0x07.toByte()
    const val RESP_CHANNEL_MSG = 0x08.toByte()
    const val RESP_CONTACT_MSG_V3 = 0x10.toByte()
    const val RESP_CHANNEL_MSG_V3 = 0x11.toByte()
    const val TXT_TYPE_PLAIN = 0
    const val TXT_TYPE_CLI_DATA = 1
    const val TXT_TYPE_SIGNED_PLAIN = 2

    /**
     * Kanal-/Direktnachricht aus der Offline-Queue des Companions:
     *  - 0x07 `[code][prefix(6)][path_len][txt_type][ts(4)][extra][text]`, 0x10 dasselbe mit `[snr×4][res][res]` nach dem Code
     *  - 0x08 `[code][ch_idx][path_len][txt_type][ts(4)][text]`, 0x11 dasselbe mit `[snr×4][res][res]` nach dem Code
     * `extra` = 4 Byte Absender-Präfix bei signierten Nachrichten (txt_type 2). path_len 0xFF = direkt geroutet.
     */
    fun parseCompanionMessage(f: ByteArray, receivedAtMs: Long = System.currentTimeMillis()): CompanionMessage? {
        if (f.isEmpty()) return null
        val code = f[0]
        val v3 = code == RESP_CONTACT_MSG_V3 || code == RESP_CHANNEL_MSG_V3
        val channel = code == RESP_CHANNEL_MSG || code == RESP_CHANNEL_MSG_V3
        if (!v3 && code != RESP_CONTACT_MSG && code != RESP_CHANNEL_MSG) return null
        var i = 1
        var snr: Double? = null
        if (v3) { if (f.size < 4) return null; snr = f[1] / 4.0; i = 4 }
        var chIdx: Int? = null; var prefix: String? = null
        if (channel) { if (f.size < i + 1) return null; chIdx = f[i].toInt() and 0xFF; i += 1 }
        else { if (f.size < i + 6) return null; prefix = RepeaterProtocol.bytesToHex(f.copyOfRange(i, i + 6)); i += 6 }
        if (f.size < i + 6) return null
        val pathLen = f[i].toInt() and 0xFF; i += 1
        val txtType = f[i].toInt() and 0xFF; i += 1
        val ts = RepeaterProtocol.getLe32(f, i); i += 4
        if (!channel && txtType == TXT_TYPE_SIGNED_PLAIN && f.size >= i + 4) i += 4
        val text = if (i < f.size) String(f, i, f.size - i, StandardCharsets.UTF_8).trimEnd('\u0000') else ""
        return CompanionMessage(
            channel = channel, channelIdx = chIdx, senderPrefix = prefix,
            hops = if (pathLen == 0xFF) null else (pathLen and 63), direct = pathLen == 0xFF,
            txtType = txtType, senderTimestamp = ts, text = text, snr = snr, receivedAtMs = receivedAtMs
        )
    }

    // ---- Akku des Companions (Android v2.0; Desktop hat dieselbe Auswertung in DeviceSession) ----
    /** MeshCore companion_radio/MyMesh.cpp: CMD_GET_BATT_AND_STORAGE (20) → RESP_CODE_BATT_AND_STORAGE (12). */
    const val CMD_GET_BATT_AND_STORAGE = 0x14.toByte()
    const val RESP_BATT_AND_STORAGE = 0x0C.toByte()

    fun buildGetBatteryFrame(): ByteArray = byteArrayOf(CMD_GET_BATT_AND_STORAGE)

    /** `[0x0C][millivolts uint16 LE][used_kb uint32][total_kb uint32]` → mV (0 = nicht messbar → null). */
    fun parseBatteryMv(f: ByteArray): Int? {
        if (f.size < 3 || f[0] != RESP_BATT_AND_STORAGE) return null
        val mv = (f[1].toInt() and 0xFF) or ((f[2].toInt() and 0xFF) shl 8)
        return mv.takeIf { it > 0 }
    }

    // ---- Fehlercodes von RESP_ERR (0x01), wörtlich MeshCore companion_radio/MyMesh.cpp ----
    const val CMD_SEND_LOGIN = 0x1A.toByte()

    /** Klartextname eines Companion-Fehlercodes, z. B. 4 -> "BAD_STATE". */
    fun errorName(code: Int): String = when (code) {
        1 -> "UNSUPPORTED_CMD"
        2 -> "NOT_FOUND"
        3 -> "TABLE_FULL"
        4 -> "BAD_STATE"
        5 -> "FILE_IO_ERROR"
        6 -> "ILLEGAL_ARG"
        else -> "UNKNOWN"
    }

    /** Name des zuletzt an den Companion gesendeten Befehls (für das System-Protokoll). */
    fun commandName(cmd: Byte?): String = when (cmd) {
        null -> "—"
        0x01.toByte() -> "APP_START"
        0x02.toByte() -> "SEND_TXT_MSG"
        CMD_SEND_CHANNEL_TXT_MSG -> "SEND_CHANNEL_TXT_MSG"
        0x04.toByte() -> "GET_CONTACTS"
        CMD_ADD_UPDATE_CONTACT -> "ADD_UPDATE_CONTACT"
        0x0A.toByte() -> "SYNC_NEXT_MESSAGE"
        0x16.toByte() -> "DEVICE_QUERY"
        CMD_SEND_LOGIN -> "SEND_LOGIN"
        CMD_SEND_CONTROL_DATA -> "SEND_CONTROL_DATA"
        CMD_SET_PATH_HASH_MODE -> "SET_PATH_HASH_MODE"
        CMD_GET_DEVICE_TIME -> "GET_DEVICE_TIME"
        CMD_SET_DEVICE_TIME -> "SET_DEVICE_TIME"
        0x42.toByte() -> "RUN_CLI_COMMAND"
        else -> "0x%02X".format(cmd.toInt() and 0xFF)
    }

    /**
     * Gehört ein RESP_ERR zum laufenden Login? Nur wenn der zuletzt gesendete Befehl `CMD_SEND_LOGIN` war. Ein Fehler
     * auf einen anderen Befehl (z. B. BAD_STATE auf ein doppeltes GET_CONTACTS) darf den Login nicht abbrechen.
     */
    fun errorBelongsToLogin(lastCommand: Byte?): Boolean = lastCommand == CMD_SEND_LOGIN
}
