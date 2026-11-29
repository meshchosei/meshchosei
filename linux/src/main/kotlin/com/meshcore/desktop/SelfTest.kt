package com.meshcore.desktop


/**
 * `meshchosei --selftest`: prüft im installierten Paket, ob die gebündelte Java-Runtime alle Klassen enthält,
 * die erst zur Laufzeit gebraucht werden (jlink-Module). Exit-Code 0 = alles da.
 */
object SelfTest {
    val REQUIRED = linkedMapOf(
        // jdk.security.auth: unter Linux UnixSystem (dbus-java/BlueZ), unter Windows gibt es stattdessen NTSystem
        if (Platform.windows) "com.sun.security.auth.module.NTSystem" to "jdk.security.auth"
        else "com.sun.security.auth.module.UnixSystem" to "jdk.security.auth (dbus-java/BlueZ)",
        "sun.misc.Unsafe" to "jdk.unsupported (dbus-java)",
        "com.sun.net.httpserver.HttpServer" to "jdk.httpserver (KI-Brücke)",
        "java.net.http.HttpClient" to "java.net.http (stdio-Adapter)",
        "java.util.prefs.Preferences" to "java.prefs (Einstellungen)",
        "java.sql.Timestamp" to "java.sql",
        "javax.naming.Context" to "java.naming",
        "java.awt.Window" to "java.desktop (Oberfläche)",
    )

    /** HTTPS zu tile.openstreetmap.org braucht ECDHE/ECDSA (Provider „SunEC“, Modul jdk.crypto.ec). */
    fun tlsEcAvailable(): Boolean = runCatching {
        java.security.Security.getProvider("SunEC") != null && javax.crypto.KeyAgreement.getInstance("ECDH") != null &&
            javax.net.ssl.SSLContext.getDefault().supportedSSLParameters.cipherSuites.any { it.contains("ECDHE") }
    }.getOrDefault(false)

    /** `--selftest --net`: lädt eine OSM-Kachel (prüft HTTPS + User-Agent im installierten Paket). Nur auf Anfrage. */
    fun fetchOneTile(): String = runCatching {
        val c = java.net.URL(com.meshcore.desktop.session.SlippyMap.tileUrl(5, 17, 10)).openConnection() as java.net.HttpURLConnection
        c.setRequestProperty("User-Agent", com.meshcore.desktop.ui.TileCache.USER_AGENT)
        c.connectTimeout = 8000; c.readTimeout = 8000
        try { "HTTP ${c.responseCode} ${c.contentType}" } finally { c.disconnect() }
    }.getOrElse { "Fehler: ${it.javaClass.simpleName}: ${it.message}" }

    fun run(network: Boolean = false): Int {
        var ok = true
        for ((cls, module) in REQUIRED) {
            val present = runCatching { Class.forName(cls) }.isSuccess
            println("${if (present) "OK  " else "FEHLT"} $module  ($cls)")
            ok = ok && present
        }
        val tls = tlsEcAvailable()
        println("${if (tls) "OK  " else "FEHLT"} jdk.crypto.ec (HTTPS für OSM-Kartenkacheln)")
        ok = ok && tls
        if (network) {
            val r = fetchOneTile()
            val good = r.startsWith("HTTP 200")
            println("${if (good) "OK  " else "FEHLT"} OSM-Kachel per HTTPS: $r")
            ok = ok && good
        }
        val backend = com.meshcore.desktop.transport.Ble.backend
        val ble = runCatching { backend.isAvailable() }.getOrElse { println("BLE-Fehler: ${it.javaClass.name}: ${it.message}"); false }
        println("${if (ble) "OK  " else "--  "} Bluetooth LE (${backend.name}): ${backend.unsupportedReason ?: if (ble) "Adapter erreichbar" else "kein Adapter"}")
        return if (ok) 0 else 1
    }
}
