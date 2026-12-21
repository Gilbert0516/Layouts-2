package com.dylan.remotepad.core.session.corekit

import android.content.ContextWrapper
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.session.LivePricing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CorekitProStateTest {

    /** 只回 `paid_edition_until`，其他 key 回預設；模擬 Firebase 起來之前的 Remote Config。 */
    private fun remoteConfig(until: Long) = object : AppRemoteConfig {
        override fun string(key: String, default: String) = default
        override fun boolean(key: String, default: Boolean) = default
        override fun long(key: String, default: Long) =
            if (key == RemoteConfigKeys.PAID_EDITION_UNTIL) until else default
    }

    /**
     * 付費期裝進來的人在 corekit 還沒 init 時就是 Pro（17 D9）。
     *
     * 給一個沒有 base 的 ContextWrapper：`ProManager` 的兩個呼叫都會丟例外，被當成
     * 「真實身份、沒買」；權益只能來自安裝時間那條，仍然是 true 就證明了
     * 「不受 init 時序與 Billing 影響、首頁第一幀不閃 PRO 徽章」。
     */
    @Test
    fun `install before cutoff is pro without corekit`() {
        val proState = CorekitProState(ContextWrapper(null), remoteConfig(until = 2_000L), firstInstallMillis = 1_000_000L)
        assertTrue(proState.isPro)
    }

    @Test
    fun `install after cutoff without purchase is not pro`() {
        val proState = CorekitProState(ContextWrapper(null), remoteConfig(until = 1_000L), firstInstallMillis = 2_000_000L)
        assertFalse(proState.isPro)
    }

    /** 付款不可用就放行（docs/38 §2）：買不了的人不用看付費牆。 */
    @Test
    fun `billing unavailable unlocks pro`() {
        val proState = CorekitProState(
            ContextWrapper(null), remoteConfig(until = 1_000L), firstInstallMillis = 2_000_000L,
            billingUnavailable = { true },
        )
        assertTrue(proState.isPro)
    }

    /** 還不知道買不買得了（UNKNOWN）不放行：網路抖動不能送 Pro。 */
    @Test
    fun `billing availability unknown does not unlock pro`() {
        val proState = CorekitProState(
            ContextWrapper(null), remoteConfig(until = 1_000L), firstInstallMillis = 2_000_000L,
            billingUnavailable = { false },
        )
        assertFalse(proState.isPro)
    }

    @Test
    fun `unknown install time is not pro`() {
        val proState = CorekitProState(ContextWrapper(null), remoteConfig(until = 2_000L), firstInstallMillis = 0L)
        assertFalse(proState.isPro)
    }

    /** 抓不到遠端設定的新裝置（2026-11 裝）不能被當成付費期裝進來的人：程式碼預設值是付費期結束的時刻。 */
    @Test
    fun `default cutoff does not make a new install pro`() {
        val defaults = object : AppRemoteConfig {
            override fun string(key: String, default: String) = default
            override fun boolean(key: String, default: Boolean) = default
            override fun long(key: String, default: Long) = default
        }
        assertEquals(1_792_368_000L, RemoteConfigKeys.PAID_EDITION_UNTIL_DEFAULT) // 2026-10-19T00:00:00Z
        assertFalse(CorekitProState(ContextWrapper(null), defaults, firstInstallMillis = 1_794_787_200_000L).isPro) // 2026-11-16
        assertTrue(CorekitProState(ContextWrapper(null), defaults, firstInstallMillis = 1_790_812_800_000L).isPro) // 2026-10-01
    }

    /**
     * 直播收費狀態：讀 `live_paid_since` 與 `live_watermark_paid`。程式碼預設值是進階四項與浮水印都收
     * （時間戳預設 2026-11-18），在那之前裝的人是早期用戶。
     */
    @Test
    fun `live pricing reads both keys with code defaults`() {
        val defaults = object : AppRemoteConfig {
            override fun string(key: String, default: String) = default
            override fun boolean(key: String, default: Boolean) = default
            override fun long(key: String, default: Long) = default
        }
        // 2026-11-16 裝的：早於預設的時間戳，早期用戶
        assertEquals(
            LivePricing(advancedPaid = false, watermarkPaid = true, earlyAccess = true),
            livePricing(defaults, firstInstallMillis = 1_794_787_200_000L),
        )
        // 時間戳之後才裝的新用戶：進階四項也收
        val afterDefault = (RemoteConfigKeys.LIVE_PAID_SINCE_DEFAULT + 86_400L) * 1000L
        assertEquals(LivePricing(advancedPaid = true, watermarkPaid = true), livePricing(defaults, afterDefault))

        val configured = object : AppRemoteConfig {
            override fun string(key: String, default: String) = default
            override fun boolean(key: String, default: Boolean) =
                if (key == RemoteConfigKeys.LIVE_WATERMARK_PAID) false else default
            override fun long(key: String, default: Long) =
                if (key == RemoteConfigKeys.LIVE_PAID_SINCE) 1_794_000_000L else default
        }
        assertEquals(LivePricing(advancedPaid = true, watermarkPaid = false), livePricing(configured, 1_794_787_200_000L))
        // 2026-10-01 裝的：早於 live_paid_since，是早期用戶
        assertEquals(
            LivePricing(advancedPaid = false, watermarkPaid = false, earlyAccess = true),
            livePricing(configured, 1_790_812_800_000L),
        )

        // Remote Config 讀不到（丟例外）退回程式碼預設值，不能崩
        val broken = object : AppRemoteConfig {
            override fun string(key: String, default: String): String = error("not ready")
            override fun boolean(key: String, default: Boolean): Boolean = error("not ready")
            override fun long(key: String, default: Long): Long = error("not ready")
        }
        assertEquals(LivePricing(advancedPaid = true, watermarkPaid = true), livePricing(broken, afterDefault))
    }
}
