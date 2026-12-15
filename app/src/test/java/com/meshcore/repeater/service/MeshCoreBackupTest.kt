package com.meshcore.repeater.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshCoreBackupTest {
    @Test fun regionTreeFromFirmwareExport() {
        // Format von RegionMap::printChildRegions: Einrückung = Ebene, "^" = Home, " F" = Flood erlaubt
        val (list, home) = MeshCoreBackup.parseRegionTree(listOf("* F", " bsmesh^ F", "  harz", " other F"))
        assertEquals(4, list.size)
        assertEquals(MeshCoreBackup.RegionEntry("*", null, true), list[0])
        assertEquals(MeshCoreBackup.RegionEntry("bsmesh", "*", true), list[1])
        assertEquals(MeshCoreBackup.RegionEntry("harz", "bsmesh", false), list[2])
        assertEquals(MeshCoreBackup.RegionEntry("other", "*", true), list[3])
        assertEquals("bsmesh", home)
    }
    @Test fun placeholders() {
        assertTrue(MeshCoreBackup.isPlaceholder("XXX"))
        assertTrue(MeshCoreBackup.isPlaceholder("xxxxxxxx"))
        assertFalse(MeshCoreBackup.isPlaceholder("Max"))
        assertFalse(MeshCoreBackup.isPlaceholder(22))
    }
    @Test fun replyConversion() {
        val d = MeshCoreBackup.VARS.associateBy { it.key }
        assertEquals(true, MeshCoreBackup.replyToJson(d.getValue("repeat"), "on"))
        assertEquals(22, MeshCoreBackup.replyToJson(d.getValue("tx"), "22"))
        assertEquals(0.5, MeshCoreBackup.replyToJson(d.getValue("txdelay"), "0.5"))
        assertNull(MeshCoreBackup.replyToJson(d.getValue("txdelay"), "adaptive (est=0.3 flood=0.50)"))
        assertNull(MeshCoreBackup.replyToJson(d.getValue("agc.reset.interval"), "Removed - Automatic AGC reset is on"))
        assertEquals("1", MeshCoreBackup.replyToJson(d.getValue("multi.acks"), "1"))
    }

    // ---------------- "filter"-Block ----------------
    private val sample = MeshCoreBackup.FilterBackup(
        mode = "whitelist", dryrun = false,
        blChannels = listOf("#spam", "Public"), blPaths = listOf("A1B2"),
        senders = listOf(MeshCoreBackup.RuleEntry("bot"), MeshCoreBackup.RuleEntry("spammer", 30, 50)),
        texts = listOf(MeshCoreBackup.RuleEntry("crypto")), watch = listOf("#mesh-de"),
        wlChannels = listOf(MeshCoreBackup.WlChannelEntry("D9", "#test"), MeshCoreBackup.WlChannelEntry("11", "Public")),
        wlPaths = listOf("C3")
    )

    @Test fun filterExportImportRoundTrip() {
        val json = MeshCoreBackup.buildJson(linkedMapOf<String, Any>("name" to "Test"), null, null, null, sample)
        val plan = MeshCoreBackup.parse(json)
        assertEquals(sample, plan.filter)
        assertEquals(7, plan.filter!!.blacklistCount)
        assertEquals(3, plan.filter!!.whitelistCount)
        assertTrue(json.contains("\"filter\""))
    }

    @Test fun backupWithoutFilterStaysCompatible() {
        // offizieller MeshCore-/PEmesh-Export: nur "vars" (+ optional "regions")
        val plan = MeshCoreBackup.parse("""{"vars":{"name":"Rpt","tx":22},"regions":{"default":null,"home":null,"list":[]}}""")
        assertNull(plan.filter)
        assertEquals(listOf("set name Rpt", "region default <null>", "region save", "set tx 22"), plan.commands(false, false))
        assertFalse(MeshCoreBackup.buildJson(linkedMapOf<String, Any>("name" to "Rpt"), null, null, null).contains("\"filter\""))
    }

    @Test fun filterImportSanitizesEntries() {
        val f = MeshCoreBackup.parseFilter(org.json.JSONObject(
            """{"mode":"blacklist","blacklist":{"channels":["#ok","bad name","XXX"],"paths":["zz","a1"],"senders":[{"pattern":"x","secs":70000}]},"whitelist":{"channels":["#test","ab"]}}"""))!!
        assertEquals(listOf("#ok"), f.blChannels)
        assertEquals(listOf("A1"), f.blPaths)
        assertTrue(f.senders.isEmpty())
        assertEquals(listOf("D9", "AB"), f.wlChannels!!.map { it.hash })
        assertNull(MeshCoreBackup.parseFilter(org.json.JSONObject("""{"mode":"weird"}""")))
    }

    @Test fun filterCommandsSyncToBackupState() {
        val current = MeshCoreBackup.FilterBackup(
            mode = "off", blChannels = listOf("#spam", "#old"), senders = listOf(MeshCoreBackup.RuleEntry("spammer")),
            wlChannels = listOf(MeshCoreBackup.WlChannelEntry("EE")), wlPaths = emptyList()
        )
        val cmds = MeshCoreBackup.filterCommands(sample, current, supportsWhitelist = true)
        assertTrue("filter channel remove #old" in cmds)
        assertFalse(cmds.any { it == "filter channel add #spam" })   // schon vorhanden
        assertTrue("filter channel add Public" in cmds)
        assertTrue("filter path add A1B2" in cmds)
        assertTrue("filter sender add bot" in cmds)
        // geänderte Parameter: alte Regel entfernen, neu mit secs/prob anlegen
        assertTrue("filter sender remove spammer" in cmds)
        assertTrue("filter sender add spammer 30 50" in cmds)
        assertTrue("filter watch add #mesh-de" in cmds)
        assertTrue("filter wl channel del ee" in cmds)
        assertTrue("filter wl channel add d9" in cmds)
        assertTrue("filter wl path add C3" in cmds)
        assertEquals(listOf("filter dryrun off", "filter mode whitelist", "filter on"), cmds.takeLast(3))
    }

    @Test fun filterCommandsWithoutWhitelistFirmware() {
        // Standard-MeshCore (simple_repeater/Filter.cpp): kein "filter wl", kein "filter mode"
        val cmds = MeshCoreBackup.filterCommands(sample, MeshCoreBackup.FilterBackup("off"), supportsWhitelist = false)
        assertFalse(cmds.any { it.startsWith("filter wl") || it.startsWith("filter mode") })
        assertFalse("filter on" in cmds)   // Whitelist-Backup darf auf Blacklist-Firmware nicht die Blacklist scharf schalten
        val bl = MeshCoreBackup.filterCommands(sample.copy(mode = "blacklist"), null, supportsWhitelist = false)
        assertEquals("filter on", bl.last())
        assertEquals("filter off", MeshCoreBackup.filterCommands(MeshCoreBackup.FilterBackup("off"), null, false).single())
    }

    @Test fun exportFromStateHasNonEmptyVarsRegionsAndFilter() {
        // So baut createBackup() das JSON: aus dem frisch gelesenen Regionen-State + Filter-Snapshot
        val state = com.meshcore.repeater.model.RegionState(
            supported = true, wildcardFlood = true, home = "de-ni", default = "de-ni-bs",
            regions = listOf(
                com.meshcore.repeater.model.RegionInfo("de", "*", true, 1),
                com.meshcore.repeater.model.RegionInfo("de-ni", "de", true, 2),
                com.meshcore.repeater.model.RegionInfo("de-ni-bs", "de-ni", false, 3)
            )
        )
        val vars = linkedMapOf<String, Any>("name" to "Rpt", "tx" to 22)
        val json = MeshCoreBackup.buildJson(vars, MeshCoreBackup.regionEntries(state), state.home, state.default, sample)
        val root = org.json.JSONObject(json)

        assertTrue(root.getJSONObject("vars").length() > 0)
        val regions = root.getJSONObject("regions")
        assertEquals(4, regions.getJSONArray("list").length())          // "*" + 3 eigene
        assertEquals("de-ni", regions.getString("home"))
        assertEquals("de-ni-bs", regions.getString("default"))
        val filter = root.getJSONObject("filter")
        assertEquals("whitelist", filter.getString("mode"))
        assertTrue(filter.getJSONObject("blacklist").getJSONArray("channels").length() > 0)
        assertTrue(filter.getJSONObject("whitelist").getJSONArray("channels").length() > 0)

        // und zurück: der Import erzeugt die passenden Region-Befehle
        val plan = MeshCoreBackup.parse(json)
        assertTrue("region put de-ni de" in plan.regionCommands)
        assertTrue("region denyf de-ni-bs" in plan.regionCommands)
        assertTrue("region home de-ni" in plan.regionCommands)
        assertEquals("region save", plan.regionCommands.last())
        assertEquals(sample, plan.filter)
    }

    @Test fun freqWithoutFloatNoise() {
        val radio = MeshCoreBackup.VARS.first { it.key == "radio" }
        val o = MeshCoreBackup.replyToJson(radio, "869.6179809,62.5,8,8") as org.json.JSONObject
        assertEquals("869.618", o.getString("freq"))
        assertEquals("869.618", MeshCoreBackup.formatFreq("869.6179809"))
        assertEquals("868.000", MeshCoreBackup.formatFreq("868"))
        assertEquals("abc", MeshCoreBackup.formatFreq("abc"))
        // auch beim Export: ein bereits verrauschter Wert im radio-Objekt wird bereinigt
        val vars = linkedMapOf<String, Any>("radio" to org.json.JSONObject().put("freq", "869.6179809").put("bw", "62.5").put("sf", "8").put("cr", "8"))
        val json = MeshCoreBackup.buildJson(vars, null, null, null)
        assertTrue(json.contains("\"freq\": \"869.618\""))
        assertFalse(json.contains("869.6179809"))
    }

    @Test fun homeStarWhenUnscopedAndBackwardCompatibleImport() {
        val regions = listOf(MeshCoreBackup.RegionEntry("*", null, true))
        val vars = linkedMapOf<String, Any>("name" to "R")
        for (home in listOf<String?>(null, "", "*")) {
            val root = org.json.JSONObject(MeshCoreBackup.buildJson(vars, regions, home, null))
            assertEquals("*", root.getJSONObject("regions").getString("home"))
        }
        assertEquals("de", org.json.JSONObject(MeshCoreBackup.buildJson(vars, regions, "de", null)).getJSONObject("regions").getString("home"))
        // Import: "*", null und fehlendes Feld -> keine Home-Region, kein "region home"-Befehl
        for (body in listOf("\"home\": \"*\"", "\"home\": null", "\"x\": 1")) {
            val plan = MeshCoreBackup.parse("""{"vars":{"name":"R"},"regions":{"default":null,$body,"list":[{"name":"*","parent":null,"flood":true}]}}""")
            assertNull(body, plan.regionHome)
            assertFalse(body, plan.regionCommands.any { it.startsWith("region home") })
        }
        assertEquals("de", MeshCoreBackup.parse("""{"vars":{"name":"R"},"regions":{"home":"de","list":[]}}""").regionHome)
    }

    @Test fun adcMultiplierExportAndImport() {
        val def = MeshCoreBackup.VARS.first { it.key == "adc.multiplier" }
        assertEquals(1.05, MeshCoreBackup.replyToJson(def, "1.05"))
        assertNull(MeshCoreBackup.replyToJson(def, "Error: unsupported"))
        val json = MeshCoreBackup.buildJson(linkedMapOf<String, Any>("name" to "R", "adc.multiplier" to 1.05), null, null, null)
        assertEquals(1.05, org.json.JSONObject(json).getJSONObject("vars").getDouble("adc.multiplier"), 1e-9)
        val plan = MeshCoreBackup.parse(json)
        assertTrue("set adc.multiplier 1.05" in plan.commands(false, false))
    }

    @Test fun restoreRetriesUnansweredSetNameOnce() {
        // Issue #2: erste Antwort auf "set name" bleibt aus -> genau ein Retry, danach OK
        val calls = mutableListOf<Int>()
        val r = MeshCoreBackup.sendWithRetry("set name MyRepeater") { n -> calls += n; if (n == 0) null else "OK" }
        assertEquals("OK", r)
        assertEquals(listOf(0, 1), calls)
    }

    @Test fun restoreRetryGivesUpAfterOneRetryAndNeverRepeatsAnswers() {
        var n = 0
        assertNull(MeshCoreBackup.sendWithRetry("set name X") { n++; null })
        assertEquals(2, n)
        // Antwort vorhanden (auch Fehlerantwort) -> kein Retry
        n = 0
        MeshCoreBackup.sendWithRetry("set name X") { n++; "Error: bad" }
        assertEquals(1, n)
        // nicht idempotente Befehle werden nie wiederholt
        n = 0
        assertNull(MeshCoreBackup.sendWithRetry("set prv.key ab") { n++; null })
        assertEquals(1, n)
        assertTrue(MeshCoreBackup.restoreExtraTimeoutMs("set name X") > MeshCoreBackup.restoreExtraTimeoutMs("set lat 1"))
    }

    private val fullJson = """{"vars":{"name":"Rep","repeat":true,"allow.read.only":true,"radio":{"freq":"869.618","bw":"62.5","sf":"8","cr":"8"},
        "tx":14,"guest.password":"secret","lat":52.1,"lon":10.5,"prv.key":"${"ab".repeat(64)}"}}"""

    @Test fun fullRestoreOnRepeaterContainsAllCommandsInOrder() {
        val cmds = MeshCoreBackup.parse(fullJson).commands(includePrivateKey = true, includeGuestPassword = true)
        assertEquals(9, cmds.size)
        assertTrue("set allow.read.only on" in cmds)
        assertTrue("set guest.password secret" in cmds)
        // Funk, TX und Schlüssel zuletzt, Key ganz am Ende
        assertTrue(cmds.last().startsWith("set prv.key "))
        assertEquals(listOf("set tx 14", "set radio 869.618,62.5,8,8"), cmds.takeLast(3).dropLast(1))
    }

    @Test fun diffSkipDoesNotDropAllowReadOnlyOrSecrets() {
        // Start-Scan kennt weder allow.read.only noch guest.password/prv.key -> diese Befehle werden immer gesendet
        val cmds = MeshCoreBackup.parse(fullJson).commands(true, true)
        val (toSend, skipped) = MeshCoreBackup.withoutUnchanged(cmds, mapOf("name" to "Rep", "repeat" to "on", "lat" to "52.1", "lon" to "10.5"))
        assertEquals(4, skipped)
        assertTrue("set allow.read.only on" in toSend)
        assertTrue("set guest.password secret" in toSend)
        assertTrue(toSend.last().startsWith("set prv.key "))
    }

    @Test fun unsupportedAllowReadOnlyIsSkippedNotRejected() {
        val c = "set allow.read.only on"
        assertEquals(MeshCoreBackup.Outcome.OK, MeshCoreBackup.classifyRestoreReply(c, true, true, null))
        assertEquals(MeshCoreBackup.Outcome.SKIPPED_UNSUPPORTED, MeshCoreBackup.classifyRestoreReply(c, true, false, "unknown command"))
        assertEquals(MeshCoreBackup.Outcome.SKIPPED_UNSUPPORTED, MeshCoreBackup.classifyRestoreReply(c, true, false, "Unknown config: allow.read.only"))
        // echte Ablehnung anderer Befehle bleibt Fehler; ausbleibende Antwort ist getrennt erfasst
        assertEquals(MeshCoreBackup.Outcome.REJECTED, MeshCoreBackup.classifyRestoreReply("set tx 99", true, false, "unknown command"))
        assertEquals(MeshCoreBackup.Outcome.REJECTED, MeshCoreBackup.classifyRestoreReply(c, true, false, "Err - bad value"))
        assertEquals(MeshCoreBackup.Outcome.NO_ANSWER, MeshCoreBackup.classifyRestoreReply(c, false, false, null))
    }

    @Test fun allowReadOnlyOnlyExportedWhenDeviceAnswers() {
        val d = MeshCoreBackup.VARS.associateBy { it.key }.getValue("allow.read.only")
        assertEquals(true, MeshCoreBackup.replyToJson(d, "on"))
        assertNull(MeshCoreBackup.replyToJson(d, "unknown command"))
    }

    @Test fun aclExportAndImport() {
        val pk = "ab".repeat(32)
        val acl = MeshCoreBackup.parseAcl(listOf("ACL:", "03 $pk", "00 ${"cd".repeat(32)}", "garbage"))
        assertEquals(listOf(MeshCoreBackup.AclEntry(pk, 3)), acl)

        val json = MeshCoreBackup.buildJson(linkedMapOf<String, Any>("name" to "R"), null, null, null, null, acl)
        val arr = org.json.JSONObject(json).getJSONArray("acl")
        assertEquals(1, arr.length())
        assertEquals(pk, arr.getJSONObject(0).getString("pubkey"))
        assertEquals(3, arr.getJSONObject(0).getInt("perms"))
        assertFalse(arr.getJSONObject(0).has("permissions"))
        assertFalse(MeshCoreBackup.buildJson(linkedMapOf<String, Any>("name" to "R"), null, null, null).contains("\"acl\""))

        val plan = MeshCoreBackup.parse(json)
        assertEquals(acl, plan.acl)
        assertTrue("setperm $pk 3" in plan.commands(false, false))
        // "acl" auf oberster Ebene ist kein Variablen-Abschnitt
        assertTrue(MeshCoreBackup.parse("""{"name":"R","acl":[{"pubkey":"$pk","permissions":"2"}]}""").acl.single().permissions == 2)
    }

    @Test fun aclImportAcceptsPermsAndLegacyPermissions() {
        val pk = "ab".repeat(32)
        fun import(fields: String) = MeshCoreBackup.parse("""{"vars":{"name":"R"},"acl":[{"pubkey":"$pk",$fields}]}""")

        for (key in listOf("perms", "permissions")) {
            val plan = import("\"$key\":2")
            assertEquals(key, listOf(MeshCoreBackup.AclEntry(pk, 2)), plan.acl)
            assertTrue(key, "setperm $pk 2" in plan.commands(false, false))
        }
        // beide vorhanden: "perms" gewinnt, unabhängig von der Reihenfolge
        assertEquals(2, import("\"perms\":2,\"permissions\":3").acl.single().permissions)
        assertEquals(2, import("\"permissions\":3,\"perms\":2").acl.single().permissions)
    }
}
