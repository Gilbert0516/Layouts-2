package com.dylan.remotepad.core.session

/**
 * 只定一次的值：第一次 [latch] 的值就是答案，之後再 latch 都不改（回傳的是已定的值）。
 * 還沒定之前 [value] 是 [undecided]。拆成類別是為了單元測試能各開一個，不碰全域的 [LivePricing.current]。
 */
class LaunchLatch<T : Any>(private val undecided: T) {
    private val lock = Any()

    @Volatile
    private var decided: T? = null

    val value: T get() = decided ?: undecided

    val isDecided: Boolean get() = decided != null

    fun latch(value: T): T = synchronized(lock) {
        decided ?: value.also { decided = it }
    }
}

/**
 * 這一次啟動的直播收費狀態（docs/28 §9.7）：進階四項收不收、關浮水印收不收，兩件事各自獨立。
 *
 * - [advancedPaid]：Remote Config `live_paid_since` 有設、而且這支手機第一次安裝不早於它
 *   （[LivePricingRules.advancedPaid]）。在那之前裝的人是早期用戶，進階四項一直免費。
 * - [watermarkPaid]：Remote Config `live_watermark_paid`，跟時間戳無關；關著時人人都能自己關浮水印。
 * - [earlyAccess]：時間戳有設、而且這支手機確定在它之前就裝了（[LivePricingRules.earlyAccess]）。
 *   只給 UI 換說法用（FAQ 那題「這支手機是收費前裝的」），收費判斷不看它。
 *
 * 整次啟動只認第一次 [latch] 的值（理由同下），後台改了下次冷啟動才生效：
 * - 由 `RemotePadApplication` 在 `CoreKit.init` 之後讀一次並 [latch]。Remote Config 在 init 裡
 *   會 fetchAndActivate，新值可能在使用中途生效；收費這件事不能在使用者眼前翻面
 *   （設定頁剛畫完 Pro 入口就消失、直播到一半浮水印冒出來）。
 * - 還沒 latch 前一律當 [NothingPaid]：Hilt 在 `Application.super.onCreate()` 就會建出 [ProGates.Current]
 *   的使用者，那時 Remote Config 還沒起來，寧可什麼都不賣也不要閃一下付費牆入口。
 */
data class LivePricing(
    /** 同播、直式、疊層、精彩回放這四項（[ProFeature.LiveAdvanced]）這次啟動收不收費。 */
    val advancedPaid: Boolean,
    /** 關浮水印（[ProFeature.LiveWatermark]）這次啟動收不收費。 */
    val watermarkPaid: Boolean,
    /**
     * 早期用戶而且有憑有據：`live_paid_since` 有設、安裝時間問得到又早於它。
     *
     * 跟「[advancedPaid] 為 false」不是同一件事：時間戳沒設、或問不到安裝時間時進階也不收，
     * 但那時不能對使用者說「你是收費前裝的」。
     */
    val earlyAccess: Boolean = false,
) {
    /** 兩者任一在收，就有東西在賣。 */
    val sellsAnything: Boolean get() = advancedPaid || watermarkPaid

    companion object {
        /** 什麼都不收：latch 之前的值，也是兩個開關都關著時的狀態。 */
        val NothingPaid: LivePricing = LivePricing(advancedPaid = false, watermarkPaid = false)

        private val launch = LaunchLatch(NothingPaid)

        /** 這次啟動的收費狀態；latch 之前是 [NothingPaid]。 */
        val current: LivePricing get() = launch.value

        /** 一次啟動只有第一次有效；回傳這次啟動最後採用的值。 */
        fun latch(pricing: LivePricing): LivePricing = launch.latch(pricing)

        /**
         * 從三個原始值算出收費狀態。
         *
         * @param firstInstallMillis `PackageManager.firstInstallTime`（毫秒）；問不到傳 0
         * @param paidSinceSeconds Remote Config `live_paid_since`（epoch 秒）；0 表示沒設
         * @param watermarkPaid Remote Config `live_watermark_paid`
         */
        fun resolve(firstInstallMillis: Long, paidSinceSeconds: Long, watermarkPaid: Boolean): LivePricing =
            LivePricing(
                advancedPaid = LivePricingRules.advancedPaid(firstInstallMillis, paidSinceSeconds),
                watermarkPaid = watermarkPaid,
                earlyAccess = LivePricingRules.earlyAccess(firstInstallMillis, paidSinceSeconds),
            )
    }
}

/**
 * 直播進階功能「新舊用戶」的純規則（docs/28 §9.7）。仿 [PaidEditionRules]：
 * `paidSinceSeconds` 是 Remote Config 的秒，安裝時間是 Android 的毫秒。
 */
object LivePricingRules {

    /**
     * 第一次安裝不早於 `live_paid_since` 的人，進階四項才收費；其餘的人（含時間戳沒設）全部免費。
     *
     * - `paidSinceSeconds` 為 0（沒設）或負數：誰都不收。
     * - 取不到安裝時間（0）：當成早期用戶，不收。寧可少收一個人，也不要把早就在用的人改成收費。
     * - 比的是安裝時間而不是「現在」，所以使用者改時鐘不影響；只有解除安裝重裝會重置安裝時間，
     *   重裝之後就照新安裝算（同 [PaidEditionRules.isLegacyPaid] 的取捨）。
     * - 剛好等於時間戳的那一秒算新用戶（收費）。
     */
    fun advancedPaid(firstInstallMillis: Long, paidSinceSeconds: Long): Boolean =
        paidSinceSeconds > 0 && firstInstallMillis > 0 && firstInstallMillis / MILLIS_PER_SECOND >= paidSinceSeconds

    /**
     * 時間戳有設、而且確定在它之前就裝了：FAQ 才能對這個人說「這支手機是收費前裝的，進階功能不用買」。
     *
     * - `paidSinceSeconds` 沒設（0 或負數）：沒有「收費前」可言，false。
     * - 取不到安裝時間（0）：[advancedPaid] 照樣當早期用戶放行，但這裡回 false，不對使用者講一個查不到的事。
     * - 剛好等於時間戳的那一秒算新用戶，跟 [advancedPaid] 互補。
     */
    fun earlyAccess(firstInstallMillis: Long, paidSinceSeconds: Long): Boolean =
        paidSinceSeconds > 0 && firstInstallMillis > 0 && firstInstallMillis / MILLIS_PER_SECOND < paidSinceSeconds

    private const val MILLIS_PER_SECOND = 1000L
}
