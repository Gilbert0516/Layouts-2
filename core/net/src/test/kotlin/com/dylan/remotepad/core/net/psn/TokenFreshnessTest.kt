package com.dylan.remotepad.core.net.psn

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 「資料庫裡那組 access token 能不能直接拿去打洞」。判準對齊 chiaki-ng 桌面版
 * （只在快過期時才刷新），緩衝放寬到 5 分鐘。
 */
class TokenFreshnessTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun `a token with most of its hour left is reused`() {
        assertTrue(TokenFreshness.canReuse(now + 55 * minute, now))
    }

    @Test
    fun `five minutes or less left means refresh`() {
        assertFalse(TokenFreshness.canReuse(now + 5 * minute, now))
        assertFalse(TokenFreshness.canReuse(now + 2 * minute, now))
        assertTrue(TokenFreshness.canReuse(now + 5 * minute + 1, now))
    }

    @Test
    fun `an expired token is refreshed`() {
        assertFalse(TokenFreshness.canReuse(now - minute, now))
    }

    @Test
    fun `no recorded expiry means refresh`() {
        assertFalse(TokenFreshness.canReuse(null, now))
    }

    @Test
    fun `an implausibly long remaining time means the clock moved and we refresh`() {
        // PSN 的 access token 大約一小時；剩三小時代表裝置時鐘被往回調過
        assertTrue(TokenFreshness.canReuse(now + 120 * minute, now))
        assertFalse(TokenFreshness.canReuse(now + 180 * minute, now))
    }
}
