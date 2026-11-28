package com.meshcore.repeater.service

import com.meshcore.repeater.service.CliParamReference.Check
import com.meshcore.repeater.service.CliParamReference.Type
import com.meshcore.repeater.ui.screens.cliHelpCategories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parameter-Typen und Bereiche aus der CLI-Hilfe (CliHelpData) – Grundlage für „Wert setzen“ unter Linux. */
class CliParamReferenceTest {
    private fun p(k: String) = CliParamReference.lookup(k) ?: error("$k fehlt in der Referenz")

    @Test fun switchesFromOnOffAndZeroOne() {
        for (k in listOf("repeat", "cad", "radio.rxgain", "rxduty", "allow.read.only", "meshtimesync")) {
            assertEquals(k, Type.SWITCH, p(k).type); assertEquals(listOf("on", "off"), p(k).options)
        }
        assertEquals(listOf("1", "0"), p("multi.acks").options)
        assertEquals(Type.SWITCH, p("gps").type)   // eigener Befehl „gps on|off“
    }

    @Test fun choicesIncludingSmallIntegerRanges() {
        assertEquals(listOf("off", "minimal", "moderate", "strict"), p("loop.detect").options)
        assertEquals(listOf("0", "1", "2"), p("path.hash.mode").options)   // <0..2>
        assertEquals(listOf("on", "off", "boot"), p("leds").options)
        assertEquals(listOf("0", "40", "80", "160", "240"), p("cpu.freq").options)
        assertEquals(Type.TEXT, p("mqtt1.server").type)   // <host|url> ist Freitext
    }

    @Test fun numbersWithRangesFromSyntaxAndFirmware() {
        p("cad.busycap").let { assertEquals(Type.NUMBER, it.type); assertEquals(10.0, it.min!!, 0.0); assertEquals(90.0, it.max!!, 0.0); assertEquals(listOf("0"), it.specials) }
        p("backoff.multiplier").let { assertFalse(it.integer); assertEquals(2.0, it.max!!, 0.0) }
        p("mqtt.interval").let { assertTrue(it.integer); assertEquals(1.0, it.min!!, 0.0); assertEquals(60.0, it.max!!, 0.0) }
        p("advert.interval").let { assertEquals(60.0, it.min!!, 0.0); assertEquals(240.0, it.max!!, 0.0); assertEquals("60–240 min · auch: 0", CliParamReference.rangeText(it)) }
        assertEquals("-9–30 dBm", CliParamReference.rangeText(p("tx")))
        assertEquals("1–100 % · auch: auto", CliParamReference.rangeText(p("dutycycle")))
        assertEquals("max. 15 Zeichen", CliParamReference.rangeText(p("guest.password")))
        assertEquals(Type.TEXT, p("radio").type); assertNotNull(p("radio").note)
    }

    @Test fun getOnlyVariablesAreReadOnlyAndHelpIsTaken() {
        assertEquals(Type.READ_ONLY, p("public.key").type)
        assertTrue(p("rxdelay").help!!.startsWith("Setzt die Empfangs-Verzögerung"))
        assertEquals("set rxdelay <sek>", p("rxdelay").setSyntax)
    }

    @Test fun checkValues() {
        assertEquals(Check.Ok, CliParamReference.check(p("advert.interval"), "0"))
        assertTrue(CliParamReference.check(p("advert.interval"), "59") is Check.Invalid)
        assertTrue(CliParamReference.check(p("txdelay"), "0,5") is Check.Invalid)
        assertEquals(Check.Ok, CliParamReference.check(p("txdelay"), "0.5"))
        assertEquals(Check.Ok, CliParamReference.check(p("txdelay"), "default"))
        assertTrue(CliParamReference.check(p("tx"), "22.5") is Check.Invalid)
        assertTrue(CliParamReference.check(p("loop.detect"), "max") is Check.Invalid)
        assertTrue(CliParamReference.check(p("name"), "x".repeat(32)) is Check.Invalid)
        assertTrue(CliParamReference.check(p("name"), "") is Check.Invalid)
        assertEquals(Check.Ok, CliParamReference.check(null, "irgendwas"))
    }

    /** Jede `set <key> <…>`-Zeile der Hilfe erzeugt einen Eintrag; keine Auswahl enthält beschreibende Platzhalter. */
    @Test fun everySetCommandIsCovered() {
        val keys = cliHelpCategories.flatMap { it.commands }.map { it.syntax.split(" ") }
            .filter { it.size >= 3 && it[0] == "set" && it[2].startsWith("<") }.map { it[1] }.toSet()
        assertTrue(keys.size > 80)
        for (k in keys) assertNotNull(k, CliParamReference.lookup(k))
        for (prm in CliParamReference.params.values.filter { it.type == Type.CHOICE }) {
            assertFalse(prm.key, prm.options.any { it in setOf("host", "url", "name", "text", "pw") })
        }
    }
}
