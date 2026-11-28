package com.meshcore.desktop

import com.meshcore.desktop.mcp.ConfirmationPrompt
import com.meshcore.desktop.mcp.McpTools
import com.meshcore.desktop.mcp.Risk
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.mcp.WritePolicy
import com.meshcore.desktop.session.RepeaterValueRules
import com.meshcore.desktop.session.RepeaterValueRules.Kind
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gelesene `get`-Antworten (ZephCore/MeshCore CommonCLI) → bearbeitbarer Wert, Eingabeart und `set`-Befehl. */
class RepeaterValueRulesTest {
    private fun norm(k: String, v: String) = RepeaterValueRules.normalizeEditableValue(k, v)

    @Test fun gpsStatusLineBecomesOnOffSwitch() {
        assertEquals("on", norm("gps", "on state=standby sats=7 fix=3d"))
        assertEquals("on", norm("gps", "> standby fix 12s lat=52.52 lon=13.40"))   // ZephCore: Zustand statt "on"
        assertEquals("off", norm("gps", "> off"))
        val s = RepeaterValueRules.spec("gps", "acquiring")
        assertEquals(Kind.SWITCH, s.kind); assertEquals("on", s.value)
        assertEquals(Kind.READ_ONLY, RepeaterValueRules.spec("gps", "> not found").kind)
        // gps wird mit "gps on|off" geschaltet, nicht mit "set gps"
        assertEquals("gps on", RepeaterValueRules.setCommand("gps", "on"))
        assertEquals("gps off", RepeaterValueRules.setCommand("gps", "off"))
    }

    @Test fun booleansKeepTheReadFormat() {
        for (k in listOf("repeat", "cad", "radio.rxgain", "radio.fem.rxgain", "allow.read.only", "public.rx")) {
            val on = RepeaterValueRules.spec(k, "on")
            assertEquals(k, Kind.SWITCH, on.kind)
            assertEquals("on" to "off", on.onValue to on.offValue)
            assertEquals("off", norm(k, "> off"))
        }
        // leds kennt laut CLI-Referenz drei Werte (ZephCore: on|off|boot) → Auswahl statt Schalter
        assertEquals(Kind.CHOICE, RepeaterValueRules.spec("leds", "on").kind)
        assertEquals("on", norm("repeat", "on (flood only)"))
        // rxduty / multi.acks lesen 0/1 → Schalter mit 1/0
        val rx = RepeaterValueRules.spec("rxduty", "> 1")
        assertEquals(Kind.SWITCH, rx.kind); assertEquals("1", rx.value); assertEquals("1" to "0", rx.onValue to rx.offValue)
        assertEquals("0", norm("multi.acks", "0"))
        assertEquals("set rxduty 0", RepeaterValueRules.setCommand("rxduty", "0"))
    }

    @Test fun choicesOfferOnlyValidOptions() {
        val ld = RepeaterValueRules.spec("loop.detect", "> moderate")
        assertEquals(Kind.CHOICE, ld.kind); assertEquals("moderate", ld.value)
        assertEquals(listOf("off", "minimal", "moderate", "strict"), ld.options)
        val ph = RepeaterValueRules.spec("path.hash.mode", "1")
        assertEquals(listOf("0", "1", "2"), ph.options)                 // Firmware: "must be 0, 1, 2"
        assertEquals("1", ph.value)
    }

    @Test fun textValuesAreCleaned() {
        assertEquals("10.0", norm("dutycycle", "10.0% (auto)"))
        assertEquals("10.0", norm("dutycycle", "> 10.0%"))
        assertEquals("Funkturm-Nord", norm("name", "  -> > Funkturm-Nord"))
        assertEquals("869.618,62.5,8,8", norm("radio", "869.618,62.5,8,8"))
        assertEquals(Kind.NUMBER, RepeaterValueRules.spec("dutycycle", "10.0%").kind)   // setzbar: set dutycycle 1–100 (ZephCore 10–100)
        assertEquals("set dutycycle 10.0", RepeaterValueRules.setCommand("dutycycle", norm("dutycycle", "10.0% (auto)")))
    }

    @Test fun telemetryAndIdentityAreReadOnly() {
        for (k in listOf("public.key", "ver", "board", "batt", "power", "uptime", "noise.floor", "stats", "stats-core", "clock", "bootloader.ver")) {
            assertTrue(k, RepeaterValueRules.isReadOnly(k))
        }
        assertEquals(Kind.NUMBER, RepeaterValueRules.spec("advert.interval", "240").kind)
    }

    // ---------------------------------------------------------------- CLI-Referenz (CliHelpData → CliParamReference)

    @Test fun deprecatedAndRemovedRepliesAreReadOnlyWithHint() {
        val zeph = RepeaterValueRules.spec("rxdelay", "> adaptive (rxdelay deprecated)")
        assertEquals(Kind.READ_ONLY, zeph.kind); assertTrue(zeph.deprecated)
        assertEquals(Kind.READ_ONLY, RepeaterValueRules.spec("agc.reset.interval", "Removed - Automatic AGC reset is on").kind)
        // MeshCore: rxdelay ist setzbar (0–20)
        val mc = RepeaterValueRules.spec("rxdelay", "> 0.0")
        assertEquals(Kind.NUMBER, mc.kind); assertEquals("0.0", mc.value)
        assertEquals("0–20 s", mc.rangeText)
        assertTrue(mc.help!!.contains("Empfangs-Verzögerung"))
    }

    @Test fun booleansFromReferenceAreCleanedToOnOff() {
        val gps = RepeaterValueRules.spec("gps", "on state=standby sats=7 fix=3d")
        assertEquals(Kind.SWITCH, gps.kind); assertEquals("on", gps.value)
        for (k in listOf("repeat", "cad", "radio.rxgain", "leds.radio").filter { it != "leds.radio" }) assertEquals(k, Kind.SWITCH, RepeaterValueRules.spec(k, "> off").kind)
        // aus der Referenz statt aus der festen Liste: meshtimesync, cad.auto (nur ZephCore)
        assertEquals(Kind.SWITCH, RepeaterValueRules.spec("meshtimesync", "on").kind)
        assertEquals(Kind.SWITCH, RepeaterValueRules.spec("cad.auto", "off").kind)
        assertEquals("1", RepeaterValueRules.spec("multi.acks", "1").onValue)
    }

    @Test fun choicesComeFromReference() {
        assertEquals(listOf("on", "off", "boot"), RepeaterValueRules.spec("leds", "boot").options)
        assertEquals(listOf("tx", "rx", "all", "off"), RepeaterValueRules.spec("leds.radio", "> rx").options)
        assertEquals("rx", RepeaterValueRules.spec("leds.radio", "> rx").value)
        assertEquals(listOf("0", "1", "2"), RepeaterValueRules.spec("path.hash.mode", "2").options)
    }

    @Test fun numbersKeepOnlyCoreValueAndShowRange() {
        val tx = RepeaterValueRules.spec("tx", "> 22")
        assertEquals(Kind.NUMBER, tx.kind); assertEquals("22", tx.value); assertEquals("-9–30 dBm", tx.rangeText)
        assertEquals("60–240 min · auch: 0", RepeaterValueRules.spec("advert.interval", "> 120").rangeText)
        assertEquals("max. 31 Zeichen", RepeaterValueRules.spec("name", "Funkturm").rangeText)
        assertEquals(Kind.TEXT, RepeaterValueRules.spec("radio", "869.618,62.5,8,8").kind)
        assertNotNull(RepeaterValueRules.spec("radio", "869.618,62.5,8,8").note)
    }

    @Test fun inputIsValidatedAgainstReference() {
        assertNull(RepeaterValueRules.check("advert.interval", "120"))
        assertNull(RepeaterValueRules.check("advert.interval", "0"))
        assertEquals("außerhalb {0}", RepeaterValueRules.check("advert.interval", "30")!!.first)
        assertEquals("Dezimalpunkt statt Komma verwenden", RepeaterValueRules.check("txdelay", "1,5")!!.first)
        assertNull(RepeaterValueRules.check("txdelay", "1.5"))
        assertEquals("ganze Zahl erwartet", RepeaterValueRules.check("tx", "20.5")!!.first)
        assertNotNull(RepeaterValueRules.check("tx", "40"))
        assertNull(RepeaterValueRules.check("dutycycle", "auto"))
        assertNotNull(RepeaterValueRules.check("loop.detect", "aggressive"))
        assertNull(RepeaterValueRules.check("loop.detect", "strict"))
        assertNotNull(RepeaterValueRules.check("name", "x".repeat(32)))
        assertNull(RepeaterValueRules.check("owner.info", "Frei wählbarer Text"))   // Text ohne Bereich
        assertNull(RepeaterValueRules.check("unbekannt.var", "42"))                // unbekannte Variable: nicht blockieren
    }

    @Test fun aiBridgeUsesSameRules() = runBlocking {
        assertEquals(Risk.FORBIDDEN, WriteGuard.classifySetParam("public.key", "ab".repeat(32), remote = true).risk)
        val b = FakeBackend.directRepeater()
        val tools = McpTools(b, WriteGuard({ WritePolicy.ALLOW }, ConfirmationPrompt { true }))
        assertTrue(tools.call("set_repeater_param", JSONObject().put("key", "ver").put("value", "1")).isError)
        tools.call("set_repeater_param", JSONObject().put("key", "gps").put("value", "off"))
        assertEquals(listOf("gps off"), b.sentCommands)
    }
}
