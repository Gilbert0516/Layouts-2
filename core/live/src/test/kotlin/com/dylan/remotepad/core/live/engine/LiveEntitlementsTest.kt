package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.session.PaidEditionRules
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.session.ProGates
import com.dylan.remotepad.core.session.ProStateProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 直播權益與試用額度（docs/28 §9.2、§9.6、§9.7）。 */
class LiveEntitlementsTest {

    private class FakeTrialStore(var used: Int = 0, private val loadImmediately: Boolean = true) : LiveTrialStore {
        val saves = mutableListOf<Int>()
        private var pending: ((Int) -> Unit)? = null

        override fun load(onLoaded: (Int) -> Unit) {
            if (loadImmediately) onLoaded(used) else pending = onLoaded
        }

        override fun save(usedStreams: Int) {
            used = usedStreams
            saves += usedStreams
        }

        fun finishLoad() = pending?.invoke(used)
    }

    private class MutablePro(var pro: Boolean = false) : ProStateProvider {
        override val isPro: Boolean get() = pro
    }

    private class TrialConfig(private val trialStreams: Long? = null) : AppRemoteConfig {
        override fun string(key: String, default: String): String = default
        override fun long(key: String, default: Long): Long =
            if (key == RemoteConfigKeys.LIVE_TRIAL_STREAMS && trialStreams != null) trialStreams else default
        override fun boolean(key: String, default: Boolean): Boolean = default
    }

    private val scheduler = FakeScheduler()

    /** `live_paid_since` 之後裝的新用戶，浮水印也在收（預設）。 */
    private val selling = ProGates.catalog(advancedPaid = true, watermarkPaid = true)

    /** 早期用戶：進階免費，浮水印在收（`live_watermark_paid` 預設開）。 */
    private val early = ProGates.catalog(advancedPaid = false, watermarkPaid = true)

    /** 新用戶，但浮水印不收。 */
    private val advancedOnly = ProGates.catalog(advancedPaid = true, watermarkPaid = false)

    /** 兩者都不收。 */
    private val notSelling = ProGates.catalog(advancedPaid = false, watermarkPaid = false)

    private fun entitlements(
        gates: ProGates = selling,
        pro: ProStateProvider = MutablePro(),
        store: LiveTrialStore = FakeTrialStore(),
        config: AppRemoteConfig = TrialConfig(),
    ) = DefaultLiveEntitlements(gates, pro, store, config, scheduler)

    /** 跑一場：開播、經過 [durationMs]、結束。回傳這一場算不算試用。 */
    private fun DefaultLiveEntitlements.stream(durationMs: Long): Boolean {
        val trial = onStreamStarted()
        scheduler.advanceBy(durationMs)
        onStreamEnded(durationMs)
        return trial
    }

    private val fiveMinutes = DefaultLiveEntitlements.TRIAL_MIN_DURATION_MS

    // ---- 兩者都不收：跟 2026-10-14 起的線上版本一樣，什麼都不賣 ----

    @Test
    fun `switch off allows everything and records no trial`() {
        val store = FakeTrialStore()
        val e = entitlements(gates = notSelling, store = store)
        for (feature in ProFeature.entries) assertTrue(e.allows(feature), "feature=$feature")
        assertNull(e.trialStreamsLeft.value)

        repeat(5) { assertFalse(e.stream(30 * 60_000L)) }
        assertTrue(store.saves.isEmpty())
        assertNull(e.trialStreamsLeft.value)
        assertTrue(e.allows(ProFeature.LIVE_NO_WATERMARK))
    }

    // ---- 試用額度 ----

    @Test
    fun `three trial streams then free tier`() {
        val store = FakeTrialStore()
        val e = entitlements(store = store)
        assertEquals(3, e.trialStreamsLeft.value)
        // 還沒開播也算在試用內：開播前就能擺好鏡頭與版面
        assertTrue(e.allows(ProFeature.LIVE_OVERLAYS))

        assertTrue(e.stream(fiveMinutes))
        assertEquals(2, e.trialStreamsLeft.value)
        assertTrue(e.stream(20 * 60_000L))
        assertEquals(1, e.trialStreamsLeft.value)
        assertTrue(e.stream(fiveMinutes + 1))
        assertEquals(0, e.trialStreamsLeft.value)
        assertEquals(3, store.used)

        // 第 4 場起回到免費層
        for (feature in ProFeature.LiveAdvanced) assertFalse(e.allows(feature), "feature=$feature")
        assertFalse(e.allows(ProFeature.LIVE_NO_WATERMARK))
        assertFalse(e.stream(10 * 60_000L))
        assertEquals(3, store.used)
        assertEquals(0, e.trialStreamsLeft.value)
    }

    @Test
    fun `tier tells not selling, owned, early, trial and free apart`() {
        assertEquals(EntitlementTier.NOT_SELLING, entitlements(gates = notSelling).tier)
        assertEquals(EntitlementTier.OWNED, entitlements(pro = MutablePro(pro = true)).tier)
        assertEquals(EntitlementTier.OWNED, entitlements(gates = early, pro = MutablePro(pro = true)).tier)
        assertEquals(EntitlementTier.EARLY, entitlements(gates = early).tier)
        // 早期用戶用了幾場還是早期用戶，不會變成試用或免費層
        val earlyUser = entitlements(gates = early)
        repeat(4) { earlyUser.stream(10 * 60_000L) }
        assertEquals(EntitlementTier.EARLY, earlyUser.tier)
        assertEquals(EntitlementTier.TRIAL, entitlements(gates = advancedOnly).tier)

        val store = FakeTrialStore(used = 2)
        val e = entitlements(store = store)
        // 沒在直播：還有額度就是試用
        assertEquals(EntitlementTier.TRIAL, e.tier)
        // 最後一場試用進行中：依「這一場算不算試用」，不是看剩幾場
        assertTrue(e.onStreamStarted())
        scheduler.advanceBy(fiveMinutes)
        assertEquals(EntitlementTier.TRIAL, e.tier)
        e.onStreamEnded(fiveMinutes)
        assertEquals(EntitlementTier.FREE, e.tier)
        assertFalse(e.onStreamStarted())
        assertEquals(EntitlementTier.FREE, e.tier)
    }

    @Test
    fun `streams shorter than five minutes do not count`() {
        val store = FakeTrialStore()
        val e = entitlements(store = store)
        repeat(10) { assertTrue(e.stream(fiveMinutes - 1)) }
        assertEquals(3, e.trialStreamsLeft.value)
        assertEquals(0, store.used)
        assertTrue(store.saves.isEmpty())
    }

    /** 開播失敗（沒進到直播中）引擎報 0 毫秒，不扣。 */
    @Test
    fun `failed start does not count`() {
        val e = entitlements()
        assertTrue(e.onStreamStarted())
        e.onStreamEnded(0)
        assertEquals(3, e.trialStreamsLeft.value)
    }

    /** 滑掉 app、process 被殺：引擎來不及結束，5 分鐘時就已經寫進存檔。 */
    @Test
    fun `trial is charged at five minutes even if the stream never ends`() {
        val store = FakeTrialStore()
        val e = entitlements(store = store)
        assertTrue(e.onStreamStarted())
        scheduler.advanceBy(fiveMinutes)
        assertEquals(1, store.used)
        // 直播中對外的數字不變，結束時才變（引擎靠它變動重算生效設定）
        assertEquals(3, e.trialStreamsLeft.value)
        assertTrue(e.allows(ProFeature.LIVE_OVERLAYS))

        // 下次啟動從存檔讀回來
        val next = entitlements(store = FakeTrialStore(used = store.used))
        assertEquals(2, next.trialStreamsLeft.value)
    }

    /** 計時從開播準備就起跑，時長從真的推出畫面才算：時長不滿 5 分鐘就退回已扣的那一場。 */
    @Test
    fun `timer charge is refunded when the measured duration is short`() {
        val store = FakeTrialStore()
        val e = entitlements(store = store)
        assertTrue(e.onStreamStarted())
        scheduler.advanceBy(fiveMinutes + 3_000)
        assertEquals(1, store.used)
        e.onStreamEnded(fiveMinutes - 2_000)
        assertEquals(0, store.used)
        assertEquals(3, e.trialStreamsLeft.value)
    }

    /** 最後一場試用：直播中途扣了也不能收回 Pro；結束時對外數字變 0，引擎才會重算回免費層。 */
    @Test
    fun `last trial stream keeps pro until it ends`() {
        val store = FakeTrialStore(used = 2)
        val e = entitlements(store = store)
        assertEquals(1, e.trialStreamsLeft.value)
        assertTrue(e.onStreamStarted())
        scheduler.advanceBy(fiveMinutes + 60_000)
        assertEquals(3, store.used)
        assertTrue(e.allows(ProFeature.LIVE_VERTICAL))
        assertEquals(1, e.trialStreamsLeft.value)

        e.onStreamEnded(fiveMinutes + 60_000)
        assertEquals(0, e.trialStreamsLeft.value)
        assertFalse(e.allows(ProFeature.LIVE_VERTICAL))
    }

    @Test
    fun `remote trial count is used and clamped`() {
        assertEquals(1, entitlements(config = TrialConfig(1)).trialStreamsLeft.value)
        assertEquals(0, entitlements(config = TrialConfig(-4)).trialStreamsLeft.value)
        assertFalse(entitlements(config = TrialConfig(0)).onStreamStarted())
        assertEquals(20, entitlements(config = TrialConfig(1_000_000)).trialStreamsLeft.value)
    }

    /** 存檔還沒讀出來時不給試用；讀到之後才放行。 */
    @Test
    fun `no trial before the store has loaded`() {
        val store = FakeTrialStore(loadImmediately = false)
        val e = entitlements(store = store)
        assertNull(e.trialStreamsLeft.value)
        assertFalse(e.allows(ProFeature.LIVE_REPLAY))
        assertFalse(e.onStreamStarted())
        e.onStreamEnded(10 * 60_000L)

        store.finishLoad()
        assertEquals(3, e.trialStreamsLeft.value)
        assertTrue(e.allows(ProFeature.LIVE_REPLAY))
    }

    // ---- 已擁有 ----

    @Test
    fun `pro owner gets everything and no trial is recorded`() {
        val store = FakeTrialStore()
        val e = entitlements(pro = MutablePro(pro = true), store = store)
        for (feature in ProFeature.entries) assertTrue(e.allows(feature), "feature=$feature")
        assertNull(e.trialStreamsLeft.value)
        assertFalse(e.stream(30 * 60_000L))
        assertTrue(store.saves.isEmpty())
    }

    /**
     * 付費下載期裝進來的舊用戶（docs/28 §9.6）：`CorekitProState.isPro` 的第三條分支是
     * [PaidEditionRules.isLegacyPaid]，所以不管這次啟動收什麼，全部解鎖、沒有浮水印、不記試用。
     */
    @Test
    fun `legacy paid install is treated as pro`() {
        val paidUntil = 1_792_368_000L // 2026-10-19T00:00:00Z，付費下載期結束
        val legacy = object : ProStateProvider {
            override val isPro: Boolean = PaidEditionRules.isLegacyPaid(1_790_812_800_000L, paidUntil) // 2026-10-01 裝
        }
        for (gates in listOf(selling, early, advancedOnly, notSelling)) {
            val store = FakeTrialStore()
            val e = entitlements(gates = gates, pro = legacy, store = store)
            for (feature in ProFeature.entries) assertTrue(e.allows(feature), "gates=${gates.gated} feature=$feature")
            assertNull(e.trialStreamsLeft.value)
            assertFalse(e.stream(30 * 60_000L))
            assertTrue(store.saves.isEmpty())
            // 生效設定：沒有浮水印、使用者的設定原樣
            val wanted = LiveSettings(watermarkEnabled = false, replayBuffer = true, orientation = LiveOrientation.PORTRAIT)
            val r = EffectiveSettings.resolve(wanted, e::allows) { emptyList() }
            assertFalse(r.watermarkForced, "gates=${gates.gated}")
            assertEquals(wanted, r.settings)
        }
    }

    // ---- 早期用戶（安裝早於 live_paid_since，或時間戳沒設） ----

    /** 進階四項免費、不記試用；浮水印還在收，沒買就強制。 */
    @Test
    fun `early user gets advanced features free and records no trial`() {
        val store = FakeTrialStore()
        val e = entitlements(gates = early, store = store)
        for (feature in ProFeature.LiveAdvanced) assertTrue(e.allows(feature), "feature=$feature")
        assertFalse(e.allows(ProFeature.LIVE_NO_WATERMARK))
        assertNull(e.trialStreamsLeft.value)

        repeat(5) { assertFalse(e.stream(30 * 60_000L)) }
        assertTrue(store.saves.isEmpty())
        assertNull(e.trialStreamsLeft.value)
        for (feature in ProFeature.LiveAdvanced) assertTrue(e.allows(feature), "feature=$feature")
    }

    /** 早期用戶買 Pro（只為了關浮水印）：試用場數前後都是 null，revision 要變，引擎才會重算拿掉浮水印。 */
    @Test
    fun `early user buying pro bumps the revision`() {
        val pro = MutablePro()
        val e = entitlements(gates = early, pro = pro)
        val before = e.revision.value
        assertFalse(e.allows(ProFeature.LIVE_NO_WATERMARK))

        pro.pro = true
        e.refresh()
        assertTrue(e.allows(ProFeature.LIVE_NO_WATERMARK))
        assertNull(e.trialStreamsLeft.value)
        assertTrue(e.revision.value > before)

        // 狀態沒變的 refresh 不再遞增
        val settled = e.revision.value
        e.refresh()
        assertEquals(settled, e.revision.value)
    }

    // ---- 浮水印開關獨立於時間戳 ----

    /** 四種組合：浮水印收不收只看 `live_watermark_paid`，進階收不收只看時間戳。 */
    @Test
    fun `watermark switch is independent of the timestamp`() {
        data class Case(val gates: ProGates, val advancedFree: Boolean, val watermarkFree: Boolean)
        val cases = listOf(
            Case(selling, advancedFree = false, watermarkFree = false),
            Case(advancedOnly, advancedFree = false, watermarkFree = true),
            Case(early, advancedFree = true, watermarkFree = false),
            Case(notSelling, advancedFree = true, watermarkFree = true),
        )
        for (case in cases) {
            // 試用用完，才看得出進階四項本身收不收
            val e = entitlements(gates = case.gates, store = FakeTrialStore(used = 3))
            for (feature in ProFeature.LiveAdvanced) {
                assertEquals(case.advancedFree, e.allows(feature), "gates=${case.gates.gated} feature=$feature")
            }
            assertEquals(case.watermarkFree, e.allows(ProFeature.LIVE_NO_WATERMARK), "gates=${case.gates.gated}")
            assertEquals(case.gates.sellsLiveAdvanced, !case.advancedFree)
        }
    }

    // ---- 試用不蓋浮水印 ----

    /** 試用場能用進階四項，但浮水印照樣強制（`live_watermark_paid` 開著時）。 */
    @Test
    fun `trial stream still forces the watermark`() {
        val e = entitlements(gates = selling)
        assertTrue(e.onStreamStarted())
        for (feature in ProFeature.LiveAdvanced) assertTrue(e.allows(feature), "feature=$feature")
        assertFalse(e.allows(ProFeature.LIVE_NO_WATERMARK))
        assertEquals(EntitlementTier.TRIAL, e.tier)

        val r = EffectiveSettings.resolve(LiveSettings(watermarkEnabled = false), e::allows) { emptyList() }
        assertTrue(r.watermarkForced)
        assertTrue(r.settings.watermarkEnabled)

        // 浮水印不收時，試用場也能自己關
        val noWatermarkCharge = entitlements(gates = advancedOnly)
        assertTrue(noWatermarkCharge.onStreamStarted())
        assertTrue(noWatermarkCharge.allows(ProFeature.LIVE_NO_WATERMARK))
    }

    /** 試用用完後買了 Pro：app 叫 refresh，對外數字變 null，引擎重算回 Pro。 */
    @Test
    fun `buying pro after the trial unlocks on refresh`() {
        val pro = MutablePro()
        val e = entitlements(pro = pro, store = FakeTrialStore(used = 3))
        assertEquals(0, e.trialStreamsLeft.value)
        assertFalse(e.allows(ProFeature.LIVE_REPLAY))

        pro.pro = true
        assertTrue(e.allows(ProFeature.LIVE_REPLAY))
        e.refresh()
        assertNull(e.trialStreamsLeft.value)

        // 退款收回
        pro.pro = false
        e.refresh()
        assertEquals(0, e.trialStreamsLeft.value)
    }
}
