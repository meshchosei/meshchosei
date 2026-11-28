package com.meshcore.repeater.service

import com.meshcore.repeater.ui.screens.cliHelpCategories
import java.util.Locale

/**
 * Parameter-Referenz für `set <key> <wert>`, abgeleitet aus der firmware-geprüften CLI-Hilfe (`cliHelpCategories`,
 * CliHelpData.kt) – keine zweite Liste. Aus der Syntax wird der Typ gelesen:
 *  - `<on|off>`, `<0|1>` → Schalter
 *  - `<off|minimal|moderate|strict>`, `<0..2>` (≤ 4 ganze Zahlen) → Auswahl
 *  - `<1-60>`, `<0|10..90>`, `<0.0..2.0>` → Zahl mit Bereich (Sonderwerte wie `0` = aus bleiben erlaubt)
 *  - `<sek>`, `<dbm>`, `<name>` … → Zahl bzw. Text; Bereiche, die nur in der Firmware stehen, ergänzt [FIRMWARE_RANGES]
 *  - nur `get <key>` ohne `set` → nur lesbar
 *
 * Bereiche aus den Firmware-Quellen (MeshCore `CommonCLI.cpp`/`CommonRadioPrefs.cpp`, ZephCore `helpers/CommonCLI.cpp`).
 * Unit-getestet (CliParamReferenceTest), gemeinsam für Android und Linux.
 */
object CliParamReference {

    enum class Type { READ_ONLY, SWITCH, CHOICE, NUMBER, TEXT }

    data class Param(
        val key: String,
        val type: Type,
        /** Gültige Werte (Schalter: [an, aus]; Auswahl: alle Optionen). */
        val options: List<String> = emptyList(),
        val min: Double? = null,
        val max: Double? = null,
        /** Erlaubte Sonderwerte außerhalb des Bereichs, z. B. `0` (= aus), `auto`, `default`. */
        val specials: List<String> = emptyList(),
        val integer: Boolean = false,
        val unit: String? = null,
        val maxLength: Int? = null,
        /** Deutsche Kurzbeschreibung aus der CLI-Hilfe (Schlüssel für `tr()`). */
        val help: String? = null,
        /** Ergänzender Hinweis (deutsch, Schlüssel für `tr()`), z. B. Unterschiede MeshCore/ZephCore. */
        val note: String? = null,
        val setSyntax: String? = null
    ) {
        val hasRange get() = min != null && max != null
    }

    /** Ergebnis der Prüfung eines eingegebenen Werts. */
    sealed class Check {
        object Ok : Check()
        data class Invalid(val reason: String, val arg: String = "") : Check()
    }

    /** Bereiche/Längen, die nicht in der Syntax der Hilfe stehen, aber in der Firmware geprüft werden. */
    private data class Extra(val min: Double? = null, val max: Double? = null, val specials: List<String> = emptyList(),
                             val integer: Boolean = false, val unit: String? = null, val maxLength: Int? = null, val note: String? = null)

    private val FIRMWARE_RANGES = mapOf(
        "tx" to Extra(-9.0, 30.0, integer = true, unit = "dBm", note = "Maximum des Boards beachten (Hardware-Diagnose)."),
        "advert.interval" to Extra(60.0, 240.0, listOf("0"), integer = true, unit = "min", note = "0 = aus."),
        "flood.advert.interval" to Extra(3.0, 168.0, listOf("0"), integer = true, unit = "h", note = "0 = aus."),
        "txdelay" to Extra(0.0, 2.0),
        "direct.txdelay" to Extra(0.0, 2.0),
        "rxdelay" to Extra(0.0, 20.0, unit = "s", note = "ZephCore: adaptiv, der Wert wird ignoriert."),
        "af" to Extra(0.0, 9.0),
        "dutycycle" to Extra(1.0, 100.0, listOf("auto"), unit = "%", note = "MeshCore 1–100 oder auto, ZephCore 10–100."),
        "flood.max" to Extra(0.0, 64.0, integer = true, unit = "Hops"),
        "flood.max.unscoped" to Extra(0.0, 64.0, integer = true, unit = "Hops"),
        "flood.max.advert" to Extra(0.0, 64.0, integer = true, unit = "Hops"),
        "lat" to Extra(-90.0, 90.0, unit = "°"),
        "lon" to Extra(-180.0, 180.0, unit = "°"),
        "freq" to Extra(150.0, 2500.0, unit = "MHz"),
        "bridge.delay" to Extra(0.0, 10000.0, integer = true, unit = "ms"),
        "bridge.channel" to Extra(1.0, 14.0, integer = true),
        "name" to Extra(maxLength = 31),
        "owner.info" to Extra(maxLength = 119),
        "guest.password" to Extra(maxLength = 15),
        "radio" to Extra(note = "Format: Frequenz,Bandbreite,SF,CR – z. B. 869.618,62.5,8,8."),
    )

    /** Platzhalter, die eine Zahl bedeuten. */
    private val NUMERIC_PLACEHOLDERS = setOf("sek", "min", "std", "stunden", "hops", "dbm", "faktor", "prozent", "wert", "ms",
        "mhz", "rate", "ch", "mv", "breite", "länge", "port", "n", "meter")

    /** Beschreibende Platzhalter in Alternativen (`<host|url>`, `<#name|psk-hex|off>`): Freitext, keine Auswahl. */
    private val PLACEHOLDER_WORDS = setOf("host", "url", "name", "#name", "text", "pw", "ssid", "passwort", "code", "typ",
        "vorlage", "key", "tag", "psk-hex", "pubkey-hex", "sek", "wert")

    private val RANGE = Regex("""^(-?\d+(?:\.\d+)?)\s*(?:\.\.|-)\s*(-?\d+(?:\.\d+)?)$""")
    private val NUMBER = Regex("""^-?\d+(?:\.\d+)?$""")
    private val KEY = Regex("""^[a-z0-9][a-z0-9_.]*$""")

    /** Alle setzbaren bzw. lesbaren Variablen der CLI-Hilfe, nach Schlüssel. */
    val params: Map<String, Param> by lazy { build() }

    fun lookup(key: String): Param? = params[key.trim().lowercase(Locale.ROOT)]

    private fun build(): Map<String, Param> {
        val cmds = cliHelpCategories.flatMap { it.commands }
        val out = LinkedHashMap<String, Param>()
        val getHelp = HashMap<String, String>()
        for (c in cmds) {
            val words = c.syntax.trim().split(Regex("\\s+"))
            if (words.size == 2 && words[0] == "get" && KEY.matches(words[1])) getHelp.putIfAbsent(words[1], c.description)
            if (words.size < 3 || words[0] != "set" || !KEY.matches(words[1]) || !words[2].startsWith("<")) continue
            val key = words[1]
            if (key in out) continue
            out[key] = fromSyntax(key, c.syntax, c.description)
        }
        // `gps on|off` (eigener Befehl statt `set gps`)
        if (cmds.any { it.syntax == "gps on" } && cmds.any { it.syntax == "gps off" }) {
            out["gps"] = Param("gps", Type.SWITCH, listOf("on", "off"), help = cmds.first { it.syntax == "gps on" }.description, setSyntax = "gps <on|off>")
        }
        // Nur lesbar: `get <key>` ohne passendes `set <key>`
        for ((k, h) in getHelp) if (k !in out) out[k] = Param(k, Type.READ_ONLY, help = h)
        return out
    }

    private fun fromSyntax(key: String, syntax: String, help: String): Param {
        val extra = FIRMWARE_RANGES[key]
        val inner = syntax.substringAfter('<', "").substringBefore('>', "").trim()
        val multiArg = syntax.count { it == '<' } > 1
        val base = Param(key, Type.TEXT, help = help, note = extra?.note, setSyntax = syntax, maxLength = extra?.maxLength)
        if (multiArg) return base   // z. B. `set radio <freq>,<bw>,<sf>,<cr>`
        val alts = inner.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val ranges = alts.mapNotNull { RANGE.find(it) }
        if (ranges.isNotEmpty()) {
            val r = ranges.first()
            val lo = r.groupValues[1]; val hi = r.groupValues[2]
            val integer = '.' !in lo && '.' !in hi
            val specials = alts.filter { RANGE.find(it) == null }
            val min = lo.toDouble(); val max = hi.toDouble()
            // Kleine ganzzahlige Bereiche (z. B. path.hash.mode 0..2) als Auswahl
            if (integer && specials.isEmpty() && max - min in 1.0..3.0) {
                return base.copy(type = Type.CHOICE, options = (min.toInt()..max.toInt()).map { it.toString() })
            }
            return base.copy(type = Type.NUMBER, min = min, max = max, specials = specials, integer = integer, unit = extra?.unit)
        }
        if (alts.size >= 2 && alts.none { it.lowercase(Locale.ROOT) in PLACEHOLDER_WORDS }) {
            val lower = alts.map { it.lowercase(Locale.ROOT) }
            return when (lower.toSet()) {
                setOf("on", "off") -> base.copy(type = Type.SWITCH, options = listOf("on", "off"))
                setOf("0", "1") -> base.copy(type = Type.SWITCH, options = listOf("1", "0"))
                else -> base.copy(type = Type.CHOICE, options = alts)
            }
        }
        val placeholder = inner.lowercase(Locale.ROOT)
        if (extra?.min != null || placeholder in NUMERIC_PLACEHOLDERS) {
            return base.copy(type = Type.NUMBER, min = extra?.min, max = extra?.max, specials = extra?.specials.orEmpty(),
                integer = extra?.integer ?: false, unit = extra?.unit)
        }
        return base
    }

    /** Lesbarer Bereich, z. B. „60–240 min · auch: 0“ (Zahlen mit Punkt wie in der CLI). */
    fun rangeText(p: Param): String? {
        val parts = mutableListOf<String>()
        if (p.hasRange) parts += "${fmt(p.min!!)}–${fmt(p.max!!)}${p.unit?.let { " $it" } ?: ""}"
        if (p.specials.isNotEmpty()) parts += "auch: " + p.specials.joinToString(", ")
        p.maxLength?.let { parts += "max. $it Zeichen" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun fmt(d: Double): String = if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()

    /** Eingegebenen Wert gegen die Referenz prüfen (Freitext ohne Referenz ist immer Ok). */
    fun check(p: Param?, value: String): Check {
        val v = value.trim()
        if (v.isEmpty()) return Check.Invalid("Wert fehlt")
        if (p == null) return Check.Ok
        return when (p.type) {
            Type.READ_ONLY -> Check.Invalid("nur lesbar")
            Type.SWITCH, Type.CHOICE -> if (p.options.any { it.equals(v, ignoreCase = true) }) Check.Ok else Check.Invalid("erlaubt: {0}", p.options.joinToString(", "))
            Type.NUMBER -> {
                if (p.specials.any { it.equals(v, ignoreCase = true) } || v.equals("default", ignoreCase = true)) return Check.Ok
                // Firmware liest mit atof/atoi: Dezimalpunkt, kein Komma
                if (!NUMBER.matches(v)) return Check.Invalid(if (v.contains(',')) "Dezimalpunkt statt Komma verwenden" else "keine Zahl")
                val n = v.toDouble()
                if (p.integer && v.contains('.')) return Check.Invalid("ganze Zahl erwartet")
                if (p.hasRange && (n < p.min!! || n > p.max!!)) Check.Invalid("außerhalb {0}", rangeText(p) ?: "") else Check.Ok
            }
            Type.TEXT -> if (p.maxLength != null && v.length > p.maxLength) Check.Invalid("max. {0} Zeichen", p.maxLength.toString()) else Check.Ok
        }
    }
}
