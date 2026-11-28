package com.meshcore.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.ui.KeyboardList
import com.meshcore.desktop.ui.ListKeyNav
import com.meshcore.desktop.ui.NavKey
import com.meshcore.desktop.ui.badgeFor
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class KeyboardScrollTest {
    @get:Rule val rule = createComposeRule()

    @Test fun navigationRules() {
        assertEquals(0, ListKeyNav.next(NavKey.DOWN, -1, 10, 5))     // ↓ ohne Auswahl → erster
        assertEquals(9, ListKeyNav.next(NavKey.UP, -1, 10, 5))       // ↑ ohne Auswahl → letzter
        assertEquals(4, ListKeyNav.next(NavKey.DOWN, 3, 10, 5))
        assertEquals(9, ListKeyNav.next(NavKey.DOWN, 9, 10, 5))      // am Ende bleiben
        assertEquals(0, ListKeyNav.next(NavKey.UP, 0, 10, 5))
        assertEquals(8, ListKeyNav.next(NavKey.PAGE_DOWN, 3, 10, 5))
        assertEquals(9, ListKeyNav.next(NavKey.PAGE_DOWN, 7, 10, 5))
        assertEquals(0, ListKeyNav.next(NavKey.PAGE_UP, 3, 10, 5))
        assertEquals(0, ListKeyNav.next(NavKey.HOME, 6, 10, 5))
        assertEquals(9, ListKeyNav.next(NavKey.END, 2, 10, 5))
        assertEquals(-1, ListKeyNav.next(NavKey.DOWN, 0, 0, 5))      // leere Liste
        assertEquals(48, ListKeyNav.nextScroll(NavKey.DOWN, 0, 1000, 400))
        assertEquals(352, ListKeyNav.nextScroll(NavKey.PAGE_DOWN, 0, 1000, 400))
        assertEquals(1000, ListKeyNav.nextScroll(NavKey.END, 10, 1000, 400))
        assertEquals(0, ListKeyNav.nextScroll(NavKey.UP, 10, 1000, 400))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun keyboardListMovesSelectionScrollsAndEnters() {
        val items = (1..40).map { "get key$it" }
        var entered = -1
        rule.setContent {
            BauhausTheme(ThemeMode.DARK) {
                var sel by remember { mutableStateOf(-1) }
                KeyboardList(items, sel, onSelect = { sel = it }, onEnter = { entered = it }, modifier = Modifier.height(200.dp).fillMaxWidth()) { item, selected, select ->
                    Text((if (selected) "▶ " else "") + item, Modifier.fillMaxWidth().clickable { select() }.padding(4.dp))
                }
            }
        }
        rule.onNodeWithText("get key1").performClick()                 // Klick wählt und gibt Fokus
        rule.onNodeWithText("▶ get key1").assertIsDisplayed()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) }
        rule.onNodeWithText("▶ get key3").assertIsDisplayed()
        rule.onRoot().performKeyInput { pressKey(Key.MoveEnd) }
        rule.waitForIdle()
        rule.onNodeWithText("▶ get key40").assertIsDisplayed()          // mitgescrollt bis ans Ende
        rule.onRoot().performKeyInput { pressKey(Key.MoveHome) }
        rule.waitForIdle()
        rule.onNodeWithText("▶ get key1").assertIsDisplayed()
        rule.onRoot().performKeyInput { pressKey(Key.PageDown) }
        rule.waitForIdle()
        rule.onRoot().performKeyInput { pressKey(Key.Enter) }
        assertEquals("Enter liefert die markierte Zeile", true, entered > 0)
        rule.onNodeWithText("▶ " + items[entered]).assertIsDisplayed()
    }

    @Test fun statusBadgeShowsConnectedWithFirmware() {
        val blue = Color.Blue; val green = Color.Green; val ochre = Color.Yellow; val grey = Color.Gray
        val companion = SessionState(connecting = true, connected = true, transport = TransportKind.USB_SERIAL, role = DeviceRole.COMPANION, companionFirmware = "ZephCore")
        assertEquals(blue to "Verbunden (ZephCore)", badgeFor(companion, blue, green, ochre, grey))   // trotz connecting=true
        val mesh = companion.copy(companionFirmware = null, companion = CompanionNodeInfo(firmwareVersion = "v1.9.0 MeshCore"))
        assertEquals(blue to "Verbunden (MeshCore)", badgeFor(mesh, blue, green, ochre, grey))
        val direct = SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER, firmware = "v1.18.2-zephcore")
        assertEquals(green to "Verbunden (ZephCore)", badgeFor(direct, blue, green, ochre, grey))
        assertEquals(ochre to "Verbinde …", badgeFor(SessionState(connecting = true), blue, green, ochre, grey))
        assertEquals(ochre to "Verbinde …", badgeFor(SessionState(connected = true), blue, green, ochre, grey))   // Rolle noch unbekannt
        assertEquals(grey to "Nicht verbunden", badgeFor(SessionState(), blue, green, ochre, grey))
    }
}
