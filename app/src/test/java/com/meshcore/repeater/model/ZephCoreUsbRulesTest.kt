package com.meshcore.repeater.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.28: ZephCore-Companion per USB-OTG – Banner der Text-Sitzung löst den DTR-Reset aus. */
class ZephCoreUsbRulesTest {
    @Test fun detectsZephCoreTextBanner() {
        assertTrue(ZephCoreUsbRules.isCompanionTextBanner("=== ZephCore Companion ==="))
        assertTrue(ZephCoreUsbRules.isCompanionTextBanner("  === ZephCore Companion ===\r"))
        assertTrue(ZephCoreUsbRules.isCompanionTextBanner("ZephCore companion v1.18"))
    }

    @Test fun ignoresOtherLines() {
        assertFalse(ZephCoreUsbRules.isCompanionTextBanner("  -> v1.18.2-zephcore (Build: 2026-11-01)"))
        assertFalse(ZephCoreUsbRules.isCompanionTextBanner("-> > MeinRepeater"))
        assertFalse(ZephCoreUsbRules.isCompanionTextBanner("Companion"))   // ohne Banner-Form/ZephCore: altes Verhalten ohne Reset
    }

    @Test fun onlyOverUsbSerial() {
        assertTrue(ZephCoreUsbRules.needsDtrReset("=== ZephCore Companion ===", usbSerial = true))
        assertFalse(ZephCoreUsbRules.needsDtrReset("=== ZephCore Companion ===", usbSerial = false))
    }
}
