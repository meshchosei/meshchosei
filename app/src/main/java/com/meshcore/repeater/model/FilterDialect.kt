package com.meshcore.repeater.model

/**
 * CLI-Namensraum des DMC-Filters. Bis 1.19.0 (und bei MeshCore-DMC-Builds mit dieser Syntax): `filter …`.
 * Ab ZephCore 1.19.1-bw2: `dmc …` mit Antwortpräfix `> DMC` – `filter …` gehört dort dem Request-Filter
 * (Quelle: zephcore-bw2/DMC_FILTER.md).
 */
enum class FilterDialect { LEGACY, DMC }

/** Versionsangabe aus der `ver`-Antwort, z. B. "1.19.1-bw2 (Build: …)". Unbekannte Suffixe sind erlaubt. */
data class FirmwareVersion(val major: Int, val minor: Int, val patch: Int, val bw: Int? = null) {
    fun isAtLeast(major: Int, minor: Int, patch: Int): Boolean =
        compareValuesBy(this, FirmwareVersion(major, minor, patch), { it.major }, { it.minor }, { it.patch }) >= 0

    companion object {
        private val VERSION = Regex("""(?<![\d.])(\d{1,4})\.(\d{1,4})(?:\.(\d{1,4}))?((?:-[0-9A-Za-z.]+)*)""")
        private val BW = Regex("""-bw(\d{1,4})(?![0-9A-Za-z])""", RegexOption.IGNORE_CASE)

        /** null = keine Versionsnummer erkennbar. */
        fun parse(raw: String?): FirmwareVersion? {
            val m = VERSION.find(raw ?: return null) ?: return null
            val (major, minor, patch, suffix) = m.destructured
            return FirmwareVersion(major.toInt(), minor.toInt(), patch.toIntOrNull() ?: 0, BW.find(suffix)?.groupValues?.get(1)?.toInt())
        }
    }
}

object FilterDialects {
    /** Fähigkeitsabfrage; Antwort "> DMC: cli 1, store 1". */
    const val CMD_PROBE = "dmc ver"

    private val FILTER_CMD = Regex("""^filter(?=\s|$)""", RegexOption.IGNORE_CASE)
    private val DMC_REPLY = Regex("""^DMC(?=[ :])""", RegexOption.IGNORE_CASE)

    /** Lohnt sich `dmc ver`? Ab 1.19.1 oder wenn die Version unbekannt ist (ältere Firmware: keine Zusatzabfrage). */
    fun shouldProbe(ver: String?): Boolean = FirmwareVersion.parse(ver)?.isAtLeast(1, 19, 1) ?: true

    /** BW-Build ab 1.19.1-bw2 – dort heißt der DMC-Filter `dmc`. */
    fun expectsDmc(ver: String?): Boolean {
        val v = FirmwareVersion.parse(ver) ?: return false
        val bw = v.bw ?: return false
        return v.isAtLeast(1, 19, 2) || (v.isAtLeast(1, 19, 1) && bw >= 2)
    }

    /**
     * Dialekt nach der Erkennung. [probeReply] = Antworttext auf [CMD_PROBE] (ohne ">"), [timedOut] = keine Antwort.
     * Die Antwort des Repeaters hat Vorrang; nur ohne Antwort entscheidet die Version.
     */
    fun detect(ver: String?, probeReply: String?, timedOut: Boolean): FilterDialect = when {
        probeReply?.startsWith("DMC: cli", ignoreCase = true) == true -> FilterDialect.DMC
        timedOut && expectsDmc(ver) -> FilterDialect.DMC
        else -> FilterDialect.LEGACY
    }

    fun isFilterCommand(cmd: String): Boolean = FILTER_CMD.containsMatchIn(cmd.trim())

    /** Befehl so, wie er gesendet wird: nur bei [FilterDialect.DMC] wird aus `filter …` ein `dmc …`. */
    fun wire(cmd: String, dialect: FilterDialect): String =
        if (dialect == FilterDialect.DMC) cmd.trim().replaceFirst(FILTER_CMD, "dmc") else cmd

    /** DMC-Antwort (ohne ">") auf das Format bringen, das die Filter-Parser kennen: "DMC: …" -> "Filter: …". */
    fun canonical(reply: String): String =
        reply.replaceFirst(DMC_REPLY, if (reply.startsWith("dmc")) "filter" else "Filter")
}
