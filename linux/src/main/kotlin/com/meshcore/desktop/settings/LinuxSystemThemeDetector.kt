package com.meshcore.desktop.settings

import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.Variant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** XDG Desktop Portal – Settings-Schnittstelle (wie Chrome/Firefox sie abfragen). */
@DBusInterfaceName("org.freedesktop.portal.Settings")
interface PortalSettings : DBusInterface {
    /** Neuere Portale (v2): einfach verpackter Wert. */
    fun ReadOne(namespace: String, key: String): Variant<*>
    /** Ältere Portale: Wert doppelt in Variants verpackt. */
    fun Read(namespace: String, key: String): Variant<*>
}

/**
 * Zuverlässige Dunkel-/Hell-Erkennung für „Design: System“ unter Linux. `isSystemInDarkTheme()` liest unter
 * XFCE/GTK/KDE oft nur die AWT-Vorgabe und meldet dann fälschlich Hell.
 *
 * Reihenfolge (die erste eindeutige Antwort gewinnt, jede Stufe mit Timeout):
 *  1. XDG Desktop Portal `org.freedesktop.portal.Settings.Read("org.freedesktop.appearance", "color-scheme")`:
 *     1 = dunkel, 2 = hell, 0 = keine Vorgabe (→ weiter).
 *  2. GNOME/GTK: `gsettings get org.gnome.desktop.interface color-scheme` (`prefer-dark`/`prefer-light`),
 *     bei `default` der Themenname aus `gtk-theme` (enthält „dark“).
 *  3. XFCE: `xfconf-query -c xsettings -p /Net/ThemeName` (enthält „dark“, Groß-/Kleinschreibung egal).
 * Liefert null, wenn keine Quelle antwortet – dann nimmt die App `isSystemInDarkTheme()`.
 */
class LinuxSystemThemeDetector(
    private val runCommand: (List<String>) -> String? = ::runWithTimeout,
    private val readPortal: () -> Any? = ::readPortalColorScheme
) {
    enum class Source { PORTAL, GSETTINGS_COLOR_SCHEME, GSETTINGS_GTK_THEME, XFCONF }
    data class Result(val dark: Boolean, val source: Source)

    fun detect(): Result? {
        parsePortalValue(safe { readPortal() })?.let { return Result(it, Source.PORTAL) }
        runCommand(listOf("gsettings", "get", "org.gnome.desktop.interface", "color-scheme"))
            ?.let(::parseGsettingsColorScheme)?.let { return Result(it, Source.GSETTINGS_COLOR_SCHEME) }
        runCommand(listOf("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme"))
            ?.let(::parseThemeName)?.let { return Result(it, Source.GSETTINGS_GTK_THEME) }
        runCommand(listOf("xfconf-query", "-c", "xsettings", "-p", "/Net/ThemeName"))
            ?.let(::parseThemeName)?.let { return Result(it, Source.XFCONF) }
        return null
    }

    fun isDark(): Boolean? = detect()?.dark

    companion object {
        const val TIMEOUT_MS = 1500L

        private inline fun <T> safe(block: () -> T): T? = try { block() } catch (_: Throwable) { null }

        /**
         * Portalwert → dunkel? Akzeptiert Zahl, (verschachtelte) dbus-java-Variant oder gdbus-Text wie
         * `(<<uint32 1>>,)`. 1 = dunkel, 2 = hell, 0/unbekannt = null (keine Vorgabe).
         */
        fun parsePortalValue(v: Any?): Boolean? {
            val n: Long? = when (v) {
                null -> null
                is Variant<*> -> return parsePortalValue(v.value)
                is Number -> v.toLong()
                is String -> Regex("""(?:uint32\s+)?(\d+)""").find(v.trim())?.groupValues?.get(1)?.toLongOrNull()
                else -> v.toString().toLongOrNull()
            }
            return when (n) { 1L -> true; 2L -> false; else -> null }
        }

        /** `'prefer-dark'` → true, `'prefer-light'` → false, `'default'`/leer → null (Themenname prüfen). */
        fun parseGsettingsColorScheme(out: String): Boolean? = when (lastLine(out).trim('\'', '"', ' ').lowercase()) {
            "prefer-dark" -> true
            "prefer-light" -> false
            else -> null
        }

        /** Themenname (gsettings in Anführungszeichen oder xfconf roh): enthält „dark“ → dunkel, sonst hell. Leer → null. */
        fun parseThemeName(out: String): Boolean? {
            val name = lastLine(out).trim('\'', '"', ' ')
            if (name.isEmpty() || name.startsWith("Property", true) || name.startsWith("No such", true)) return null
            return name.contains("dark", ignoreCase = true)
        }

        /** Warnzeilen (z. B. dconf-WARNING auf stderr/stdout) überspringen: letzte nicht-leere Zeile zählt. */
        private fun lastLine(out: String): String = out.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.contains("WARNING") && !it.startsWith("(process:") } ?: ""

        /** Externes Programm mit Timeout; stderr wird verworfen. null bei Fehler, Exit-Code ≠ 0 oder Timeout. */
        fun runWithTimeout(cmd: List<String>): String? = try {
            val p = ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val out = p.inputStream.bufferedReader().let { r ->
                val f = java.util.concurrent.CompletableFuture.supplyAsync { r.readText() }
                if (!p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); return null }
                f.get(200, TimeUnit.MILLISECONDS)
            }
            if (p.exitValue() == 0) out else null
        } catch (_: Exception) { null }

        // ---- Portal über D-Bus (Session-Bus), Verbindung wird wiederverwendet ----
        private val dbusPool = Executors.newSingleThreadExecutor { r -> Thread(r, "theme-portal").apply { isDaemon = true } }
        @Volatile private var session: DBusConnection? = null
        @Volatile private var portalBroken = false

        fun readPortalColorScheme(): Any? {
            if (portalBroken) return null
            val f = dbusPool.submit<Any?> {
                val c = session ?: DBusConnectionBuilder.forSessionBus().build().also { session = it }
                val s = c.getRemoteObject("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop", PortalSettings::class.java, false)
                try { s.ReadOne("org.freedesktop.appearance", "color-scheme") } catch (_: Exception) { s.Read("org.freedesktop.appearance", "color-scheme") }
            }
            return try { f.get(TIMEOUT_MS, TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) {
                f.cancel(true); null
            } catch (e: Exception) {
                // kein Portal auf diesem System: nicht bei jeder Abfrage erneut versuchen
                if (e.cause is org.freedesktop.dbus.exceptions.DBusException || e.cause is org.freedesktop.dbus.exceptions.DBusExecutionException) portalBroken = true
                null
            }
        }

        fun close() { try { session?.close() } catch (_: Exception) {}; session = null }
    }
}
