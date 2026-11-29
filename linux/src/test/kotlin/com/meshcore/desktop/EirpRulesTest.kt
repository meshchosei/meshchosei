package com.meshcore.desktop

import com.meshcore.desktop.session.EirpRules
import com.meshcore.desktop.ui.MenuSection
import com.meshcore.desktop.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Antennen- & EIRP-Rechner: EIRP = TX + G − L, ERP = EIRP − 2,15; EU/DE-Teilband-Grenzwerte. */
class EirpRulesTest {
    private val eps = 1e-6

    @Test fun eirpAndErpFormula() {
        val r = EirpRules.calculate(txDbm = 22.0, gainDbi = 5.8, lossDb = 1.0, freqMhz = 869.618)
        assertEquals(26.8, r.eirpDbm, eps)
        assertEquals(24.65, r.erpDbm, eps)
        assertEquals(478.63, r.eirpMw, 0.01)
        assertEquals(true, r.compliant)
        assertEquals(2.35, r.marginDb!!, eps)
        // max. TX = floor(27 + 2,15 − 5,8 + 1,0) = 24
        assertEquals(24, r.maxTxDbm)
    }

    @Test fun limitsFollowEuSubBands() {
        val g3 = EirpRules.limitFor(869.525)!!
        assertEquals(27.0, g3.erpDbm, eps); assertEquals(500.0, g3.erpMw, 2.0); assertEquals("10 %", g3.dutyCycle)
        assertEquals(27.0, EirpRules.limitFor(869.4)!!.erpDbm, eps)
        assertEquals(27.0, EirpRules.limitFor(869.65)!!.erpDbm, eps)
        for (f in listOf(868.1, 868.3, 868.5, 869.0, 869.85)) assertEquals("$f", 14.0, EirpRules.limitFor(f)!!.erpDbm, eps)
        assertEquals(25.0, EirpRules.limitFor(868.1)!!.erpMw, 0.2)
        assertEquals(30.0, EirpRules.limitFor(915.0)!!.erpDbm, eps)
        assertNull(EirpRules.limitFor(869.3))   // Lücke zwischen g2 und g3
        assertNull(EirpRules.limitFor(433.175))
        assertNull(EirpRules.limitFor(null))
    }

    @Test fun overLimitIn25mWBand() {
        // 22 dBm + 2 dBi − 0,5 dB auf 868,3 MHz → ERP 21,35 dBm > 14 dBm
        val r = EirpRules.calculate(22.0, 2.0, 0.5, 868.3)
        assertEquals(false, r.compliant)
        assertEquals(-7.35, r.marginDb!!, eps)
        assertEquals(14, r.maxTxDbm)              // floor(14 + 2,15 − 2 + 0,5) = 14
        // Genau auf dem Limit gilt als zulässig
        assertEquals(true, EirpRules.calculate(24.85, 0.0, 0.0, 869.5).compliant)
    }

    @Test fun hardwareMaximumCapsRecommendation() {
        assertEquals(22, EirpRules.calculate(14.0, 0.0, 3.0, 869.618, hardwareMaxDbm = 22.0).maxTxDbm)
        val none = EirpRules.calculate(14.0, 2.0, 0.5, 433.0)
        assertNull(none.compliant); assertNull(none.maxTxDbm); assertNull(none.marginDb)
    }

    @Test fun parsesRepeaterValues() {
        assertEquals(22.0, EirpRules.parseTx("22")!!, eps)
        assertEquals(14.0, EirpRules.parseTx("> 14 dBm")!!, eps)
        assertEquals(-4.0, EirpRules.parseTx("-4")!!, eps)
        assertNull(EirpRules.parseTx(null))
        assertEquals(869.618, EirpRules.parseFreqMhz("869.618,62.5,8,8")!!, eps)
        assertEquals(915.0, EirpRules.parseFreqMhz("> 915,250,11,5")!!, eps)
        assertNull(EirpRules.parseFreqMhz("?"))
        assertEquals(5.8, EirpRules.parseNumber("5,8", -10.0..30.0)!!, eps)
        assertNull(EirpRules.parseNumber("99", 0.0..20.0))
        assertEquals(1.0, EirpRules.dbmToMw(0.0), eps)
    }

    @Test fun antennaMenuSitsInRepeaterSection() {
        assertEquals(MenuSection.REPEATER, Screen.ANTENNA.section)
    }
}
