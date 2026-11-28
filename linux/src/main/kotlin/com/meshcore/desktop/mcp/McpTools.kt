package com.meshcore.desktop.mcp

import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.MeshBackend
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.TransportKind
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
            "Listet verfügbare Verbindungen: USB-Seriell-Ports (/dev/ttyUSB*, /dev/ttyACM*) und optional per BLE-Scan gefundene MeshCore-Nodes.",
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
                    .put("port", JSONObject().put("type", "string").put("description", "USB: z. B. /dev/ttyACM0; BLE: MAC-Adresse (aus list_ports)"))
                    .put("transport", JSONObject().put("type", "string").put("enum", JSONArray(listOf("usb", "ble"))).put("description", "Standard: usb"))
                    .put("baud", JSONObject().put("type", "integer").put("description", "Nur USB, Standard 115200")),
                required = listOf("port")
            )
        ) { a ->
            val port = a.optString("port").trim()
            val kind = if (a.optString("transport", "usb").equals("ble", true)) TransportKind.BLE else TransportKind.USB_SERIAL
            if (kind == TransportKind.USB_SERIAL && !port.startsWith("/dev/")) return@McpTool ToolResult.error("Ungültiger USB-Port „$port“ (erwartet /dev/tty…).")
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
