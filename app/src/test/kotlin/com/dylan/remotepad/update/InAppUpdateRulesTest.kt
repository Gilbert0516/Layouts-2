package com.dylan.remotepad.update

import com.dylan.remotepad.navigation.Routes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 應用內更新的提示門檻與橫條可出現的頁面（docs/38 A2）。 */
class InAppUpdateRulesTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    private fun prompt(
        available: Boolean = true,
        flexible: Boolean = true,
        last: Long = 0L,
    ) = InAppUpdateRules.shouldPrompt(available, flexible, now, last)

    @Test
    fun `first time with flexible update prompts`() {
        assertTrue(prompt())
    }

    @Test
    fun `no update or flexible not allowed never prompts`() {
        assertFalse(prompt(available = false))
        assertFalse(prompt(flexible = false))
    }

    @Test
    fun `within seven days does not prompt again`() {
        assertFalse(prompt(last = now - 6 * day))
        assertFalse(prompt(last = now - 7 * day + 1))
    }

    @Test
    fun `seven days later prompts again`() {
        assertTrue(prompt(last = now - 7 * day))
        assertTrue(prompt(last = now - 30 * day))
    }

    @Test
    fun `clock moved backwards still prompts`() {
        assertTrue(prompt(last = now + day))
    }

    @Test
    fun `bar only on shell pages`() {
        assertTrue(showsUpdateBar(Routes.HOME))
        assertTrue(showsUpdateBar(Routes.SETTINGS))
        assertTrue(showsUpdateBar(Routes.QUALITY))
        assertTrue(showsUpdateBar(Routes.ABOUT))
        assertTrue(showsUpdateBar(Routes.FAQ))
        assertFalse(showsUpdateBar(null))
        assertFalse(showsUpdateBar(Routes.PAYWALL))
        assertFalse(showsUpdateBar("live/setup?hostId={hostId}"))
        assertFalse(showsUpdateBar("stream/{hostId}"))
    }
}
