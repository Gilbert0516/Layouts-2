package com.dylan.remotepad.pro

import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.StreamPreferences
import com.dylan.remotepad.core.session.LivePricing
import com.dylan.remotepad.core.session.PaywallSource
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.session.ProGates
import com.dylan.remotepad.core.session.ProStateProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pro 狀態查詢與付費點攔截（04 §5.5、17 D10）。
 *
 * 付費點只有四個：畫質 Pro 檔位、外網連線、Android TV 首次串流、設定頁 Pro 入口。
 * 控制器模式的任何路徑都不呼叫這裡。
 *
 * 17 D10 起「買了沒有」（[isPro]）與「這個功能收不收費」（[gates]）是兩件事：
 * 既有功能全部免費，[gate] 對不收費的功能一律放行、不報 `paywall_trigger`；
 * UI 要掛 PRO 標籤問 [locked]，不要直接拿 `!isPro` 當答案。
 *
 * 介面刻意不綁 corekit：呼叫端只看得到這裡的四個常數與 [gate]，
 * 真正要不要開付費牆由呼叫端的 `onPaywall` 決定（主 agent 統一接 corekit 的付費牆入口）。
 */
interface ProAccess {

    /** 目前是否已購買 Pro（Billing 買過，或付費下載期裝進來）。值由 [refresh] 與 [gate] 更新。 */
    val isPro: StateFlow<Boolean>

    /**
     * 功能目錄：哪些功能現在還收費（17 D10）。注入的是 [ProGates.Current]：既有功能永遠免費，
     * 直播的進階四項與關浮水印各自看這次啟動的 `LivePricing`（docs/28 §9.7）。
     */
    val gates: ProGates

    /**
     * 現在有沒有任何東西在賣；false 時設定頁 Pro 入口、FAQ 購買區都不渲染。
     * `live_watermark_paid` 預設開，所以正常情況下是 true（至少在賣關浮水印）。
     */
    val sellsAnything: Boolean get() = gates.sellsAnything

    /**
     * 直播的進階四項這次啟動收不收費（[ProGates.sellsLiveAdvanced]）。false 時是早期用戶：
     * 付費牆、FAQ、設定頁的 Pro 說法只能講「關閉浮水印」，不能講試用與進階功能。
     */
    val sellsLiveAdvanced: Boolean get() = gates.sellsLiveAdvanced

    /**
     * 這支手機是 `live_paid_since` 之前就裝的早期用戶，而且時間戳真的有設（[LivePricing.earlyAccess]）。
     * 只給 FAQ「這支手機是收費前裝的」那一題用；[sellsLiveAdvanced] 為 false 不代表這個為 true
     * （時間戳沒設、問不到安裝時間時都不能這樣講）。讀的是這次啟動 latch 的值，整次啟動不變。
     */
    val liveEarlyAccess: Boolean get() = LivePricing.current.earlyAccess

    /** 這個功能要不要擋：收費而且沒買。讀的是 [isPro] 的目前值，不觸發重讀。 */
    fun locked(feature: ProFeature): Boolean = gates.requiresPro(feature) && !isPro.value

    /**
     * 功能型付費點攔截：功能不收費或已購買回 `true`；收費且未購買回 `false` 並以 [source]
     * 呼叫 [onPaywall]、報 `paywall_trigger`。
     *
     * @param source 付費牆來源代號，預設是功能自己的；首頁遠端入口要分開計（`home_remote`）才另傳。
     */
    fun gate(feature: ProFeature, onPaywall: (source: String) -> Unit, source: String = feature.source): Boolean

    /**
     * 重讀一次 Pro 狀態。權威來源是同步屬性，所以進頁面時主動叫一次。
     */
    fun refresh()

    /**
     * 付費點攔截：已解鎖回 `true`；未解鎖回 `false` 並以 [source] 呼叫 [onPaywall]。
     *
     * @param source 付費牆來源，取 [SOURCE_QUALITY]、[SOURCE_REMOTE]、[SOURCE_TV]、[SOURCE_SETTINGS]。
     *
     * 付費點總共五個，但**不是每一個都經過這裡**：Android TV 首次串流與串流中接上外接螢幕的觸發點
     * 在 feature 模組，看不到這個類別，判定改放 core-session（`StreamPolicy.requiresPro`、
     * `ExternalDisplayPolicy.canTakeOver`），只靠 [PaywallSource] 這組共用代號把來源傳回來（04 §5.5）。
     *
     * 17 D10 起這是**入口型**攔截（設定頁、TV 首頁的「升級 Pro」鍵）：只看有沒有買，不問功能目錄。
     * 功能型付費點一律走 [gate] 的 [ProFeature] 版；入口本身只在 [sellsAnything] 時渲染。
     */
    fun gate(source: String, onPaywall: (source: String) -> Unit): Boolean

    companion object {
        // 代號的單一來源在 core-session 的 PaywallSource：feature 模組也要用同一組字串，
        // 而它們看不到這個類別（04 §2.2 規則 1）
        const val SOURCE_QUALITY: String = PaywallSource.QUALITY
        const val SOURCE_REMOTE: String = PaywallSource.REMOTE
        const val SOURCE_TV: String = PaywallSource.TV
        const val SOURCE_SETTINGS: String = PaywallSource.SETTINGS
    }
}

/**
 * 暫時實作：直接問 core-session 的 [ProStateProvider]（背後是 corekit 的 ProManager）。
 *
 * [ProStateProvider.isPro] 是同步屬性，沒有事件流，所以這裡拿一個 [MutableStateFlow] 當鏡像，
 * 在 [refresh] 與 [gate] 時重讀；購買完成回到畫質頁時的 refresh 就會讓 pending 選擇套上去。
 *
 * 建構子刻意不讀 [ProStateProvider.isPro]：本類是 `@Singleton`，Hilt 會在
 * `Application.super.onCreate()` 的欄位注入階段就把它建出來，那時 `CoreKit.init` 還沒跑，
 * 讀下去會直接 `CoreKit.init must be called first` 崩在啟動。初值一律 false，
 * 真值由 `CoreKit.init` 結尾的 proStateListener 首次回調（→ [refresh]）補上；那一次回調在
 * `Application.onCreate` 裡同步發生，早於任何畫面，所以付費期的首頁不會閃 PRO 徽章（17 D9）。
 */
@Singleton
class CachedProAccess @Inject constructor(
    private val proState: ProStateProvider,
    private val analytics: AppAnalytics,
    private val streamPreferences: StreamPreferences,
    override val gates: ProGates,
) : ProAccess {

    private val state = MutableStateFlow(false)

    /** 這是 `@Singleton`，生命週期與 app 相同，所以內部開一個 scope 不會洩漏。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val isPro: StateFlow<Boolean> = state.asStateFlow()

    override fun refresh() {
        val previous = state.value
        val next = proState.isPro
        state.value = next
        // 失去 Pro（退款、換機還原失敗、debug 身分切回 FREE）時把畫質偏好收回免費檔。
        // 不回退的話設定頁會一直寫著 1080p／60fps，而實際會話跑的是免費檔，
        // 使用者看到的就是「非會員卻預設選了 1080p 和 60fps」（實機回饋 三-1）。
        // 畫質不收費（17 D10）時沒有免費檔可退，偏好照舊。
        if (previous && !next && gates.requiresPro(ProFeature.QUALITY)) {
            scope.launch { runCatching { streamPreferences.resetToFreeProfile() } }
        }
    }

    override fun gate(feature: ProFeature, onPaywall: (source: String) -> Unit, source: String): Boolean {
        // 不收費的功能直接放行，也不重讀 Pro 狀態、不報 paywall_trigger：沒有牆就沒有漏斗
        if (!gates.requiresPro(feature)) return true
        return gateByPurchase(source, onPaywall)
    }

    override fun gate(source: String, onPaywall: (source: String) -> Unit): Boolean =
        gateByPurchase(source, onPaywall)

    private fun gateByPurchase(source: String, onPaywall: (source: String) -> Unit): Boolean {
        refresh()
        if (state.value) return true
        // 漏斗第一步（corekit README §3.5）：這裡不走 corekit 的 ProGate，所以 paywall_trigger 要自己報
        analytics.log(AnalyticsEvents.PAYWALL_TRIGGER, source)
        onPaywall(source)
        return false
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ProAccessModule {

    @Binds
    @Singleton
    abstract fun bindProAccess(impl: CachedProAccess): ProAccess
}
