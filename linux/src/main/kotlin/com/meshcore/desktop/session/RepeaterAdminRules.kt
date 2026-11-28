package com.meshcore.desktop.session

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * Reine Regeln für die Repeater-Menüs „Uhrzeit“, „Passwörter“ und „Firmware / OTA“ (unit-getestet, RepeaterAdminRulesTest).
 * Quellen: MeshCore `src/helpers/CommonCLI.cpp`, ZephCore `zephcore/helpers/CommonCLI.cpp`.
 */
object RepeaterAdminRules {

    // ------------------------------------------------------------------ Uhrzeit

    /**
     * `time <epoch>` stellt die Uhr – wie `clock sync`, aber mit der PC-Zeit statt der Companion-Zeit; geht also auch
     * per USB direkt (dort ist der `clock sync`-Zeitstempel 0). Beide Firmwares stellen nur **vorwärts**
     * („ERR: clock cannot go backwards“).
     */
    fun timeCommand(nowSecs: Long): String = "time $nowSecs"

    private val CLOCK = Regex("""(\d{1,2}):(\d{2})\s*-\s*(\d{1,2})/(\d{1,2})/(\d{4})""")

    /** Antwort auf `clock` („14:05 - 28/11/2026 UTC“, Tag/Monat/Jahr) → Epoch-Sekunden (Minutengenau), sonst null. */
    fun parseClock(reply: String?): Long? {
        val m = CLOCK.find(reply ?: return null) ?: return null
        val (h, mi, d, mo, y) = m.destructured
        return runCatching { LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt()).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
    }

    /** Abweichung Repeater − PC in Sekunden; `clock` ist minutengenau, ±90 s gelten als synchron. */
    fun clockSkew(repeaterSecs: Long?, nowSecs: Long): Long? = repeaterSecs?.let { it - nowSecs }
    fun inSync(skew: Long?): Boolean = skew != null && kotlin.math.abs(skew) <= 90

    fun backwardsRefused(reply: String?): Boolean = reply?.contains("cannot go backwards", ignoreCase = true) == true

    // ------------------------------------------------------------------ Passwörter

    /** Firmware: `char password[16]` / `guest_password[16]` → höchstens 15 Zeichen (Bytes). */
    const val MAX_PASSWORD = 15

    /** null = gültig, sonst Grund (deutsch). Leer ist nur beim Gast-Passwort erlaubt (= Gastzugang aus). */
    fun checkPassword(pw: String, allowEmpty: Boolean = false): String? = when {
        pw.isEmpty() -> if (allowEmpty) null else "Passwort fehlt"
        pw.toByteArray(Charsets.UTF_8).size > MAX_PASSWORD -> "Höchstens 15 Zeichen"
        pw != pw.trim() -> "Keine Leerzeichen am Anfang oder Ende"
        pw.any { it.code < 0x20 || it.code == 0x7F } -> "Keine Steuerzeichen"
        else -> null
    }

    fun adminPasswordCommand(pw: String) = "password $pw"
    /** Leer = Gastzugang aus (`set guest.password ` mit Leerzeichen, wie Android). */
    fun guestPasswordCommand(pw: String) = "set guest.password $pw"

    /** `password now: …` (MeshCore/ZephCore) bzw. `OK` bestätigen die Änderung. */
    fun passwordChanged(reply: String?): Boolean = reply != null && (reply.contains("password now", true) || reply.trim().startsWith("OK", true))

    private val SECRET = Regex("""(?i)\b(password(?:\s+now:)?|guest\.password|prv\.key)(\s+)(?!•)\S.*$""")

    /** Passwörter und Schlüssel im Protokoll (und damit in `get_logs` der KI-Brücke) schwärzen. */
    fun redact(text: String): String = SECRET.replace(text) { m -> m.groupValues[1] + m.groupValues[2] + "•••" }

    // ------------------------------------------------------------------ Firmware (UF2 über USB)

    const val UF2_MAGIC_START0 = 0x0A324655L
    const val UF2_MAGIC_START1 = 0x9E5D5157L
    const val UF2_MAGIC_END = 0x0AB16F30L
    const val UF2_FAMILY_NRF52840 = 0xADA52840L
    const val UF2_FAMILY_NRF52833 = 0x621E937AL
    const val UF2_FAMILY_NRF52 = 0x1B57745FL
    private const val FLAG_FAMILY = 0x00002000L

    data class Uf2Info(val blocks: Int, val familyId: Long?, val payloadBytes: Long) {
        val familyName: String? get() = when (familyId) {
            UF2_FAMILY_NRF52840 -> "nRF52840"; UF2_FAMILY_NRF52833 -> "nRF52833"; UF2_FAMILY_NRF52 -> "nRF52832"
            null -> null; else -> "0x%08X".format(familyId)
        }
    }

    sealed class Uf2Check {
        data class Ok(val info: Uf2Info) : Uf2Check()
        data class Bad(val reason: String) : Uf2Check()
    }

    private fun le32(b: ByteArray, o: Int): Long = (0..3).fold(0L) { a, k -> a or ((b[o + k].toLong() and 0xFF) shl (8 * k)) }

    /** UF2-Datei prüfen: 512-Byte-Blöcke mit beiden Start-Magics und End-Magic, Familie aus dem ersten Block. */
    fun checkUf2(bytes: ByteArray): Uf2Check {
        if (bytes.isEmpty() || bytes.size % 512 != 0) return Uf2Check.Bad("Keine UF2-Datei (Größe kein Vielfaches von 512 Byte)")
        val n = bytes.size / 512
        var family: Long? = null
        var payload = 0L
        for (i in 0 until n) {
            val o = i * 512
            if (le32(bytes, o) != UF2_MAGIC_START0 || le32(bytes, o + 4) != UF2_MAGIC_START1 || le32(bytes, o + 508) != UF2_MAGIC_END)
                return Uf2Check.Bad("Keine gültige UF2-Datei (beschädigter Block)")
            if (i == 0 && le32(bytes, o + 8) and FLAG_FAMILY != 0L) family = le32(bytes, o + 28)
            payload += le32(bytes, o + 16)
        }
        return Uf2Check.Ok(Uf2Info(n, family, payload))
    }

    /** Passt die UF2-Familie zur MCU des Repeaters (BoardDatabase)? null = nicht prüfbar. */
    fun familyMatches(info: Uf2Info, mcu: String?): Boolean? {
        val m = mcu?.lowercase(Locale.ROOT) ?: return null
        val fam = info.familyName?.lowercase(Locale.ROOT) ?: return null
        if (!m.contains("nrf52")) return false
        return m.contains(fam.removePrefix("0x"))
    }

    /** UF2-Bootloader-Laufwerk: Wurzel enthält `INFO_UF2.TXT`. */
    fun isUf2Drive(dir: File): Boolean = File(dir, "INFO_UF2.TXT").isFile

    /** Eingehängte Laufwerke aus `/proc/mounts` (Mountpunkte, `\040` = Leerzeichen). */
    fun mountPoints(procMounts: String): List<String> = procMounts.lines().mapNotNull { l ->
        val p = l.split(' ')
        if (p.size < 3) null else p[1].replace("\\040", " ")
    }.filter { it.startsWith("/media/") || it.startsWith("/run/media/") || it.startsWith("/mnt/") }

    /** Alle eingehängten UF2-Bootloader-Laufwerke. */
    fun findUf2Drives(procMounts: String = runCatching { File("/proc/mounts").readText() }.getOrDefault("")): List<File> =
        mountPoints(procMounts).map(::File).filter(::isUf2Drive)

    /** `Board-ID: …`-Zeile aus INFO_UF2.TXT. */
    fun boardIdOf(infoUf2: String): String? = infoUf2.lines().firstOrNull { it.startsWith("Board-ID:", true) }?.substringAfter(':')?.trim()

    /** `start dfu` (nur ZephCore nRF52: „OK - rebooting to UF2 DFU“). */
    const val START_DFU = "start dfu"
    fun dfuStarted(reply: String?): Boolean = reply?.contains("UF2", true) == true && reply.trim().startsWith("OK", true)
}
