package com.dylan.remotepad

import com.dylan.remotepad.core.session.NativeTrustStore
import android.app.Application
import com.common.corekit.CoreKit
import com.common.corekit.CoreKitConfig
import com.common.corekit.billing.BillingAvailability
import com.common.corekit.billing.BillingManager
import com.common.corekit.report.ReportManager
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.prefs.PrivacyPreferences
import com.dylan.remotepad.core.data.prefs.ProCachePreferences
import com.dylan.remotepad.core.live.engine.DefaultLiveEntitlements
import com.dylan.remotepad.core.net.route.LocalLanBypassCoordinator
import com.dylan.remotepad.core.session.LivePricing
import com.dylan.remotepad.core.session.corekit.firstInstallMillis
import com.dylan.remotepad.core.session.corekit.livePricing
import com.dylan.remotepad.paywall.PaywallRouter
import com.dylan.remotepad.promo.CrossPromo
import com.dylan.remotepad.pro.ProAccess
import com.dylan.remotepad.pro.ProProducts
import com.dylan.remotepad.widget.HostWidgetSync
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application 入口：初始化 corekit（04 §4.5）。
 *
 * - 商品定義集中在 [ProProducts]（docs/28 §9.7）：定價與首發價兩個一次性商品；客戶端不寫死價格，只放佔位。
 * - 首發價倒數不用 corekit 的每用戶折扣窗口，改走 Remote Config `pro_launch_price_until`（04 §1.3）。
 * - 直播收費狀態（`live_paid_since` 對安裝時間、`live_watermark_paid`）在 `CoreKit.init` 之後讀一次並鎖住整次啟動（[LivePricing]）。
 * - Pro 狀態變化鏡像到 core-data，離線啟動時 core-session 也能讀到（04 §5.4）。
 * - 設定頁關閉統計後 ReportManager 不送事件（04 §5.4）。
 */
@HiltAndroidApp
class RemotePadApplication : Application() {

    @Inject
    lateinit var proCache: ProCachePreferences

    @Inject
    lateinit var privacy: PrivacyPreferences

    @Inject
    lateinit var proAccess: ProAccess

    @Inject
    lateinit var hostWidgetSync: HostWidgetSync

    /** 熄屏與背景直播（docs/28 L9）。遠端開關預設關：關著時每次回前景只讀一次遠端值，不碰直播引擎。 */
    @Inject
    lateinit var liveBackground: com.dylan.remotepad.live.LiveBackgroundCoordinator

    @Inject
    lateinit var remoteConfig: AppRemoteConfig

    @Inject
    lateinit var analytics: AppAnalytics

    /** 直播權益（docs/28 §9.7）。用 Lazy：什麼都沒賣時整次啟動都不建它；有在賣也等用到（開直播頁、Pro 狀態變化）才建。 */
    @Inject
    lateinit var liveEntitlements: dagger.Lazy<DefaultLiveEntitlements>

    /** debug 的本地區網直連開關（跳過 VPN）。release 包不啟動，原生基底路由維持 null。 */
    @Inject
    lateinit var localLanBypass: LocalLanBypassCoordinator

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // 原生 curl 的 CA 來源，要在任何 PSN 呼叫之前設好（見 NativeTrustStore）
        NativeTrustStore.install(this)
        CoreKit.init(
            this,
            CoreKitConfig.Builder()
                // 付費下載期 Billing 照開（17 D9）：權益來自安裝時間，查不到購買無所謂；
                // 轉免費加內購那天只改 Remote Config 與 defaults 的 paid_edition_until，程式碼不動
                .billingEnabled(true)
                // 沒開賣時連上 Play 就查商品只會白報 product_unfetched（一個月 3 萬次，27 D1），
                // 所以預設不預查。購買時商品詳情不在會補查、還原只查購買紀錄，都不受影響；
                // 直播有東西在賣時下面 latch 之後再把預查撥回來（這裡還讀不到 Remote Config）
                .prefetchProductDetails(false)
                .debuggable(BuildConfig.DEBUG)
                .proProducts(ProProducts.ORIGINAL, ProProducts.LAUNCH)
                // 舊商品的購買紀錄照樣算 Pro，換商品不能讓買過舊商品、兌換過舊商品促銷碼的人掉權益
                .retiredProProducts(*ProProducts.RETIRED)
                .fallbackPrices(
                    ProProducts.FALLBACK_PRICE_ORIGINAL,
                    ProProducts.FALLBACK_PRICE_LAUNCH,
                    ProProducts.FALLBACK_DISCOUNT_PERCENT,
                )
                .softPaywall(REMOTE_KEY_SOFT_PAYWALL)
                .paywallLauncher { context, source -> PaywallRouter.launch(context, source) }
                // Pro 狀態一變（購買、還原、退款收回、debug 身份切換）就同時更新離線快取與
                // UI 端的鏡像，畫質頁被擋下的選擇才會在購買後自動套上去（01 §4.10）
                .proStateListener { pro ->
                    proAccess.refresh()
                    // 直播權益沒有購買事件流：有東西在賣時把變化轉過去，買完或退款後浮水印與 PRO 標籤才會馬上跟著變。
                    // init 裡第一次回調時還沒 latch（current 是 NothingPaid），不會在這裡提早把它建出來
                    if (LivePricing.current.sellsAnything) liveEntitlements.get().refresh()
                    appScope.launch { proCache.setProCached(pro) }
                }
                .build(),
        )
        // 付款不可用就放行（docs/38 §2）：可用性是連上 Play、查完商品才知道的，比 proStateListener 晚；
        // 一變成 UNAVAILABLE 就把 Pro 鏡像與直播權益刷一次，浮水印與 PRO 標籤才會馬上消失
        BillingManager.getInstance().addListener(object : BillingManager.Listener {
            override fun onProductDetailsReady() = Unit
            override fun onProUnlocked() = Unit
            override fun onPurchaseFailed(userCanceled: Boolean) = Unit
            override fun onAvailabilityChanged(availability: BillingAvailability) {
                proAccess.refresh()
                if (LivePricing.current.sellsAnything) liveEntitlements.get().refresh()
            }
        })
        // 直播收費狀態，整次啟動只讀這一次（docs/28 §9.7）：init 已經載入上次啟用的 Remote Config，
        // 這次 fetch 回來的新值下次冷啟動才生效，不會在使用中途冒出或收起付費牆。
        // earlyAccess（收費前就裝的早期用戶）在 resolve 裡一起算好、跟著鎖住，FAQ 那一題讀的就是這個值
        val pricing = LivePricing.latch(livePricing(remoteConfig, firstInstallMillis(this)))
        if (pricing.sellsAnything) {
            // 有東西在賣才恢復商品預查（live_watermark_paid 預設開，等於預設就會預查）：
            // 還沒連上 Play 時只是打開旗標，連上後一起查商品詳情與已購
            BillingManager.getInstance().refreshPurchases()
        }
        appScope.launch {
            privacy.analyticsEnabled.collect { enabled -> ReportManager.setEnabled(enabled) }
        }
        // 導流問卷（21 §2）：狀態走 app 自己的 SharedPreferences（同步讀，首幀就能決定要不要畫），
        // 遠端開關與埋點走既有的 AppRemoteConfig／AppAnalytics，CrossPromo 本身不綁任何 SDK
        CrossPromo.hooks = CrossPromoHooks(this, remoteConfig, analytics)
        // 桌面小工具跟著主機改名、刪除更新（01 §4.6）；桌面上沒放小工具時只是一個資料庫觀察
        hostWidgetSync.start(appScope)
        // 背景直播的協調器：要在第一個 Activity 起來之前註冊，才數得到「app 可不可見」
        liveBackground.start()
        // debug 的本地區網直連（跳過 VPN）：第一個探索／串流之前就要把原生 UDP 基底路由設好；
        // release 包沒有這個入口，也不該多一個常駐的網路回呼
        if (BuildConfig.DEBUG) localLanBypass.start(appScope)
    }

    private class CrossPromoHooks(
        app: Application,
        private val remoteConfig: AppRemoteConfig,
        private val analytics: AppAnalytics,
    ) : CrossPromo.Hooks {
        private val prefs = app.getSharedPreferences(CROSS_PROMO_PREFS, MODE_PRIVATE)
        override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
        override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
        override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
        override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
        // corekit 的 RemoteConfigHelper 已按 value.source 判斷 STATIC：線上沒配置就回 default，
        // 不會把「沒配置」當成「配置為關閉」
        override fun remoteBoolean(key: String, default: Boolean) = remoteConfig.boolean(key, default)
        override fun remoteString(key: String, default: String) = remoteConfig.string(key, default)
        override fun remoteInt(key: String, default: Int) = remoteConfig.long(key, default.toLong()).toInt()
        override fun report(event: String, value: String) = analytics.log(event, value)
    }

    companion object {
        private const val CROSS_PROMO_PREFS = "cross_promo"
        private const val REMOTE_KEY_SOFT_PAYWALL = "app_pro_soft_paywall"
    }
}
