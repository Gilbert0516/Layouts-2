package com.dylan.remotepad.core.session

/**
 * 曾經或現在掛在 Pro 後面的功能代號（17 D10）。
 *
 * 2026-10-14 定案：既有的 Pro 功能全部改成免費，任何人都不再撞付費牆；內購、付費牆畫面與
 * 「付費下載期裝進來的人永久解鎖」（[PaidEditionRules.isLegacyPaid]）都保留，留給日後新的
 * 付費功能用。因此「買了沒有」（[ProStateProvider.isPro]）和「這個功能收不收費」
 * （[ProGates.requiresPro]）從這裡起是兩件事：前者是購買狀態，後者是功能目錄；
 * 一個功能要擋人，必須同時「收費」且「沒買」（[ProGates.unlocked]）。
 *
 * @param source 這個功能撞付費牆時報的來源代號（[PaywallSource]）；幾個串流中的開關共用 `quality`。
 */
enum class ProFeature(val source: String) {
    /** 畫質 Pro 檔位：超過免費上限的解析度／幀率、HEVC 與 HDR、手調位元率、指定解碼器。 */
    QUALITY(PaywallSource.QUALITY),

    /** FSR 放大（01 §4.3）。 */
    FSR(PaywallSource.QUALITY),

    /** 串流中的效能疊層（01 §4.3）。 */
    PERFORMANCE_OVERLAY(PaywallSource.QUALITY),

    /** 離開 app 時縮成小窗（01 §4.3）；沒有付費牆，未解鎖只是不生效。 */
    PIP(PaywallSource.QUALITY),

    /** 外網連線（01 §3）。 */
    REMOTE(PaywallSource.REMOTE),

    /** Android TV 串流（01 §3）。 */
    TV_STREAM(PaywallSource.TV),

    /** 串流中接管外接顯示（13 §4.4）。 */
    EXTERNAL_DISPLAY(PaywallSource.EXTERNAL_DISPLAY),

    // ---- 直播助手（docs/28 §9.2、§9.7）。登記在這裡不等於收費，收不收費看 [ProGates.Current] ----
    // 畫質（720p30 到 1080p60、手調碼率、1080p 錄影）2026-11-16 起不收費，不在這裡登記

    /** 同播第二個平台、雙格式（一橫一直各推一個）。 */
    LIVE_SIMULCAST(PaywallSource.LIVE_SIMULCAST),

    /** 直式版面（9:16）。 */
    LIVE_VERTICAL(PaywallSource.LIVE_VERTICAL),

    /** 鏡頭小窗、圖片與文字圖層、聊天室疊加、alert，以及需要它們的版面。 */
    LIVE_OVERLAYS(PaywallSource.LIVE_OVERLAYS),

    /** 精彩回放（最近 30 秒存成片段）。 */
    LIVE_REPLAY(PaywallSource.LIVE_REPLAY),

    /** 關掉直播畫面角落的浮水印。 */
    LIVE_NO_WATERMARK(PaywallSource.LIVE_WATERMARK),
    ;

    companion object {
        /**
         * 付費牆來源代號對回功能。`quality` 有多個功能共用，回 [QUALITY]；
         * `settings`／`home_remote` 這種入口型來源不對應任何功能，回 null。
         */
        fun fromSource(source: String): ProFeature? = when (source) {
            PaywallSource.QUALITY -> QUALITY
            PaywallSource.REMOTE -> REMOTE
            PaywallSource.TV -> TV_STREAM
            PaywallSource.EXTERNAL_DISPLAY -> EXTERNAL_DISPLAY
            PaywallSource.LIVE_SIMULCAST -> LIVE_SIMULCAST
            PaywallSource.LIVE_VERTICAL -> LIVE_VERTICAL
            PaywallSource.LIVE_OVERLAYS -> LIVE_OVERLAYS
            PaywallSource.LIVE_REPLAY -> LIVE_REPLAY
            PaywallSource.LIVE_WATERMARK -> LIVE_NO_WATERMARK
            else -> null
        }

        /**
         * 直播的進階四項（docs/28 §9.2）：只對 `live_paid_since` 之後才裝的人收費（[LivePricing.advancedPaid]），
         * 試用額度也只蓋這四項。
         */
        val LiveAdvanced: Set<ProFeature> = setOf(
            LIVE_SIMULCAST,
            LIVE_VERTICAL,
            LIVE_OVERLAYS,
            LIVE_REPLAY,
        )

        /**
         * 關浮水印（docs/28 §9.2）：收不收費只看 `live_watermark_paid`（[LivePricing.watermarkPaid]），
         * 跟安裝時間無關；試用場也不放行，浮水印照樣強制。
         */
        val LiveWatermark: Set<ProFeature> = setOf(LIVE_NO_WATERMARK)
    }
}

/**
 * 功能目錄：哪些功能現在還鎖在 Pro 後面。
 *
 * 單一真源是 [Current]。硬約束（`StreamPolicy`、`ExternalDisplayPolicy`）、app 層的
 * `ProAccess.gate`、各頁的 PRO 標籤全部問這裡，不再各自拿 `isPro` 當答案。
 * 「哪些功能可收費」只在 [catalog] 定義一次；「現在收不收」看這次啟動的 [LivePricing.current]（docs/28 §9.7）。
 * 測試可以傳 [All] 驗證擋人的路徑。
 *
 * [gated] 每次讀都重新問來源：[Current] 是 Hilt 的單例，在 [LivePricing] latch 之前就被建出來，
 * 若在建構時把集合定死，整次啟動都會停在「不賣」。
 */
class ProGates private constructor(private val source: () -> Set<ProFeature>) {

    /** @param gated 目前收費的功能（固定集合，給測試與 [All]／[None]）。 */
    constructor(gated: Set<ProFeature>) : this({ gated })

    /** 目前收費的功能。 */
    val gated: Set<ProFeature> get() = source()

    /** 這個功能現在收不收費。 */
    fun requiresPro(feature: ProFeature): Boolean = feature in gated

    /** 這個功能能不能用：不收費，或已經買了。 */
    fun unlocked(feature: ProFeature, proState: ProStateProvider): Boolean =
        !requiresPro(feature) || proState.isPro

    /** 要不要擋：收費而且沒買。[unlocked] 的反面，給 UI 掛 PRO 標籤與開付費牆用。 */
    fun locked(feature: ProFeature, proState: ProStateProvider): Boolean = !unlocked(feature, proState)

    /**
     * 現在有沒有任何東西在賣。
     *
     * false 時設定頁的 Pro 入口、FAQ 的購買區都不該渲染：付費牆列的權益全是免費的，
     * 讓人花錢買一個什麼都不多的 Pro 是欺騙。`live_watermark_paid` 預設開，所以正常情況下是 true。
     */
    val sellsAnything: Boolean get() = gated.isNotEmpty()

    /**
     * 直播的進階四項（[ProFeature.LiveAdvanced]）現在收不收費。
     *
     * 給 UI 換說法用：false 時這個人是早期用戶（或時間戳沒設），進階功能本來就免費，
     * 付費牆只該講「關閉浮水印」那一項，也沒有試用可講。
     */
    val sellsLiveAdvanced: Boolean get() = gated.any { it in ProFeature.LiveAdvanced }

    companion object {
        /**
         * 功能目錄的唯一定義（17 D10、docs/28 §9.2）。
         *
         * 既有的七個功能永遠不在裡面（docs/28 §9.1「既有功能不回收」）；直播的進階四項只在 [advancedPaid]、
         * 關浮水印只在 [watermarkPaid] 為 true 時收費，兩者互不相干。以後加訂閱或新的層，也是在這裡登記。
         */
        fun catalog(advancedPaid: Boolean, watermarkPaid: Boolean): ProGates = when {
            advancedPaid && watermarkPaid -> AdvancedAndWatermarkGates
            advancedPaid -> AdvancedGates
            watermarkPaid -> WatermarkGates
            else -> None
        }

        /** [catalog] 的 [LivePricing] 版。 */
        fun catalog(pricing: LivePricing): ProGates = catalog(pricing.advancedPaid, pricing.watermarkPaid)

        /** 現在的目錄：[catalog] 套上這次啟動的 [LivePricing.current]。latch 之前等於 [None]。 */
        val Current: ProGates = ProGates { catalog(LivePricing.current).gated }

        /** 全部收費：給測試驗證擋人的路徑，與 2026-10-14 之前的行為相同。 */
        val All: ProGates = ProGates(ProFeature.entries.toSet())

        /** 全部免費。 */
        val None: ProGates = ProGates(emptySet())

        // 四種組合各一個固定實例：[Current] 每次讀都會走 [catalog]，不要每次都配一個新集合
        private val AdvancedGates: ProGates = ProGates(ProFeature.LiveAdvanced)
        private val WatermarkGates: ProGates = ProGates(ProFeature.LiveWatermark)
        private val AdvancedAndWatermarkGates: ProGates = ProGates(ProFeature.LiveAdvanced + ProFeature.LiveWatermark)
    }
}
