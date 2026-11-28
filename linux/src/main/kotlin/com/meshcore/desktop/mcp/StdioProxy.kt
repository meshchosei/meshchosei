package com.meshcore.desktop.mcp

import com.meshcore.desktop.settings.DesktopSettings
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * `meshchosei --mcp-stdio`: kleiner stdio↔HTTP-Adapter für MCP-Clients, die nur stdio-Server starten können
 * (z. B. Claude Desktop). Startet KEINE zweite App, sondern leitet jede JSON-RPC-Zeile an die laufende
 * meshchōsei-Instanz weiter (127.0.0.1, Token aus den lokalen Einstellungen). Ausgaben nur auf stdout = JSON-RPC.
 */
object StdioProxy {
    fun run(settings: DesktopSettings) {
        val out = PrintStream(System.out, true, Charsets.UTF_8)
        val url = URI("http://127.0.0.1:${settings.bridgePort}/mcp")
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
        val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val id = try { JSONObject(line).opt("id") } catch (_: Exception) { null }
            try {
                val req = HttpRequest.newBuilder(url)
                    .timeout(Duration.ofMinutes(10))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .header("Authorization", "Bearer ${settings.bridgeToken}")
                    .POST(HttpRequest.BodyPublishers.ofString(line, Charsets.UTF_8))
                    .build()
                val resp = client.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
                when {
                    resp.statusCode() == 200 && resp.body().isNotBlank() -> out.println(resp.body().replace("\n", ""))
                    resp.statusCode() == 202 -> Unit
                    id != null -> out.println(errorJson(id, "meshchōsei-KI-Brücke antwortet mit HTTP ${resp.statusCode()}"))
                }
            } catch (e: Exception) {
                if (id != null) out.println(errorJson(id, "meshchōsei läuft nicht oder die KI-Brücke ist ausgeschaltet (Port ${settings.bridgePort})."))
            }
        }
    }

    private fun errorJson(id: Any, msg: String) = JSONObject().put("jsonrpc", "2.0").put("id", id)
        .put("error", JSONObject().put("code", -32001).put("message", msg)).toString()
}
