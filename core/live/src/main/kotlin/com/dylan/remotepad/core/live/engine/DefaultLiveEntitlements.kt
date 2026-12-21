package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.session.ProGates
import com.dylan.remotepad.core.session.ProStateProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 直播的權益判定（docs/28 §9.2、§9.3、§9.7）。
 *
 * 一個功能能用的條件，依序：
 * 1. 這項不收費（[ProGates]，套的是這次啟動的 `LivePricing`）：進階四項對早期用戶不收費，
 *    關浮水印看 `live_watermark_paid`；不收費就一路放行；
 * 2. 有這項權益（[ProStateProvider.isPro]：Billing 買過，或付費下載期裝進來的舊用戶，docs/28 §9.6）；
 * 3. 試用，**只限進階四項**（[ProFeature.LiveAdvanced]）：這一場是試用場，或還有試用額度
 *    （還沒開播也算，讓人開播前就能擺好鏡頭與版面）。關浮水印不吃試用，試用場的浮水印照樣強制。
 *
 * 試用（額度、扣場、[trialStreamsLeft]）只在進階四項有在收費時存在；早期用戶開幾場都不記。
 *
 * 只問「有沒有這項權益」，不問是哪一種商品（docs/28 §9.3 第 3 點）：這裡不出現商品 ID，
 * 以後多一個訂閱來源只是讓 `isPro` 多一條為真的路，這個類別不用動。
 *
 * 試用的扣法（docs/28 §9.2「不滿 5 分鐘的不算一場」）：
 * - [onStreamStarted] 時不是 Pro、還有額度，這一場整場算試用。
 * - 開播滿 5 分鐘時先把扣掉的那一場寫進存檔。不等 [onStreamEnded] 才扣，是因為從最近使用的 app
 *   滑掉、系統殺 process 時引擎根本來不及結束，只在結束時扣等於留了一條無限試用的路。
 * - [onStreamEnded] 以引擎量的直播時長為準：計時從開播準備就開始、時長從真的推出畫面才算，
 *   兩者差幾秒；時長不滿 5 分鐘而計時已經扣了，就退回那一場。
 * - 試用場進行中，[trialStreamsLeft] 對外維持開播前的數字，結束時才變：引擎靠 [revision]（跟著它變）
 *   重算生效設定，若在直播中途就把 1 變 0、結束時值沒再變，引擎會一直停在 Pro 的生效設定。
 *
 * 執行緒：[allows] 可在任何執行緒呼叫；[onStreamStarted]／[onStreamEnded] 由引擎在自己的執行緒呼叫。
 * 內部狀態都在 [lock] 底下。
 */
@Singleton
class DefaultLiveEntitlements @Inject constructor(
    private val gates: ProGates,
    private val proState: ProStateProvider,
    private val store: LiveTrialStore,
    private val remoteConfig: AppRemoteConfig,
    private val scheduler: EngineScheduler,
) : LiveEntitlements {

    private val lock = Any()

    /** 已用掉的試用場數；存檔還沒讀出來時為 null（這段期間不給試用，通常只有啟動後幾毫秒）。 */
    private var usedStreams: Int? = null

    /** 這次啟動的試用總場數；第一次用到才讀 Remote Config，之後整次啟動不變（同 `LivePricing`）。 */
    private var totalStreams: Int? = null

    private var streamOpen = false
    private var streamIsTrial = false

    /** 這一場的試用已經在 5 分鐘時扣掉了。 */
    private var charged = false

    /** 每一場一個序號，計時器回來時對一下，避免上一場的計時扣到下一場。 */
    private var streamSeq = 0L
    private var chargeTimer: Cancellable? = null

    private val _trialStreamsLeft = MutableStateFlow<Int?>(null)
    override val trialStreamsLeft: StateFlow<Int?> = _trialStreamsLeft.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    override val revision: StateFlow<Long> = _revision.asStateFlow()

    /** 上次對外發布時是不是擁有；null 表示還沒發布過。和 [trialStreamsLeft] 一起決定 [revision] 要不要遞增。 */
    private var publishedOwned: Boolean? = null

    init {
        store.load { used ->
            synchronized(lock) {
                // 讀檔回來之前不可能扣過（沒讀到就不給試用），直接採用存檔的值
                if (usedStreams == null) usedStreams = used
            }
            refresh()
        }
    }

    override fun allows(feature: ProFeature): Boolean {
        if (!gates.requiresPro(feature)) return true
        if (proState.isPro) return true
        // 試用只蓋進階四項；關浮水印（以及測試用的全收費目錄裡的既有功能）沒買就是不行
        if (feature !in ProFeature.LiveAdvanced) return false
        synchronized(lock) {
            return streamIsTrial || (leftLocked() ?: 0) > 0
        }
    }

    override val tier: EntitlementTier
        get() {
            if (!gates.sellsAnything) return EntitlementTier.NOT_SELLING
            if (proState.isPro) return EntitlementTier.OWNED
            if (!advancedPaid()) return EntitlementTier.EARLY
            synchronized(lock) {
                val trial = if (streamOpen) streamIsTrial else (leftLocked() ?: 0) > 0
                return if (trial) EntitlementTier.TRIAL else EntitlementTier.FREE
            }
        }

    override fun onStreamStarted(): Boolean {
        val trial = synchronized(lock) {
            chargeTimer?.cancel()
            chargeTimer = null
            streamSeq++
            streamOpen = true
            charged = false
            streamIsTrial = advancedPaid() && !proState.isPro && (leftLocked() ?: 0) > 0
            if (streamIsTrial) {
                val seq = streamSeq
                chargeTimer = scheduler.postDelayed(TRIAL_MIN_DURATION_MS) { onChargeTimer(seq) }
            }
            streamIsTrial
        }
        refresh()
        return trial
    }

    override fun onStreamEnded(durationMs: Long) {
        synchronized(lock) {
            if (!streamOpen) return
            chargeTimer?.cancel()
            chargeTimer = null
            if (streamIsTrial) {
                val counts = durationMs >= TRIAL_MIN_DURATION_MS
                if (counts && !charged) {
                    chargeLocked()
                } else if (!counts && charged) {
                    // 計時比時長早起跑幾秒（見類別說明），真的不滿 5 分鐘就退回這一場
                    val used = usedStreams
                    if (used != null && used > 0) {
                        usedStreams = used - 1
                        store.save(used - 1)
                    }
                    charged = false
                }
            }
            streamOpen = false
            streamIsTrial = false
            charged = false
        }
        refresh()
    }

    /**
     * 重算 [trialStreamsLeft] 與 [revision]。購買狀態沒有事件流（[ProStateProvider] 是同步屬性），
     * 所以 app 在 Pro 狀態變化（購買、還原、退款、debug 身分切換）與 `LivePricing` latch 之後要叫這個；
     * 引擎靠 [revision] 變動重算生效設定，不叫的話買完 Pro 浮水印還在。
     */
    fun refresh() {
        // 算與寫要在同一把鎖裡：鎖外寫的話，兩條執行緒同時 refresh（Billing 回呼與引擎結束一場）時，
        // 先算的舊值可能後寫，把新值蓋掉，引擎就停在錯的生效設定上
        synchronized(lock) {
            val left = publishedLeftLocked()
            val owned = proState.isPro
            val changed = left != _trialStreamsLeft.value || owned != publishedOwned
            _trialStreamsLeft.value = left
            publishedOwned = owned
            if (changed) _revision.value += 1
        }
    }

    private fun onChargeTimer(seq: Long) {
        synchronized(lock) {
            chargeTimer = null
            if (!streamOpen || !streamIsTrial || charged || seq != streamSeq) return
            chargeLocked()
        }
        // 對外的數字要等結束才變（見類別說明），這裡不 refresh
    }

    private fun chargeLocked() {
        val used = usedStreams ?: return
        usedStreams = used + 1
        store.save(used + 1)
        charged = true
    }

    /** 對外的剩餘場數：進階四項不收費或已擁有時為 null；試用場進行中維持開播前的數字。 */
    private fun publishedLeftLocked(): Int? {
        if (!advancedPaid() || proState.isPro) return null
        val used = usedStreams ?: return null
        val visibleUsed = if (streamIsTrial && charged) used - 1 else used
        return (totalLocked() - visibleUsed).coerceAtLeast(0)
    }

    private fun leftLocked(): Int? {
        val used = usedStreams ?: return null
        return (totalLocked() - used).coerceAtLeast(0)
    }

    private fun totalLocked(): Int = totalStreams ?: readTotal().also { totalStreams = it }

    private fun readTotal(): Int {
        val raw = runCatching {
            remoteConfig.long(RemoteConfigKeys.LIVE_TRIAL_STREAMS, RemoteConfigKeys.LIVE_TRIAL_STREAMS_DEFAULT)
        }.getOrDefault(RemoteConfigKeys.LIVE_TRIAL_STREAMS_DEFAULT)
        // 後台填錯（負數、天文數字）不能讓試用變成無限或負的
        return raw.coerceIn(0L, MAX_TRIAL_STREAMS).toInt()
    }

    /** 進階四項這次啟動有沒有在收費（`live_paid_since` 對安裝時間，經 [ProGates] 的單一真源）。試用只在這時存在。 */
    private fun advancedPaid(): Boolean = gates.sellsLiveAdvanced

    companion object {
        /** 試用場滿這麼久才算一場（docs/28 §9.2）。 */
        const val TRIAL_MIN_DURATION_MS: Long = 5 * 60 * 1000L

        private const val MAX_TRIAL_STREAMS = 20L
    }
}
