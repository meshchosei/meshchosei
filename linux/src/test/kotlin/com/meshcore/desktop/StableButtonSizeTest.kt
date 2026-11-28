package com.meshcore.desktop

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.meshcore.desktop.mcp.BridgeStatus
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.ui.Sidebar
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.components.BusyButton
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Braille-Spinner im Arbeitszustand: Buttons behalten Breite und Höhe (kein Wackeln). */
class StableButtonSizeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun busyButtonKeepsItsSize() {
        for ((label, busyText) in listOf("Suchen" to "Suche…", "Senden" to null, "Alle einlesen" to "Speichere…", "Einloggen" to "Login läuft…", "OK" to "Verbinde mit dem Companion…")) {
            var busy by mutableStateOf(false)
            val r = createComposeRule()
            r.apply(object : org.junit.runners.model.Statement() {
                override fun evaluate() {
                    r.mainClock.autoAdvance = false
                    r.setContent { BauhausTheme(ThemeMode.DARK) {
                        BusyButton(busy = busy, onClick = {}, containerColor = Color.Blue, busyText = busyText, modifier = Modifier.testTag("b")) { Text(label) }
                        SegmentButton(label, false, {}, Modifier.testTag("s"), busy = busy)
                    } }
                    r.mainClock.advanceTimeByFrame()
                    val idle = r.onNodeWithTag("b").fetchSemanticsNode().size
                    val idleSeg = r.onNodeWithTag("s").fetchSemanticsNode().size
                    busy = true
                    r.mainClock.advanceTimeBy(250)
                    assertEquals("$label: Größe im Arbeitszustand", idle, r.onNodeWithTag("b").fetchSemanticsNode().size)
                    assertEquals("$label (Segment)", idleSeg, r.onNodeWithTag("s").fetchSemanticsNode().size)
                    busy = false
                    r.mainClock.advanceTimeBy(100)
                    assertEquals(idle, r.onNodeWithTag("b").fetchSemanticsNode().size)
                }
            }, org.junit.runner.Description.EMPTY).evaluate()
        }
    }

    @Test fun bleScanButtonKeepsSizeWhenSwitchingToStop() {
        var scanning by mutableStateOf(false)
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { com.meshcore.desktop.ui.BleScanButton(scanning, enabled = true, Modifier.testTag("scan")) {} } }
        rule.mainClock.advanceTimeByFrame()
        val idle = rule.onNodeWithTag("scan").fetchSemanticsNode().size
        rule.onNodeWithText("BLE-Scan").assertExists()
        scanning = true
        rule.mainClock.advanceTimeBy(250)
        rule.onNodeWithText("Stopp").assertExists()
        assertEquals(idle, rule.onNodeWithTag("scan").fetchSemanticsNode().size)
    }

    /** Textfeld und Aktions-Button daneben: beide 40 dp, bündig (mit und ohne Beschriftung/Text). */
    @Test fun textFieldsAndButtonsShareOneHeight() {
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { androidx.compose.foundation.layout.Column {
            com.meshcore.desktop.ui.CompactTextField("", {}, label = { Text("Befehl an Berg") }, modifier = Modifier.testTag("f1"))
            com.meshcore.desktop.ui.CompactTextField("52.520008", {}, label = { Text("Breitengrad (lat)") }, isError = true, modifier = Modifier.testTag("f2"))
            com.meshcore.desktop.ui.CompactTextField("x", {}, modifier = Modifier.testTag("f3"))
            BusyButton(busy = false, onClick = {}, containerColor = Color.Red, modifier = Modifier.testTag("b").height(com.meshcore.desktop.ui.CONTROL_HEIGHT)) { Text("Senden") }
        } } }
        rule.mainClock.advanceTimeByFrame()
        val px = with(rule.density) { com.meshcore.desktop.ui.CONTROL_HEIGHT.roundToPx() }
        for (t in listOf("f1", "f2", "f3", "b")) assertEquals(t, px, rule.onNodeWithTag(t).fetchSemanticsNode().size.height)
    }

    @Test fun headerShowsAtMostThreeQuietBadges() {
        val none = SessionState()
        assertEquals(emptyList<com.meshcore.desktop.ui.HeaderBadge>(), com.meshcore.desktop.ui.headerBadges(none, false))
        val node = SessionState(connected = true, role = com.meshcore.desktop.session.DeviceRole.COMPANION)
        assertEquals(listOf("Node OK"), com.meshcore.desktop.ui.headerBadges(node, false).map { it.label })
        val both = node.copy(loggedIn = true)
        assertEquals(listOf("Node OK", "Repeater OK", "KI-Brücke an"), com.meshcore.desktop.ui.headerBadges(both, true).map { it.label })
        val usb = SessionState(connected = true, role = com.meshcore.desktop.session.DeviceRole.DIRECT_REPEATER)
        assertEquals(listOf("Repeater OK"), com.meshcore.desktop.ui.headerBadges(usb, false).map { it.label })
    }

    @Test fun sharedLoginFilterMatchesNameOrKeyPrefix() {
        val f = com.meshcore.desktop.session.NearbyFilter
        assertEquals(true, f.matches("", "Berg", "cc35"))
        assertEquals(true, f.matches("berg", "Funk Berg-Süd", "cc35"))
        assertEquals(true, f.matches("CC3", "x", "cc35126550d6"))
        assertEquals(false, f.matches("35", "x", "cc35126550d6"))   // Key nur als Präfix
    }

    @Test fun sidebarHeaderHasNoStatusLine() {
        rule.mainClock.autoAdvance = false
        rule.setContent { BauhausTheme(ThemeMode.DARK) { Sidebar(SessionState(), Screen.CONNECTION, BridgeStatus(), false, {}, {}) } }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("meshchōsei").assertExists()
        rule.onNodeWithText("Nicht verbunden").assertDoesNotExist()
    }
}
