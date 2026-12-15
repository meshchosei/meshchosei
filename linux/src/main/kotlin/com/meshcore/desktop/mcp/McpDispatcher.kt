package com.meshcore.desktop.mcp

import com.meshcore.desktop.AppVersion
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * JSON-RPC-2.0-Verarbeitung der KI-Brücke, unabhängig vom HTTP-Transport (testbar).
 *
 * MCP-Methoden: `initialize`, `notifications/initialized`, `ping`, `tools/list`, `tools/call`.
 * Zusätzlich „einfaches“ JSON-RPC für Skripte: Methode = Tool-Name, `params` = Argumente, `result` = Tool-Daten,
 * z. B. `{"jsonrpc":"2.0","id":1,"method":"get_connection_status"}`.
 */
class McpDispatcher(private val tools: McpTools) {

    /** Verarbeitet einen Request-Body (Objekt oder Batch-Array). null = nur Notifications, keine Antwort. */
    suspend fun handle(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val arr = try { JSONArray(trimmed) } catch (e: JSONException) { return error(null, PARSE_ERROR, "Parse error").toString() }
            if (arr.length() == 0) return error(null, INVALID_REQUEST, "Empty batch").toString()
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.opt(i) as? JSONObject
                val r = if (o == null) error(null, INVALID_REQUEST, "Invalid request") else handleOne(o)
                if (r != null) out.put(r)
            }
            return if (out.length() == 0) null else out.toString()
        }
        val obj = try { JSONObject(trimmed) } catch (e: JSONException) { return error(null, PARSE_ERROR, "Parse error").toString() }
        return handleOne(obj)?.toString()
    }

    suspend fun handleOne(req: JSONObject): JSONObject? {
        val id = req.opt("id")
        val isNotification = !req.has("id")
        if (req.optString("jsonrpc") != "2.0" || req.opt("method") !is String) {
            return if (isNotification) null else error(id, INVALID_REQUEST, "Invalid request")
        }
        val method = req.getString("method")
        val params = req.optJSONObject("params") ?: JSONObject()
        if (isNotification) return null   // notifications/initialized, notifications/cancelled …

        return when (method) {
            "initialize" -> result(id, JSONObject()
                .put("protocolVersion", negotiate(params.optString("protocolVersion")))
                .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                .put("serverInfo", JSONObject().put("name", "meshchosei").put("title", "meshchōsei").put("version", AppVersion.NAME))
                .put("instructions", INSTRUCTIONS))
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", JSONArray(tools.tools.map { it.descriptor() })))
            "tools/call" -> {
                val name = params.optString("name")
                if (tools.find(name) == null) return error(id, INVALID_PARAMS, "Unknown tool: $name")
                val r = tools.call(name, params.optJSONObject("arguments") ?: JSONObject())
                result(id, JSONObject()
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", r.text())))
                    .put("isError", r.isError))
            }
            else -> {
                // einfaches JSON-RPC: Methode = Tool-Name
                if (tools.find(method) == null) return error(id, METHOD_NOT_FOUND, "Method not found: $method")
                val r = tools.call(method, params)
                if (r.isError) {
                    val msg = (r.payload as? JSONObject)?.optString("error") ?: r.text()
                    error(id, TOOL_ERROR, msg, r.payload)
                } else result(id, r.payload)
            }
        }
    }

    private fun negotiate(requested: String): String = if (requested in SUPPORTED_VERSIONS) requested else SUPPORTED_VERSIONS.first()

    private fun result(id: Any?, r: Any) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", r)
    private fun error(id: Any?, code: Int, msg: String, data: Any? = null) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", msg).apply { if (data != null) put("data", data) })

    companion object {
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val TOOL_ERROR = -32000
        val SUPPORTED_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")

        const val INSTRUCTIONS = "meshchōsei steuert MeshCore/ZephCore-Repeater über USB oder einen Companion-Node. " +
            "Erst get_connection_status lesen. Lese-Tools sind frei; steuernde Tools (connect_device, login_repeater, " +
            "set_repeater_param, send_advert, reboot_device, set_companion_config, send_companion_message) müssen ggf. vom Menschen in der App bestätigt werden. " +
            "Companion-Node: get_companion_config, get_companion_contacts und get_companion_messages (vom Node entschlüsselte Kanal-/Direktnachrichten) lesen. " +
            "Über LoRa ist jede Abfrage langsam (Sekunden) – nur benötigte Werte lesen. Funkparameter eines Remote-Repeaters " +
            "nie ohne ausdrücklichen Wunsch ändern: Er wäre danach nicht mehr erreichbar."
    }
}
