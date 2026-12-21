package com.dylan.remotepad.paywall

import android.app.Activity
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.common.corekit.CoreKit
import com.common.corekit.billing.BillingAvailability
import com.common.corekit.billing.BillingManager
import com.common.corekit.billing.RestoreResult
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.session.PaywallSource
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.navigation.Routes
import com.dylan.remotepad.pro.ProAccess
import com.dylan.remotepad.pro.ProProducts
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 付費牆一次性提示（05 §7 提示條）。文案在 Compose 端對應到 `pro_*` 字串。 */
enum class PaywallMessage {
    PURCHASE_SUCCESS,
    PURCHASE_FAILED,
    PURCHASE_CANCELED,
    RESTORE_SUCCESS,
    RESTORE_NONE,
    PRICE_NOT_READY,

    /** 購買流程回來但付款還在處理中（19 D2）。 */
    PURCHASE_PENDING,

    /** 還原時連不上 Google Play，不是「沒買過」（19 D3）。 */
    RESTORE_ERROR,

    /** 還原查到的是還沒付清的訂單（19 D3）。 */
    RESTORE_PENDING,

    /** 這個地區或裝置不能透過 Play 購買：購買回 BILLING_UNAVAILABLE（3），或價格區已判定買不了（docs/38 A4）。 */
    BILLING_UNAVAILABLE,
}

/**
 * 購買失敗的提示（docs/38 A4）。BILLING_UNAVAILABLE（3）不是「稍後再試」能解決的：
 * 墨西哥那位使用者看到通用的失敗提示又按了一次，所以改講「此地區或裝置無法購買」。
 */
internal fun purchaseFailureMessage(userCanceled: Boolean, responseCode: Int): PaywallMessage = when {
    userCanceled -> PaywallMessage.PURCHASE_CANCELED
    responseCode == BILLING_UNAVAILABLE_CODE -> PaywallMessage.BILLING_UNAVAILABLE
    else -> PaywallMessage.PURCHASE_FAILED
}

/** 與 BillingClient.BillingResponseCode.BILLING_UNAVAILABLE 同值。 */
private const val BILLING_UNAVAILABLE_CODE = 3

/**
 * 還原結果對應的提示（19 D3）。以前連不上也說「找不到紀錄」，已付款的人會以為錢不見了。
 * 抽成純函式讓 JVM 單測直接覆蓋四種結果。
 */
internal fun restoreMessageFor(status: RestoreResult.Status): PaywallMessage = when (status) {
    RestoreResult.Status.RESTORED -> PaywallMessage.RESTORE_SUCCESS
    RestoreResult.Status.NONE -> PaywallMessage.RESTORE_NONE
    RestoreResult.Status.PENDING -> PaywallMessage.RESTORE_PENDING
    RestoreResult.Status.ERROR -> PaywallMessage.RESTORE_ERROR
}

/**
 * 付費牆狀態（01 §4.10、05 §9）。
 *
 * @param isPro 已解鎖時隱藏購買區，只顯示「已解鎖」。包含付費下載期裝進來的舊用戶（docs/28 §9.6）：
 *   他們不在 Billing 的購買紀錄裡，只看 corekit 的解鎖標記會讓他們看到購買鍵、花冤枉錢。
 * @param launchPriceActive 目前是否落在首發期（04 §1.3，全體用戶共用一個截止時刻）：顯示劃線原價、折扣與倒數。
 *   早期用戶恆為 false，他們買的一直是首發價商品，但沒有「限時」可講（見 [PaywallViewModel.alwaysLaunchPrice]）。
 * @param fixedLaunchPrice 早期用戶：[price] 是首發價商品的價格，不掛「首發價／原價」標籤、不劃線、不倒數。
 * @param productId 這次要買的商品；首發期或早期用戶是 [ProProducts.LAUNCH]，否則 [ProProducts.ORIGINAL]。
 * @param price 目前商品的當地價格；Play 價格未就緒時是 corekit 的佔位價。
 * @param originalPrice 原價，首發期用來做劃線價。
 * @param discountPercent 折扣百分比，由兩檔實際價格算出，拿不到時走 fallback。
 * @param remainingMillis 首發期剩餘毫秒，只顯示真實剩餘時間（01 §4.10）。
 * @param purchasePending 有 Pro 訂單付款還在處理中（19 D2）：顯示常駐說明並停用購買按鈕，避免重複下單。
 * @param billingUnavailable 確定買不了（corekit [BillingAvailability.UNAVAILABLE]，docs/38 A4）：價格區不顯示兜底價、
 *   改講「此地區或裝置無法購買」，購買鈕停用。還沒結論（UNKNOWN）時是 false，照舊顯示兜底價。
 */
data class PaywallUiState(
    val isPro: Boolean = false,
    val launchPriceActive: Boolean = false,
    val fixedLaunchPrice: Boolean = false,
    val productId: String = ProProducts.ORIGINAL,
    val price: String = "",
    val originalPrice: String = "",
    val discountPercent: Int = 0,
    val remainingMillis: Long = 0L,
    val purchasePending: Boolean = false,
    val billingUnavailable: Boolean = false,
)

/**
 * 付費牆（01 §4.10、corekit README §3.2 的 Compose 版）。
 *
 * 首發價不用 corekit 的每用戶折扣窗口（`ensureDiscountStarted`／`isDiscountActive`），
 * 改讀 Remote Config `pro_launch_price_until`（epoch 秒，0 表示不在首發期），
 * 這樣全體用戶看到的是同一個截止時刻（04 §1.3）。
 */
@HiltViewModel
class PaywallViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val remoteConfig: AppRemoteConfig,
    private val analytics: AppAnalytics,
    private val proAccess: ProAccess,
    savedStateHandle: SavedStateHandle,
) : ViewModel(), BillingManager.Listener {

    /** 付費牆來源（04 §5.5 的四個付費點之一）；沒帶就記 unknown。 */
    val source: String =
        savedStateHandle.get<String>(Routes.ARG_SOURCE)?.takeIf { it.isNotBlank() } ?: SOURCE_UNKNOWN

    /**
     * 從哪一項直播 Pro 功能點進來的（docs/28 §9.7）：權益表把它排到第一列並加強調。
     * 入口型來源（設定頁、試用結束）與既有功能的來源回 null，表照原順序。
     */
    val highlight: ProFeature? = ProFeature.fromSource(source)
        ?.takeIf { it in ProFeature.LiveAdvanced || it in ProFeature.LiveWatermark }

    /**
     * 這次啟動直播的進階四項收不收費（docs/28 §9.7）。false 時這個人是早期用戶（或 `live_paid_since` 沒設）：
     * 付費牆只列「關閉浮水印」那一項、換一句副標，不講試用、不列「免費就有」。整次啟動不變，進頁取一次就好。
     */
    val advancedOffered: Boolean = proAccess.sellsLiveAdvanced

    /**
     * 這次啟動在收費的功能（[ProAccess.gates]）。權益表的 Pro 列只畫裡面有的：早期用戶只剩關浮水印，
     * `live_watermark_paid` 關掉時浮水印那一列也不畫。跟 [advancedOffered] 一樣進頁取一次。
     */
    val offeredFeatures: Set<ProFeature> = proAccess.gates.gated

    /**
     * 早期用戶一律看首發價商品（[ProProducts.LAUNCH]）的價格、買的也是它，不劃線、不倒數：
     * 他們的進階功能本來就免費，只剩關浮水印可買，沒有「限時特價」可催。
     * 新用戶照舊走 `pro_launch_price_until` 的首發期。
     */
    private val alwaysLaunchPrice: Boolean = !advancedOffered

    /** 從試用結束的總結頁進來（docs/28 §9.2）：權益表上面多一段說明，已經擺好的設定還在。 */
    val fromTrialEnd: Boolean = source == PaywallSource.LIVE_TRIAL_END

    private val billing = BillingManager.getInstance()

    private val _state = MutableStateFlow(PaywallUiState())
    val state: StateFlow<PaywallUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<PaywallMessage>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val messages: SharedFlow<PaywallMessage> = _messages.asSharedFlow()

    /** 購買成功後由畫面延遲一小段時間再退回觸發位置（01 §4.10）。 */
    private val _purchased = MutableStateFlow(false)
    val purchased: StateFlow<Boolean> = _purchased.asStateFlow()

    /** 首發期截止時刻（epoch ms）；0 表示不在首發期。 */
    private val launchUntilMillis: Long =
        remoteConfig.long(RemoteConfigKeys.PRO_LAUNCH_PRICE_UNTIL, 0L) * MILLIS_PER_SECOND

    init {
        // CoreKit.init 已經初始化過，這裡再叫一次是為了頁面直接被外部喚起的情況（init 內部有防重入）
        billing.init(context)
        billing.addListener(this)
        refresh()
        // pending 訂單可能在頁面外付清或被取消，進頁重查一次；結果經 listener 回來（19 D2）
        billing.refreshPurchases()
        startCountdown()
    }

    override fun onCleared() {
        billing.removeListener(this)
        super.onCleared()
    }

    // ---- BillingManager.Listener ----

    override fun onProductDetailsReady() {
        refresh()
    }

    override fun onProUnlocked() {
        proAccess.refresh()
        refresh()
        // 還原或背景校正解鎖時 corekit 也會走到這裡（它會先於還原結果回呼）：
        // 還原中就讓還原結果那條提示自己說，不要先跳一句「購買成功」
        if (!restoring) _messages.tryEmit(PaywallMessage.PURCHASE_SUCCESS)
        _purchased.value = true
    }

    override fun onPurchaseFailed(userCanceled: Boolean) {
        _messages.tryEmit(purchaseFailureMessage(userCanceled, responseCode = -1))
    }

    // corekit 實際呼叫的是這個帶回應碼的版本（default 才會轉回上面那個）
    override fun onPurchaseFailed(userCanceled: Boolean, responseCode: Int) {
        _messages.tryEmit(purchaseFailureMessage(userCanceled, responseCode))
    }

    override fun onAvailabilityChanged(availability: BillingAvailability) {
        refresh()
    }

    override fun onPurchasePending() {
        refresh()
        _messages.tryEmit(PaywallMessage.PURCHASE_PENDING)
    }

    override fun onPendingPurchaseChanged(pending: Boolean) {
        // 背景重查的結果：付清時 isPro 也會跟著變，一起重讀；提示只在購買流程當下給，這裡不發
        proAccess.refresh()
        refresh()
    }

    // ---- 埋點（corekit README §3.5，事件名與其他 app 對齊） ----

    /** 進頁一次。畫面用 rememberSaveable 旗標防轉屏重報。 */
    fun logShow() = analytics.log(AnalyticsEvents.PAYWALL_SHOW, source)

    /** 未購買就離開才算關閉。 */
    fun logClose() {
        if (!_state.value.isPro) analytics.log(AnalyticsEvents.PAYWALL_CLOSE)
    }

    // ---- 動作 ----

    /**
     * 發起購買。[activity] 由畫面沿 ContextWrapper 鏈找出來，拿不到就當 billing 不可用。
     *
     * 點擊瞬間再校驗一次首發期：剛好過期就改買原價商品並把 UI 一起換掉，
     * 不會讓使用者以為在買首發價卻扣了原價（Play 的購買頁還會再顯示一次實際金額）。
     */
    fun onBuyClick(activity: Activity?) {
        // 按鈕在 pending 時已停用；TV 遙控器或連點仍可能打進來，這裡再擋一次
        if (_state.value.purchasePending) {
            _messages.tryEmit(PaywallMessage.PURCHASE_PENDING)
            return
        }
        // 買不了時按鈕也是停用的，同樣防 TV 遙控器與連點
        if (_state.value.billingUnavailable) {
            _messages.tryEmit(PaywallMessage.BILLING_UNAVAILABLE)
            return
        }
        val active = isLaunchWindowActive()
        val productId = productIdFor(active)
        if (active != _state.value.launchPriceActive) refresh()
        analytics.log(AnalyticsEvents.PAYWALL_BUY_CLICK, productId)
        if (activity == null || !billing.launchPurchase(activity, productId)) {
            _messages.tryEmit(PaywallMessage.PRICE_NOT_READY)
        }
    }

    /** 還原進行中；[onProUnlocked] 看它決定要不要提示「購買成功」。只在主執行緒讀寫。 */
    private var restoring = false

    /**
     * 還原購買。已是 Pro 時 restore 也會回 RESTORED，只提示不重複跳轉。
     *
     * 結果分四種（19 D3），`restore_result` 事件由 corekit 報，這裡不重複。
     */
    fun onRestoreClick() {
        analytics.log(AnalyticsEvents.PAYWALL_RESTORE_CLICK)
        restoring = true
        billing.restore { result ->
            restoring = false
            if (result.status == RestoreResult.Status.RESTORED || result.status == RestoreResult.Status.PENDING) {
                proAccess.refresh()
                refresh()
            }
            _messages.tryEmit(restoreMessageFor(result.status))
        }
    }

    // ---- 內部 ----

    /** 每秒更新倒數；歸零時自動切回原價卡。早期用戶沒有倒數。 */
    private fun startCountdown() {
        if (alwaysLaunchPrice || launchUntilMillis <= 0L) return
        viewModelScope.launch {
            while (isLaunchWindowActive()) {
                delay(TICK_MS)
                refresh()
            }
            // 跳出迴圈代表剛過期，再刷一次讓 UI 落在原價卡
            refresh()
        }
    }

    /** 首發期（限時、要倒數）；早期用戶恆為 false，他們的首發價不是限時的。 */
    private fun isLaunchWindowActive(): Boolean =
        !alwaysLaunchPrice && launchUntilMillis > 0L && launchUntilMillis > System.currentTimeMillis()

    private fun productIdFor(launchActive: Boolean): String = if (launchActive || alwaysLaunchPrice) {
        ProProducts.LAUNCH
    } else {
        ProProducts.ORIGINAL
    }

    /**
     * 重讀價格、折扣與剩餘時間。
     *
     * 價格未就緒（商品詳情還沒回來）時走 corekit 的佔位價，頁面不會空白也不會崩（corekit README §3.2）。
     * 確定買不了（billing 不可用、商品都查不到、debug 模擬不可用）時 [PaywallUiState.billingUnavailable] 為 true，
     * 畫面改顯示說明、不顯示佔位價（docs/38 A4）。
     */
    private fun refresh() {
        val config = CoreKit.getConfig()
        val active = isLaunchWindowActive()
        val originalPrice = billing.getFormattedPrice(ProProducts.ORIGINAL)
            ?: config.fallbackPriceOriginal
        val launchPrice = billing.getFormattedPrice(ProProducts.LAUNCH)
            ?: config.fallbackPriceSale
        // 權益一律經 ProAccess（背後是 CorekitProState：Billing 買過，或付費下載期裝進來）
        proAccess.refresh()
        _state.update {
            it.copy(
                isPro = proAccess.isPro.value,
                launchPriceActive = active,
                fixedLaunchPrice = alwaysLaunchPrice,
                productId = productIdFor(active),
                price = if (active || alwaysLaunchPrice) launchPrice else originalPrice,
                originalPrice = originalPrice,
                discountPercent = billing.discountPercent,
                remainingMillis = (launchUntilMillis - System.currentTimeMillis()).coerceAtLeast(0L),
                purchasePending = billing.hasPendingPurchase(),
                billingUnavailable = billing.availability == BillingAvailability.UNAVAILABLE,
            )
        }
    }

    companion object {
        /** 沒帶來源時的埋點值（corekit README §3.5）。 */
        const val SOURCE_UNKNOWN: String = "unknown"

        private const val MILLIS_PER_SECOND = 1_000L
        private const val TICK_MS = 1_000L
    }
}
