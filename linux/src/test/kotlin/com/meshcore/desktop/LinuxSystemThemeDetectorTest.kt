package com.meshcore.desktop

import com.meshcore.desktop.settings.LinuxSystemThemeDetector
import com.meshcore.desktop.settings.LinuxSystemThemeDetector.Companion.parseGsettingsColorScheme
import com.meshcore.desktop.settings.LinuxSystemThemeDetector.Companion.parsePortalValue
import com.meshcore.desktop.settings.LinuxSystemThemeDetector.Companion.parseThemeName
import com.meshcore.desktop.settings.LinuxSystemThemeDetector.Source
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class LinuxSystemThemeDetectorTest {

    // ---------------------------------------------------------------- Parser

    @Test fun portalValues() {
        assertEquals(true, parsePortalValue(UInt32(1)))
        assertEquals(false, parsePortalValue(UInt32(2)))
        assertNull("0 = keine Vorgabe", parsePortalValue(UInt32(0)))
        assertEquals(true, parsePortalValue(Variant(UInt32(1))))
        assertEquals(true, parsePortalValue(Variant(Variant(UInt32(1)))))   // Settings.Read: doppelt verpackt
        assertEquals(true, parsePortalValue("(<<uint32 1>>,)"))              // gdbus-Ausgabe
        assertEquals(false, parsePortalValue("(<uint32 2>,)"))
        assertNull(parsePortalValue(null))
        assertNull(parsePortalValue("kaputt"))
    }

    @Test fun gsettingsColorScheme() {
        assertEquals(true, parseGsettingsColorScheme("'prefer-dark'\n"))
        assertEquals(false, parseGsettingsColorScheme("'prefer-light'"))
        assertNull(parseGsettingsColorScheme("'default'"))
        // dconf-Warnung vor dem Wert (wie auf XFCE ohne /etc/dconf/db/local)
        assertEquals(true, parseGsettingsColorScheme("(process:24908): dconf-WARNING **: unable to open file\n'prefer-dark'\n"))
    }

    @Test fun themeNames() {
        assertEquals(true, parseThemeName("'Adwaita-dark'"))
        assertEquals(true, parseThemeName("Greybird-dark\n"))
        assertEquals(true, parseThemeName("Arc-Dark"))
        assertEquals(true, parseThemeName("Breeze-DARK"))
        assertEquals(false, parseThemeName("'Adwaita'"))
        assertEquals(false, parseThemeName("Greybird"))
        assertEquals(false, parseThemeName("Arc"))
        assertNull(parseThemeName(""))
        assertNull(parseThemeName("Property \"/Net/ThemeName\" does not exist on channel \"xsettings\"."))
    }

    // ---------------------------------------------------------------- Stufen-Reihenfolge

    private class FakeCmd(val replies: Map<String, String?>) : (List<String>) -> String? {
        val calls = mutableListOf<String>()
        override fun invoke(cmd: List<String>): String? { val k = cmd.joinToString(" "); calls += k; return replies[k] }
    }
    private val cs = "gsettings get org.gnome.desktop.interface color-scheme"
    private val gtk = "gsettings get org.gnome.desktop.interface gtk-theme"
    private val xf = "xfconf-query -c xsettings -p /Net/ThemeName"

    @Test fun portalWinsAndSkipsCommands() {
        val cmd = FakeCmd(emptyMap())
        val r = LinuxSystemThemeDetector(cmd) { Variant(UInt32(1)) }.detect()
        assertEquals(LinuxSystemThemeDetector.Result(true, Source.PORTAL), r)
        assertEquals(emptyList<String>(), cmd.calls)
    }

    @Test fun portalLightIsDefinitive() {
        assertEquals(false, LinuxSystemThemeDetector(FakeCmd(mapOf(xf to "Greybird-dark"))) { UInt32(2) }.isDark())
    }

    @Test fun noPortalPreferenceFallsBackToGsettings() {
        val r = LinuxSystemThemeDetector(FakeCmd(mapOf(cs to "'prefer-dark'"))) { UInt32(0) }.detect()
        assertEquals(Source.GSETTINGS_COLOR_SCHEME, r!!.source)
        assertEquals(true, r.dark)
    }

    @Test fun defaultColorSchemeUsesGtkThemeName() {
        val r = LinuxSystemThemeDetector(FakeCmd(mapOf(cs to "'default'", gtk to "'Adwaita-dark'"))) { null }.detect()
        assertEquals(LinuxSystemThemeDetector.Result(true, Source.GSETTINGS_GTK_THEME), r)
    }

    @Test fun xfceOnlyViaXfconf() {
        val r = LinuxSystemThemeDetector(FakeCmd(mapOf(xf to "Greybird-dark"))) { throw RuntimeException("kein Portal") }.detect()
        assertEquals(LinuxSystemThemeDetector.Result(true, Source.XFCONF), r)
        assertEquals(false, LinuxSystemThemeDetector(FakeCmd(mapOf(xf to "Greybird"))) { null }.isDark())
    }

    @Test fun nothingAnswersGivesNullForAwtFallback() {
        assertNull(LinuxSystemThemeDetector(FakeCmd(emptyMap())) { null }.detect())
    }

    @Test fun commandTimeoutIsEnforced() {
        val t0 = System.currentTimeMillis()
        assertNull(LinuxSystemThemeDetector.runWithTimeout(listOf("sleep", "5")))
        assert(System.currentTimeMillis() - t0 < 3000)
        assertNull(LinuxSystemThemeDetector.runWithTimeout(listOf("/gibt/es/nicht")))
    }

    /** Echtes System: `MESHCHOSEI_THEME_IT=1 ./gradlew :desktop:test`. */
    @Test fun realDesktop() {
        assumeTrue(System.getenv("MESHCHOSEI_THEME_IT") == "1")
        val r = LinuxSystemThemeDetector().detect()
        println("Linux-Design erkannt: $r")
        assertNotNull(r)
    }
}
