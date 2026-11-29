package com.meshcore.desktop

/**
 * Betriebssystem-Weiche der Desktop-App. Linux ist die Hauptplattform (BlueZ, udisks, /dev/tty*); Windows läuft als
 * Debug-Testversion: USB-Seriell über COM-Ports, UF2 über Laufwerksbuchstaben, BLE nur als Hinweis auf USB.
 */
object Platform {
    fun isWindows(osName: String?): Boolean = osName.orEmpty().lowercase().contains("win")

    val windows: Boolean = isWindows(System.getProperty("os.name"))
    val linux: Boolean = !windows

    /** Kurzname für Seitenleiste, Über-Ansicht und Debug-Bericht. */
    val label: String get() = if (windows) "Windows" else "Linux"

    /** Hinweis in Fenstertitel, Seitenleiste und Über-Ansicht der Windows-Vorschau. */
    const val WINDOWS_DEBUG_NOTE = "Windows Debug-Testversion"

    /** Fenstertitel: unter Windows mit dezentem Debug-Hinweis. */
    fun windowTitle(version: String, windows: Boolean = this.windows): String =
        "meshchōsei $version" + if (windows) " – $WINDOWS_DEBUG_NOTE" else ""
}
