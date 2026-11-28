package com.meshcore.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppVersion
import com.meshcore.desktop.session.SlippyMap
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * OSM-Kacheln laden – nach der Tile Usage Policy von openstreetmap.org: eindeutiger User-Agent, höchstens 2 parallele
 * Verbindungen, Disk-Cache (`~/.cache/meshchosei/tiles`, 7 Tage gültig) und Memory-Cache. Fehlgeschlagene Kacheln
 * werden 60 s nicht erneut angefragt (offline → Raster statt Dauerschleife).
 */
object TileCache {
    const val USER_AGENT = "meshchosei/${AppVersion.NAME} (+https://github.com/meshchosei/meshchosei)"
    private const val MAX_AGE_MS = 7L * 24 * 3600 * 1000
    private val dir: File by lazy {
        val base = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(::File) ?: File(System.getProperty("user.home"), ".cache")
        File(base, "meshchosei/tiles")
    }
    private val memory = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 300
    }
    private val failedUntil = HashMap<String, Long>()
    private val net = Semaphore(2)
    @Volatile var lastOnline: Boolean? = null; private set
    /** false = keine Netzabfragen (Tests); Kacheln nur aus dem Cache. */
    @Volatile var networkEnabled = true

    fun cached(k: String): ImageBitmap? = synchronized(memory) { memory[k] }

    suspend fun load(z: Int, x: Int, y: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val k = "$z/$x/$y"
        cached(k)?.let { return@withContext it }
        val f = File(dir, "$k.png")
        if (f.isFile && System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS) decode(f.readBytes())?.let { put(k, it); return@withContext it }
        if (!networkEnabled || (synchronized(failedUntil) { failedUntil[k] } ?: 0L) > System.currentTimeMillis()) return@withContext decodeStale(f, k)
        val bytes = net.withPermit {
            runCatching {
                val c = URL(SlippyMap.tileUrl(z, x, y)).openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.connectTimeout = 6000; c.readTimeout = 8000
                try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
            }.getOrNull()
        }
        if (bytes == null) {
            lastOnline = false
            synchronized(failedUntil) { failedUntil[k] = System.currentTimeMillis() + 60_000L }
            return@withContext decodeStale(f, k)
        }
        lastOnline = true
        runCatching { f.parentFile.mkdirs(); f.writeBytes(bytes) }
        decode(bytes)?.also { put(k, it) }
    }

    /** Abgelaufene Kachel von der Platte ist offline besser als nichts. */
    private fun decodeStale(f: File, k: String): ImageBitmap? = if (f.isFile) decode(f.readBytes())?.also { put(k, it) } else null
    private fun put(k: String, b: ImageBitmap) = synchronized(memory) { memory[k] = b }
    private fun decode(b: ByteArray): ImageBitmap? = runCatching { org.jetbrains.skia.Image.makeFromEncoded(b).toComposeImageBitmap() }.getOrNull()
}

/** Weiterer Punkt auf der Karte (Nachbar-Repeater). */
data class MapPoint(val lat: Double, val lon: Double, val label: String)

/**
 * Schlanke OSM-Karte: Ziehen verschiebt, Mausrad und +/− zoomen (um den Mauszeiger), Klick setzt den Marker.
 * Ohne Netz bleibt ein Koordinaten-Raster mit den Nachbarn als Orientierung.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun OsmMapView(
    centerLat: Double, centerLon: Double, zoom: Int,
    marker: Pair<Double, Double>?, points: List<MapPoint>,
    /** Beschriftung des Standortmarkers (Name des aktiven Repeaters), null = ohne. */
    markerLabel: String? = null,
    onViewChange: (lat: Double, lon: Double, zoom: Int) -> Unit,
    onPick: (lat: Double, lon: Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val bc = LocalBauhausColors.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val tiles = remember { mutableStateMapOf<String, ImageBitmap>() }
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val cx = SlippyMap.lonToX(centerLon, zoom); val cy = SlippyMap.latToY(centerLat, zoom)
    val visible = remember(cx.toInt() / 64, cy.toInt() / 64, zoom, size) { SlippyMap.visibleTiles(cx, cy, size.width, size.height, zoom) }
    LaunchedEffect(visible) {
        for (t in visible) {
            val k = "${t.z}/${t.x}/${t.y}"
            if (k !in tiles) TileCache.cached(k)?.let { tiles[k] = it } ?: scope.launch { TileCache.load(t.z, t.x, t.y)?.let { tiles[k] = it } }
        }
    }
    // aktuelle Werte für die Gesten (die pointerInput-Blöcke laufen weiter)
    val view by androidx.compose.runtime.rememberUpdatedState(Triple(centerLat, centerLon, zoom))
    fun screenToLatLon(p: Offset): Pair<Double, Double> {
        val (la, lo, z) = view
        val wx = SlippyMap.lonToX(lo, z) + p.x - size.width / 2.0
        val wy = SlippyMap.latToY(la, z) + p.y - size.height / 2.0
        return SlippyMap.yToLat(wy, z).coerceIn(-SlippyMap.MAX_LAT, SlippyMap.MAX_LAT) to SlippyMap.wrapLon(SlippyMap.xToLon(wx, z))
    }
    fun zoomAt(p: Offset, newZoom: Int) {
        val (la, lo, z) = view
        val nz = SlippyMap.clampZoom(newZoom); if (nz == z) return
        // Punkt unter dem Mauszeiger bleibt stehen
        val (pla, plo) = screenToLatLon(p)
        val nx = SlippyMap.lonToX(plo, nz) - (p.x - size.width / 2.0)
        val ny = SlippyMap.latToY(pla, nz) - (p.y - size.height / 2.0)
        onViewChange(SlippyMap.yToLat(ny, nz), SlippyMap.wrapLon(SlippyMap.xToLon(nx, nz)), nz)
    }

    Box(modifier.clip(BauhausCornerShape).background(MaterialTheme.colorScheme.surfaceVariant).border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)) {
        Canvas(
            Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        val (la, lo, z) = view
                        val nx = SlippyMap.lonToX(lo, z) - drag.x; val ny = SlippyMap.latToY(la, z) - drag.y
                        onViewChange(SlippyMap.yToLat(ny, z).coerceIn(-SlippyMap.MAX_LAT, SlippyMap.MAX_LAT), SlippyMap.wrapLon(SlippyMap.xToLon(nx, z)), z)
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onTap = { p -> val (a, b) = screenToLatLon(p); onPick(a, b) }, onDoubleTap = { p -> zoomAt(p, view.third + 1) }) }
                .onPointerEvent(PointerEventType.Scroll) { e ->
                    val ch = e.changes.first()
                    val dy = ch.scrollDelta.y
                    if (dy != 0f) zoomAt(ch.position, view.third + if (dy < 0) 1 else -1)
                }
        ) {
            val left = cx - size.width / 2.0; val top = cy - size.height / 2.0
            // Text nur innerhalb der Fläche zeichnen – drawText verlangt positive Restbreite/-höhe
            fun label(text: String, at: Offset, style: TextStyle) {
                if (at.x < 0f || at.y < 0f || at.x > size.width - 24f || at.y > size.height - 12f) return
                drawText(measurer, text, at, style, maxLines = 1, size = Size(size.width - at.x, size.height - at.y))
            }
            fun toScreen(la: Double, lo: Double): Offset {
                var x = SlippyMap.lonToX(lo, zoom) - left
                val w = SlippyMap.worldSize(zoom)
                if (x < -w / 2) x += w else if (x > size.width + w / 2) x -= w
                return Offset(x.toFloat(), (SlippyMap.latToY(la, zoom) - top).toFloat())
            }
            // Kacheln
            for (t in visible) tiles["${t.z}/${t.x}/${t.y}"]?.let {
                drawImage(it, dstOffset = IntOffset(t.screenX.toInt(), t.screenY.toInt()), dstSize = IntSize(SlippyMap.TILE, SlippyMap.TILE))
            }
            // Koordinaten-Raster (immer dezent, ohne Kacheln die Orientierung)
            val spanDeg = 360.0 / 2.0.pow(zoom) * (size.width / SlippyMap.TILE.toDouble())
            val step = gridStep(spanDeg)
            val gridColor = if (tiles.isEmpty()) Color(0x55888888) else Color(0x22000000)
            val lonStart = floor(SlippyMap.xToLon(left, zoom) / step) * step
            var lo = lonStart
            while (lo <= SlippyMap.xToLon(left + size.width, zoom) + step) {
                val x = toScreen(0.0, lo).x
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height.toFloat()))
                if (tiles.isEmpty()) label(fmtDeg(lo, step), Offset(x + 3, 3f), TextStyle(fontSize = 10.sp, color = Color(0xFF999999)))
                lo += step
            }
            val latTop = SlippyMap.yToLat(top, zoom); val latBottom = SlippyMap.yToLat(top + size.height, zoom)
            var la = floor(latBottom / step) * step
            while (la <= latTop + step) {
                val y = toScreen(la, 0.0).y
                drawLine(gridColor, Offset(0f, y), Offset(size.width.toFloat(), y))
                if (tiles.isEmpty()) label(fmtDeg(la, step), Offset(3f, y + 2), TextStyle(fontSize = 10.sp, color = Color(0xFF999999)))
                la += step
            }
            // Nachbarn: kleine Kobalt-Quadrate mit Namen
            for (p in points) {
                val o = toScreen(p.lat, p.lon)
                if (o.x < -50 || o.y < -20 || o.x > size.width + 50 || o.y > size.height + 20) continue
                drawRect(bc.cobalt, topLeft = o - Offset(5f, 5f), size = Size(10f, 10f))
                drawRect(Color.Black, topLeft = o - Offset(5f, 5f), size = Size(10f, 10f), style = Stroke(1.5f))
                label(p.label, o + Offset(8f, -7f), TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Black, background = Color(0xCCFFFFFF)))
            }
            // Bauhaus-Standortmarker: roter Kreis mit schwarzem Rand, Ocker-Fadenkreuz
            marker?.let { (ma, mo) ->
                val o = toScreen(ma, mo)
                drawLine(bc.ochre, o - Offset(18f, 0f), o + Offset(18f, 0f), strokeWidth = 3f)
                drawLine(bc.ochre, o - Offset(0f, 18f), o + Offset(0f, 18f), strokeWidth = 3f)
                drawCircle(bc.signalRed, radius = 9f, center = o)
                drawCircle(Color.Black, radius = 9f, center = o, style = Stroke(2.5f))
                markerLabel?.takeIf { it.isNotBlank() }?.let { label(it, o + Offset(14f, -22f), TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.Black, background = Color(0xE6FFFFFF))) }
            }
        }
        // Zoom-Knöpfe
        Column(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            listOf("+" to 1, "−" to -1).forEach { (t, d) ->
                OutlinedButton(onClick = { zoomAt(Offset(size.width / 2f, size.height / 2f), zoom + d) }, shape = BauhausCornerShape,
                    modifier = Modifier.size(40.dp).padding(bottom = 4.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Text(t, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("z$zoom", fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)).padding(horizontal = 4.dp))
        // Pflicht-Namensnennung (ODbL)
        Text(if (tiles.isEmpty()) tr("Offline – Koordinaten-Raster") else "© OpenStreetMap-Mitwirkende", fontSize = 10.sp,
            color = Color.Black, modifier = Modifier.align(Alignment.BottomEnd).background(Color(0xCCFFFFFF)).padding(horizontal = 4.dp, vertical = 1.dp))
    }
}

/** Rasterweite in Grad, ca. 4–8 Linien über die Breite. */
internal fun gridStep(spanDeg: Double): Double {
    val raw = spanDeg / 6.0
    val mag = 10.0.pow(floor(log10(raw)))
    return listOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { it >= raw }
}

private fun fmtDeg(v: Double, step: Double): String {
    val dec = when { step >= 1 -> 0; step >= 0.1 -> 1; step >= 0.01 -> 2; else -> 3 }
    return String.format(java.util.Locale.US, "%.${dec}f°", if (abs(v) < 1e-9) 0.0 else v)
}
