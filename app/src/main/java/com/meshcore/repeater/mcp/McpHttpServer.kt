package com.meshcore.repeater.mcp

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Minimaler HTTP/1.1-Server für die MCP-Brücke (Android hat kein `com.sun.net.httpserver`). Endpunkte wie Desktop:
 * `POST /mcp` (Alias `/rpc`) = MCP „Streamable HTTP“ mit JSON-Antworten, `GET /health`.
 *
 * Sicherheit (Server lauscht im WLAN, nicht nur auf Loopback):
 *  - Nur Clients aus privaten Netzen (Loopback, RFC 1918, Link-Local, IPv6 ULA) – alles andere 403.
 *  - Bearer-Token Pflicht, Vergleich in konstanter Zeit.
 *  - Anfragen mit `Origin`-Header (Browser) werden abgewiesen – Schutz vor Webseiten im selben WLAN (CSRF/Rebinding).
 *  - Body höchstens 256 KiB, Header höchstens 16 KiB, keine Chunked-Bodies, Lese-Timeout 15 s.
 */
class McpHttpServer(
    private val dispatcher: McpDispatcher,
    private val token: () -> String,
    private val onRequest: (client: String) -> Unit = {},
) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var pool: ExecutorService? = null

    val port: Int get() = server?.localPort ?: 0
    val running: Boolean get() = server?.isClosed == false

    /** Startet auf allen Schnittstellen ([bindAddress] null) bzw. der angegebenen Adresse. Wirft bei belegtem Port. */
    @Synchronized
    fun start(port: Int, bindAddress: InetAddress? = null) {
        stop()
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bindAddress, port), 16)
        val p = Executors.newFixedThreadPool(4) { r -> Thread(r, "mcp-http").apply { isDaemon = true } }
        server = s; pool = p
        Thread({ acceptLoop(s, p) }, "mcp-accept").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        pool?.shutdownNow()
        server = null; pool = null
    }

    private fun acceptLoop(s: ServerSocket, p: ExecutorService) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (_: SocketException) { break } catch (_: Exception) { continue }
            try { p.execute { serve(c) } } catch (_: Exception) { try { c.close() } catch (_: Exception) {} }
        }
    }

    private fun serve(c: Socket) {
        c.use { sock ->
            try {
                sock.soTimeout = 15_000
                val client = sock.inetAddress?.hostAddress ?: "?"
                val out = sock.getOutputStream()
                if (!isPrivateAddress(sock.inetAddress)) return send(out, 403, """{"error":"Nur Geräte im lokalen Netz"}""")
                val input = BufferedInputStream(sock.getInputStream())
                val req = readRequest(input) ?: return send(out, 400, """{"error":"Ungültige Anfrage"}""")
                if (req.headers["origin"] != null) return send(out, 403, """{"error":"Browser-Anfragen (Origin) sind nicht erlaubt"}""")
                val path = req.path.substringBefore('?')
                when {
                    path == "/health" && req.method == "GET" -> send(out, 200, """{"ok":true,"name":"meshchosei-android"}""")
                    path == "/mcp" || path == "/rpc" -> when (req.method) {
                        "POST" -> {
                            if (!isAuthorized(req.headers["authorization"], token()))
                                return send(out, 401, """{"error":"Token fehlt oder falsch"}""", extra = mapOf("WWW-Authenticate" to "Bearer realm=\"meshchosei\""))
                            if (req.headers["transfer-encoding"] != null) return send(out, 411, """{"error":"Content-Length erforderlich"}""")
                            val len = req.headers["content-length"]?.trim()?.toIntOrNull() ?: return send(out, 411, """{"error":"Content-Length erforderlich"}""")
                            if (len < 0 || len > MAX_BODY) return send(out, 413, """{"error":"Anfrage zu groß"}""")
                            val body = readExactly(input, len) ?: return send(out, 400, """{"error":"Body unvollständig"}""")
                            onRequest(client)
                            val response = runBlocking { dispatcher.handle(String(body, Charsets.UTF_8), client) }
                            if (response == null) send(out, 202, "") else send(out, 200, response)
                        }
                        "GET" -> send(out, 405, """{"error":"Nur POST (kein SSE-Stream)"}""", extra = mapOf("Allow" to "POST"))
                        "DELETE" -> send(out, 405, """{"error":"Keine Sitzungen"}""")
                        else -> send(out, 405, """{"error":"Methode nicht erlaubt"}""")
                    }
                    else -> send(out, 404, """{"error":"Nicht gefunden – Endpunkt ist /mcp"}""")
                }
            } catch (_: Exception) { /* Verbindung abgebrochen / Timeout */ }
        }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>)

    private fun readRequest(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.size() > MAX_HEADER) return null
        }
        val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size < 3 || !parts[2].startsWith("HTTP/1.")) return null
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        return Request(parts[0].uppercase(), parts[1], headers)
    }

    private fun readExactly(input: InputStream, len: Int): ByteArray? {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) return null
            off += n
        }
        return buf
    }

    private fun send(out: OutputStream, code: Int, body: String, extra: Map<String, String> = emptyMap()) {
        val b = body.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
        if (b.isNotEmpty()) sb.append("Content-Type: application/json; charset=utf-8\r\n")
        sb.append("Content-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n")
        extra.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(b)
        out.flush()
    }

    companion object {
        const val MAX_BODY = 256 * 1024
        const val MAX_HEADER = 16 * 1024

        private fun reason(code: Int) = when (code) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 411 -> "Length Required"; 413 -> "Payload Too Large"; else -> "Error"
        }

        fun isAuthorized(header: String?, expected: String): Boolean {
            val given = header?.trim()?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: return false
            return expected.isNotEmpty() && MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
        }

        /** Loopback, RFC 1918, Link-Local (IPv4/IPv6) oder IPv6 Unique Local (fc00::/7). */
        fun isPrivateAddress(a: InetAddress?): Boolean {
            if (a == null) return false
            if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress) return true
            if (a is Inet6Address) {
                val b0 = a.address[0].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC) return true
            }
            return false
        }
    }
}
