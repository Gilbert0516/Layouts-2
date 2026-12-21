package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 直播進階功能「新舊用戶」的時間戳規則（docs/28 §9.7）。 */
class LivePricingRulesTest {

    private val since = 1_800_000_000L // epoch 秒

    @Test
    fun `unset timestamp charges nobody`() {
        assertFalse(LivePricingRules.advancedPaid(firstInstallMillis = since * 1000, paidSinceSeconds = 0L))
        assertFalse(LivePricingRules.advancedPaid(firstInstallMillis = Long.MAX_VALUE, paidSinceSeconds = 0L))
        // 後台填錯成負數也當沒設
        assertFalse(LivePricingRules.advancedPaid(firstInstallMillis = since * 1000, paidSinceSeconds = -1L))
    }

    @Test
    fun `install before the timestamp is an early user`() {
        assertFalse(LivePricingRules.advancedPaid((since - 1) * 1000, since))
        assertFalse(LivePricingRules.advancedPaid(1_000L, since))
    }

    /** 剛好在那一秒裝的算新用戶。 */
    @Test
    fun `install at the timestamp is charged`() {
        assertTrue(LivePricingRules.advancedPaid(since * 1000, since))
        // 毫秒 → 秒是整數除法：那一秒之內的任何毫秒都算那一秒
        assertTrue(LivePricingRules.advancedPaid(since * 1000 + 999, since))
        assertFalse(LivePricingRules.advancedPaid(since * 1000 - 1, since))
    }

    @Test
    fun `install after the timestamp is charged`() {
        assertTrue(LivePricingRules.advancedPaid((since + 1) * 1000, since))
        assertTrue(LivePricingRules.advancedPaid((since + 86_400L * 365) * 1000, since))
    }

    /** 取不到安裝時間（`PackageManager` 丟例外，回 0）：當成早期用戶，不收。 */
    @Test
    fun `unknown install time is treated as an early user`() {
        assertFalse(LivePricingRules.advancedPaid(firstInstallMillis = 0L, paidSinceSeconds = since))
        assertFalse(LivePricingRules.advancedPaid(firstInstallMillis = -1L, paidSinceSeconds = since))
    }

    /** 規則只吃安裝時間，沒有「現在」這個參數：把手機時鐘調到哪裡都改變不了結果。 */
    @Test
    fun `result depends only on install time, not on the clock`() {
        val early = (since - 3600) * 1000
        val late = (since + 3600) * 1000
        repeat(3) {
            assertFalse(LivePricingRules.advancedPaid(early, since))
            assertTrue(LivePricingRules.advancedPaid(late, since))
        }
    }

    /** 時間戳往後改：原本收費的人變免費，原本免費的人不會變收費（「只能往後改」的理由）。 */
    @Test
    fun `moving the timestamp later never charges an early user`() {
        val installs = listOf((since - 10) * 1000, since * 1000, (since + 10) * 1000)
        for (install in installs) {
            if (!LivePricingRules.advancedPaid(install, since)) {
                assertFalse(LivePricingRules.advancedPaid(install, since + 100), "install=$install")
            }
        }
    }

    // ---- 浮水印開關獨立於時間戳 ----

    @Test
    fun `watermark switch is carried through regardless of the timestamp`() {
        val earlyInstall = (since - 1) * 1000
        val newInstall = since * 1000
        assertEquals(
            LivePricing(advancedPaid = false, watermarkPaid = true, earlyAccess = true),
            LivePricing.resolve(earlyInstall, since, true),
        )
        assertEquals(
            LivePricing(advancedPaid = false, watermarkPaid = false, earlyAccess = true),
            LivePricing.resolve(earlyInstall, since, false),
        )
        assertEquals(LivePricing(advancedPaid = true, watermarkPaid = true), LivePricing.resolve(newInstall, since, true))
        assertEquals(LivePricing(advancedPaid = true, watermarkPaid = false), LivePricing.resolve(newInstall, since, false))
        // 時間戳沒設：進階不收，浮水印照開關
        assertEquals(LivePricing(advancedPaid = false, watermarkPaid = true), LivePricing.resolve(newInstall, 0L, true))
    }

    // ---- 早期用戶（FAQ 換說法用）：時間戳有設而且確定早於它 ----

    @Test
    fun `early access needs a set timestamp and a known earlier install`() {
        assertTrue(LivePricingRules.earlyAccess((since - 1) * 1000, since))
        assertTrue(LivePricingRules.earlyAccess(since * 1000 - 1, since))
        // 剛好那一秒與之後是新用戶
        assertFalse(LivePricingRules.earlyAccess(since * 1000, since))
        assertFalse(LivePricingRules.earlyAccess((since + 1) * 1000, since))
        // 時間戳沒設：進階一樣免費，但沒有「收費前」可講
        assertFalse(LivePricingRules.earlyAccess((since - 1) * 1000, 0L))
        assertFalse(LivePricingRules.earlyAccess((since - 1) * 1000, -1L))
        // 問不到安裝時間：進階照樣放行（advancedPaid 為 false），但不對使用者說他是收費前裝的
        assertFalse(LivePricingRules.earlyAccess(0L, since))
        assertFalse(LivePricingRules.advancedPaid(0L, since))
    }

    /** 時間戳有設時，問得到安裝時間的人不是早期用戶就是收費對象，兩者互補。 */
    @Test
    fun `early access and advanced paid are complementary once the timestamp is set`() {
        val installs = listOf(1_000L, (since - 1) * 1000, since * 1000 - 1, since * 1000, (since + 10) * 1000)
        for (install in installs) {
            assertTrue(
                LivePricingRules.earlyAccess(install, since) != LivePricingRules.advancedPaid(install, since),
                "install=$install",
            )
        }
    }

    @Test
    fun `resolve carries early access`() {
        assertTrue(LivePricing.resolve((since - 1) * 1000, since, true).earlyAccess)
        assertFalse(LivePricing.resolve(since * 1000, since, true).earlyAccess)
        assertFalse(LivePricing.resolve((since - 1) * 1000, 0L, true).earlyAccess)
        assertFalse(LivePricing.resolve(0L, since, true).earlyAccess)
        assertFalse(LivePricing.NothingPaid.earlyAccess)
    }

    @Test
    fun `sells anything when either is paid`() {
        assertFalse(LivePricing.NothingPaid.sellsAnything)
        assertTrue(LivePricing(advancedPaid = true, watermarkPaid = false).sellsAnything)
        assertTrue(LivePricing(advancedPaid = false, watermarkPaid = true).sellsAnything)
        assertTrue(LivePricing(advancedPaid = true, watermarkPaid = true).sellsAnything)
    }
}
