package com.meshcore.repeater.mcp

import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionConfigRules
import com.meshcore.repeater.model.CompanionMessage
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.CompanionSendRules
import com.meshcore.repeater.model.CompanionWriteResult
import com.meshcore.repeater.model.MeshContact
import com.meshcore.repeater.model.RadioParams
import com.meshcore.repeater.service.CompanionProtocol
import org.json.JSONArray
import org.json.JSONObject

/** Momentaufnahme dessen, was die Brücke über die laufende Verbindung wissen darf (keine Schlüssel, keine PIN). */
data class CompanionSnapshot(
    val connected: Boolean = false,
    /** "ble" oder "usb" */
    val transport: String? = null,
    val deviceLabel: String? = null,
    val isCompanion: Boolean = false,
    val isDirectRepeater: Boolean = false,
    val info: CompanionNodeInfo? = null,
    val position: Pair<Double, Double>? = null,
    val batteryMv: Int? = null,
    val contacts: List<MeshContact> = emptyList(),
    val channelNames: Map<Int, String> = emptyMap(),
    val messages: List<CompanionMessage> = emptyList(),
    val targetRepeater: String? = null,
    val remoteLoggedIn: Boolean = false,
) {
    val companionActive: Boolean get() = connected && isCompanion && !isDirectRepeater
}

/** Das ViewModel stellt der Brücke diese Schnittstelle bereit (Android-frei, damit testbar). */
interface CompanionMcpBackend {
    fun snapshot(): CompanionSnapshot
    suspend fun refreshContacts(): List<MeshContact>
    suspend fun setCompanionConfig(change: CompanionConfigChange): CompanionWriteResult
    suspend fun sendCompanionAdvert(flood: Boolean): CompanionWriteResult
    /** Ziel und Text sind bereits mit [CompanionSendRules] geprüft. */
    suspend fun sendCompanionMessage(target: CompanionSendRules.Target, text: String): CompanionWriteResult
}

/**
 * Die MCP-Werkzeuge der Android-Brücke. Lese-Tools laufen sofort; schreibende gehen durch den [McpWriteGuard].
 * Privater Schlüssel, BLE-PIN und Kanal-Schlüssel sind strukturell nicht erreichbar (kein Tool, kein Feld).
 */
class CompanionMcpTools(private val backend: () -> CompanionMcpBackend?, private val guard: McpWriteGuard) : McpToolbox {

    private fun noApp() = ToolResult.error("meshchōsei ist auf dem Smartphone nicht aktiv (App geschlossen).")
    private fun noCompanion() = ToolResult.error("Kein Companion-Node mit dem Smartphone verbunden (BLE oder USB).")

    override val tools: List<McpTool> = listOf(
        McpTool(
            "get_connection_status",
            "Verbindungsstatus des Smartphones: verbunden?, Transport (ble/usb), Rolle (companion / direct_repeater), Node-Name, Firmware, gewählter Remote-Repeater.",
            ToolAccess.READ, McpTool.schema()
        ) { val b = backend() ?: return@McpTool noApp(); ToolResult(statusJson(b.snapshot())) },
        McpTool(
            "get_companion_config",
            "Alle aktuellen Einstellungen des gekoppelten Companion-Nodes: Name, Funkprofil (Frequenz, Bandbreite, SF, CR), Sendeleistung, Advert-Position, Pfad-Hash-Modus, Kontakt-Verhalten, Telemetrie, Akku, Kontaktanzahl und Kanalnamen. Kanal-Schlüssel, BLE-PIN und privater Schlüssel werden nie ausgegeben.",
            ToolAccess.READ, McpTool.schema()
        ) {
            val s = backend()?.snapshot() ?: return@McpTool noApp()
            if (!s.companionActive) return@McpTool noCompanion()
            ToolResult(configJson(s))
        },
        McpTool(
            "set_companion_config",
            "Setzt Einstellungen des Companion-Nodes: name, Funkprofil (freq_mhz + bw_khz + sf + cr nur zusammen), tx_power_dbm, lat + lon (zusammen), path_hash_mode (0–2), manual_add_contacts. Nur angegebene Felder werden geändert. Nur wenn schreibende Werkzeuge in der App freigegeben sind; jede Änderung muss auf dem Smartphone bestätigt werden.",
            ToolAccess.WRITE,
            McpTool.schema(props = JSONObject()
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
            val b = backend() ?: return@McpTool noApp()
            val s = b.snapshot()
            if (!s.companionActive) return@McpTool noCompanion()
            val change = changeOf(a)
            if (change.isEmpty) return@McpTool ToolResult.error("Keine Änderung angegeben.")
            val problems = CompanionConfigRules.validate(change, s.info)
            if (problems.isNotEmpty()) return@McpTool ToolResult.error(problems.joinToString("; "))
            val req = McpWriteRequest("set_companion_config", "${change.summary()}  →  Companion ${s.info?.name ?: ""}".trimEnd(), change.critical,
                if (change.radio != null) "Mit einem anderen Funkprofil hört der Node das bisherige Mesh nicht mehr." else null)
            guarded(req) {
                val r = b.setCompanionConfig(change)
                val res = JSONObject().put("ok", r.ok).put("results", JSONArray(r.results.map { (f, e) -> JSONObject().put("field", f).put("ok", e == null).putOpt("error", e) }))
                if (r.ok) ToolResult(res) else ToolResult(res, isError = true)
            }
        },
        McpTool(
            "get_companion_contacts",
            "Kontakte im Companion-Node: Name, Typ (chat/repeater/room/sensor), Key-Präfix, Pfad (Flood/direkt/Hops), letztes Advert. Optional nach Typ oder Name/Key filtern.",
            ToolAccess.READ,
            McpTool.schema(props = JSONObject()
                .put("type", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "chat", "repeater", "room", "sensor"))))
                .put("query", JSONObject().put("type", "string").put("description", "Teil von Name oder Public Key"))
                .put("refresh", JSONObject().put("type", "boolean").put("description", "Kontaktliste vorher neu vom Node laden"))
                .put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 500).put("description", "Standard 200")))
        ) { a ->
            val b = backend() ?: return@McpTool noApp()
            val s = b.snapshot()
            if (!s.companionActive) return@McpTool noCompanion()
            val all = if (a.optBoolean("refresh", false)) b.refreshContacts() else s.contacts
            val type = a.optString("type", "all").lowercase()
            val q = a.optString("query", "").trim()
            val list = all.filter { c ->
                (type == "all" || CompanionConfigRules.contactType(c.type).lowercase() == type) &&
                    (q.isEmpty() || c.name.contains(q, true) || c.pubKeyHex.startsWith(q, true))
            }
            val limit = a.optInt("limit", 200).coerceIn(1, 500)
            ToolResult(JSONObject().put("total", all.size).put("matching", list.size).put("contacts", JSONArray(list.take(limit).map { c ->
                JSONObject().put("name", c.name).put("type", CompanionConfigRules.contactType(c.type).lowercase())
                    .put("key_prefix", c.pubKeyHex.take(12)).put("path", CompanionConfigRules.pathText(c.outPathLen))
                    .putOpt("last_advert", c.lastAdvertTimestamp.takeIf { it > 0 }?.let { isoSeconds(it) })
            })))
        },
        McpTool(
            "get_companion_messages",
            "Vom Companion-Node empfangene und entschlüsselte Kanal- und Direktnachrichten dieser Verbindung (Zeit, Kanal bzw. Absender, Hops, SNR, Text). Rein lesend – es wird nichts gesendet.",
            ToolAccess.READ,
            McpTool.schema(props = JSONObject()
                .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("all", "channel", "direct"))))
                .put("channel", JSONObject().put("type", "integer").put("description", "Nur dieser Kanal-Index"))
                .put("limit", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 500).put("description", "Neueste n, Standard 100")))
        ) { a ->
            val s = backend()?.snapshot() ?: return@McpTool noApp()
            val kind = a.optString("kind", "all")
            val ch = if (a.has("channel")) a.getInt("channel") else null
            val list = s.messages.filter { m -> (kind == "all" || (kind == "channel") == m.channel) && (ch == null || m.channelIdx == ch) }
                .takeLast(a.optInt("limit", 100).coerceIn(1, 500))
            ToolResult(JSONObject().put("total", s.messages.size).put("messages", JSONArray(list.map { m ->
                JSONObject().put("received", isoMillis(m.receivedAtMs))
                    .put("kind", if (m.channel) "channel" else "direct")
                    .putOpt("channel_index", m.channelIdx).putOpt("channel_name", m.channelIdx?.let { s.channelNames[it] })
                    .putOpt("sender", m.sender).putOpt("sender_key_prefix", m.senderPrefix)
                    .putOpt("sender_name", m.senderPrefix?.let { p -> s.contacts.firstOrNull { it.pubKeyHex.startsWith(p, true) }?.name })
                    .put("route", if (m.direct) "direct" else "flood").putOpt("hops", m.hops).putOpt("snr_db", m.snr)
                    .putOpt("sent_at", m.senderTimestamp.takeIf { it > 0 }?.let { isoSeconds(it) })
                    .put("text", m.body)
            })))
        },
        McpTool(
            "send_companion_message",
            "Sendet eine Textnachricht über den Companion-Node: in einen Kanal (\"channel\", z. B. \"#test\") oder als Direktnachricht (\"recipient\"). Genau eines von beiden. Höchstens ${CompanionSendRules.MAX_CHARS} Zeichen und einzeilig; zu lange Texte werden abgelehnt, nie gekürzt. Bestätigungspflichtig auf dem Smartphone.",
            ToolAccess.WRITE,
            McpTool.schema(props = JSONObject()
                .put("text", JSONObject().put("type", "string").put("maxLength", CompanionSendRules.MAX_CHARS))
                .put("channel", JSONObject().put("type", "string").put("description", "Kanalname wie auf dem Node (z. B. \"#test\") oder Kanal-Index"))
                .put("recipient", JSONObject().put("type", "string").put("description", "Kontaktname oder Public-Key-Anfang (mind. 4 Hex-Zeichen)")),
                required = listOf("text"))
        ) { a ->
            val b = backend() ?: return@McpTool noApp()
            val s = b.snapshot()
            if (!s.companionActive) return@McpTool noCompanion()
            val text = a.opt("text") as? String ?: return@McpTool ToolResult.error("Parameter „text“ fehlt.")
            val target = CompanionSendRules.resolve(a.optString("channel", ""), a.optString("recipient", ""), s.channelNames, s.contacts)
            if (target is CompanionSendRules.Target.Invalid) return@McpTool ToolResult.error(target.reason)
            CompanionSendRules.textProblem(text, target is CompanionSendRules.Target.Channel, s.info?.name)?.let { return@McpTool ToolResult.error(it) }
            val to = when (target) {
                is CompanionSendRules.Target.Channel -> "Kanal ${target.name}"
                is CompanionSendRules.Target.Direct -> "${target.contact.name} (${target.contact.pubKeyHex.take(12)})"
                is CompanionSendRules.Target.Invalid -> ""
            }
            guarded(McpWriteRequest("send_companion_message", "Nachricht an $to: „$text“")) {
                val r = b.sendCompanionMessage(target, text)
                if (r.ok) ToolResult(JSONObject().put("ok", true).put("to", to).put("note", "An den Companion-Node übergeben – keine Zustellbestätigung."))
                else ToolResult.error(r.errors.joinToString("; "))
            }
        },
        McpTool(
            "send_companion_advert",
            "Lässt den Companion-Node ein Advert senden: \"flood\" (über das ganze Mesh) oder \"zerohop\" (nur direkte Nachbarn, Standard). Bestätigungspflichtig auf dem Smartphone.",
            ToolAccess.WRITE,
            McpTool.schema(props = JSONObject().put("mode", JSONObject().put("type", "string").put("enum", JSONArray(listOf("flood", "zerohop")))))
        ) { a ->
            val b = backend() ?: return@McpTool noApp()
            val s = b.snapshot()
            if (!s.companionActive) return@McpTool noCompanion()
            val flood = a.optString("mode", "zerohop") == "flood"
            guarded(McpWriteRequest("send_companion_advert", "Advert senden (${if (flood) "Flood" else "Zero-Hop"})  →  Companion ${s.info?.name ?: ""}".trimEnd())) {
                val r = b.sendCompanionAdvert(flood)
                if (r.ok) ToolResult(JSONObject().put("ok", true)) else ToolResult.error(r.errors.joinToString("; "))
            }
        }
    )

    private suspend fun guarded(req: McpWriteRequest, block: suspend () -> ToolResult): ToolResult {
        val reason = guard.authorize(req) ?: return block()
        return ToolResult(JSONObject().put("error", reason).put("denied", true).put("action", req.summary), isError = true, denied = true)
    }

    companion object {
        private fun isoSeconds(s: Long) = java.time.Instant.ofEpochSecond(s).toString()
        private fun isoMillis(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString()

        /** MCP-Argumente → Änderung (fehlende Felder = unverändert). Funkprofil nur vollständig. */
        fun changeOf(a: JSONObject): CompanionConfigChange {
            val radioKeys = listOf("freq_mhz", "bw_khz", "sf", "cr")
            val radio = when {
                radioKeys.all { a.has(it) } -> RadioParams(a.getDouble("freq_mhz"), a.getDouble("bw_khz"), a.getInt("sf"), a.getInt("cr"))
                radioKeys.any { a.has(it) } -> throw IllegalArgumentException("Funkprofil nur vollständig angeben: freq_mhz, bw_khz, sf und cr")
                else -> null
            }
            return CompanionConfigChange(
                name = if (a.has("name")) a.getString("name") else null,
                radio = radio,
                txPowerDbm = if (a.has("tx_power_dbm")) a.getInt("tx_power_dbm") else null,
                lat = if (a.has("lat")) a.getDouble("lat") else null,
                lon = if (a.has("lon")) a.getDouble("lon") else null,
                pathHashMode = if (a.has("path_hash_mode")) a.getInt("path_hash_mode") else null,
                manualAddContacts = if (a.has("manual_add_contacts")) a.getBoolean("manual_add_contacts") else null,
            )
        }

        fun statusJson(s: CompanionSnapshot): JSONObject = JSONObject()
            .put("connected", s.connected)
            .putOpt("transport", s.transport)
            .putOpt("device", s.deviceLabel)
            .put("role", when { !s.connected -> "none"; s.isDirectRepeater -> "direct_repeater"; s.isCompanion -> "companion"; else -> "unknown" })
            .put("companion_active", s.companionActive)
            .putOpt("companion_name", s.info?.name?.takeIf { it.isNotEmpty() })
            .putOpt("firmware", s.info?.firmwareVersion?.takeIf { it.isNotEmpty() })
            .putOpt("model", s.info?.model?.takeIf { it.isNotEmpty() })
            .putOpt("target_repeater", s.targetRepeater)
            .put("remote_logged_in", s.remoteLoggedIn)
            .put("host", "android")

        fun configJson(s: CompanionSnapshot): JSONObject {
            val c = s.info
            return JSONObject()
                .put("name", c?.name).put("public_key", c?.publicKeyHex).put("model", c?.model).put("firmware", c?.firmwareVersion)
                .put("radio", JSONObject().putOpt("freq_mhz", c?.freqMhz).putOpt("bw_khz", c?.bwKhz).putOpt("sf", c?.sf).putOpt("cr", c?.cr)
                    .putOpt("preset", CompanionConfigRules.presetOf(c)?.label))
                .putOpt("tx_power_dbm", c?.txPowerDbm).putOpt("max_tx_power_dbm", c?.maxTxPowerDbm)
                .putOpt("lat", s.position?.first).putOpt("lon", s.position?.second)
                .putOpt("path_hash_mode", c?.pathHashMode)
                .putOpt("manual_add_contacts", c?.manualAddContacts)
                .putOpt("telemetry", c?.telemetryModes?.let { CompanionProtocol.telemetryModesOf(it) }?.let { (b, l, e) ->
                    val n = listOf("deny", "favourites", "all")
                    JSONObject().put("base", n.getOrElse(b) { "$b" }).put("location", n.getOrElse(l) { "$l" }).put("sensors", n.getOrElse(e) { "$e" })
                })
                .putOpt("autoadd_config", c?.autoaddConfig).putOpt("autoadd_max_hops", c?.autoaddMaxHops)
                .putOpt("battery_mv", s.batteryMv)
                .put("contacts", s.contacts.size).putOpt("max_contacts", c?.maxContacts)
                .put("channels", JSONArray(s.channelNames.toSortedMap().map { (i, n) -> JSONObject().put("index", i).put("name", n) }))
                .put("messages_received", s.messages.size)
        }
    }
}
