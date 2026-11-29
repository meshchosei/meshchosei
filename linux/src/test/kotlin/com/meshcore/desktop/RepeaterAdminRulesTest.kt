package com.meshcore.desktop

import com.meshcore.desktop.session.RepeaterAdminRules
import com.meshcore.desktop.session.RepeaterAdminRules.Uf2Check
import com.meshcore.desktop.ui.MenuSection
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Uhrzeit, Passwörter, UF2-Firmware und die neuen Menüpunkte. */
class RepeaterAdminRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---------------------------------------------------------------- Uhrzeit

    @Test fun clockReplyIsParsedForBothFirmwares() {
        // MeshCore/ZephCore: "%02d:%02d - %d/%d/%d UTC" (Tag/Monat/Jahr)
        assertEquals(1_795_874_700L, RepeaterAdminRules.parseClock("14:05 - 28/11/2026 UTC"))
        assertEquals(1_795_874_700L, RepeaterAdminRules.parseClock("> 14:05 - 28/11/2026 UTC"))
        assertEquals(9600L, RepeaterAdminRules.parseClock("02:40 - 1/1/1970 UTC"))
        assertNull(RepeaterAdminRules.parseClock("Unknown command"))
        assertNull(RepeaterAdminRules.parseClock("25:99 - 40/13/2026 UTC"))
    }

    @Test fun clockSyncUsesPcTimeAndDetectsBackwards() {
        assertEquals("time 1795874700", RepeaterAdminRules.timeCommand(1_795_874_700L))
        assertTrue(RepeaterAdminRules.inSync(RepeaterAdminRules.clockSkew(1000L, 1060L)))
        assertFalse(RepeaterAdminRules.inSync(RepeaterAdminRules.clockSkew(9600L, 1_795_874_700L)))
        assertFalse(RepeaterAdminRules.inSync(null))
        assertTrue(RepeaterAdminRules.backwardsRefused("(ERR: clock cannot go backwards)"))
        assertTrue(RepeaterAdminRules.backwardsRefused("ERR: clock cannot go backwards"))
        assertFalse(RepeaterAdminRules.backwardsRefused("OK - clock set: 14:05 - 28/11/2026 UTC"))
    }

    // ---------------------------------------------------------------- Passwörter

    @Test fun passwordRulesMatchFirmwareBuffers() {
        assertNull(RepeaterAdminRules.checkPassword("geheim123"))
        assertNull(RepeaterAdminRules.checkPassword("x".repeat(15)))
        assertEquals("Höchstens 15 Zeichen", RepeaterAdminRules.checkPassword("x".repeat(16)))
        assertEquals("Höchstens 15 Zeichen", RepeaterAdminRules.checkPassword("ääääääää"))   // 16 Byte UTF-8
        assertEquals("Passwort fehlt", RepeaterAdminRules.checkPassword(""))
        assertNull(RepeaterAdminRules.checkPassword("", allowEmpty = true))
        assertEquals("Keine Leerzeichen am Anfang oder Ende", RepeaterAdminRules.checkPassword(" pw"))
        assertEquals("Keine Steuerzeichen", RepeaterAdminRules.checkPassword("a\tb"))
        assertEquals("password neu", RepeaterAdminRules.adminPasswordCommand("neu"))
        assertEquals("set guest.password ", RepeaterAdminRules.guestPasswordCommand(""))
        assertTrue(RepeaterAdminRules.passwordChanged("password now: neu"))
        assertTrue(RepeaterAdminRules.passwordChanged("OK"))
        assertFalse(RepeaterAdminRules.passwordChanged("Unknown command"))
    }

    @Test fun secretsAreRedactedInLogs() {
        assertEquals("[→ Berg #a1] password •••", RepeaterAdminRules.redact("[→ Berg #a1] password geheim"))
        assertEquals("[Berg] password now: •••", RepeaterAdminRules.redact("[Berg] password now: geheim"))
        assertEquals("set guest.password •••", RepeaterAdminRules.redact("set guest.password gast"))
        assertEquals("set prv.key •••", RepeaterAdminRules.redact("set prv.key abcdef"))
        assertEquals("Admin-Passwort ändern", RepeaterAdminRules.redact("Admin-Passwort ändern"))
        assertEquals("get guest.password", RepeaterAdminRules.redact("get guest.password"))
        assertEquals("[Login → Berg] …", RepeaterAdminRules.redact("[Login → Berg] …"))
    }

    // ---------------------------------------------------------------- UF2

    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun uf2(blocks: Int, family: Long? = RepeaterAdminRules.UF2_FAMILY_NRF52840, breakAt: Int = -1): ByteArray {
        val out = ByteArray(blocks * 512)
        for (i in 0 until blocks) {
            val b = ByteArray(512)
            le32(RepeaterAdminRules.UF2_MAGIC_START0).copyInto(b, 0)
            le32(RepeaterAdminRules.UF2_MAGIC_START1).copyInto(b, 4)
            le32(if (family != null) 0x2000L else 0L).copyInto(b, 8)
            le32(0x26000L + i * 256L).copyInto(b, 12)
            le32(256).copyInto(b, 16)
            le32(i.toLong()).copyInto(b, 20)
            le32(blocks.toLong()).copyInto(b, 24)
            le32(family ?: 0L).copyInto(b, 28)
            le32(if (i == breakAt) 0L else RepeaterAdminRules.UF2_MAGIC_END).copyInto(b, 508)
            b.copyInto(out, i * 512)
        }
        return out
    }

    @Test fun uf2FilesAreChecked() {
        val ok = RepeaterAdminRules.checkUf2(uf2(8)) as Uf2Check.Ok
        assertEquals(8, ok.info.blocks)
        assertEquals(2048L, ok.info.payloadBytes)
        assertEquals("nRF52840", ok.info.familyName)
        assertEquals(true, RepeaterAdminRules.familyMatches(ok.info, "nRF52840"))
        assertEquals(false, RepeaterAdminRules.familyMatches(ok.info, "ESP32-S3"))
        assertNull(RepeaterAdminRules.familyMatches(ok.info, null))
        assertTrue(RepeaterAdminRules.checkUf2(uf2(4, breakAt = 2)) is Uf2Check.Bad)
        assertTrue(RepeaterAdminRules.checkUf2(ByteArray(1000)) is Uf2Check.Bad)
        assertTrue(RepeaterAdminRules.checkUf2("PK zip".toByteArray()) is Uf2Check.Bad)
        assertNull((RepeaterAdminRules.checkUf2(uf2(2, family = null)) as Uf2Check.Ok).info.familyName)
    }

    /** UF2-Laufwerke erkennt [com.meshcore.desktop.session.Uf2Flasher] (Uf2FlasherTest); hier nur die `start dfu`-Antwort. */
    @Test fun startDfuReply() {
        assertTrue(RepeaterAdminRules.dfuStarted("OK - rebooting to UF2 DFU"))
        assertFalse(RepeaterAdminRules.dfuStarted("Err: no DFU bootloader on this chip - flash over SWD"))
    }

    // ---------------------------------------------------------------- Menü

    @Test fun newMenuItemsSitInTheRightSections() {
        assertEquals(MenuSection.BASIS, Screen.ABOUT.section)
        // „In der Nähe“ steht im Repeater-Login, kein eigener Menüpunkt
        assertEquals(listOf(Screen.COMPANION_INFO, Screen.COMPANION_CONFIG, Screen.REMOTE_LOGIN), Screen.values().filter { it.section == MenuSection.COMPANION })
        assertEquals(listOf(Screen.CLOCK, Screen.PASSWORDS, Screen.OTA).map { it.section }.toSet(), setOf(MenuSection.REPEATER))
        // OTA bleibt offen, solange ein Update läuft (Repeater im Bootloader = getrennt)
        val disconnected = SessionState()
        assertEquals(Screen.CONNECTION, Screen.effective(Screen.OTA, disconnected))
        assertEquals(Screen.OTA, Screen.effective(Screen.OTA, disconnected, otaHold = true))
        assertEquals(Screen.CONNECTION, Screen.effective(Screen.PASSWORDS, disconnected, otaHold = true))
        assertEquals(Screen.ABOUT, Screen.effective(Screen.ABOUT, disconnected))
        assertEquals(Screen.CLOCK, Screen.effective(Screen.CLOCK, SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER)))
    }

    /** CLI-Konsole (wie alle Repeater-Menüpunkte) erst mit USB-direkt verbundenem oder eingeloggtem Repeater. */
    @Test fun cliConsoleStaysLockedWithCompanionOnly() {
        val companionOnly = SessionState(connected = true, role = DeviceRole.COMPANION)
        val targetNotLoggedIn = companionOnly.copy(target = FakeBackend.contact("Berg"))
        for (s in listOf(SessionState(), companionOnly, targetNotLoggedIn)) {
            assertFalse(MenuSection.REPEATER.isActive(s))
            assertEquals(Screen.CONNECTION, Screen.effective(Screen.CLI, s))
            assertTrue(Screen.values().filter { it.section == MenuSection.REPEATER }.none { Screen.effective(it, s) == it })
        }
        assertTrue(MenuSection.COMPANION.isActive(companionOnly))
        assertEquals(Screen.CLI, Screen.effective(Screen.CLI, targetNotLoggedIn.copy(loggedIn = true)))
        assertEquals(Screen.CLI, Screen.effective(Screen.CLI, SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER)))
    }
}
