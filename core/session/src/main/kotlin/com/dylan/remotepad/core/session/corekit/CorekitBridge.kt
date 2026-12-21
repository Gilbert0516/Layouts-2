package com.dylan.remotepad.core.session.corekit

import android.content.Context
import com.common.corekit.billing.BillingAvailability
import com.common.corekit.billing.BillingManager
import com.common.corekit.billing.ProManager
import com.common.corekit.config.RemoteConfigHelper
import com.common.corekit.report.ReportManager
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.core.session.FreeTierCap
import com.dylan.remotepad.core.session.LivePricing
import com.dylan.remotepad.core.session.LivePricingRules
import com.dylan.remotepad.core.session.PaidEditionRules
import com.dylan.remotepad.core.session.ProStateProvider

/**
 * Pro 狀態的唯一來源（04 §2.2 規則 4、17 D9）：**Billing 買過，或安裝時間早於付費期截止時刻**。
 *
 * 前者問 corekit 的 ProManager（含 Billing 校正後的真實購買狀態）；後者是
 * [PaidEditionRules.isLegacyPaid]——付費下載期（含 0 元特價）裝進來的人，日後轉免費加內購
 * 也不收回。這是整個付費判定唯一的分支點：UI 的 `CachedProAccess`、畫質硬約束
 * [StreamPolicy][com.dylan.remotepad.core.session.StreamPolicy]、外接顯示、TV 攔截都經本類拿值。
 *
 * **付款不可用就放行**（docs/38 §2，2026-12-08 使用者拍板）：Play 回 BILLING_UNAVAILABLE／FEATURE_NOT_SUPPORTED，
 * 或連上了但兩個商品一個都查不到（俄羅斯等 Play 不提供付款的地區，1.1.0 那裡 94% 的活躍都是這樣），
 * 這台裝置根本買不了，直播進階功能與關浮水印一律當成已擁有。判定來自 [BillingManager.getAvailability]，
 * 只有確定買不了才算，網路抖動是 UNKNOWN 不放行；debug 模擬 billing 不可用也走這條，才測得到。
 *
 * debug 模擬身份切成 FREE 時壓過安裝時間判定，否則付費期測不到免費路徑。
 *
 * `CoreKit.init` 之前被讀到（Hilt 在 Application 注入階段就可能建出依賴方）不能崩：
 * corekit 那兩個呼叫會丟 `CoreKit.init must be called first`，一律當「沒買、真實身份」；
 * Remote Config 在 Firebase 還沒起來時回程式碼預設值，安裝時間那條照樣算得出來，
 * 所以付費期的首頁第一幀就已經是 Pro，不會閃 PRO 徽章。
 */
class CorekitProState(
    private val context: Context,
    private val remoteConfig: AppRemoteConfig,
    private val firstInstallMillis: Long,
    /** 這台裝置確定買不了（測試可換掉）；預設問 corekit 的 [BillingManager]。 */
    private val billingUnavailable: () -> Boolean = { billingUnavailableNow() },
) : ProStateProvider {
    override val isPro: Boolean
        get() {
            val identity = runCatching { ProManager.getDebugIdentity(context) }.getOrDefault(ProManager.IDENTITY_REAL)
            if (identity == ProManager.IDENTITY_FREE) return false
            // 買不了就放行（含 debug 模擬 billing 不可用）
            if (runCatching { billingUnavailable() }.getOrDefault(false)) return true
            if (runCatching { ProManager.isPro(context) }.getOrDefault(false)) return true
            return PaidEditionRules.isLegacyPaid(firstInstallMillis, paidEditionUntil(remoteConfig))
        }

    companion object {
        /** `CoreKit.init` 之前 getInstance 也拿得到單例，availability 是 UNKNOWN，不會提早放行。 */
        fun billingUnavailableNow(): Boolean =
            BillingManager.getInstance().availability == BillingAvailability.UNAVAILABLE
    }
}

/** 版本身分（17 D9）：現在早於付費期截止時刻就是 [AppEdition.PAID]，每次讀都重新算。 */
class CorekitEditionProvider(private val remoteConfig: AppRemoteConfig) : EditionProvider {
    override val edition: AppEdition
        get() = PaidEditionRules.editionAt(System.currentTimeMillis(), paidEditionUntil(remoteConfig))
}

/** `paid_edition_until`（epoch 秒）；讀不到一律回程式碼預設值，與 defaults xml 同值（17 §7.1）。 */
fun paidEditionUntil(remoteConfig: AppRemoteConfig): Long = runCatching {
    remoteConfig.long(RemoteConfigKeys.PAID_EDITION_UNTIL, RemoteConfigKeys.PAID_EDITION_UNTIL_DEFAULT)
}.getOrDefault(RemoteConfigKeys.PAID_EDITION_UNTIL_DEFAULT)

/**
 * 這次啟動的直播收費狀態（docs/28 §9.7）：`live_paid_since` 對安裝時間、`live_watermark_paid` 原樣。
 * 讀不到一律回程式碼預設值（與 defaults xml 同值）。只算不 latch，latch 由 `RemotePadApplication` 做。
 *
 * @param firstInstallMillis [firstInstallMillis] 的結果；0 當成早期用戶（[LivePricingRules.advancedPaid]）
 */
fun livePricing(remoteConfig: AppRemoteConfig, firstInstallMillis: Long): LivePricing {
    val paidSince = runCatching {
        remoteConfig.long(RemoteConfigKeys.LIVE_PAID_SINCE, RemoteConfigKeys.LIVE_PAID_SINCE_DEFAULT)
    }.getOrDefault(RemoteConfigKeys.LIVE_PAID_SINCE_DEFAULT)
    val watermarkPaid = runCatching {
        remoteConfig.boolean(RemoteConfigKeys.LIVE_WATERMARK_PAID, RemoteConfigKeys.LIVE_WATERMARK_PAID_DEFAULT)
    }.getOrDefault(RemoteConfigKeys.LIVE_WATERMARK_PAID_DEFAULT)
    return LivePricing.resolve(firstInstallMillis, paidSince, watermarkPaid)
}

/**
 * 這個 app 在這支手機上第一次安裝的時刻（毫秒）；問不到回 0，[PaidEditionRules.isLegacyPaid] 對 0 恆 false，
 * [LivePricingRules.advancedPaid] 對 0 也恆 false（當成早期用戶）。
 *
 * 跨版本更新不變、解除安裝重裝才重置，正是 17 D9 要的「買進來的人」訊號。
 */
fun firstInstallMillis(context: Context): Long = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
}.getOrDefault(0L)

/** Remote Config 讀取集中在 corekit 的 RemoteConfigHelper（04 §2.2 規則 5）。 */
class CorekitRemoteConfig : AppRemoteConfig {
    override fun string(key: String, default: String): String = RemoteConfigHelper.getString(key, default)
    override fun long(key: String, default: Long): Long = RemoteConfigHelper.getLong(key, default)
    override fun boolean(key: String, default: Boolean): Boolean = RemoteConfigHelper.getBoolean(key, default)

    /** 免費層畫質上限（02 §9）。 */
    fun freeTierCap(): FreeTierCap =
        FreeTierCap.parse(string(RemoteConfigKeys.FREE_STREAM_MAX_PROFILE, RemoteConfigKeys.FREE_STREAM_MAX_PROFILE_DEFAULT))
}

/** 統計事件走 corekit 的 ReportManager；關閉統計由 ReportManager.setEnabled 控制（04 §5.4）。 */
class CorekitAnalytics : AppAnalytics {
    override fun log(event: String, value: String?) {
        if (value == null) ReportManager.reportEvent(event) else ReportManager.reportEvent(event, value)
    }
}
