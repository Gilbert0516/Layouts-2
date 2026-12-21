package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 功能目錄（17 D10、docs/28 §9.7）：「買了沒有」與「這個功能收不收費」拆開之後的判定。 */
class ProGatesTest {

    private val free = ProStateProvider.Free
    private val pro = object : ProStateProvider {
        override val isPro: Boolean = true
    }

    /** 直播的五個收費項：進階四項加關浮水印。 */
    private val live = ProFeature.LiveAdvanced + ProFeature.LiveWatermark

    /** 既有的七個功能（17 D10 起免費，docs/28 §9.1 不回收）。 */
    private val existing = ProFeature.entries.toSet() - live

    /**
     * [LivePricing] 還沒 latch（這個 JVM 裡沒有人 latch）時等於不賣：沒東西在賣，
     * 設定頁 Pro 入口與 FAQ 購買區都不該出現，跟 2026-10-14 起的線上版本一樣。
     */
    @Test
    fun `current catalog sells nothing before pricing is latched`() {
        assertFalse(ProGates.Current.sellsAnything)
        assertFalse(ProGates.Current.sellsLiveAdvanced)
        assertTrue(ProGates.Current.gated.isEmpty())
        assertEquals(LivePricing.NothingPaid, LivePricing.current)
    }

    /** 直播畫質不再登記：所有人免費（docs/28 §9.2，2026-11-16 起）。 */
    @Test
    fun `live features are the four advanced plus the watermark`() {
        assertEquals(
            setOf(ProFeature.LIVE_SIMULCAST, ProFeature.LIVE_VERTICAL, ProFeature.LIVE_OVERLAYS, ProFeature.LIVE_REPLAY),
            ProFeature.LiveAdvanced,
        )
        assertEquals(setOf(ProFeature.LIVE_NO_WATERMARK), ProFeature.LiveWatermark)
        assertTrue(ProFeature.LiveAdvanced.intersect(ProFeature.LiveWatermark).isEmpty())
        assertEquals(12, ProFeature.entries.size)
        assertEquals(7, existing.size)
    }

    /** 兩個都關：什麼都不賣，十二個功能對免費用戶全部放行。 */
    @Test
    fun `nothing paid sells nothing`() {
        val gates = ProGates.catalog(advancedPaid = false, watermarkPaid = false)
        assertFalse(gates.sellsAnything)
        assertFalse(gates.sellsLiveAdvanced)
        for (feature in ProFeature.entries) {
            assertFalse(gates.requiresPro(feature), "feature=$feature")
            assertTrue(gates.unlocked(feature, free), "feature=$feature")
        }
    }

    /** 四種組合各自只收該收的那一組，既有七個永遠免費。 */
    @Test
    fun `catalog gates exactly the paid groups`() {
        for (advancedPaid in listOf(false, true)) {
            for (watermarkPaid in listOf(false, true)) {
                val gates = ProGates.catalog(advancedPaid = advancedPaid, watermarkPaid = watermarkPaid)
                val expected = (if (advancedPaid) ProFeature.LiveAdvanced else emptySet()) +
                    (if (watermarkPaid) ProFeature.LiveWatermark else emptySet())
                val label = "advanced=$advancedPaid watermark=$watermarkPaid"
                assertEquals(expected, gates.gated, label)
                assertEquals(advancedPaid || watermarkPaid, gates.sellsAnything, label)
                assertEquals(advancedPaid, gates.sellsLiveAdvanced, label)
                assertEquals(gates.gated, ProGates.catalog(LivePricing(advancedPaid, watermarkPaid)).gated, label)
                for (feature in expected) {
                    assertTrue(gates.locked(feature, free), "$label feature=$feature")
                    assertTrue(gates.unlocked(feature, pro), "$label feature=$feature")
                }
                for (feature in existing) {
                    assertFalse(gates.requiresPro(feature), "$label feature=$feature")
                    assertTrue(gates.unlocked(feature, free), "$label feature=$feature")
                }
            }
        }
    }

    /** 時間戳沒設（後台把 `live_paid_since` 填成 0）、`live_watermark_paid` 開：只賣關浮水印，進階四項人人免費。 */
    @Test
    fun `no paid-since timestamp sells only the watermark`() {
        val pricing = LivePricing.resolve(firstInstallMillis = 1_794_787_200_000L, paidSinceSeconds = 0L, watermarkPaid = true)
        val gates = ProGates.catalog(pricing)
        assertTrue(gates.sellsAnything)
        assertFalse(gates.sellsLiveAdvanced)
        assertEquals(ProFeature.LiveWatermark, gates.gated)
    }

    /**
     * 付費下載期裝進來的人（docs/28 §9.6）：`CorekitProState.isPro` 的第三條分支就是
     * [PaidEditionRules.isLegacyPaid]，所以不管收什麼，直播五項照樣全部解鎖，不用再買。
     */
    @Test
    fun `legacy paid install unlocks every live feature when selling`() {
        val paidUntil = 1_792_368_000L // 2026-10-19T00:00:00Z，付費下載期結束
        val legacy = object : ProStateProvider {
            override val isPro: Boolean = PaidEditionRules.isLegacyPaid(1_790_812_800_000L, paidUntil) // 2026-10-01 裝
        }
        val newcomer = object : ProStateProvider {
            override val isPro: Boolean = PaidEditionRules.isLegacyPaid(1_794_787_200_000L, paidUntil) // 2026-11-16 裝
        }
        val gates = ProGates.catalog(advancedPaid = true, watermarkPaid = true)
        for (feature in live) {
            assertTrue(gates.unlocked(feature, legacy), "feature=$feature")
            assertTrue(gates.locked(feature, newcomer), "feature=$feature")
        }
    }

    /** 一次啟動只認第一次讀到的值，之後 Remote Config 怎麼變都不翻面。 */
    @Test
    fun `launch latch keeps the first value`() {
        val on = LaunchLatch(false)
        assertFalse(on.value)
        assertFalse(on.isDecided)
        assertTrue(on.latch(true))
        // 回傳的是已定的值，不是這次傳進去的
        assertTrue(on.latch(false), "second latch must not flip")
        assertTrue(on.value)

        val off = LaunchLatch(false)
        assertFalse(off.latch(false))
        assertTrue(off.isDecided)
        assertFalse(off.latch(true))
        assertFalse(off.value)

        val pricing = LaunchLatch(LivePricing.NothingPaid)
        assertEquals(LivePricing.NothingPaid, pricing.value)
        val first = LivePricing(advancedPaid = false, watermarkPaid = true)
        assertEquals(first, pricing.latch(first))
        assertEquals(first, pricing.latch(LivePricing(advancedPaid = true, watermarkPaid = false)))
        assertEquals(first, pricing.value)
    }

    @Test
    fun `current catalog unlocks every feature for a free user`() {
        for (feature in ProFeature.entries) {
            assertFalse(ProGates.Current.requiresPro(feature), "feature=$feature")
            assertTrue(ProGates.Current.unlocked(feature, free), "feature=$feature")
            assertFalse(ProGates.Current.locked(feature, free), "feature=$feature")
        }
    }

    @Test
    fun `all gates lock a free user and unlock a buyer`() {
        assertTrue(ProGates.All.sellsAnything)
        assertTrue(ProGates.All.locked(ProFeature.QUALITY, free))
        assertFalse(ProGates.All.unlocked(ProFeature.QUALITY, free))
        assertTrue(ProGates.All.unlocked(ProFeature.QUALITY, pro))
        assertFalse(ProGates.All.locked(ProFeature.QUALITY, pro))
        for (feature in ProFeature.entries) {
            assertTrue(ProGates.All.requiresPro(feature), "feature=$feature")
        }
    }

    /** 只收一部分時，其他功能照樣放行：收費且沒買才擋。 */
    @Test
    fun `partial catalog only locks the listed features`() {
        val gates = ProGates(setOf(ProFeature.REMOTE))
        assertTrue(gates.sellsAnything)
        assertTrue(gates.locked(ProFeature.REMOTE, free))
        assertTrue(gates.unlocked(ProFeature.QUALITY, free))
        assertTrue(gates.unlocked(ProFeature.REMOTE, pro))
    }

    @Test
    fun `none catalog sells nothing`() {
        assertFalse(ProGates.None.sellsAnything)
        assertTrue(ProGates.None.unlocked(ProFeature.TV_STREAM, free))
    }

    @Test
    fun `paywall sources map back to features`() {
        assertEquals(ProFeature.QUALITY, ProFeature.fromSource(PaywallSource.QUALITY))
        assertEquals(ProFeature.REMOTE, ProFeature.fromSource(PaywallSource.REMOTE))
        assertEquals(ProFeature.TV_STREAM, ProFeature.fromSource(PaywallSource.TV))
        assertEquals(ProFeature.EXTERNAL_DISPLAY, ProFeature.fromSource(PaywallSource.EXTERNAL_DISPLAY))
        // 入口型來源不對應任何功能
        assertNull(ProFeature.fromSource(PaywallSource.SETTINGS))
        assertNull(ProFeature.fromSource("settings"))
        assertNull(ProFeature.fromSource("home_remote"))
        assertNull(ProFeature.fromSource(""))
    }

    /** 每個功能報的來源都對得回一個功能；共用 `quality` 的幾個開關對回 QUALITY。 */
    @Test
    fun `every feature source round trips to a feature`() {
        for (feature in ProFeature.entries) {
            val back = ProFeature.fromSource(feature.source)
            if (feature.source == PaywallSource.QUALITY) {
                assertEquals(ProFeature.QUALITY, back, "feature=$feature")
            } else {
                assertEquals(feature, back, "feature=$feature")
            }
        }
    }
}
