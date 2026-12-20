package com.meshcore.repeater.model

import com.meshcore.repeater.service.CliAutocomplete
import com.meshcore.repeater.service.ManualCliRetry
import com.meshcore.repeater.service.QuerySpec
import com.meshcore.repeater.service.RepeaterProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DMC-Filter ab 1.19.1-bw2: Befehle `dmc …`, Antworten `> DMC …` (zephcore-bw2/DMC_FILTER.md). */
class FilterDialectTest {
    private val new = "1.19.1-bw2 (Build: 13 Dec 2026)"

    @Test fun parsesVersionsWithAndWithoutSuffix() {
        assertEquals(FirmwareVersion(1, 19, 1, 2), FirmwareVersion.parse(new))
        assertEquals(FirmwareVersion(1, 19, 1, 2), FirmwareVersion.parse("v1.19.1-BW2"))
        assertEquals(FirmwareVersion(1, 19, 0, 2), FirmwareVersion.parse("1.19.0-zephcore-BW2"))
        assertEquals(FirmwareVersion(1, 11, 0), FirmwareVersion.parse("v1.11.0-6d32193"))
        assertEquals(FirmwareVersion(1, 19, 1), FirmwareVersion.parse("1.19.1-irgendwas.neu-bwx"))
        assertEquals(FirmwareVersion(1, 19, 0), FirmwareVersion.parse("1.19"))
    }

    @Test fun unreadableVersionIsNull() {
        for (v in listOf(null, "", "unknown", "ZephCore", "99999999999.1")) assertNull(v, FirmwareVersion.parse(v))
    }

    @Test fun probesOnlyFrom1191OrUnknown() {
        assertFalse(FilterDialects.shouldProbe("1.18.2-zephcore-BW2"))
        assertFalse(FilterDialects.shouldProbe("1.19.0-zephcore-BW2"))
        assertTrue(FilterDialects.shouldProbe(new))
        assertTrue(FilterDialects.shouldProbe("1.20.0"))
        assertTrue(FilterDialects.shouldProbe(""))
    }

    @Test fun detection() {
        val yes = "DMC: cli 1, store 1"
        assertEquals(FilterDialect.DMC, FilterDialects.detect(new, yes, false))
        assertEquals(FilterDialect.DMC, FilterDialects.detect("", yes, false))
        // keine Antwort (LoRa): die Version entscheidet
        assertEquals(FilterDialect.DMC, FilterDialects.detect(new, null, true))
        assertEquals(FilterDialect.LEGACY, FilterDialects.detect("1.19.1-zephcore", null, true))
        assertEquals(FilterDialect.LEGACY, FilterDialects.detect("1.19.1-bw1", null, true))
        // Fehlerantwort (Build ohne DMC bzw. MeshCore mit alter Syntax): keine neuen Befehle
        assertEquals(FilterDialect.LEGACY, FilterDialects.detect(new, null, false))
    }

    @Test fun commandsOldVersusNew() {
        val cmds = mapOf(
            RepeaterProtocol.CMD_FILTER_STATUS to "dmc",
            "filter help" to "dmc help",
            RepeaterProtocol.CMD_FILTER_MODE_WHITELIST to "dmc mode whitelist",
            RepeaterProtocol.CMD_FILTER_RESET to "dmc RESET",
            RepeaterProtocol.buildWlChannelAdd("#test") to "dmc wl channel add #test",
            RepeaterProtocol.buildFilterAge(0) to "dmc age off",
            FilterStatusRules.CMD_STATS_AIR to "dmc stats air"
        )
        for ((old, dmc) in cmds) {
            assertEquals(old, FilterDialects.wire(old, FilterDialect.LEGACY))
            assertEquals(dmc, FilterDialects.wire(old, FilterDialect.DMC))
        }
        assertEquals("set name filter", FilterDialects.wire("set name filter", FilterDialect.DMC))
        assertEquals("filterx", FilterDialects.wire("filterx", FilterDialect.DMC))
    }

    private fun canon(s: String) = FilterDialects.canonical(s)

    @Test fun dmcRepliesPassTheExistingParsers() {
        val summary = canon("DMC off: Blocked [ Hops: 3 | Rate: 0 | Channel: 1 | Hash: 0 | Malformed: 0 | WL: 5 ] (whitelist)")
        assertTrue(QuerySpec.validatorFor("filter")(summary))
        val stats = RepeaterProtocol.parseFilterStats(summary, FilterStats())
        assertFalse(stats.filterEnabled)
        assertEquals(3L, stats.counters?.hops)
        assertEquals(FilterMode.WHITELIST, RepeaterProtocol.parseFilterStats(canon("DMC: mode whitelist"), FilterStats()).mode)
        assertTrue(QuerySpec.isBlacklistHelp(canon("dmc [on|off|dryrun|mode|wl|channel|path|sender|text|watch|ver|RESET]")))
        assertTrue(QuerySpec.isWhitelistHelp(canon("dmc wl [channel|path] [list|add|del] <#name|Public|hex>")))
        assertEquals(84210L, RepeaterProtocol.parseSavedAirtimeMs(canon("DMC: saved airtime 84210 ms (1m 24s)").lowercase()))
    }

    @Test fun dmcErrorsAreErrors() {
        for (e in listOf("DMC: error path prefix is 2-8 hex digits", "DMC: syntax error 'dmc on|off'", "DMC: command error, see 'dmc help'")) {
            assertTrue(e, QuerySpec.isErrorReply(e))
            assertTrue(e, QuerySpec.isErrorReply(canon(e)))
        }
        assertFalse(QuerySpec.isErrorReply("DMC: OK"))
        assertFalse(QuerySpec.isErrorReply("DMC: path A1 added"))
    }

    @Test fun autocompleteUsesTheDialect() {
        val e = CliAutocomplete.entryFor("filter channel add <#kanal>")
        assertEquals("dmc channel add ", CliAutocomplete.forDialect(e, FilterDialect.DMC).insertText)
        assertEquals(e, CliAutocomplete.forDialect(e, FilterDialect.LEGACY))
        val reset = CliAutocomplete.forDialect(CliAutocomplete.entryFor("filter RESET"), FilterDialect.DMC)
        assertTrue(reset.dangerous)
        assertFalse(ManualCliRetry.isRetrySafe("dmc RESET"))
    }

    @Test fun typesAndHashFollowDmcReference() {
        val types = CliAutocomplete.forDialect(CliAutocomplete.entryFor("filter types <mask>"), FilterDialect.DMC)
        assertEquals("dmc types", types.syntax)
        assertEquals("dmc types", types.insertText)
        val hash = CliAutocomplete.forDialect(CliAutocomplete.entryFor("filter hash <on|off>"), FilterDialect.DMC)
        assertEquals("dmc hash <1-3>", hash.syntax)
        assertEquals("dmc hash ", hash.insertText)
    }
}
