package com.meshcore.desktop

import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.update.UpdateNotifier
import com.meshcore.repeater.service.UpdateCheck
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toAwtImage

/** v2.0: Update-Hinweis der Desktop-App – nur bei neuerer GitHub-Version, offline still. */
class UpdateNotifierTest {
    private val settings = InMemorySettings()
    private fun rel(tag: String) = UpdateCheck.ReleaseInfo(tag, UpdateCheck.RELEASES_PAGE_URL, "## Neu\n- **Karte** mit `zoom`")
    private fun notifier(local: String, remote: UpdateCheck.ReleaseInfo?) = UpdateNotifier(settings, local) { remote }

    @Test fun versionComparison_2_0_vs_2_0_1_vs_2_1() {
        assertTrue(UpdateCheck.isNewer("v2.0.1", "2.0"))
        assertTrue(UpdateCheck.isNewer("v2.1", "2.0.1"))
        assertFalse(UpdateCheck.isNewer("v2.0", "2.0"))
        assertFalse(UpdateCheck.isNewer("v2.0", "2.0.1"))
        assertFalse(UpdateCheck.isNewer("v2.0.1", "2.1"))
    }

    @Test fun showsOnlyNewerVersions() = runBlocking {
        val same = notifier("2.0", rel("v2.0"))
        assertEquals(UpdateNotifier.Result.UP_TO_DATE, same.checkOnStart()); assertNull(same.available.value)
        val older = notifier("2.0.1", rel("v2.0"))
        assertEquals(UpdateNotifier.Result.UP_TO_DATE, older.checkOnStart()); assertNull(older.available.value)
        val newer = notifier("2.0", rel("v2.0.1"))
        assertEquals(UpdateNotifier.Result.NEWER, newer.checkOnStart())
        assertEquals("v2.0.1", newer.available.value!!.displayVersion)
        newer.dismiss(); assertNull(newer.available.value)
    }

    @Test fun offlineIsSilent() = runBlocking {
        val n = UpdateNotifier(settings, "2.0") { throw java.io.IOException("offline") }
        assertEquals(UpdateNotifier.Result.UNREACHABLE, n.checkOnStart()); assertNull(n.available.value)
        assertEquals(UpdateNotifier.Result.UNREACHABLE, notifier("2.0", null).checkNow())
    }

    @Test fun skippedVersionStaysQuietUntilANewerOneOrManualCheck() = runBlocking {
        val n = notifier("2.0", rel("v2.1"))
        n.checkOnStart(); n.skip()
        assertEquals("v2.1", settings.get(UpdateNotifier.SKIPPED_KEY))
        val again = notifier("2.0", rel("v2.1"))
        again.checkOnStart(); assertNull("übersprungen", again.available.value)
        again.checkNow(); assertEquals("v2.1", again.available.value?.tagName)   // „Nach Updates suchen“ zeigt sie trotzdem
        val newer = notifier("2.0", rel("v2.1.1"))
        newer.checkOnStart(); assertEquals("v2.1.1", newer.available.value?.tagName)
    }

    @Test fun notesAndSwitch() {
        assertEquals("Neu\n• Karte mit zoom", UpdateNotifier.plainNotes("## Neu\n- **Karte** mit `zoom`"))
        assertEquals("a\n\nb", UpdateNotifier.plainNotes("a\n\n\n\nb\n```\n"))
        assertTrue(UpdateNotifier.plainNotes((1..60).joinToString("\n") { "Zeile $it" }).endsWith("…"))
        assertTrue(UpdateNotifier.autoCheckEnabled(emptyMap()))
        assertFalse(UpdateNotifier.autoCheckEnabled(mapOf("MESHCHOSEI_NO_UPDATE_CHECK" to "1")))
        assertEquals(4000, UpdateNotifier.TIMEOUT_MS)
    }
}

/** Der Hinweis-Dialog zeigt Version, Release-Notes und beide Links (Bild unter linux/build/test-shots/). */
class UpdateDialogRenderTest {
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun dialogShowsVersionNotesAndLinks() = androidx.compose.ui.test.runDesktopComposeUiTest(width = 900, height = 760) {
        com.meshcore.repeater.i18n.I18n.init(); com.meshcore.repeater.i18n.I18n.initDesktopExtras(); com.meshcore.repeater.i18n.I18n.language = "de"
        val info = UpdateCheck.ReleaseInfo("v2.1", UpdateCheck.RELEASES_PAGE_URL, "## Neu\n- **Karte** im Companion-Menü\n- Schnellere BLE-Verbindung\n\n## Fehlerkorrekturen\n- Pfad-Hash-Modus wird korrekt gelesen")
        setContent {
            com.meshcore.repeater.ui.theme.BauhausTheme(themeMode = com.meshcore.repeater.model.ThemeMode.LIGHT) {
                com.meshcore.desktop.ui.UpdateAvailableDialog(info, onLater = {}, onSkip = {})
            }
        }
        waitForIdle()
        onNodeWithText("Neue Version verfügbar (v2.1)").assertExists()
        onNodeWithText("Latest Release").assertExists()
        onNodeWithText("README").assertExists()
        onNodeWithText("Diese Version überspringen").assertExists()
        java.io.File("build/test-shots").mkdirs()
        val roots = onAllNodes(androidx.compose.ui.test.isRoot())
        javax.imageio.ImageIO.write(roots[roots.fetchSemanticsNodes().size - 1].captureToImage().toAwtImage(), "png", java.io.File("build/test-shots/update-dialog.png"))
    }
}
