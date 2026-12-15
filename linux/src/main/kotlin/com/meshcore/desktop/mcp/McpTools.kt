package com.meshcore.desktop.mcp

import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.MeshBackend
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.model.CompanionSendRules
import org.json.JSONArray
import org.json.JSONObject

enum class ToolAccess { READ, WRITE }

/** Ergebnis eines Tool-Aufrufs: [payload] wird als JSON-Text an die KI gegeben. */
data class ToolResult(val payload: Any, val isError: Boolean = false) {
    fun text(): String = when (payload) {
        is JSONObject -> payload.toString(2)
        is JSONArray -> payload.toString(2)
        else -> payload.toString()
    }
    companion object {
        fun error(msg: String) = ToolResult(JSONObject().put("error", msg), isError = true)
    }
}

class McpTool(
    val name: String,
    val description: String,
    val access: ToolAccess,
    val inputSchema: JSONObject,
    val handler: suspend (JSONObject) -> ToolResult
) {
    fun descriptor(): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("inputSchema", inputSchema)
        .put("annotations", JSONObject()
            .put("readOnlyHint", access == ToolAccess.READ)
            .put("destructiveHint", access == ToolAccess.WRITE)
            .put("openWorldHint", false))
}

/**
 * Die MCP-Tools der KI-Brücke. Lese-Tools laufen sofort; alle steuernden/schreibenden Tools gehen vorher durch den
 * [WriteGuard] (Richtlinie + Bestätigung in der App). Passwörter, privater Schlüssel und Gast-Passwort werden nie
 * ausgegeben.
 */
class McpTools(private val backend: MeshBackend, private val guard: WriteGuard) {

    val tools: List<McpTool> = listOf(
        // ---------------------------------------------------------------- Lesen
        McpTool(
            "list_ports",
            "Listet verfügbare Verbindungen: USB-Seriell-Ports (Linux /dev/ttyUSB*, /dev/ttyACM*; Windows COMn) und optional per BLE-Scan gefundene MeshCore-Nodes.",
            ToolAccess.READ,
            schema(props = JSONObject()
                .put("include_ble", JSONObject().put("type", "boolean").put("description", "Zusätzlich BLE-Scan über BlueZ (dauert einige Sekunden). Standard: false"))
                .put("ble_scan_seconds", JSONObject().put("type", "integer").put("minimum", 2).put("maximum", 15).put("description", "Dauer des BLE-Scans, Standard 4")))
        ) { a ->
            val ports = backend.listPorts(a.optBoolean("include_ble", false), a.optInt("ble_scan_seconds", 4).coerceIn(2, 15) * 1000)
            ToolResult(JSONObject().put("ports", JSONArray(ports.map { p ->
                JSONObject().put("transport", if (p.kind == TransportKind.BLE) "ble" else "usb").put("port", p.id).put("label", p.label)
                    .put("description", p.description).putOpt("vendor_id", p.vendorId?.let { "%04x".format(it) })
                    .putOpt("product_id", p.productId?.let { "%04x".format(it) }).putOpt("rssi", p.rssi)
            })))
        },
        McpTool(
            "get_connection_status",
            "Verbindungsstatus: verbunden?, Transport (usb/ble), erkannte Rolle (direct_repeater / companion), gewählter bzw. eingeloggter Remote-Repeater, Firmware und Board.",
            ToolAccess.READ, schema()
        ) { ToolResult(statusJson(backend.state.value)) },
        McpTool(
            "get_repeater_config",
            "Liest Konfigurationswerte des aktiven Repeaters (USB direkt oder per Companion eingeloggt) mit `get <key>`. Über LoRa ist jeder Wert eine eigene Funkabfrage – nur benötigte Keys anfragen. Geheimnisse (prv.key, guest.password) werden nie gelesen.",
            ToolAccess.READ,
            schema(props = JSONObject()
                .put("keys", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", "z. B. [\"name\",\"radio\",\"tx\"]. Ohne Angabe: name, radio, tx, repeat, advert.interval, flood.advert.interval, flood.max, lat, lon, owner.info"))
                .put("cached", JSONObject().put("type", "boolean").put("description", "true = nur zuletzt gelesene Werte zurückgeben, nichts senden")))
        ) { a ->
            val s = backend.state.value
            if (!s.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv. Erst per USB verbinden oder über einen Companion einloggen (login_repeater).")
            val values = if (a.optBoolean("cached", false)) s.repeaterConfig else backend.readRepeaterConfig(a.optJSONArray("keys")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } })
            ToolResult(JSONObject().put("repeater", s.repeaterName).put("values", JSONObject(values as Map<*, *>)))
        },
        McpTool(
            "get_companion_info",
            "Daten des verbundenen Companion-Nodes (Name, Public Key, Funkparameter, Firmware, Modell) und seine Kontaktliste der Repeater (Name, Key-Präfix, Hops, ob ein Passwort in meshchōsei gespeichert ist).",
            ToolAccess.READ,
            schema(props = JSONObject().put("refresh_contacts", JSONObject().put("type", "boolean").put("description", "Kontaktliste vorher neu laden")))
        ) { a ->
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val contacts = if (a.optBoolean("refresh_contacts", false)) backend.refreshContacts() else s.contacts
            val c = s.companion
            ToolResult(JSONObject()
                .put("companion", JSONObject().put("name", c?.name).put("public_key", c?.publicKeyHex).put("model", c?.model).put("firmware", c?.firmwareVersion)
                    .put("build_date", c?.buildDate).putOpt("freq_mhz", c?.freqMhz).putOpt("bw_khz", c?.bwKhz).putOpt("sf", c?.sf).putOpt("cr", c?.cr)
                    .putOpt("tx_power_dbm", c?.txPowerDbm).putOpt("max_contacts", c?.maxContacts))
                .put("repeaters", JSONArray(contacts.filter { it.isRepeater }.map {
                    JSONObject().put("name", it.name).put("key_prefix", it.pubKeyHex.take(12)).put("hops", if (it.outPathLen < 0 || it.outPathLen == 0xFF) "flood" else it.outPathLen)
                }))
                .put("other_contacts", contacts.count { !it.isRepeater }))
        },
        McpTool(
            "get_companion_config",
            "Alle aktuellen Einstellungen des verbundenen Companion-Nodes: Name, Funkprofil (Frequenz, Bandbreite, SF, CR), Sendeleistung, Advert-Position, Pfad-Hash-Modus, Kontakt-Verhalten, Akku, Kontaktanzahl und Kanalnamen. Kanal-Schlüssel, BLE-PIN und privater Schlüssel werden nie ausgegeben.",
            ToolAccess.READ, schema()
        ) {
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val c = s.companion
            ToolResult(JSONObject()
                .put("name", c?.name).put("public_key", c?.publicKeyHex).put("model", c?.model).put("firmware", c?.firmwareVersion)
                .put("radio", JSONObject().putOpt("freq_mhz", c?.freqMhz).putOpt("bw_khz", c?.bwKhz).putOpt("sf", c?.sf).putOpt("cr", c?.cr)
                    .putOpt("preset", com.meshcore.repeater.model.CompanionConfigRules.presetOf(c)?.label))
                .putOpt("tx_power_dbm", c?.txPowerDbm).putOpt("max_tx_power_dbm", c?.maxTxPowerDbm)
                .putOpt("lat", s.companionPosition?.first).putOpt("lon", s.companionPosition?.second)
                .putOpt("path_hash_mode", c?.pathHashMode)
                .putOpt("manual_add_contacts", c?.manualAddContacts)
                .putOpt("telemetry", c?.telemetryModes?.let { com.meshcore.repeater.service.CompanionProtocol.telemetryModesOf(it) }?.let { (b, l, e) ->
                    val n = listOf("deny", "favourites", "all")
                    JSONObject().put("base", n.getOrElse(b) { "$b" }).put("location", n.getOrElse(l) { "$l" }).put("sensors", n.getOrElse(e) { "$e" })
                })
                .putOpt("autoadd_config", c?.autoaddConfig).putOpt("autoadd_max_hops", c?.autoaddMaxHops)
                .putOpt("battery_mv", s.companionBatteryMv)
                .put("contacts", s.contacts.size).putOpt("max_contacts", c?.maxContacts)
                .put("channels", JSONArray(s.channelNames.toSortedMap().map { (i, n) -> JSONObject().put("index", i).put("name", n) }))
                .put("messages_received", s.messages.size))
        },
        McpTool(
            "set_companion_config",
            "Setzt Einstellungen des Companion-Nodes: name, Funkprofil (freq_mhz + bw_khz + sf + cr nur zusammen), tx_power_dbm, lat + lon (zusammen), path_hash_mode (0–2), manual_add_contacts. Nur angegebene Felder werden geändert. Funkprofil und Sendeleistung brauchen immer eine Bestätigung in der App (der Node kann danach das bisherige Mesh nicht mehr hören).",
            ToolAccess.WRITE,
            schema(props = JSONObject()
                .put("name", JSONObject().put("type", "string").put("description", "Node-Name, höchstens 31 Byte UTF-8"))
                .put("freq_mhz", JSONObject().put("type", "number").put("description", "z. B. 869.618"))
                .put("bw_khz", JSONObject().put("type", "number").put("description", "z. B. 62.5"))
                .put("sf", JSONObject().put("type", "integer").put("minimum", 5).put("maximum", 12))
                .put("cr", JSONObject().put("type", "integer").put("minimum", 5).put("maximum", 8).put("description", "5–8 für 4/5 … 4/8"))
                .put("tx_power_dbm", JSONObject().put("type", "integer"))
                .put("lat", JSONObject().put("type", "number"))
                .put("lon", JSONObject().put("type", "number"))
                .put("path_hash_mode", JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 2))
                .put("manual_add_contacts", JSONObject().put("type", "boolean").put("description", "true = neue Kontakte nur manuell übernehmen")))
        ) { a ->
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val change = companionChangeOf(a)
            if (change.isEmpty) return@McpTool ToolResult.error("Keine Änderung angegeben.")
            val problems = com.meshcore.repeater.model.CompanionConfigRules.validate(change, s.companion)
            if (problems.isNotEmpty()) return@McpTool ToolResult.error(problems.joinToString("; "))
            val req = WriteRequest("set_companion_config", "${change.summary()}  →  Companion ${s.companion?.name ?: ""}".trimEnd(),
                if (change.critical) Risk.CRITICAL else Risk.NORMAL,
                if (change.radio != null) "Mit einem anderen Funkprofil hört der Node das bisherige Mesh nicht mehr." else null)
            guarded(req) {
                val r = backend.setCompanionConfig(change)
                val res = JSONObject().put("ok", r.ok).put("results", JSONArray(r.results.map { (f, e) -> JSONObject().put("field", f).put("ok", e == null).putOpt("error", e) }))
                if (r.ok) ToolResult(res) else ToolResult(res, isError = true)
            }
        },
        McpTool(
            "get_companion_contacts",
            "Kontakte im Companion-Node: Name, Typ (chat/repeater/room/sensor), Key-Präfix, Pfad (Flood/direkt/Hops), letztes Advert. Optional nach Typ oder Name/Key filtern.",
            ToolAccess.READ,
            schema(props = JSONObject()
                .put("type", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "chat", "repeater", "room", "sensor"))))
                .put("query", JSONObject().put("type", "string").put("description", "Teil von Name oder Public Key"))
                .put("refresh", JSONObject().put("type", "boolean").put("description", "Kontaktliste vorher neu laden"))
                .put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 500).put("description", "Standard 200")))
        ) { a ->
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val all = if (a.optBoolean("refresh", false)) backend.refreshContacts() else s.contacts
            val type = a.optString("type", "all").lowercase()
            val q = a.optString("query", "").trim()
            val list = all.filter { c ->
                (type == "all" || com.meshcore.repeater.model.CompanionConfigRules.contactType(c.type).lowercase() == type) &&
                    (q.isEmpty() || c.name.contains(q, true) || c.pubKeyHex.startsWith(q, true))
            }
            val limit = a.optInt("limit", 200).coerceIn(1, 500)
            ToolResult(JSONObject().put("total", all.size).put("matching", list.size).put("contacts", JSONArray(list.take(limit).map { c ->
                JSONObject().put("name", c.name).put("type", com.meshcore.repeater.model.CompanionConfigRules.contactType(c.type).lowercase())
                    .put("key_prefix", c.pubKeyHex.take(12)).put("path", com.meshcore.repeater.model.CompanionConfigRules.pathText(c.outPathLen))
                    .putOpt("last_advert", c.lastAdvertTimestamp.takeIf { it > 0 }?.let { java.time.Instant.ofEpochSecond(it).toString() })
            })))
        },
        McpTool(
            "get_companion_messages",
            "Vom Companion-Node empfangene und entschlüsselte Kanal- und Direktnachrichten dieser Verbindung (Zeit, Kanal bzw. Absender, Hops, SNR, Text). Rein lesend – es wird nichts gesendet.",
            ToolAccess.READ,
            schema(props = JSONObject()
                .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "channel", "direct"))))
                .put("channel", JSONObject().put("type", "integer").put("description", "Nur dieser Kanal-Index"))
                .put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 500).put("description", "Neueste n, Standard 100")))
        ) { a ->
            val s = backend.state.value
            val kind = a.optString("kind", "all")
            val ch = if (a.has("channel")) a.optInt("channel") else null
            val list = s.messages.filter { m ->
                (kind == "all" || (kind == "channel") == m.channel) && (ch == null || m.channelIdx == ch)
            }.takeLast(a.optInt("limit", 100).coerceIn(1, 500))
            ToolResult(JSONObject().put("total", s.messages.size).put("messages", JSONArray(list.map { m ->
                JSONObject().put("received", java.time.Instant.ofEpochMilli(m.receivedAtMs).toString())
                    .put("kind", if (m.channel) "channel" else "direct")
                    .putOpt("channel_index", m.channelIdx).putOpt("channel_name", m.channelIdx?.let { s.channelNames[it] })
                    .putOpt("sender", m.sender).putOpt("sender_key_prefix", m.senderPrefix)
                    .putOpt("sender_name", m.senderPrefix?.let { p -> s.contacts.firstOrNull { it.pubKeyHex.startsWith(p, true) }?.name })
                    .put("route", if (m.direct) "direct" else "flood").putOpt("hops", m.hops).putOpt("snr_db", m.snr)
                    .putOpt("sent_at", m.senderTimestamp.takeIf { it > 0 }?.let { java.time.Instant.ofEpochSecond(it).toString() })
                    .put("text", m.body)
            })))
        },
        McpTool(
            "send_companion_message",
            "Sendet eine Textnachricht über den Companion-Node: in einen Kanal (\"channel\", z. B. \"#test\") oder als Direktnachricht (\"recipient\"). Genau eines von beiden. Höchstens ${CompanionSendRules.MAX_CHARS} Zeichen und einzeilig; zu lange Texte werden abgelehnt, nie gekürzt.",
            ToolAccess.WRITE,
            schema(props = JSONObject()
                .put("text", JSONObject().put("type", "string").put("maxLength", CompanionSendRules.MAX_CHARS))
                .put("channel", JSONObject().put("type", "string").put("description", "Kanalname wie auf dem Node (z. B. \"#test\") oder Kanal-Index"))
                .put("recipient", JSONObject().put("type", "string").put("description", "Kontaktname oder Public-Key-Anfang (mind. 4 Hex-Zeichen)")),
                required = listOf("text"))
        ) { a ->
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val text = a.opt("text") as? String ?: return@McpTool ToolResult.error("Parameter „text“ fehlt.")
            val target = CompanionSendRules.resolve(a.optString("channel", ""), a.optString("recipient", ""), s.channelNames, s.contacts)
            if (target is CompanionSendRules.Target.Invalid) return@McpTool ToolResult.error(target.reason)
            CompanionSendRules.textProblem(text, target is CompanionSendRules.Target.Channel, s.companion?.name)?.let { return@McpTool ToolResult.error(it) }
            val to = when (target) {
                is CompanionSendRules.Target.Channel -> "Kanal ${target.name}"
                is CompanionSendRules.Target.Direct -> "${target.contact.name} (${target.contact.pubKeyHex.take(12)})"
                is CompanionSendRules.Target.Invalid -> ""
            }
            guarded(WriteRequest("send_companion_message", "Nachricht an $to: „$text“", Risk.NORMAL)) {
                val r = backend.sendCompanionMessage(target, text)
                if (r.ok) ToolResult(JSONObject().put("ok", true).put("to", to).put("note", "An den Companion-Node übergeben – keine Zustellbestätigung."))
                else ToolResult.error(r.errors.joinToString("; "))
            }
        },
        McpTool(
            "get_neighbors",
            "Nachbarliste des aktiven Repeaters (`neighbors`): direkt gehörte Repeater mit Key-Präfix, Sekunden seit zuletzt gehört und SNR (dB).",
            ToolAccess.READ, schema()
        ) {
            if (!backend.state.value.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv.")
            val list = backend.readNeighbors()
            ToolResult(JSONObject().put("neighbors", JSONArray(list.map {
                JSONObject().put("key_prefix", it.keyPrefix).putOpt("heard_seconds_ago", it.heardSecondsAgo).putOpt("snr_db", it.snr)
            })))
        },
        McpTool(
            "get_logs",
            "Letzte Einträge des Verbindungs-/CLI-Protokolls von meshchōsei (gesendet, empfangen, System).",
            ToolAccess.READ,
            schema(props = JSONObject().put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 500).put("description", "Anzahl Einträge, Standard 100")))
        ) { a ->
            val list = backend.logs(a.optInt("limit", 100).coerceIn(1, 500))
            ToolResult(JSONObject().put("logs", JSONArray(list.map {
                JSONObject().put("t", java.time.Instant.ofEpochMilli(it.timeMs).toString()).put("dir", it.direction.name.lowercase()).put("category", it.category.name.lowercase()).put("text", it.text)
            })))
        },
        McpTool(
            "export_backup_json",
            "Erstellt ein MeshCore-/PEmesh-kompatibles JSON-Backup des aktiven Repeaters (Variablen + Regionen). Der private Schlüssel ist nie enthalten, das Gast-Passwort als \"XXX\" geschwärzt. Über LoRa dauert das mehrere Minuten.",
            ToolAccess.READ, schema()
        ) {
            if (!backend.state.value.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv.")
            ToolResult(JSONObject(backend.exportBackupJson()))
        },

        // ---------------------------------------------------------------- Steuern & Schreiben
        McpTool(
            "connect_device",
            "Verbindet meshchōsei mit einem Node (USB-Seriell oder BLE). Ein bestehender Link wird vorher getrennt. Erfordert je nach Einstellung eine Bestätigung in der App.",
            ToolAccess.WRITE,
            schema(
                props = JSONObject()
                    .put("port", JSONObject().put("type", "string").put("description", "USB: z. B. /dev/ttyACM0 (Linux) oder COM3 (Windows); BLE: MAC-Adresse (aus list_ports)"))
                    .put("transport", JSONObject().put("type", "string").put("enum", JSONArray(listOf("usb", "ble"))).put("description", "Standard: usb"))
                    .put("baud", JSONObject().put("type", "integer").put("description", "Nur USB, Standard 115200")),
                required = listOf("port")
            )
        ) { a ->
            val port = a.optString("port").trim()
            val kind = if (a.optString("transport", "usb").equals("ble", true)) TransportKind.BLE else TransportKind.USB_SERIAL
            if (kind == TransportKind.USB_SERIAL && !com.meshcore.desktop.transport.SerialTransport.isValidPortId(port))
                return@McpTool ToolResult.error("Ungültiger USB-Port „$port“ (erwartet ${if (com.meshcore.desktop.Platform.windows) "COMn" else "/dev/tty…"}).")
            if (kind == TransportKind.BLE && !Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$").matches(port)) return@McpTool ToolResult.error("Ungültige BLE-Adresse „$port“.")
            guarded(WriteRequest("connect_device", "Verbinden mit ${if (kind == TransportKind.BLE) "BLE" else "USB"} $port", Risk.NORMAL)) {
                val s = backend.connect(kind, port, a.optInt("baud", 115200))
                if (!s.connected) ToolResult.error("Verbindung fehlgeschlagen: ${s.lastError ?: "unbekannt"}") else ToolResult(statusJson(s))
            }
        },
        McpTool(
            "login_repeater",
            "Admin-Login auf einen Remote-Repeater über den verbundenen Companion. Ohne `password` wird das in meshchōsei gespeicherte Passwort verwendet (empfohlen – dann sieht die KI es nie).",
            ToolAccess.WRITE,
            schema(
                props = JSONObject()
                    .put("repeater", JSONObject().put("type", "string").put("description", "Name oder Public-Key-Präfix (mind. 4 Hex-Zeichen) aus get_companion_info"))
                    .put("password", JSONObject().put("type", "string").put("description", "Optional; sonst gespeichertes Passwort")),
                required = listOf("repeater")
            )
        ) { a ->
            val s = backend.state.value
            if (!s.companionActive) return@McpTool ToolResult.error("Kein Companion-Node verbunden.")
            val target = a.optString("repeater").trim()
            if (target.isEmpty()) return@McpTool ToolResult.error("Parameter „repeater“ fehlt.")
            guarded(WriteRequest("login_repeater", "Admin-Login auf Repeater „$target“", Risk.NORMAL, remote = true)) {
                val r = backend.loginRepeater(target, a.optString("password", "").ifEmpty { null })
                if (r.loggedIn) ToolResult(statusJson(r)) else ToolResult.error(r.lastError ?: r.loginStatus)
            }
        },
        McpTool(
            "set_repeater_param",
            "Setzt eine Variable des aktiven Repeaters (`set <key> <value>`), z. B. name, owner.info, advert.interval, flood.max, lat, lon. Kritische Werte (radio, tx, repeat, …) brauchen immer eine Bestätigung in der App; prv.key und Passwörter sind gesperrt.",
            ToolAccess.WRITE,
            schema(
                props = JSONObject()
                    .put("key", JSONObject().put("type", "string").put("description", "Variablenname, z. B. \"advert.interval\""))
                    .put("value", JSONObject().put("type", "string").put("description", "Neuer Wert als Text, z. B. \"240\"; radio als \"869.618,62.5,8,8\"")),
                required = listOf("key", "value")
            )
        ) { a ->
            val s = backend.state.value
            if (!s.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv.")
            val req = WriteGuard.classifySetParam(a.optString("key"), a.optString("value"), remote = s.role == DeviceRole.COMPANION)
            guarded(req.copy(summary = "${req.summary}  →  ${s.repeaterName}")) {
                val key = a.optString("key").trim().lowercase()
                // gleiche Regel wie die Oberfläche: gps → "gps on|off", sonst "set <key> <wert>"
                val r = backend.runCli(com.meshcore.desktop.session.RepeaterValueRules.setCommand(key, a.optString("value")))
                if (r.ok) ToolResult(JSONObject().put("ok", true).put("reply", r.reply)) else ToolResult.error(r.error ?: "keine Antwort")
            }
        },
        McpTool(
            "send_advert",
            "Lässt den aktiven Repeater ein Advert senden: \"flood\" (über das ganze Mesh, Standard) oder \"zerohop\" (nur direkte Nachbarn).",
            ToolAccess.WRITE,
            schema(props = JSONObject().put("mode", JSONObject().put("type", "string").put("enum", JSONArray(listOf("flood", "zerohop")))))
        ) { a ->
            val s = backend.state.value
            if (!s.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv.")
            val cmd = if (a.optString("mode", "flood") == "zerohop") "advert.zerohop" else "advert"
            guarded(WriteRequest("send_advert", "$cmd  →  ${s.repeaterName}", Risk.NORMAL, remote = s.role == DeviceRole.COMPANION)) {
                val r = backend.runCli(cmd)
                if (r.ok) ToolResult(JSONObject().put("ok", true).put("reply", r.reply)) else ToolResult.error(r.error ?: "keine Antwort")
            }
        },
        McpTool(
            "reboot_device",
            "Startet den aktiven Repeater neu (`reboot`). Immer bestätigungspflichtig. Bei USB-direkt bricht die Verbindung danach ab, bei Remote-Repeatern ist ein erneuter Login nötig.",
            ToolAccess.WRITE, schema()
        ) {
            val s = backend.state.value
            if (!s.repeaterActive) return@McpTool ToolResult.error("Kein Repeater aktiv.")
            val remote = s.role == DeviceRole.COMPANION
            guarded(WriteRequest("reboot_device", "reboot  →  ${s.repeaterName}", Risk.CRITICAL,
                if (remote) "Der Remote-Repeater startet neu und ist einige Sekunden nicht erreichbar; danach erneut einloggen." else "Die USB-Verbindung bricht beim Neustart ab.", remote)) {
                val r = backend.runCli("reboot", 3000L)
                // Viele Firmwares antworten vor dem Neustart nicht mehr – fehlende Antwort ist kein Fehler
                ToolResult(JSONObject().put("ok", true).put("reply", r.reply ?: "(keine Antwort – Neustart läuft)"))
            }
        }
    )

    private val byName = tools.associateBy { it.name }

    fun find(name: String): McpTool? = byName[name]

    suspend fun call(name: String, args: JSONObject): ToolResult {
        val t = byName[name] ?: return ToolResult.error("Unbekanntes Tool „$name“.")
        return try { t.handler(args) } catch (e: IllegalArgumentException) {
            ToolResult.error(e.message ?: "Ungültige Argumente")
        } catch (e: Exception) {
            ToolResult.error("Interner Fehler: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** MCP-Argumente → Änderung (fehlende Felder = unverändert). Funkprofil nur vollständig. */
    private fun companionChangeOf(a: JSONObject): com.meshcore.repeater.model.CompanionConfigChange {
        val radioKeys = listOf("freq_mhz", "bw_khz", "sf", "cr")
        val radio = when {
            radioKeys.all { a.has(it) } -> com.meshcore.repeater.model.RadioParams(a.getDouble("freq_mhz"), a.getDouble("bw_khz"), a.getInt("sf"), a.getInt("cr"))
            radioKeys.any { a.has(it) } -> throw IllegalArgumentException("Funkprofil nur vollständig angeben: freq_mhz, bw_khz, sf und cr")
            else -> null
        }
        return com.meshcore.repeater.model.CompanionConfigChange(
            name = a.optString("name", "").takeIf { a.has("name") },
            radio = radio,
            txPowerDbm = if (a.has("tx_power_dbm")) a.getInt("tx_power_dbm") else null,
            lat = if (a.has("lat")) a.getDouble("lat") else null,
            lon = if (a.has("lon")) a.getDouble("lon") else null,
            pathHashMode = if (a.has("path_hash_mode")) a.getInt("path_hash_mode") else null,
            manualAddContacts = if (a.has("manual_add_contacts")) a.getBoolean("manual_add_contacts") else null,
        )
    }

    private suspend fun guarded(req: WriteRequest, block: suspend () -> ToolResult): ToolResult =
        when (val d = guard.authorize(req)) {
            is GuardDecision.Allowed -> block()
            is GuardDecision.Denied -> ToolResult(JSONObject().put("error", d.reason).put("denied", true).put("action", req.summary), isError = true)
        }

    companion object {
        fun schema(props: JSONObject = JSONObject(), required: List<String> = emptyList()): JSONObject = JSONObject()
            .put("type", "object").put("properties", props).put("additionalProperties", false)
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }

        fun statusJson(s: SessionState): JSONObject = JSONObject()
            .put("connected", s.connected)
            .put("connecting", s.connecting)
            .putOpt("transport", s.transport?.let { if (it == TransportKind.BLE) "ble" else "usb" })
            .putOpt("port", s.portLabel)
            .put("role", when (s.role) { DeviceRole.DIRECT_REPEATER -> "direct_repeater"; DeviceRole.COMPANION -> "companion"; DeviceRole.UNKNOWN -> "unknown" })
            .put("companion_active", s.companionActive)
            .put("repeater_active", s.repeaterActive)
            .putOpt("companion_name", s.companion?.name?.takeIf { it.isNotEmpty() })
            .putOpt("target_repeater", s.target?.let { JSONObject().put("name", it.name).put("key_prefix", it.pubKeyHex.take(12)) })
            .put("logged_in", s.loggedIn)
            .putOpt("login_status", s.loginStatus.takeIf { it.isNotEmpty() })
            .putOpt("firmware", s.firmware.takeIf { it.isNotEmpty() })
            .putOpt("board", s.board.takeIf { it.isNotEmpty() })
            .putOpt("last_error", s.lastError)
    }
}
