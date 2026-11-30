package com.meshcore.repeater.ui

import androidx.compose.ui.graphics.Color
import com.meshcore.repeater.ui.components.McpIconRules
import com.meshcore.repeater.ui.components.ScrollbarRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v2.0: feste Köpfe/Füße der Seitenmenüs, sichtbare Scroll-Leiste und grünes MCP-Symbol. */
class SideMenuScrollTest {
    private val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private fun read(p: String) = File(src, "com/meshcore/repeater/ui/components/$p").readText()

    @Test fun noScrollbarWithoutOverflow() {
        assertNull(ScrollbarRules.thumb(800f, 0f, 0f, 96f))
        assertNull(ScrollbarRules.thumb(0f, 100f, 0f, 96f))
    }

    @Test fun thumbSizeAndPositionFollowTheContent() {
        // Inhalt doppelt so hoch wie sichtbar → Schieber halb so hoch
        assertEquals(0f to 400f, ScrollbarRules.thumb(800f, 800f, 0f, 96f))
        assertEquals(400f to 400f, ScrollbarRules.thumb(800f, 800f, 800f, 96f))
        assertEquals(200f to 400f, ScrollbarRules.thumb(800f, 800f, 400f, 96f))
        // sehr langer Inhalt → Mindestgröße, Ende bündig unten
        val (off, size) = ScrollbarRules.thumb(800f, 100_000f, 100_000f, 96f)!!
        assertEquals(96f, size); assertEquals(704f, off)
        // Werte außerhalb werden begrenzt
        assertEquals(0f, ScrollbarRules.thumb(800f, 800f, -50f, 96f)!!.first)
    }

    @Test fun draggingTheThumbMovesContentProportionally() {
        // Schieberbahn 400 px für 800 px Inhalt → 1 px Ziehen = 2 px scrollen
        assertEquals(100f, ScrollbarRules.scrollForDrag(50f, 800f, 400f, 800f))
        assertEquals(-100f, ScrollbarRules.scrollForDrag(-50f, 800f, 400f, 800f))
        assertEquals(0f, ScrollbarRules.scrollForDrag(50f, 400f, 400f, 800f))
    }

    @Test fun mcpIconIsGreenWhenRunningAndDimmedWhenOff() {
        val green = Color(0xFF2E7D32); val ochre = Color(0xFFE0A100); val grey = Color(0xFF777777)
        assertEquals(green, McpIconRules.tint(running = true, pending = false, ok = green, attention = ochre, off = grey))
        assertEquals(ochre, McpIconRules.tint(running = true, pending = true, ok = green, attention = ochre, off = grey))
        assertEquals(grey.copy(alpha = McpIconRules.OFF_ALPHA), McpIconRules.tint(running = false, pending = false, ok = green, attention = ochre, off = grey))
        assertTrue("TopBar nutzt die Bauhaus-OK-Farbe", read("TopBar.kt").contains("ok = bColors.successGreen"))
    }

    /** Linkes Menü: Kopf vor, Fuß nach dem Scrollbereich; dieser hat weight(1f) und die Scroll-Leiste. */
    @Test fun leftMenuHasFixedHeaderAndFooter() {
        val s = read("AppDrawer.kt")
        val header = s.indexOf("MeshchoseiLogoIcon(")
        val scroll = s.indexOf("hintedVerticalScroll(navScroll")
        val bar = s.indexOf("BauhausScrollbar(navScroll")
        val footer = s.indexOf("ThemeMode.LIGHT, ThemeMode.DARK")
        assertTrue(header in 0 until scroll); assertTrue(scroll < bar); assertTrue(bar < footer)
        assertTrue(s.contains("Box(Modifier.weight(1f).fillMaxWidth())"))
        assertTrue("Kein Scrollen über das ganze Menü mehr", !s.contains("Column(Modifier.fillMaxHeight().hintedVerticalScroll"))
    }

    @Test fun mcpDrawerHasFixedHeader() {
        val s = read("McpBridgeDrawer.kt")
        assertTrue(s.indexOf("Icons.Default.Close") in 0 until s.indexOf("hintedVerticalScroll(bodyScroll"))
        assertTrue(s.contains("BauhausScrollbar(bodyScroll"))
        assertTrue(s.contains("Box(Modifier.weight(1f).fillMaxWidth())"))
    }
}
