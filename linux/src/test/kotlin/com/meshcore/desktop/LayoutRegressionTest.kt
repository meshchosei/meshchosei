package com.meshcore.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.meshcore.desktop.mcp.BridgeStatus
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.ui.BauhausCard
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.ui.Sidebar
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import org.junit.Rule
import org.junit.Test

/**
 * Regression: „Asking for intrinsic measurements of SubcomposeLayout layouts is not supported“.
 * BauhausCard maß früher mit IntrinsicSize.Min – mit einer LazyColumn im Inhalt (Repeater-Login) stürzte die App ab.
 */
class LayoutRegressionTest {
    @get:Rule val rule = createComposeRule()

    @Test fun bauhausCardWithLazyColumnRenders() {
        rule.setContent {
            BauhausTheme(ThemeMode.DARK) {
                Row(Modifier.height(400.dp)) {
                    BauhausCard(Modifier.weight(1f).fillMaxHeight(), title = "Repeater", edge = androidx.compose.ui.graphics.Color.Blue) {
                        LazyColumn(Modifier.fillMaxWidth().weight(1f)) { items((1..50).toList()) { Text("Repeater $it") } }
                    }
                    BauhausCard(Modifier.weight(1f), title = "Ohne Kante") { Text("Inhalt") }
                }
            }
        }
        rule.onNodeWithText("Repeater 1").assertIsDisplayed()
        rule.onNodeWithText("Inhalt").assertIsDisplayed()
    }

    @Test fun sidebarRendersAllSectionsLockedAndActive() {
        for (s in listOf(SessionState(), SessionState(connected = true, role = DeviceRole.COMPANION, loggedIn = true))) {
            val r = createComposeRule()
            r.apply(object : org.junit.runners.model.Statement() {
                override fun evaluate() {
                    r.setContent {
                        BauhausTheme(ThemeMode.DARK) { Sidebar(s, Screen.CONNECTION, BridgeStatus(), false, {}, {}) }
                    }
                    r.onNodeWithText("Backup").assertExists()
                    r.onNodeWithText("Repeater-Login").assertExists()
                }
            }, org.junit.runner.Description.EMPTY).evaluate()
        }
    }
}
