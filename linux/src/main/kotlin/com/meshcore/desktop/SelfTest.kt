package com.meshcore.desktop

import com.meshcore.desktop.transport.BleTransport

/**
 * `meshchosei --selftest`: prüft im installierten Paket, ob die gebündelte Java-Runtime alle Klassen enthält,
 * die erst zur Laufzeit gebraucht werden (jlink-Module). Exit-Code 0 = alles da.
 */
object SelfTest {
    val REQUIRED = linkedMapOf(
        "com.sun.security.auth.module.UnixSystem" to "jdk.security.auth (dbus-java/BlueZ)",
        "sun.misc.Unsafe" to "jdk.unsupported (dbus-java)",
        "com.sun.net.httpserver.HttpServer" to "jdk.httpserver (KI-Brücke)",
        "java.net.http.HttpClient" to "java.net.http (stdio-Adapter)",
        "java.util.prefs.Preferences" to "java.prefs (Einstellungen)",
        "java.sql.Timestamp" to "java.sql",
        "javax.naming.Context" to "java.naming",
        "java.awt.Window" to "java.desktop (Oberfläche)",
    )

    fun missingClasses(): List<String> = REQUIRED.keys.filter { runCatching { Class.forName(it) }.isFailure }

    fun run(): Int {
        var ok = true
        for ((cls, module) in REQUIRED) {
            val present = runCatching { Class.forName(cls) }.isSuccess
            println("${if (present) "OK  " else "FEHLT"} $module  ($cls)")
            ok = ok && present
        }
        val ble = runCatching { BleTransport.isAvailable() }.getOrElse { println("BLE-Fehler: ${it.javaClass.name}: ${it.message}"); false }
        println("${if (ble) "OK  " else "--  "} BlueZ-Adapter über D-Bus erreichbar")
        return if (ok) 0 else 1
    }
}
