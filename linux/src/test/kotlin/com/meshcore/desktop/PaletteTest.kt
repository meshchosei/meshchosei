package com.meshcore.desktop

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.settings.PreferencesSettings
import com.meshcore.desktop.ui.PalettePicker
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausPalette
import com.meshcore.repeater.ui.theme.BauhausTheme
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import com.meshcore.repeater.ui.theme.LocalBauhausPalette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.prefs.Preferences

/** Farbpalette unter „Darstellung“: dieselben vier Paletten wie Android, gespeichert, sofort wirksam. */
class PaletteTest {
    @get:Rule val rule = createComposeRule()

    @Test fun sameFourPalettesAsAndroid() {
        assertEquals(listOf("BAUHAUS", "TACTICAL", "NORDIC", "STEALTH"), BauhausPalette.values().map { it.name })
    }

    @Test fun paletteIsPersistedAndUnknownFallsBack() {
        val node = Preferences.userRoot().node("com/meshcore/desktop-test-${System.nanoTime()}")
        try {
            assertEquals(BauhausPalette.BAUHAUS, PreferencesSettings(node).palette)
            PreferencesSettings(node).palette = BauhausPalette.NORDIC
            assertEquals("nach Neustart", BauhausPalette.NORDIC, PreferencesSettings(node).palette)
            node.put("bauhaus_palette", "NEON")
            assertEquals(BauhausPalette.BAUHAUS, PreferencesSettings(node).palette)
        } finally { node.removeNode() }
    }

    @Test fun pickingAPaletteRecolorsThemeLiveAndSaves() {
        val settings = InMemorySettings()
        val state = mutableStateOf(settings.palette)
        var red = Color.Unspecified; var cobalt = Color.Unspecified; var ochre = Color.Unspecified; var green = Color.Unspecified
        rule.setContent {
            CompositionLocalProvider(LocalBauhausPalette provides state) {
                BauhausTheme(ThemeMode.DARK) {
                    val bc = LocalBauhausColors.current
                    red = bc.signalRed; cobalt = bc.cobalt; ochre = bc.ochre; green = bc.successGreen
                    Surface { PalettePicker(onChange = { settings.palette = it }) }
                }
            }
        }
        assertEquals(BauhausPalette.BAUHAUS.primary, red)
        val greenBefore = green
        rule.onNodeWithContentDescription("palette-TACTICAL").performClick()
        rule.waitForIdle()
        assertEquals(BauhausPalette.TACTICAL, settings.palette)
        assertEquals(BauhausPalette.TACTICAL.primary, red)       // Signalrot → Buttons, Akzente
        assertEquals(BauhausPalette.TACTICAL.secondary, cobalt)  // Kobalt → Schalter, Markierungen
        assertEquals(BauhausPalette.TACTICAL.tertiary, ochre)    // Ocker → Basis-Kante
        assertEquals("Grün bleibt wie in Android fest", greenBefore, green)
    }
}
