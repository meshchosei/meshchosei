package com.meshcore.repeater.model

/**
 * ZephCore-Companion über USB (zephcore/adapters/usb/ZephyrCompanionUSB.cpp): Die **erste** Eingabe nach dem Öffnen
 * legt die Sitzung fest. Eine Textzeile (z. B. das Erkennungs-`ver` der App) startet eine Text-CLI-Sitzung mit dem
 * Banner `=== ZephCore Companion ===`; darin sendet die Firmware **keine** Binärantworten, bis DTR fällt
 * (`on_dtr_change`). Gemeinsame Regel für Android (v1.28) und Linux-Desktop (v2.0):
 * Banner erkannt → DTR kurz fallen lassen → erstes Binärpaket `CMD_DEVICE_QUERY`, dann `CMD_APP_START`.
 */
object ZephCoreUsbRules {
    /** DTR aus, dann wieder an – die Firmware beendet dabei die Text-Sitzung. */
    const val DTR_LOW_MS = 300L
    /** Danach kurz warten, bis die Firmware auf das erste Paket wartet. */
    const val DTR_SETTLE_MS = 400L

    /** Textzeile ist das Banner einer Companion-Text-Sitzung (ZephCore). */
    fun isCompanionTextBanner(line: String): Boolean {
        val l = line.trim()
        return l.contains("Companion", ignoreCase = true) && (l.startsWith("===") || l.contains("ZephCore", ignoreCase = true))
    }

    /** DTR-Reset nötig: Banner über USB-Seriell (BLE hat keine Text-Sitzung). */
    fun needsDtrReset(line: String, usbSerial: Boolean): Boolean = usbSerial && isCompanionTextBanner(line)
}
