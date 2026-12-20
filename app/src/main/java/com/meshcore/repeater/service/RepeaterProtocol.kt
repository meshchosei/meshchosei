package com.meshcore.repeater.service

import com.meshcore.repeater.model.FilterMode
import com.meshcore.repeater.model.FilterDialect
import com.meshcore.repeater.model.FilterDialects
import com.meshcore.repeater.model.FilterCounters
import com.meshcore.repeater.model.FilterStats
import com.meshcore.repeater.model.MeshContact
import java.nio.charset.StandardCharsets
import java.util.Locale

object RepeaterProtocol {

    // === Echte ZephCore / MeshCore CLI-Befehle (RepeaterMesh.cpp & CommonCLI.cpp) ===
    const val CMD_VER = "ver"
    const val CMD_BOARD = "board"
    const val CMD_POWER = "power"
    const val CMD_REBOOT = "reboot"
    const val CMD_POWEROFF = "poweroff"
    const val CMD_START_DFU = "start dfu"
    const val CMD_START_OTA = "start ota"
    const val CMD_STOP_OTA = "stop ota"

    const val CMD_CLOCK = "clock"
    const val CMD_CLOCK_SYNC = "clock sync"
    const val CMD_ADVERT = "advert"
    const val CMD_ADVERT_ZEROHOP = "advert.zerohop"
    const val CMD_NEIGHBORS = "neighbors"
    const val CMD_DISCOVER_NEIGHBORS = "discover.neighbors"

    const val CMD_GET_RADIO = "get radio"
    const val CMD_GET_TX = "get tx"
    const val CMD_GET_FLOOD_MAX = "get flood.max"
    const val CMD_GET_FLOOD_ADVERT_INTERVAL = "get flood.advert.interval"
    const val CMD_GET_LEDS = "get leds"
    const val CMD_GET_GPS = "get gps"
    const val CMD_GET_CAD = "get cad.stats"
    const val CMD_CLEAR_STATS = "clear stats"

    // === Filter & Whitelist Commands (Filter.cpp) ===
    const val CMD_FILTER_STATUS = "filter"
    const val CMD_FILTER_STATS = "filter stats"
    const val CMD_FILTER_ON = "filter on"
    const val CMD_FILTER_OFF = "filter off"
    const val CMD_FILTER_DRYRUN_ON = "filter dryrun on"
    const val CMD_FILTER_DRYRUN_OFF = "filter dryrun off"
    const val CMD_FILTER_MODE_BLACKLIST = "filter mode blacklist"
    const val CMD_FILTER_MODE_WHITELIST = "filter mode whitelist"
    const val CMD_FILTER_MODE_QUERY = "filter mode"
    // ABSICHTLICH in Großbuchstaben: "filter RESET" ist ein Schutz der Firmware gegen versehentliches
    // Löschen aller Filterlisten. Nicht in "filter reset" ändern – muss exakt so gesendet werden.
    const val CMD_FILTER_RESET = "filter RESET"

    fun buildWlChannelAdd(channelOrName: String): String = "filter wl channel add $channelOrName"
    fun buildWlChannelDel(channelOrName: String): String = "filter wl channel del $channelOrName"
    const val CMD_FILTER_WL_CHANNEL_LIST = "filter wl channel list"

    fun buildWlPathAdd(prefixHex: String): String = "filter wl path add $prefixHex"
    fun buildWlPathDel(prefixHex: String): String = "filter wl path del $prefixHex"
    const val CMD_FILTER_WL_PATH_LIST = "filter wl path list"

    // === Blacklist & Content Rules (Filter.cpp) ===
    fun buildChannelAdd(name: String): String = "filter channel add $name"
    fun buildChannelRemove(name: String): String = "filter channel remove $name"
    const val CMD_FILTER_CHANNEL_LIST = "filter channel list"

    fun buildPathAdd(prefixHex: String): String = "filter path add $prefixHex"
    fun buildPathRemove(prefixHex: String): String = "filter path remove $prefixHex"
    const val CMD_FILTER_PATH_LIST = "filter path list"

    fun buildSenderRuleAdd(pattern: String, secs: Int = 0, prob: Int = 100): String =
        if (secs > 0) "filter sender add $pattern $secs $prob" else "filter sender add $pattern"
    fun buildSenderRuleRemove(pattern: String): String = "filter sender remove $pattern"
    const val CMD_FILTER_SENDER_LIST = "filter sender list"

    fun buildTextRuleAdd(pattern: String, secs: Int = 0, prob: Int = 100): String =
        if (secs > 0) "filter text add $pattern $secs $prob" else "filter text add $pattern"
    fun buildTextRuleRemove(pattern: String): String = "filter text remove $pattern"
    const val CMD_FILTER_TEXT_LIST = "filter text list"

    fun buildWatchAdd(name: String): String = "filter watch add $name"
    fun buildWatchRemove(name: String): String = "filter watch remove $name"
    const val CMD_FILTER_WATCH_LIST = "filter watch list"

    fun buildFilterHops(type: Int, maxHops: Int): String = "filter hops $type $maxHops"
    fun buildFilterAge(minutes: Int): String = if (minutes <= 0) "filter age off" else "filter age $minutes"

    // === Radio-Befehle (kommagetrennt nach CommonCLI.cpp) ===
    // tempradio <freq>,<bw>,<sf>,<cr>,<timeout_mins>
    fun buildTempRadio(
        freqMhz: Double,
        bwKhz: Double,
        sf: Int,
        cr: Int, // 5=4/5, 8=4/8
        timeoutMinutes: Int
    ): String = String.format(Locale.US, "tempradio %.3f,%.1f,%d,%d,%d", freqMhz, bwKhz, sf, cr, timeoutMinutes)

    // set radio <freq>,<bw>,<sf>,<cr>
    fun buildSetRadio(
        freqMhz: Double,
        bwKhz: Double,
        sf: Int,
        cr: Int
    ): String = String.format(Locale.US, "set radio %.3f,%.1f,%d,%d", freqMhz, bwKhz, sf, cr)

    fun buildSetTx(powerDbm: Int): String = "set tx $powerDbm"

    // ---- RX-Duty-Cycle (v1.27, nur ZephCore: CommonCLI.cpp "rxduty") ----
    const val CMD_GET_RXDUTY = "get rxduty"
    /**
     * ZephCore `get rxduty` antwortet `> 0` bzw. `> 1` (Präfix entfernt die App vorher); `on`/`off`/`true`/`false`
     * werden ebenfalls verstanden. null = unbekanntes Format bzw. Firmware ohne Variable (Schalter bleibt ausgeblendet).
     */
    fun parseRxDuty(reply: String?): Boolean? = when (reply?.trim()?.removePrefix(">")?.trim()?.lowercase()?.substringBefore(' ')) {
        "1", "on", "true" -> true
        "0", "off", "false" -> false
        else -> null
    }
    /** `set rxduty on|off` (Firmware akzeptiert 0/1/on/off; Antwort `OK - rxduty=1 (reboot to apply)`, wirkt nach Neustart). */
    fun buildSetRxDuty(on: Boolean): String = "set rxduty ${if (on) "on" else "off"}"
    /** Bestätigung von `set rxduty …`: der gemeldete neue Wert, null wenn die Antwort keinen enthält. */
    fun parseSetRxDutyReply(reply: String?): Boolean? = Regex("rxduty=([01])").find(reply.orEmpty())?.groupValues?.get(1)?.let { it == "1" }
    fun buildSetFloodMax(hops: Int): String = "set flood.max $hops"
    fun buildSetFloodAdvertInterval(hours: Int): String = "set flood.advert.interval $hours"
    fun buildSetPassword(newPass: String): String = "password $newPass"


    // =========================================================================
    // MeshCore Companion BLE Protocol Framing (CompanionProtocol.h)
    // =========================================================================
    const val CMD_APP_START = 0x01.toByte()
    const val CMD_SEND_TXT_MSG = 0x02.toByte()
    const val CMD_GET_CONTACTS = 0x04.toByte()
    const val CMD_DEVICE_QUERY = 0x16.toByte()
    const val CMD_SEND_LOGIN = 0x1A.toByte()
    const val CMD_RUN_CLI_COMMAND = 0x42.toByte()

    const val PACKET_OK = 0x00.toByte()
    const val PACKET_ERROR = 0x01.toByte()
    const val PACKET_CONTACT_START = 0x02.toByte()
    const val PACKET_CONTACT = 0x03.toByte()
    const val PACKET_CONTACT_END = 0x04.toByte()
    const val PACKET_SELF_INFO = 0x05.toByte()
    const val PACKET_SENT = 0x06.toByte()
    const val PACKET_DEVICE_INFO = 0x0D.toByte()
    const val PACKET_CONTACT_MSG_V3 = 0x10.toByte()
    const val PACKET_CLI_REPLY = 0x1D.toByte()
    const val PACKET_CONTACT_MSG_V2 = 0x07.toByte()   // RESP_CODE_CONTACT_MSG_RECV (app_ver < 3)
    const val PACKET_NO_MORE_MESSAGES = 0x0A.toByte() // Antwort auf CMD_SYNC_NEXT_MESSAGE bei leerer Queue
    const val PUSH_MSG_WAITING = 0x83.toByte()        // Companion: Nachricht(en) in der Offline-Queue
    const val PUSH_LOGIN_SUCCESS = 0x85.toByte()
    const val PUSH_LOGIN_FAIL = 0x86.toByte()

    const val CMD_SYNC_NEXT_MESSAGE = 0x0A.toByte()

    const val TXT_TYPE_PLAIN = 0.toByte()
    const val TXT_TYPE_CLI_DATA = 1.toByte() // Standard MeshCore Remote-CLI Nachrichtentyp
    const val TXT_TYPE_CLI_COMMAND = 3.toByte()

    const val PUB_KEY_SIZE = 32
    const val MAX_PATH_SIZE = 64

    fun putLe32(buf: ByteArray, offset: Int, v: Long) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
        buf[offset + 2] = ((v shr 16) and 0xFF).toByte()
        buf[offset + 3] = ((v shr 24) and 0xFF).toByte()
    }

    fun getLe32(buf: ByteArray, offset: Int): Long {
        if (offset + 4 > buf.size) return 0L
        return (buf[offset].toLong() and 0xFF) or
                ((buf[offset + 1].toLong() and 0xFF) shl 8) or
                ((buf[offset + 2].toLong() and 0xFF) shl 16) or
                ((buf[offset + 3].toLong() and 0xFF) shl 24)
    }

    fun bytesToHex(bytes: ByteArray, maxBytes: Int = bytes.size): String {
        val limit = minOf(bytes.size, maxBytes)
        val sb = StringBuilder(limit * 2)
        for (i in 0 until limit) {
            sb.append(String.format("%02x", bytes[i]))
        }
        return sb.toString()
    }

    // CMD_SYNC_NEXT_MESSAGE: holt die nächste Nachricht (z. B. Remote-CLI-Antwort) aus der Companion-Offline-Queue
    fun buildSyncNextMessageFrame(): ByteArray = byteArrayOf(CMD_SYNC_NEXT_MESSAGE)

    // Parse RESP_CODE_CONTACT_MSG_RECV (v2): [0x07][6-byte prefix][path_len][txt_type][timestamp(4)][text...]
    fun parseContactMsgV2(data: ByteArray): Pair<ByteArray, String>? {
        if (data.size < 13 || data[0] != PACKET_CONTACT_MSG_V2) return null
        val prefix = data.copyOfRange(1, 7)
        val text = String(data, 13, data.size - 13, StandardCharsets.UTF_8).trimEnd('\u0000', '\r', '\n')
        return prefix to text
    }

    fun buildDeviceQueryFrame(appVer: Int = 3): ByteArray =
        byteArrayOf(CMD_DEVICE_QUERY, (appVer and 0xFF).toByte())

    // CMD_APP_START: cmd(1) + ver(1) + res(2) + timestamp(4) + appName + NUL
    fun buildAppStartFrame(appVer: Int = 3): ByteArray {
        val nameBytes = "RepeaterCfg\u0000".toByteArray(StandardCharsets.UTF_8)
        val frame = ByteArray(8 + nameBytes.size)
        frame[0] = CMD_APP_START
        frame[1] = (appVer and 0xFF).toByte()
        frame[2] = 0
        frame[3] = 0
        putLe32(frame, 4, System.currentTimeMillis() / 1000L)
        System.arraycopy(nameBytes, 0, frame, 8, nameBytes.size)
        return frame
    }

    // CMD_GET_CONTACTS: cmd(1) + since_timestamp(4) = 5 Bytes
    fun buildGetContactsFrame(since: Long = 0L): ByteArray {
        val frame = ByteArray(5)
        frame[0] = CMD_GET_CONTACTS
        putLe32(frame, 1, since)
        return frame
    }

    // CMD_SEND_LOGIN: cmd(1) + pub_key(32) + password(N)
    fun buildLoginFrame(pubKey: ByteArray, password: String): ByteArray {
        val pwBytes = password.toByteArray(StandardCharsets.UTF_8)
        val frame = ByteArray(1 + PUB_KEY_SIZE + pwBytes.size + 1)
        frame[0] = CMD_SEND_LOGIN
        val copyKeyLen = minOf(pubKey.size, PUB_KEY_SIZE)
        System.arraycopy(pubKey, 0, frame, 1, copyKeyLen)
        System.arraycopy(pwBytes, 0, frame, 1 + PUB_KEY_SIZE, pwBytes.size)
        frame[frame.size - 1] = 0.toByte()
        return frame
    }

    // CMD_SEND_TXT_MSG (Remote Admin CLI über Mesh):
    // cmd(1) + txt_type(1) + attempt(1) + timestamp(4) + pub_key_prefix(6) + text(N)
    fun buildRemoteCliFrame(pubKeyPrefix6: ByteArray, command: String): ByteArray {
        val cmdBytes = command.toByteArray(StandardCharsets.UTF_8)
        val frame = ByteArray(1 + 1 + 1 + 4 + 6 + cmdBytes.size)
        var i = 0
        frame[i++] = CMD_SEND_TXT_MSG
        frame[i++] = TXT_TYPE_CLI_DATA // 1
        frame[i++] = 0.toByte() // attempt
        putLe32(frame, i, System.currentTimeMillis() / 1000L)
        i += 4
        val copyLen = minOf(pubKeyPrefix6.size, 6)
        System.arraycopy(pubKeyPrefix6, 0, frame, i, copyLen)
        i += 6
        System.arraycopy(cmdBytes, 0, frame, i, cmdBytes.size)
        return frame
    }

    // CMD_RUN_CLI_COMMAND (Lokal am Companion-Node): cmd(1) + text(N)
    fun buildLocalCliFrame(command: String): ByteArray {
        val cmdBytes = command.toByteArray(StandardCharsets.UTF_8)
        val frame = ByteArray(1 + cmdBytes.size)
        frame[0] = CMD_RUN_CLI_COMMAND
        System.arraycopy(cmdBytes, 0, frame, 1, cmdBytes.size)
        return frame
    }

    // Parse PACKET_CONTACT: [0x03][pub_key(32)][type(1)][flags(1)][out_path_len(1)][out_path(64)][name(32)][last_adv(4)][lat(4)][lon(4)][lastmod(4)]
    fun parseContactFrame(data: ByteArray): MeshContact? {
        if (data.size < 1 + PUB_KEY_SIZE + 1 + 1 + 1 + MAX_PATH_SIZE + 32) return null
        if (data[0] != PACKET_CONTACT) return null

        var offset = 1
        val pubKey = ByteArray(PUB_KEY_SIZE)
        System.arraycopy(data, offset, pubKey, 0, PUB_KEY_SIZE)
        offset += PUB_KEY_SIZE

        val type = data[offset++].toInt() and 0xFF
        val flags = data[offset++].toInt() and 0xFF
        // out_path_len (MeshCore Packet.h): Bits 0–5 = Hop-Anzahl, Bits 6–7 = Hash-Größe − 1.
        // 0xFF = OUT_PATH_UNKNOWN (kein bekannter Pfad -> Flood) -> -1. Ohne Maske würde ein direkter
        // Kontakt mit 2-Byte-Hashes (0x40) fälschlich als "64 Hops" erscheinen.
        val rawPathLen = data[offset++].toInt() and 0xFF
        val outPathLen = if (rawPathLen == 0xFF) -1 else rawPathLen and 0x3F

        offset += MAX_PATH_SIZE // Path bytes überspringen

        // Name: bis zu 32 Bytes nullterminiert
        val nameBytes = ByteArray(32)
        val nameCopyLen = minOf(32, data.size - offset)
        System.arraycopy(data, offset, nameBytes, 0, nameCopyLen)
        offset += 32

        val rawName = String(nameBytes, StandardCharsets.UTF_8).trimEnd('\u0000', ' ')
        val nodeName = if (rawName.isBlank()) "Node-${bytesToHex(pubKey, 4)}" else rawName

        var lastAdv = 0L
        var lat = 0.0
        var lon = 0.0
        if (offset + 12 <= data.size) {
            lastAdv = getLe32(data, offset)
            offset += 4
            val rawLat = getLe32(data, offset).toInt()
            offset += 4
            val rawLon = getLe32(data, offset).toInt()
            lat = rawLat / 1000000.0
            lon = rawLon / 1000000.0
        }

        val fullHex = bytesToHex(pubKey)
        val prefix = fullHex.take(12)

        return MeshContact(
            pubKey = pubKey,
            pubKeyHex = fullHex,
            keyPrefix = prefix,
            type = type,
            flags = flags,
            outPathLen = outPathLen,
            name = nodeName,
            lastAdvertTimestamp = lastAdv,
            gpsLat = lat,
            gpsLon = lon
        )
    }

    // Parse PACKET_CONTACT_MSG_V3: [0x10][SNR*4][0][0][6-byte prefix][path_len][txt_type][timestamp(4)][text...]
    fun parseContactMsgV3(data: ByteArray): Triple<ByteArray, String, Float>? {
        if (data.size < 16 || data[0] != PACKET_CONTACT_MSG_V3) return null
        val snr = (data[1].toInt()).toFloat() / 4.0f
        val prefix = ByteArray(6)
        System.arraycopy(data, 4, prefix, 0, 6)
        val textBytes = ByteArray(data.size - 16)
        System.arraycopy(data, 16, textBytes, 0, textBytes.size)
        val text = String(textBytes, StandardCharsets.UTF_8).trimEnd('\u0000', '\r', '\n')
        return Triple(prefix, text, snr)
    }

    // === Text-Antworten parsen ===
    fun parseVersion(response: String): String? {
        val line = response.lineSequence().firstOrNull { it.contains("zephcore", ignoreCase = true) || it.contains("meshcore", ignoreCase = true) || Regex("""\d+\.\d+\.\d+""").containsMatchIn(it) }
        return line?.trim()
    }

    private val FILTER_ON_RE = Regex("""^filter:?\s+on\b""")
    private val FILTER_OFF_RE = Regex("""^filter:?\s+off\b""")
    private val MODE_RE = Regex("""\bmode:?\s+(whitelist|blacklist)\b""")

    private val SUMMARY_RE = Regex("""^filter (?:on|off):\s*blocked\s*\[(.*)""")
    private val SUMMARY_FIELD_RE = Regex("""\b(hops|rate|channel|hash|malformed):\s*(\d+)""")
    private val AIR_RE = Regex("""^filter:\s*saved airtime\s+(\d+)\s*ms\b""")

    /**
     * Zähler aus der Zusammenfassung von "filter" (v1.22):
     * "filter on: blocked [ hops: 326 | rate: 0 | channel: 0 | hash: 8097 | malformed: 0 ]" (+ " (dry-run)").
     * Erwartet eine kleingeschriebene Zeile ohne ">". Fehlende Felder (z. B. gekürzte Antwort "..") zählen 0;
     * ohne ein einziges Feld -> null (keine Zusammenfassung).
     */
    fun parseFilterCounters(lower: String): FilterCounters? {
        val inner = SUMMARY_RE.find(lower)?.groupValues?.get(1) ?: return null
        val f = SUMMARY_FIELD_RE.findAll(inner).associate { it.groupValues[1] to (it.groupValues[2].toLongOrNull() ?: 0L) }
        if (f.isEmpty()) return null
        return FilterCounters(f["hops"] ?: 0L, f["rate"] ?: 0L, f["channel"] ?: 0L, f["hash"] ?: 0L, f["malformed"] ?: 0L)
    }

    /** "filter stats air": "filter: saved airtime 214500 ms (3m 34s)" -> 214500, "filter: no airtime saved yet" -> 0. */
    fun parseSavedAirtimeMs(lower: String): Long? = when {
        lower.startsWith("filter: no airtime saved") -> 0L
        else -> AIR_RE.find(lower)?.groupValues?.get(1)?.toLongOrNull()
    }

        fun parseFilterStats(text: String, current: FilterStats): FilterStats {
        var updated = current
        val lines = text.lines()
        for (line in lines) {
            val lower = line.trim().removePrefix(">").trim().lowercase(Locale.ROOT)
            parseFilterCounters(lower)?.let { updated = updated.copy(counters = it) }
            parseSavedAirtimeMs(lower)?.let { updated = updated.copy(savedAirtimeMs = it) }
            when {
                // Ein/Aus: "Filter on: Blocked [...]" (Status), "Filter: on" / "Filter: off" (Befehlsantwort)
                // Zusammenfassung (FilterStat::formatSummary) hängt bei aktivem Dry-Run " (dry-run)" an
                FILTER_ON_RE.containsMatchIn(lower) || lower.contains("filter: enabled") || lower.contains("filter is on") -> {
                    updated = updated.copy(filterEnabled = true)
                    if (lower.contains("blocked [")) updated = updated.copy(dryRun = lower.contains("(dry-run)"))
                }
                FILTER_OFF_RE.containsMatchIn(lower) || lower.contains("filter: disabled") || lower.contains("filter is off") -> {
                    updated = updated.copy(filterEnabled = false)
                    if (lower.contains("blocked [")) updated = updated.copy(dryRun = lower.contains("(dry-run)"))
                }
                lower.contains("dryrun: on") || lower.contains("dry-run on") || lower.contains("dryrun: enabled") -> {
                    updated = updated.copy(dryRun = true)
                }
                lower.contains("dryrun: off") || lower.contains("dry-run off") || lower.contains("dryrun: disabled") -> {
                    updated = updated.copy(dryRun = false)
                }
                // Modus: exakt "mode whitelist" bzw. "mode blacklist" (nicht die Hilfe "filter mode [blacklist|whitelist]")
                MODE_RE.find(lower) != null -> {
                    updated = updated.copy(mode = if (MODE_RE.find(lower)!!.groupValues[1] == "whitelist") FilterMode.WHITELIST else FilterMode.BLACKLIST)
                }
            }
        }
        return updated
    }
}

/**
 * CLI-Autocomplete (v1.18): reine, unit-getestete Vorschlagslogik für die Chip-Leiste über dem CLI-Eingabefeld.
 * Datenbasis ist ausschließlich die firmware-geprüfte CLI-Hilfe (`cliHelpCategories`), hier nur als [Entry] gespiegelt.
 */
object CliAutocomplete {

    /**
     * Ein Vorschlag: [syntax] wird angezeigt, [insertText] beim Antippen ins Feld übernommen (nie gesendet).
     * [description] ist der deutsche Schlüssel der Kurzbeschreibung (Anzeige über `tr()`).
     */
    data class Entry(val syntax: String, val insertText: String, val dangerous: Boolean = false, val description: String = "")

    private val DANGEROUS = setOf("reboot", "poweroff", "shutdown", "clkreboot", "erase", "start ota", "start dfu", "filter reset", "dmc reset", "set prv.key",
        // Forks (v1.21): Firmware wechseln/zurückrollen, ganze Regelwerke löschen
        "ota apply", "ota rollback", "ota update", "filter clear", "set cmd.pubkey")

    /**
     * Befehle, die die Firmware nur von der seriellen Konsole annimmt (`sender_timestamp == 0` in
     * MeshCore/ZephCore `CommonCLI.cpp` bzw. `get acl` in `simple_repeater`/`RepeaterMesh`).
     */
    /** Regelbefehle des jhuebert-Filters (FILTER.md), unabhängig von der ZephCore-Filtererkennung (v1.21). */
    val JHUEBERT_FILTER = setOf("filter add", "filter list", "filter get", "filter enable", "filter disable", "filter move", "filter del",
        "filter clear", "filter stats reset", "filter chan list", "filter chan add", "filter chan del", "filter ratelimit",
        "filter ratelimit advert", "filter ratelimit clear")

    private val USB_ONLY = setOf("get prv.key", "erase", "log", "stats-core", "stats-radio", "stats-packets", "set freq", "get acl",
        "set cmd.debug")  // Sweden-Mesh LOU: nur serielle Konsole

    /**
     * Text, der beim Antippen übernommen wird: der Befehl ohne Platzhalter. Erwartet er einen Parameter
     * (`<…>` oder `[…]` in der Syntax), folgt ein Leerzeichen, damit der Wert direkt weitergetippt werden kann.
     */
    fun insertTextFor(syntax: String): String {
        val cut = syntax.indexOfFirst { it == '<' || it == '[' }
        return if (cut < 0) syntax.trim() else syntax.substring(0, cut).trimEnd() + " "
    }

    fun entryFor(syntax: String, dangerousOta: Boolean = false, description: String = ""): Entry {
        val ins = insertTextFor(syntax)
        val key = ins.trim().lowercase(Locale.ROOT)
        return Entry(syntax, ins, dangerousOta || key in DANGEROUS, description)
    }

    /** Befehle, deren Parameter sich bei DMC unterscheiden (Referenz: zephcore-bw2/DMC_FILTER.md §3.4). */
    private val DMC_SIGNATURES = mapOf(
        "filter types" to Entry("dmc types", "dmc types", description = "Listet die Nummern der Pakettypen (0–11) auf."),
        "filter hash" to Entry("dmc hash <1-3>", "dmc hash ", description = "Verwirft Pakete mit kürzerem Pfad-Hash (1–3 Byte); ohne Wert wird die Grenze angezeigt.")
    )

    /**
     * Filter-Vorschlag in der Schreibweise der Firmware (ab 1.19.1-bw2 `dmc …`). Die jhuebert-Regelbefehle
     * bleiben `filter …`. Erst nach [isAvailable] anwenden (dort wird die `filter`-Schreibweise geprüft).
     */
    fun forDialect(e: Entry, dialect: FilterDialect): Entry {
        val key = e.insertText.trim().lowercase(Locale.ROOT)
        if (dialect != FilterDialect.DMC || key in JHUEBERT_FILTER) return e
        DMC_SIGNATURES[key]?.let { return it.copy(dangerous = e.dangerous) }
        // wire() trimmt – das Leerzeichen vor dem Parameter wieder anhängen
        val insert = FilterDialects.wire(e.insertText, dialect)
        return e.copy(syntax = FilterDialects.wire(e.syntax, dialect), insertText = if (e.insertText.endsWith(" ")) "${insert.trimEnd()} " else insert)
    }

    /**
     * Ist der Befehl auf diesem Gerät sinnvoll?
     * - `filter …` nur bei Filter-Unterstützung (Blacklist), `filter wl …`/`filter mode …` nur bei Whitelist-Unterstützung;
     * - serielle Befehle ([USB_ONLY], z. B. `get prv.key`, `log`, `stats-*`, `set freq`) nur bei direkter
     *   USB-Verbindung zum Repeater; remote ignoriert die Firmware sie.
     */
    fun isAvailable(e: Entry, supportsBlacklist: Boolean, supportsWhitelist: Boolean, usbDirect: Boolean): Boolean {
        val cmd = e.insertText.trim().lowercase(Locale.ROOT)
        // jhuebert-Fork: Regelbefehle immer anbieten – die ZephCore-Erkennung per "filter help" greift dort nicht
        if (cmd in JHUEBERT_FILTER) return true
        if (cmd == "filter" || cmd.startsWith("filter ")) {
            val needsWl = cmd.startsWith("filter wl") || cmd.startsWith("filter mode")
            return if (needsWl) supportsWhitelist else supportsBlacklist
        }
        if (cmd in USB_ONLY) return usbDirect
        return true
    }

    /**
     * Vorschläge zur Eingabe [input] (v1.18): alle Befehle, die die Eingabe enthalten, zweistufig alphabetisch:
     * 1. Befehle, die mit der Eingabe **beginnen** (`ver` → `ver`), untereinander alphabetisch;
     * 2. danach alle übrigen Teilwort-Treffer (`ver` → `advert`, `advert.interval`, `get bootloader.ver` …), ebenfalls alphabetisch.
     * Groß-/Kleinschreibung egal, keine Duplikate. Leer bei leerer Eingabe, wenn der einzige Treffer die Eingabe selbst
     * ist (z. B. `get name`), oder wenn schon Parameter eingetippt sind (`set dutycycle 10`).
     */
    fun suggest(input: String, entries: List<Entry>, limit: Int = Int.MAX_VALUE): List<Entry> {
        val unique = entries.distinctBy { it.insertText.lowercase(Locale.ROOT) }
        val q = input.trimStart().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (q.isEmpty()) return emptyList()
        val qt = q.trimEnd()
        fun key(e: Entry) = e.insertText.trim().lowercase(Locale.ROOT)
        // Bereits vollständig übernommener Text (z. B. "set dutycycle ") wird nicht erneut vorgeschlagen.
        val matches = unique.filter { key(it).contains(q) && !(it.insertText.endsWith(" ") && it.insertText.lowercase(Locale.ROOT) == q) }
        if (matches.all { key(it) == qt }) return emptyList()   // nur die Eingabe selbst → nichts mehr anzubieten
        val alpha = compareBy<Entry> { key(it) }.thenBy { it.syntax.lowercase(Locale.ROOT) }
        val (prefix, rest) = matches.partition { key(it).startsWith(q) }
        return (prefix.sortedWith(alpha) + rest.sortedWith(alpha)).take(limit)
    }
}
