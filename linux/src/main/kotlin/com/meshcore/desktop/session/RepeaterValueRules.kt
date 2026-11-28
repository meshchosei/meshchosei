package com.meshcore.desktop.session

import com.meshcore.repeater.service.CliParamReference
import java.util.Locale

/**
 * Gelesene Repeater-Werte → bearbeitbarer Wert und passende Eingabe (Unit-getestet).
 *
 * Viele `get`-Antworten enthalten Zusatzinfos, die ein `set` nicht verträgt (z. B. `get gps` → `on state=standby
 * sats=7 …`, `get dutycycle` → `10.0% (auto)`). Quellen: ZephCore/MeshCore `helpers/CommonCLI.cpp`, Android
 * (RepeaterViewModel, CliHelpData):
 *  - `gps` wird mit **`gps on|off`** geschaltet (kein `set gps`); `get gps` liefert `off`, `not found` oder eine Statuszeile.
 *  - `dutycycle` ist setzbar (`set dutycycle 10–100`); gelesen wird `10.0%` bzw. `10.0% (auto)`.
 *  - `path.hash.mode` nur 0, 1, 2 („Error, must be 0, 1, 2 or default“).
 *  - `rxduty` liest `0`/`1`, `multi.acks` `0`/`1`, die übrigen Schalter `on`/`off`.
 *  - Typ, Optionen, Wertebereich und Hilfe aller übrigen Variablen kommen aus der gemeinsamen CLI-Referenz
 *    ([CliParamReference], abgeleitet aus der Android-CLI-Hilfe `CliHelpData.kt`).
 *  - Veraltete Variablen erkennt die Antwort selbst: ZephCore `get rxdelay` → `adaptive (rxdelay deprecated)`,
 *    `get agc.reset.interval` → `Removed - Automatic AGC reset is on`.
 */
object RepeaterValueRules {

    enum class Kind { SWITCH, CHOICE, NUMBER, TEXT, READ_ONLY }

    data class EditSpec(
        val key: String,
        val kind: Kind,
        /** Bearbeitbarer Wert (normalisiert). */
        val value: String,
        val options: List<String> = emptyList(),
        val onValue: String = "on",
        val offValue: String = "off",
        /** Grund für „nur lesbar“ (Anzeige). */
        val readOnlyReason: String? = null,
        /** Eintrag der CLI-Referenz (Hilfe, Bereich), null = unbekannte Variable. */
        val param: CliParamReference.Param? = null
    ) {
        /** Deutsche Kurzbeschreibung aus der CLI-Referenz (Schlüssel für `tr()`). */
        val help: String? get() = param?.help
        val note: String? get() = param?.note
        val rangeText: String? get() = param?.let { CliParamReference.rangeText(it) }
        val deprecated: Boolean get() = readOnlyReason == DEPRECATED
    }

    const val DEPRECATED = "veraltet – die Firmware ignoriert den Wert"

    /** Ein/Aus-Variablen (Firmware: on/off; `rxduty`/`multi.acks` lesen 0/1). */
    val SWITCH_KEYS = setOf("repeat", "cad", "radio.rxgain", "radio.fem.rxgain", "rxduty", "allow.read.only", "public.rx", "leds", "multi.acks", "gps")

    val CHOICES = mapOf(
        "loop.detect" to listOf("off", "minimal", "moderate", "strict"),
        "path.hash.mode" to listOf("0", "1", "2")
    )

    /** Nur lesbar: Identität und Telemetrie/Diagnose (gibt es kein `set` für). */
    val READ_ONLY = mapOf(
        "public.key" to "Identität des Repeaters",
        "ver" to "Firmware-Version", "board" to "Hardware", "power" to "Telemetrie", "batt" to "Telemetrie",
        "uptime" to "Telemetrie", "noise.floor" to "Telemetrie", "clock" to "Uhrzeit (per „clock sync“ stellen)",
        "stats" to "Statistik", "stats-core" to "Statistik", "stats-radio" to "Statistik", "stats-packets" to "Statistik",
        "bootloader.ver" to "Bootloader-Version", "cad.stats" to "Statistik"
    )

    private val ON = setOf("on", "1", "true", "yes", "enabled")
    private val OFF = setOf("off", "0", "false", "no", "disabled")

    /** Antwort ohne CLI-Präfix ("> ", "-> ") und Leerraum. */
    private fun clean(raw: String) = raw.trim().removePrefix("->").trim().removePrefix(">").trim()

    private fun firstToken(raw: String) = clean(raw).lowercase(Locale.ROOT).split(Regex("[\\s,;=(]+")).firstOrNull().orEmpty()

    fun spec(key: String, rawValue: String): EditSpec {
        val k = key.trim().lowercase(Locale.ROOT)
        val raw = clean(rawValue)
        val ref = CliParamReference.lookup(k)
        READ_ONLY[k]?.let { return EditSpec(k, Kind.READ_ONLY, raw, readOnlyReason = it, param = ref) }
        val low = raw.lowercase(Locale.ROOT)
        if (low.contains("deprecated") || low.startsWith("removed")) return EditSpec(k, Kind.READ_ONLY, raw, readOnlyReason = DEPRECATED, param = ref)
        if (k == "gps" && low.startsWith("not found")) return EditSpec(k, Kind.READ_ONLY, raw, readOnlyReason = "kein GPS-Modul", param = ref)
        if (ref?.type == CliParamReference.Type.READ_ONLY) return EditSpec(k, Kind.READ_ONLY, raw, readOnlyReason = "kein „set“ in der CLI-Referenz", param = ref)
        val choices = CHOICES[k] ?: ref?.options?.takeIf { ref.type == CliParamReference.Type.CHOICE }
        choices?.let { opts ->
            val t = firstToken(raw)
            return EditSpec(k, Kind.CHOICE, opts.firstOrNull { it.equals(t, true) } ?: t, opts, param = ref)
        }
        if (k in SWITCH_KEYS || ref?.type == CliParamReference.Type.SWITCH) {
            val t = firstToken(raw)
            // gps: jede Statuszeile außer "off" bedeutet eingeschaltet (on, standby, acquiring, Position …)
            val on = if (k == "gps") t.isNotEmpty() && t !in OFF else t in ON
            val numericRef = ref?.options == listOf("1", "0")
            val numeric = numericRef || t == "0" || t == "1" || (t.isEmpty() && k in setOf("rxduty", "multi.acks"))
            val (onV, offV) = if (numeric && k != "gps") "1" to "0" else "on" to "off"
            return EditSpec(k, Kind.SWITCH, if (on) onV else offV, onValue = onV, offValue = offV, param = ref)
        }
        if (ref?.type == CliParamReference.Type.NUMBER) return EditSpec(k, Kind.NUMBER, normalizeNumber(k, raw), param = ref)
        return EditSpec(k, Kind.TEXT, normalizeText(k, raw), param = ref)
    }

    /** Eingabe prüfen: null = in Ordnung, sonst Grund (deutsch, `{0}` = [Pair.second]). */
    fun check(key: String, value: String): Pair<String, String>? {
        val s = spec(key, value)
        if (s.kind == Kind.READ_ONLY) return "nur lesbar" to ""
        if (s.kind == Kind.SWITCH) return if (value.trim() == s.onValue || value.trim() == s.offValue) null else "erlaubt: {0}" to "${s.onValue}, ${s.offValue}"
        if (s.kind == Kind.CHOICE) return if (s.options.any { it.equals(value.trim(), true) }) null else "erlaubt: {0}" to s.options.joinToString(", ")
        return when (val c = CliParamReference.check(s.param, value)) {
            CliParamReference.Check.Ok -> null
            is CliParamReference.Check.Invalid -> c.reason to c.arg
        }
    }

    /** Bearbeitbarer Wert für das Feld „Neuer Wert“. */
    fun normalizeEditableValue(key: String, rawValue: String): String = spec(key, rawValue).value

    /** Zahl mit Einheit/Zusatz („22 dBm“, „10.0% (auto)“) → Kernwert; `auto`/`default` bleiben. */
    private fun normalizeNumber(k: String, raw: String): String {
        if (k == "dutycycle") return normalizeText(k, raw)
        return Regex("""^(-?\d+(?:\.\d+)?)""").find(raw.trim())?.groupValues?.get(1) ?: raw
    }

    private fun normalizeText(k: String, raw: String): String = when (k) {
        // "10.0%" / "10.0% (auto)" → "10.0"
        "dutycycle" -> Regex("""^(\d{1,3}(?:\.\d+)?)\s*%""").find(raw)?.groupValues?.get(1) ?: raw
        else -> raw
    }

    fun isReadOnly(key: String, rawValue: String = ""): Boolean = spec(key, rawValue).kind == Kind.READ_ONLY

    /** CLI-Befehl zum Setzen: `gps on|off` bzw. `set <key> <wert>`. */
    fun setCommand(key: String, value: String): String {
        val k = key.trim().lowercase(Locale.ROOT)
        val v = value.trim()
        return if (k == "gps") "gps ${if (v.lowercase(Locale.ROOT) in ON) "on" else "off"}" else "set $k $v"
    }
}
