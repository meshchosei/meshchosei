package com.meshcore.desktop.settings

import java.security.SecureRandom
import java.util.prefs.Preferences

/** Ablage der Desktop-Einstellungen (Java-Preferences, unter Linux `~/.java/.userPrefs/com/meshcore/desktop`). */
interface DesktopSettings {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    /** Alle gespeicherten Schlüssel (für den Debug-Bericht: gespeicherte Passwörter schwärzen). */
    fun keys(): Collection<String> = emptyList()

    /** Alle auf diesem Rechner gespeicherten Repeater-Passwörter – nur zum Schwärzen, nie zur Ausgabe. */
    fun savedPasswords(): List<String> = keys().filter { it.startsWith("pwd_") }.mapNotNull { get(it) }.filter { it.isNotEmpty() }

    /** Haftungsausschluss bestätigt? Bis dahin erscheint er bei jedem Start (wie Android `disclaimer_accepted`). */
    var disclaimerAccepted: Boolean
        get() = get("disclaimer_accepted") == "true"
        set(v) = put("disclaimer_accepted", v.toString())

    fun password(pubKeyHex: String): String? = get("pwd_${pubKeyHex.lowercase()}")?.takeIf { it.isNotEmpty() }
    fun setPassword(pubKeyHex: String, password: String?) = put("pwd_${pubKeyHex.lowercase()}", password)

    var language: String
        get() = get("app_lang") ?: "system"
        set(v) = put("app_lang", v)
    var themeMode: String
        get() = get("theme_mode") ?: "DARK"
        set(v) = put("theme_mode", v)
    /** Bauhaus-Farbpalette wie in der Android-App (BAUHAUS, TACTICAL, NORDIC, STEALTH); Unbekanntes → BAUHAUS. */
    var palette: com.meshcore.repeater.ui.theme.BauhausPalette
        get() = runCatching { com.meshcore.repeater.ui.theme.BauhausPalette.valueOf(get("bauhaus_palette") ?: "") }.getOrDefault(com.meshcore.repeater.ui.theme.BauhausPalette.BAUHAUS)
        set(v) = put("bauhaus_palette", v.name)

    /** Nach Verbinden/Login automatisch wechseln und einlesen (Standard: an). */
    var autoRead: Boolean
        get() = get("auto_read") != "false"
        set(v) = put("auto_read", v.toString())

    /** Zuletzt genutztes Verzeichnis der Firmware-Dateiauswahl (.uf2 und .zip teilen es). */
    var firmwareLastDir: String?
        get() = get(FIRMWARE_LAST_DIR_KEY)
        set(v) = put(FIRMWARE_LAST_DIR_KEY, v)

    // ---- KI-Brücke ----
    var bridgeEnabled: Boolean
        get() = get("bridge_enabled") == "true"
        set(v) = put("bridge_enabled", v.toString())
    var bridgePort: Int
        get() = get("bridge_port")?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: DEFAULT_BRIDGE_PORT
        set(v) = put("bridge_port", v.toString())
    var writePolicy: String
        get() = get("bridge_write_policy") ?: "CONFIRM"
        set(v) = put("bridge_write_policy", v)
    /** Zugriffs-Token der KI-Brücke; wird beim ersten Zugriff zufällig erzeugt. */
    val bridgeToken: String
        get() = get("bridge_token")?.takeIf { it.length >= 32 } ?: newToken().also { put("bridge_token", it) }
    fun regenerateBridgeToken(): String = newToken().also { put("bridge_token", it) }

    companion object {
        const val DEFAULT_BRIDGE_PORT = 47913
        /** Schlüssel bleibt „uf2_last_dir“, damit das bisher gespeicherte Verzeichnis erhalten bleibt. */
        const val FIRMWARE_LAST_DIR_KEY = "uf2_last_dir"
        fun newToken(): String {
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }
    }
}

class PreferencesSettings(private val prefs: Preferences = Preferences.userRoot().node("com/meshcore/desktop")) : DesktopSettings {
    override fun get(key: String): String? = prefs.get(key, null)
    override fun keys(): Collection<String> = runCatching { prefs.keys().toList() }.getOrDefault(emptyList())
    override fun put(key: String, value: String?) {
        if (value == null) prefs.remove(key) else prefs.put(key, value)
        try { prefs.flush() } catch (_: Exception) {}
    }
}

/** Für Tests. */
class InMemorySettings : DesktopSettings {
    private val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun keys(): Collection<String> = map.keys.toList()
    override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
}
