package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PaidEditionRulesTest {

    private val until = 1_800_000_000L // epoch 秒

    @Test
    fun `zero cutoff never grants legacy and means free edition`() {
        assertFalse(PaidEditionRules.isLegacyPaid(firstInstallMillis = 1_000L, paidUntilSeconds = 0L))
        assertEquals(AppEdition.FREE, PaidEditionRules.editionAt(nowMillis = 1_000L, paidUntilSeconds = 0L))
    }

    @Test
    fun `unknown install time never grants legacy`() {
        assertFalse(PaidEditionRules.isLegacyPaid(firstInstallMillis = 0L, paidUntilSeconds = until))
        assertFalse(PaidEditionRules.isLegacyPaid(firstInstallMillis = -1L, paidUntilSeconds = until))
    }

    @Test
    fun `install before cutoff is legacy, at or after is not`() {
        assertTrue(PaidEditionRules.isLegacyPaid((until - 1) * 1000, until))
        assertFalse(PaidEditionRules.isLegacyPaid(until * 1000, until))
        assertFalse(PaidEditionRules.isLegacyPaid((until + 1) * 1000, until))
    }

    @Test
    fun `edition flips exactly at the cutoff`() {
        assertEquals(AppEdition.PAID, PaidEditionRules.editionAt((until - 1) * 1000, until))
        assertEquals(AppEdition.FREE, PaidEditionRules.editionAt(until * 1000, until))
    }

    @Test
    fun `sub-second precision does not leak across the cutoff`() {
        // 毫秒 → 秒是整數除法：截止前 999 ms 仍算截止前那一秒
        assertTrue(PaidEditionRules.isLegacyPaid(until * 1000 - 999, until))
    }
}
