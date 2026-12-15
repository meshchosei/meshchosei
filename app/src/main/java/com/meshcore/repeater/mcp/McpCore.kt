package com.meshcore.repeater.mcp

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * MCP-KI-Brücke der Android-App (v2.0): JSON-RPC-2.0-Kern, unabhängig vom HTTP-Transport und ohne Android-API
 * (JVM-Unit-Tests). Gleiches Protokoll wie die Desktop-Brücke (linux/…/mcp/McpDispatcher.kt): MCP-Methoden
 * `initialize`, `ping`, `tools/list`, `tools/call` und „einfaches“ JSON-RPC (Methode = Tool-Name).
 */
enum class ToolAccess { READ, WRITE }

/** Ergebnis eines Tool-Aufrufs: [payload] geht als JSON-Text an die KI. [denied] = vom Schreibschutz abgelehnt. */
data class ToolResult(val payload: Any, val isError: Boolean = false, val denied: Boolean = false) {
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

    companion object {
        fun schema(props: JSONObject = JSONObject(), required: List<String> = emptyList()): JSONObject = JSONObject()
            .put("type", "object").put("properties", props).put("additionalProperties", false)
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }
    }
}

/** Werkzeugkasten, den der [McpDispatcher] bedient. */
interface McpToolbox {
    val tools: List<McpTool>
    fun find(name: String): McpTool? = tools.firstOrNull { it.name == name }
    suspend fun call(name: String, args: JSONObject): ToolResult {
        val t = find(name) ?: return ToolResult.error("Unbekanntes Tool „$name“.")
        return try { t.handler(args) } catch (e: IllegalArgumentException) {
            ToolResult.error(e.message ?: "Ungültige Argumente")
        } catch (e: org.json.JSONException) {
            ToolResult.error("Ungültige Argumente: ${e.message}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.error("Interner Fehler: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

/** Ein abgeschlossener Tool-Aufruf (für „Letzte MCP-Aufrufe“). */
data class McpCallRecord(
    val atMs: Long,
    val tool: String,
    val client: String,
    val outcome: Outcome,
    val durationMs: Long,
    val detail: String? = null
) {
    enum class Outcome { OK, ERROR, DENIED }
}

class McpDispatcher(
    private val toolbox: McpToolbox,
    private val serverVersion: String,
    private val onCall: (McpCallRecord) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Verarbeitet einen Request-Body (Objekt oder Batch). null = nur Notifications, keine Antwort. */
    suspend fun handle(body: String, client: String = "?"): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val arr = try { JSONArray(trimmed) } catch (e: JSONException) { return error(null, PARSE_ERROR, "Parse error").toString() }
            if (arr.length() == 0) return error(null, INVALID_REQUEST, "Empty batch").toString()
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.opt(i) as? JSONObject
                val r = if (o == null) error(null, INVALID_REQUEST, "Invalid request") else handleOne(o, client)
                if (r != null) out.put(r)
            }
            return if (out.length() == 0) null else out.toString()
        }
        val obj = try { JSONObject(trimmed) } catch (e: JSONException) { return error(null, PARSE_ERROR, "Parse error").toString() }
        return handleOne(obj, client)?.toString()
    }

    suspend fun handleOne(req: JSONObject, client: String = "?"): JSONObject? {
        val id = req.opt("id")
        val isNotification = !req.has("id")
        if (req.optString("jsonrpc") != "2.0" || req.opt("method") !is String) {
            return if (isNotification) null else error(id, INVALID_REQUEST, "Invalid request")
        }
        val method = req.getString("method")
        val params = req.optJSONObject("params") ?: JSONObject()
        if (isNotification) return null

        return when (method) {
            "initialize" -> result(id, JSONObject()
                .put("protocolVersion", negotiate(params.optString("protocolVersion")))
                .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                .put("serverInfo", JSONObject().put("name", "meshchosei-android").put("title", "meshchōsei (Android)").put("version", serverVersion))
                .put("instructions", INSTRUCTIONS))
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", JSONArray(toolbox.tools.map { it.descriptor() })))
            "tools/call" -> {
                val name = params.optString("name")
                if (toolbox.find(name) == null) return error(id, INVALID_PARAMS, "Unknown tool: $name")
                val r = timedCall(name, params.optJSONObject("arguments") ?: JSONObject(), client)
                result(id, JSONObject()
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", r.text())))
                    .put("isError", r.isError))
            }
            else -> {
                if (toolbox.find(method) == null) return error(id, METHOD_NOT_FOUND, "Method not found: $method")
                val r = timedCall(method, params, client)
                if (r.isError) error(id, TOOL_ERROR, (r.payload as? JSONObject)?.optString("error") ?: r.text(), r.payload)
                else result(id, r.payload)
            }
        }
    }

    private suspend fun timedCall(name: String, args: JSONObject, client: String): ToolResult {
        val t0 = clock()
        val r = toolbox.call(name, args)
        val outcome = when { r.denied -> McpCallRecord.Outcome.DENIED; r.isError -> McpCallRecord.Outcome.ERROR; else -> McpCallRecord.Outcome.OK }
        onCall(McpCallRecord(t0, name, client, outcome, clock() - t0, (r.payload as? JSONObject)?.optString("error")?.takeIf { it.isNotEmpty() }))
        return r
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

        const val INSTRUCTIONS = "meshchōsei (Android) gibt Zugriff auf den am Smartphone per BLE oder USB gekoppelten " +
            "MeshCore/ZephCore-Companion-Node. Erst get_connection_status lesen. Lese-Tools: get_companion_config, " +
            "get_companion_contacts, get_companion_messages (vom Node entschlüsselte Kanal-/Direktnachrichten). " +
            "Schreibende Tools (set_companion_config, send_companion_message, send_companion_advert) sind nur verfügbar, wenn sie in der App " +
            "freigegeben sind, und jede Ausführung muss auf dem Smartphone bestätigt werden – bis zu 90 s warten. " +
            "Funkprofil oder Sendeleistung nie ohne ausdrücklichen Wunsch ändern: Der Node hört danach ggf. das bisherige Mesh nicht mehr."
    }
}
