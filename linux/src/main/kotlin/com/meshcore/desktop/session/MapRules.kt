package com.meshcore.desktop.session

import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * Slippy-Map-Mathematik (OpenStreetMap/Web-Mercator, 256-px-Kacheln). „Weltpixel“ = Pixel auf der gesamten Karte
 * bei Zoomstufe z (Breite 256·2^z). Rein und unit-getestet (MapRulesTest).
 */
object SlippyMap {
    const val TILE = 256
    const val MIN_ZOOM = 2
    const val MAX_ZOOM = 19
    /** Web-Mercator-Grenze (Kacheln decken nur ±85.0511° ab). */
    const val MAX_LAT = 85.05112878

    fun worldSize(z: Int): Double = TILE * 2.0.pow(z)

    fun lonToX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * worldSize(z)

    fun latToY(lat: Double, z: Int): Double {
        val r = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * worldSize(z)
    }

    fun xToLon(x: Double, z: Int): Double = x / worldSize(z) * 360.0 - 180.0

    fun yToLat(y: Double, z: Int): Double {
        val n = PI - 2.0 * PI * y / worldSize(z)
        return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n))))
    }

    /** Kachel (x, y) mit dem Punkt bei Zoom z. */
    fun tileOf(lat: Double, lon: Double, z: Int): Pair<Int, Int> =
        floor(lonToX(lon, z) / TILE).toInt() to floor(latToY(lat, z) / TILE).toInt()

    /** Pixel innerhalb der Kachel (0..255). */
    fun pixelInTile(lat: Double, lon: Double, z: Int): Pair<Int, Int> =
        (floor(lonToX(lon, z)).toInt().mod(TILE)) to (floor(latToY(lat, z)).toInt().mod(TILE))

    fun clampZoom(z: Int): Int = z.coerceIn(MIN_ZOOM, MAX_ZOOM)

    /** Längengrad auf -180..180 zurückfalten (nach Verschieben über die Datumsgrenze). */
    fun wrapLon(lon: Double): Double { var l = (lon + 180.0) % 360.0; if (l < 0) l += 360.0; return l - 180.0 }

    data class Tile(val z: Int, val x: Int, val y: Int, val screenX: Double, val screenY: Double)

    /**
     * Sichtbare Kacheln für eine Ansicht [width]×[height] px mit Mittelpunkt in Weltpixeln ([cx], [cy]).
     * x wird um die Welt gefaltet, Kacheln außerhalb ±85° (y) entfallen.
     */
    fun visibleTiles(cx: Double, cy: Double, width: Int, height: Int, z: Int): List<Tile> {
        val n = 1 shl z
        val left = cx - width / 2.0; val top = cy - height / 2.0
        val tx0 = floor(left / TILE).toInt(); val tx1 = floor((left + width) / TILE).toInt()
        val ty0 = floor(top / TILE).toInt(); val ty1 = floor((top + height) / TILE).toInt()
        val out = ArrayList<Tile>()
        for (ty in ty0..ty1) {
            if (ty < 0 || ty >= n) continue
            for (tx in tx0..tx1) out += Tile(z, tx.mod(n), ty, tx * TILE - left, ty * TILE - top)
        }
        return out
    }

    /** OSM-Kachel-URL. */
    fun tileUrl(z: Int, x: Int, y: Int) = "https://tile.openstreetmap.org/$z/$x/$y.png"
}

/** Koordinaten lesen, prüfen, formatieren und die `set lat`/`set lon`-Befehle bauen. */
object PositionRules {
    /** Eingabe → Grad (Punkt oder Komma), null = keine Zahl. */
    fun parse(text: String?): Double? = text?.trim()?.removePrefix(">")?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun validLat(v: Double?) = v != null && v in -90.0..90.0
    fun validLon(v: Double?) = v != null && v in -180.0..180.0

    /** „Gesetzt“: gültig und nicht der Firmware-Platzhalter 0.0/0.0. */
    fun isSet(lat: Double?, lon: Double?) = validLat(lat) && validLon(lon) && !(lat == 0.0 && lon == 0.0)

    /** 6 Nachkommastellen (≈ 0,1 m), immer mit Punkt – die Firmware liest mit atof. */
    fun format(v: Double): String = String.format(Locale.US, "%.6f", v)

    /** Erst `set lat`, dann `set lon` – nacheinander, je eine Antwort abwarten. */
    fun commands(lat: Double, lon: Double): List<String> {
        require(validLat(lat) && validLon(lon)) { "Koordinaten außerhalb des gültigen Bereichs" }
        return listOf("set lat ${format(lat)}", "set lon ${format(lon)}")
    }
}

/** Startposition der Karte: eigene Koordinaten → Nachbar-Schwerpunkt → Zeitzone → Mitteleuropa. */
object MapStart {
    enum class Source { OWN, NEIGHBORS, TIMEZONE, DEFAULT }
    data class Start(val lat: Double, val lon: Double, val zoom: Int, val source: Source) {
        /** Nur eigene Koordinaten sind genau; sonst Hinweis „Ungefähre Startposition“. */
        val approximate get() = source != Source.OWN
    }

    /** Grobe Mittelpunkte häufiger Zeitzonen (Land/Region), Rest über den Kontinent. */
    private val ZONES = mapOf(
        "Europe/Berlin" to (51.1 to 10.4), "Europe/Vienna" to (47.6 to 14.1), "Europe/Zurich" to (46.8 to 8.2),
        "Europe/Amsterdam" to (52.2 to 5.3), "Europe/Brussels" to (50.6 to 4.6), "Europe/Luxembourg" to (49.8 to 6.1),
        "Europe/Paris" to (46.6 to 2.4), "Europe/London" to (53.0 to -1.5), "Europe/Dublin" to (53.3 to -7.7),
        "Europe/Madrid" to (40.2 to -3.7), "Europe/Lisbon" to (39.6 to -8.0), "Europe/Rome" to (42.8 to 12.6),
        "Europe/Copenhagen" to (56.0 to 10.0), "Europe/Stockholm" to (60.1 to 15.6), "Europe/Oslo" to (61.0 to 9.5),
        "Europe/Helsinki" to (62.0 to 25.7), "Europe/Warsaw" to (52.1 to 19.4), "Europe/Prague" to (49.8 to 15.5),
        "Europe/Budapest" to (47.2 to 19.5), "Europe/Athens" to (39.1 to 22.0), "Europe/Kyiv" to (49.0 to 31.3),
        "America/New_York" to (40.7 to -74.0), "America/Chicago" to (41.9 to -87.6), "America/Denver" to (39.7 to -105.0),
        "America/Los_Angeles" to (34.1 to -118.2), "America/Toronto" to (43.7 to -79.4), "Australia/Sydney" to (-33.9 to 151.2),
        "Asia/Tokyo" to (35.7 to 139.7)
    )
    private val CONTINENTS = mapOf(
        "Europe" to (50.0 to 10.0), "America" to (39.0 to -98.0), "Africa" to (2.0 to 20.0), "Asia" to (34.0 to 100.0),
        "Australia" to (-25.0 to 134.0), "Pacific" to (-15.0 to 170.0), "Atlantic" to (40.0 to -30.0), "Indian" to (-10.0 to 75.0)
    )

    fun fromTimeZone(tzId: String): Pair<Double, Double>? =
        ZONES[tzId] ?: CONTINENTS[tzId.substringBefore('/')]

    fun choose(ownLat: Double?, ownLon: Double?, neighbors: List<Pair<Double, Double>>, tzId: String): Start {
        if (PositionRules.isSet(ownLat, ownLon)) return Start(ownLat!!, ownLon!!, 15, Source.OWN)
        val pts = neighbors.filter { (a, b) -> PositionRules.isSet(a, b) }
        if (pts.isNotEmpty()) return Start(pts.map { it.first }.average(), pts.map { it.second }.average(), 10, Source.NEIGHBORS)
        fromTimeZone(tzId)?.let { (a, b) -> return Start(a, b, if (tzId in ZONES) 6 else 4, Source.TIMEZONE) }
        return Start(50.0, 10.0, 4, Source.DEFAULT)
    }
}
