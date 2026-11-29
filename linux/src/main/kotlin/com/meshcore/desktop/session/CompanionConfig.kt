package com.meshcore.desktop.session

import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.service.CompanionProtocol

/**
 * Änderungen an den Einstellungen des Companion-Nodes (Menü „Node-Konfiguration“ und MCP `set_companion_config`).
 * null = Feld nicht ändern. Geprüft wird vorab mit [validate] – gleiche Grenzen wie die Firmware.
 */
data class CompanionConfigChange(
    val name: String? = null,
    val radio: RadioParams? = null,
    val txPowerDbm: Int? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val pathHashMode: Int? = null,
    val manualAddContacts: Boolean? = null,
    /** Telemetrie teilen (0 = niemand, 1 = Favoriten, 2 = alle): Akku & Status, Standort, Sensoren. */
    val telemetryBase: Int? = null,
    val telemetryLoc: Int? = null,
    val telemetryEnv: Int? = null,
    /** Auto-Add-Bits (CompanionProtocol.AUTO_ADD_*), gelten bei „Kontakte manuell hinzufügen“. */
    val autoaddConfig: Int? = null,
    /** BLE-Kopplungs-PIN (sechsstellig, 0 = Firmware-Standard). Erscheint nie in Zusammenfassung oder Protokoll. */
    val devicePin: Int? = null,
) {
    val telemetryChanged: Boolean get() = telemetryBase != null || telemetryLoc != null || telemetryEnv != null
    val isEmpty: Boolean get() = this == CompanionConfigChange()
    /** Funkparameter ändern trennt den Node ggf. vom bisherigen Mesh – immer kritisch (Bestätigung erzwingen). */
    val critical: Boolean get() = radio != null || txPowerDbm != null

    /** Kurzbeschreibung für Bestätigung und Protokoll. */
    fun summary(): String = listOfNotNull(
        name?.let { "Name „$it“" },
        radio?.let { "Funk ${it.label}" },
        txPowerDbm?.let { "TX $it dBm" },
        if (lat != null && lon != null) "Position %.6f, %.6f".format(java.util.Locale.US, lat, lon) else null,
        pathHashMode?.let { "Pfad-Hash-Modus $it" },
        manualAddContacts?.let { if (it) "Kontakte nur manuell hinzufügen" else "Kontakte automatisch hinzufügen" },
        if (telemetryChanged) "Telemetrie teilen" else null,
        autoaddConfig?.let { "Auto-Add-Typen" },
        devicePin?.let { "BLE-PIN ändern" },
    ).joinToString(" · ")
}

data class RadioParams(val freqMhz: Double, val bwKhz: Double, val sf: Int, val cr: Int) {
    val label: String get() = "%.3f MHz / %s kHz / SF%d / CR%d".format(java.util.Locale.US, freqMhz, fmtBw(bwKhz), sf, cr)
    private fun fmtBw(b: Double) = if (b % 1.0 == 0.0) b.toInt().toString() else b.toString()
}

/** Ergebnis eines Schreibvorgangs: je Feld ok/Fehler. */
data class CompanionWriteResult(val results: List<Pair<String, String?>>) {
    constructor(error: String) : this(listOf("Companion" to error))
    val ok: Boolean get() = results.isNotEmpty() && results.all { it.second == null }
    val errors: List<String> get() = results.mapNotNull { (f, e) -> e?.let { "$f: $it" } }
}

object CompanionConfigRules {
    /** Funkprofile (Region/EU). */
    data class Preset(val label: String, val radio: RadioParams)

    val PRESETS = listOf(
        Preset("EU 869.618 MHz / 62.5 kHz / SF8 / CR8 (MeshCore DE/EU-Standard)", RadioParams(869.618, 62.5, 8, 8)),
        Preset("EU 869.618 MHz / 62.5 kHz / SF7 / CR8 (High-Speed-Test)", RadioParams(869.618, 62.5, 7, 8)),
        Preset("EU 869.525 MHz / 250 kHz / SF11 / CR5 (EU868 Classic)", RadioParams(869.525, 250.0, 11, 5)),
        Preset("UK 869.525 MHz / 250 kHz / SF11 / CR5", RadioParams(869.525, 250.0, 11, 5)),
        Preset("US 910.525 MHz / 62.5 kHz / SF7 / CR5", RadioParams(910.525, 62.5, 7, 5)),
    )

    /** Passt das aktuelle Funkprofil zu einem Preset? */
    fun presetOf(info: CompanionNodeInfo?): Preset? {
        val f = info?.freqMhz ?: return null
        return PRESETS.firstOrNull { p ->
            kotlin.math.abs(p.radio.freqMhz - f) < 0.0005 && kotlin.math.abs(p.radio.bwKhz - (info.bwKhz ?: -1.0)) < 0.05 &&
                p.radio.sf == info.sf && p.radio.cr == info.cr
        }
    }

    /** Fehlertexte (leer = gültig). Grenzen wie MeshCore/ZephCore. */
    fun validate(c: CompanionConfigChange, info: CompanionNodeInfo?): List<String> = buildList {
        c.name?.let { n ->
            when {
                n.isBlank() -> add("Name darf nicht leer sein")
                n.trim().toByteArray(Charsets.UTF_8).size > CompanionProtocol.MAX_NAME_BYTES -> add("Name ist länger als 31 Byte (UTF-8)")
                else -> Unit
            }
        }
        c.radio?.let { r ->
            if (r.freqMhz !in 150.0..2500.0) add("Frequenz muss zwischen 150 und 2500 MHz liegen")
            if (r.bwKhz !in 7.0..500.0) add("Bandbreite muss zwischen 7 und 500 kHz liegen")
            if (r.sf !in 5..12) add("Spreading Factor muss 5–12 sein")
            if (r.cr !in 5..8) add("Coding Rate muss 5–8 sein")
        }
        c.txPowerDbm?.let { p ->
            val max = info?.maxTxPowerDbm ?: 30
            if (p < -9 || p > max) add("Sendeleistung muss zwischen −9 und $max dBm liegen")
        }
        if ((c.lat == null) != (c.lon == null)) add("Breiten- und Längengrad nur zusammen setzen")
        c.lat?.let { if (it !in -90.0..90.0) add("Breitengrad muss zwischen −90 und 90 liegen") }
        c.lon?.let { if (it !in -180.0..180.0) add("Längengrad muss zwischen −180 und 180 liegen") }
        c.pathHashMode?.let { if (it !in 0..2) add("Pfad-Hash-Modus muss 0, 1 oder 2 sein") }
        if ((c.manualAddContacts != null || c.telemetryChanged) && info?.telemetryModes == null) add("Kontakt-Verhalten erst nach dem Einlesen der Node-Daten änderbar")
        listOfNotNull(c.telemetryBase, c.telemetryLoc, c.telemetryEnv).forEach { if (it !in 0..2) add("Telemetrie-Modus muss 0, 1 oder 2 sein") }
        c.autoaddConfig?.let { if (it !in 0..0x1F) add("Auto-Add-Konfiguration ungültig") }
        c.devicePin?.let { if (it != 0 && it !in 100_000..999_999) add("PIN muss sechsstellig sein (100000–999999) oder 0") }
    }

    /** Kontakttyp als Text (ADV_TYPE_*). */
    fun contactType(type: Int): String = when (type) { 1 -> "Chat"; 2 -> "Repeater"; 3 -> "Room"; 4 -> "Sensor"; else -> "Typ $type" }

    /** Pfadlänge des Kontakts: „Flood“ (unbekannt), „direkt“ (0 Hops) oder „n Hops“. */
    fun pathText(outPathLen: Int): String = when {
        outPathLen < 0 || outPathLen == 0xFF -> "Flood"
        outPathLen == 0 -> "direkt"
        else -> "${outPathLen and 63} Hops"
    }
}
