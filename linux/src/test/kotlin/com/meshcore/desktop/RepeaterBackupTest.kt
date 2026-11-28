package com.meshcore.desktop

import com.meshcore.desktop.session.CliResult
import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.RepeaterBackup
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.repeater.model.CompanionNodeInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Attrappe mit getrennten Welten: Antworten des **Repeaters** (Remote-CLI) und Daten des **Companions**
 * (SELF_INFO). Ein Backup darf ausschließlich Repeater-Werte enthalten.
 */
class RepeaterBackupTest {
    private val repeaterKey = "a1b2c3d4e5f6" + "0".repeat(52)
    private val companionKey = "ff".repeat(32)

    private val repeaterReplies = mapOf(
        "get public.key" to repeaterKey,
        "ver" to "1.18.2-zephcore (Build: 2026-11-01)",
        "board" to "Seeed Wio Tracker L1",
        "get name" to "Funkturm-Nord",
        "get radio" to "869.618,62.5,8,8",
        "get tx" to "22",
        "get advert.interval" to "240",
        "get repeat" to "on",
        "get guest.password" to "geheim",
        "get prv.key" to "dd".repeat(64),
        "region" to "*  F\\n eu^ F".replace("\\n", "\n")
    )

    private inner class TwoWorlds(state: SessionState) : FakeBackend(state) {
        override suspend fun runCli(command: String, timeoutMs: Long?): CliResult {
            sentCommands += command
            return repeaterReplies[command]?.let { CliResult(command, it) } ?: CliResult(command, null, "Timeout")
        }
    }

    private val remoteLoggedIn = SessionState(
        connected = true, transport = TransportKind.BLE, role = DeviceRole.COMPANION,
        companion = CompanionNodeInfo(name = "MeinCompanion", publicKeyHex = companionKey, freqMhz = 869.525, bwKhz = 250.0, sf = 11, cr = 5, txPowerDbm = 20),
        contacts = listOf(FakeBackend.contact("Funkturm-Nord", repeaterKey.take(12))),
        target = FakeBackend.contact("Funkturm-Nord", repeaterKey.take(12)),
        loggedIn = true
    )

    @Test fun remoteBackupExportsRepeaterNotCompanion() = runBlocking {
        val b = TwoWorlds(remoteLoggedIn)
        val json = JSONObject(RepeaterBackup.export(b, nowMs = 1_764_000_000_000))
        val vars = json.getJSONObject("vars")
        val meta = json.getJSONObject("meta")

        assertEquals("Funkturm-Nord", vars.getString("name"))
        assertEquals("869.618", vars.getJSONObject("radio").getString("freq"))   // Repeater-Funk, nicht Companion 869.525
        assertEquals(22, vars.getInt("tx"))                                      // nicht Companion 20 dBm
        assertEquals(repeaterKey, meta.getString("public_key"))
        assertEquals("Seeed Wio Tracker L1", meta.getString("board"))
        assertEquals("remote_admin", meta.getString("connection"))
        assertEquals("MeinCompanion", meta.getString("via"))
        assertEquals("repeater", meta.getString("type"))
        assertTrue(meta.getString("created").startsWith("2025-11-24"))

        val text = json.toString()
        assertFalse("Companion-Key darf nicht im Backup stehen", text.contains(companionKey))
        assertFalse("Companion-Frequenz darf nicht im Backup stehen", text.contains("869.525"))
        assertFalse("privater Schlüssel nie", text.contains("dd".repeat(64)) || vars.has("prv.key"))
        assertEquals("XXX", vars.getString("guest.password"))
        assertFalse("kein get prv.key gesendet", "get prv.key" in b.sentCommands)
        assertTrue(json.getJSONObject("regions").getJSONArray("list").length() >= 1)
    }

    @Test fun refusesWithoutActiveRepeaterAndSendsNothing() = runBlocking {
        // Companion verbunden, aber kein Login → keine lokale Companion-CLI für ein „Backup“
        val b = TwoWorlds(remoteLoggedIn.copy(loggedIn = false, target = null))
        try { RepeaterBackup.export(b); fail("erwartet Abbruch") } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("Kein Repeater")) }
        assertTrue(b.sentCommands.isEmpty())
        assertNull(RepeaterBackup.target(b.state.value))
    }

    @Test fun abortsWhenReplyComesFromAnotherNode() = runBlocking {
        val b = TwoWorlds(remoteLoggedIn.copy(target = FakeBackend.contact("Anderer", "0f0f0f0f0f0f")))
        try { RepeaterBackup.export(b); fail("erwartet Abbruch") } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("passt nicht")) }
        assertEquals("nach dem Schlüssel-Abgleich nichts weiter gelesen", listOf("get public.key"), b.sentCommands)
    }

    @Test fun targetAndFileName() {
        val t = RepeaterBackup.target(remoteLoggedIn)!!
        assertTrue(t.remote)
        assertEquals("Funkturm-Nord", t.name)
        assertEquals(repeaterKey.take(12), t.shortKey)
        assertEquals("meshcore-repeater-Funkturm-Nord-a1b2c3d4-20251124-1600.json".substringBefore("-2025"),
            RepeaterBackup.fileName(t, 1_764_000_000_000).substringBefore("-2025"))
        assertTrue(RepeaterBackup.fileName(t, 1_764_000_000_000).matches(Regex("meshcore-repeater-Funkturm-Nord-a1b2c3d4-\\d{8}-\\d{4}\\.json")))
        val direct = SessionState(connected = true, role = DeviceRole.DIRECT_REPEATER, portLabel = "/dev/ttyACM0", repeaterConfig = mapOf("name" to "Mein Repeater"))
        assertFalse(RepeaterBackup.target(direct)!!.remote)
        assertTrue(RepeaterBackup.fileName(RepeaterBackup.target(direct)).startsWith("meshcore-repeater-Mein_Repeater-"))
    }

    @Test fun restorePlanDiffsAgainstRepeaterAndAppliesToRepeater() = runBlocking {
        val b = TwoWorlds(remoteLoggedIn.copy(repeaterConfig = mapOf("name" to "Funkturm-Nord", "tx" to "22")))
        val backup = """{"vars":{"name":"Funkturm-Nord","tx":20,"advert.interval":180,"guest.password":"XXX","prv.key":"${"ab".repeat(64)}"},
            "meta":{"repeater_name":"Funkturm-Süd","public_key":"${"0e".repeat(32)}"}}"""
        val plan = RepeaterBackup.planRestore(b, backup)
        assertEquals("Funkturm-Nord", plan.target.name)
        assertEquals(listOf("advert.interval", "tx"), plan.changes.map { it.key })   // tx (kritisch) zuletzt
        assertEquals("22", plan.changes.first { it.key == "tx" }.current)
        assertEquals("240", plan.changes.first { it.key == "advert.interval" }.current)  // per get vom Repeater gelesen
        assertEquals(1, plan.unchanged)                                             // name gleich
        assertTrue(plan.fromOtherRepeater)
        assertFalse("prv.key nie einspielen", plan.commands.any { it.contains("prv.key") })
        assertFalse("Platzhalter nie einspielen", plan.commands.any { it.contains("guest.password") })

        b.sentCommands.clear()
        val r = RepeaterBackup.apply(b, plan)
        assertEquals(listOf("set advert.interval 180", "set tx 20"), b.sentCommands)
        assertEquals(2, r.failed.size)   // Attrappe kennt keine set-Antworten → Timeout, aber Befehle gingen an den Repeater
    }

    @Test fun applyStopsWhenRepeaterNoLongerActive() = runBlocking {
        val b = TwoWorlds(remoteLoggedIn.copy(repeaterConfig = mapOf("advert.interval" to "240")))
        val plan = RepeaterBackup.planRestore(b, """{"vars":{"advert.interval":180}}""")
        b.state.value = b.state.value.copy(loggedIn = false)
        b.sentCommands.clear()
        val r = RepeaterBackup.apply(b, plan)
        assertTrue(b.sentCommands.isEmpty())
        assertEquals("Repeater nicht mehr aktiv", r.failed.single().second)
    }
}
