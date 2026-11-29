package com.meshcore.desktop.session

import com.meshcore.repeater.model.AntennaPreset
import kotlin.math.floor
import kotlin.math.pow

/**
 * Antennen- & EIRP-Rechner (wie „Hardware & Antenne“ der Android-App, [AntennaPreset] geteilt):
 * `EIRP = P_TX + G − L`, `ERP = EIRP − 2,15 dB`. Der Grenzwert richtet sich nach dem Frequenz-Teilband
 * (EU SRD 863–870 MHz, ERC/REC 70-03 Anhang 1 – in DE über die Allgemeinzuteilung der BNetzA umgesetzt).
 */
object EirpRules {
    const val DIPOLE_DBI = 2.15

    /** Teilband mit ERP-Grenzwert. */
    data class BandLimit(val name: String, val fromMhz: Double, val toMhz: Double, val erpDbm: Double, val dutyCycle: String) {
        val erpMw: Double get() = dbmToMw(erpDbm)
        val eirpDbm: Double get() = erpDbm + DIPOLE_DBI
    }

    val BANDS = listOf(
        BandLimit("EU 863–865 MHz", 863.0, 865.0, 14.0, "0,1 %"),
        BandLimit("EU 865–868 MHz", 865.0, 868.0, 14.0, "1 %"),
        BandLimit("EU g1 868,0–868,6 MHz", 868.0, 868.6, 14.0, "1 %"),
        BandLimit("EU g2 868,7–869,2 MHz", 868.7, 869.2, 14.0, "0,1 %"),
        BandLimit("EU g3 869,4–869,65 MHz", 869.4, 869.65, 27.0, "10 %"),
        BandLimit("EU g4 869,7–870,0 MHz", 869.7, 870.0, 14.0, "1 %"),
        BandLimit("US/FCC 902–928 MHz", 902.0, 928.0, 30.0, "—"),
    )

    /** Teilband für [freqMhz] (Kanalmitte); null = Lücke zwischen den Teilbändern oder unbekannte Region. */
    fun limitFor(freqMhz: Double?): BandLimit? = freqMhz?.let { f -> BANDS.firstOrNull { f >= it.fromMhz - 1e-6 && f <= it.toMhz + 1e-6 } }

    fun dbmToMw(dbm: Double): Double = 10.0.pow(dbm / 10.0)

    data class Result(
        val txDbm: Double, val gainDbi: Double, val lossDb: Double,
        val eirpDbm: Double, val erpDbm: Double, val limit: BandLimit?,
        /** Höchster zulässiger `tx`-Wert (ganze dBm, abgerundet); null ohne Grenzwert. */
        val maxTxDbm: Int?,
    ) {
        val eirpMw: Double get() = dbmToMw(eirpDbm)
        val erpMw: Double get() = dbmToMw(erpDbm)
        /** true/false = innerhalb/über dem Grenzwert, null = kein Grenzwert bekannt. */
        val compliant: Boolean? get() = limit?.let { erpDbm <= it.erpDbm + 0.01 }
        /** Reserve (positiv) bzw. Überschreitung (negativ) in dB. */
        val marginDb: Double? get() = limit?.let { it.erpDbm - erpDbm }
    }

    fun calculate(txDbm: Double, gainDbi: Double, lossDb: Double, freqMhz: Double?, hardwareMaxDbm: Double? = null): Result {
        val eirp = txDbm + gainDbi - lossDb
        val limit = limitFor(freqMhz)
        val maxTx = limit?.let { l ->
            val legal = floor(l.erpDbm + DIPOLE_DBI - gainDbi + lossDb + 1e-9).toInt()
            hardwareMaxDbm?.let { minOf(legal, floor(it).toInt()) } ?: legal
        }
        return Result(txDbm, gainDbi, lossDb, eirp, eirp - DIPOLE_DBI, limit, maxTx)
    }

    /** `get tx` → „22“, „22 dBm“, „> 22“. */
    fun parseTx(raw: String?): Double? = raw?.let { Regex("""-?\d+(?:[.,]\d+)?""").find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }

    /** `get radio` → „869.618,62.5,8,8“ → 869.618 (MHz). */
    fun parseFreqMhz(raw: String?): Double? = raw?.let { Regex("""\d{3,4}(?:\.\d+)?""").find(it)?.value?.toDoubleOrNull() }

    /** Dezimalzahl mit Komma oder Punkt in [range], sonst null. */
    fun parseNumber(text: String, range: ClosedFloatingPointRange<Double>): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in range }

    val PRESETS: List<AntennaPreset> = AntennaPreset.values().toList()
}
