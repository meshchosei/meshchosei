package com.meshcore.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.MapStart
import com.meshcore.desktop.session.PositionRules
import com.meshcore.desktop.session.SlippyMap
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.desktop.ui.PositionScreen
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.ui.MenuSection
import com.meshcore.desktop.ui.TileCache
import com.meshcore.desktop.ui.gridStep
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Slippy-Map-Umrechnung, Startposition und Speichern von lat/lon. */
class MapRulesTest {
    @get:Rule val rule = createComposeRule()

    // ---------------------------------------------------------------- Umrechnung (Referenzwerte: OSM-Wiki „Slippy map tilenames“)

    @Test fun latLonToTileAndPixel() {
        // Berlin, Brandenburger Tor bei z = 15 → 17601/10746 (unabhängig nachgerechnet mit der OSM-Wiki-Formel
        // x = ⌊(lon+180)/360·2^z⌋, y = ⌊(1 − asinh(tan φ)/π)/2·2^z⌋)
        assertEquals(17601 to 10746, SlippyMap.tileOf(52.516275, 13.377704, 15))
        assertEquals(0 to 0, SlippyMap.tileOf(85.0, -180.0, 0))
        // Weltmitte = Mitte der z0-Kachel
        assertEquals(128.0, SlippyMap.lonToX(0.0, 0), 1e-9)
        assertEquals(128.0, SlippyMap.latToY(0.0, 0), 1e-9)
        assertEquals(0.0, SlippyMap.latToY(SlippyMap.MAX_LAT, 0), 1e-6)
        val (px, py) = SlippyMap.pixelInTile(52.516275, 13.377704, 15)
        assertTrue(px in 0..255 && py in 0..255)
    }

    @Test fun roundTripKeepsSixDecimals() {
        for ((la, lo) in listOf(52.520008 to 13.404954, -33.868820 to 151.209296, 0.0 to 0.0, 64.1466 to -21.9426)) {
            for (z in listOf(2, 10, 18)) {
                assertEquals(la, SlippyMap.yToLat(SlippyMap.latToY(la, z), z), 1e-7)
                assertEquals(lo, SlippyMap.xToLon(SlippyMap.lonToX(lo, z), z), 1e-7)
            }
        }
        assertEquals(SlippyMap.MAX_LAT, SlippyMap.yToLat(SlippyMap.latToY(89.9, 5), 5), 1e-6)   // Pol wird geklemmt
        assertEquals(-170.0, SlippyMap.wrapLon(190.0), 1e-9)
        assertEquals(170.0, SlippyMap.wrapLon(-190.0), 1e-9)
    }

    @Test fun visibleTilesWrapAroundAndSkipPoles() {
        val z = 2
        val tiles = SlippyMap.visibleTiles(cx = 10.0, cy = 512.0, width = 512, height = 512, z = z)
        assertTrue(tiles.any { it.x == 3 })            // links über die Datumsgrenze → Kachel 3
        assertTrue(tiles.all { it.y in 0..3 })
        assertTrue(SlippyMap.visibleTiles(512.0, -300.0, 256, 256, z).isEmpty())   // oberhalb der Karte
        assertEquals("https://tile.openstreetmap.org/15/17601/10746.png", SlippyMap.tileUrl(15, 17601, 10746))
        assertEquals(2, SlippyMap.clampZoom(0)); assertEquals(19, SlippyMap.clampZoom(25))
        assertEquals(1.0, gridStep(6.0), 1e-9); assertEquals(0.01, gridStep(0.05), 1e-9)
    }

    // ---------------------------------------------------------------- Startposition

    @Test fun startUsesOwnCoordinatesFirst() {
        val s = MapStart.choose(52.520008, 13.404954, listOf(48.1 to 11.6), "Europe/Berlin")
        assertEquals(MapStart.Source.OWN, s.source); assertFalse(s.approximate)
        assertEquals(52.520008, s.lat, 0.0); assertEquals(15, s.zoom)
    }

    @Test fun startFallsBackToNeighborCentroidThenTimezone() {
        val n = MapStart.choose(0.0, 0.0, listOf(52.0 to 13.0, 54.0 to 15.0, 0.0 to 0.0), "Europe/Berlin")
        assertEquals(MapStart.Source.NEIGHBORS, n.source); assertTrue(n.approximate)
        assertEquals(53.0, n.lat, 1e-9); assertEquals(14.0, n.lon, 1e-9)            // 0.0/0.0 zählt nicht
        val tz = MapStart.choose(null, null, emptyList(), "Europe/Berlin")
        assertEquals(MapStart.Source.TIMEZONE, tz.source); assertEquals(51.1, tz.lat, 1e-9)
        assertEquals(MapStart.Source.TIMEZONE, MapStart.choose(0.0, 0.0, emptyList(), "Europe/Tallinn").source)   // Kontinent
        assertEquals(MapStart.Source.DEFAULT, MapStart.choose(0.0, 0.0, emptyList(), "UTC").source)
    }

    // ---------------------------------------------------------------- Werte & Befehle

    @Test fun positionValuesAndCommands() {
        assertEquals(52.520008, PositionRules.parse("> 52.520008")!!, 0.0)
        assertEquals(13.5, PositionRules.parse("13,5")!!, 0.0)
        assertNull(PositionRules.parse("abc"))
        assertFalse(PositionRules.isSet(0.0, 0.0)); assertTrue(PositionRules.isSet(0.0, 13.4))
        assertFalse(PositionRules.validLat(91.0)); assertFalse(PositionRules.validLon(-181.0))
        assertEquals(listOf("set lat 52.520008", "set lon 13.404954"), PositionRules.commands(52.5200081, 13.4049539))
        assertEquals(listOf("set lat -33.868820", "set lon 151.209296"), PositionRules.commands(-33.86882, 151.209296))
    }

    /** USB-direkt-Repeater: set lat, dann set lon – nacheinander; bei Fehler kein zweiter Befehl. */
    @Test fun saveSendsLatThenLonSequentially() = runBlocking {
        val sent = mutableListOf<String>()
        var failLat = false
        var listener: TransportListener? = null
        val t = object : Transport {
            override val kind = TransportKind.USB_SERIAL
            override val label = "ttyACM0"
            override fun open(l: TransportListener) { listener = l }
            override fun sendFrame(payload: ByteArray) {}
            override fun sendLine(text: String) {
                val c = text.trim(); synchronized(sent) { sent += c }
                val reply = when {
                    c == "ver" -> "v1.14.0 (Build: 1-Nov-2026)"; c == "board" -> "Seeed Wio Tracker L1"
                    c.startsWith("set lat") && failLat -> "Error: unknown config"
                    c.startsWith("set ") -> "OK"; c == "get lat" -> "> 52.520008"; c == "get lon" -> "> 13.404954"; else -> "OK"
                }
                Thread { Thread.sleep(15); listener!!.onLine(c); listener!!.onLine("  -> $reply") }.start()
            }
            override fun close() {}
        }
        val session = DeviceSession(InMemorySettings(), handshakeWaitMs = 50L, transportFactory = { _, _, _, _ -> t })
        session.connect(TransportKind.USB_SERIAL, "/dev/ttyACM0")
        val r = session.saveRepeaterPosition(52.5200081, 13.4049539)
        assertTrue(r.all { it.ok })
        val sets = synchronized(sent) { sent.filter { it.startsWith("set ") || it.startsWith("get l") } }
        assertEquals(listOf("set lat 52.520008", "set lon 13.404954", "get lat", "get lon"), sets)
        assertEquals("52.520008", session.state.value.repeaterConfig["lat"])

        synchronized(sent) { sent.clear() }; failLat = true
        val r2 = session.saveRepeaterPosition(48.0, 11.0)
        assertEquals(1, r2.size); assertFalse(r2[0].ok)
        assertFalse("kein set lon nach Fehler", synchronized(sent) { sent.any { it.startsWith("set lon") } })
        session.close()
    }

    // ---------------------------------------------------------------- Menü & Oberfläche

    @Test fun menuAndScreenRenderOffline() {
        assertEquals(MenuSection.REPEATER, Screen.POSITION.section)
        TileCache.networkEnabled = false   // Tests laden nie Kacheln aus dem Netz
        val app = AppController(InMemorySettings())
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Box(Modifier.size(1280.dp, 760.dp)) { PositionScreen(app) } } }
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Position speichern").assertExists()
        rule.onNodeWithText("+").assertExists()
        app.shutdown()
    }
}
