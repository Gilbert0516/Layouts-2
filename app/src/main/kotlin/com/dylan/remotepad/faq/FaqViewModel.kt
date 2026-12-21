package com.dylan.remotepad.faq

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.copilot.gate.CopilotGate
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.pro.ProAccess
import com.dylan.remotepad.support.SupportDiagnostics
import com.dylan.remotepad.support.SupportEmail
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * FAQ 頁的埋點與寄信（01 §4.9）。
 *
 * 埋點走注入的 [AppAnalytics]（04 §5.4），統計關掉時實作端自己不送，這裡不判斷。
 * 兩個事件的口徑固定：進頁一筆 `faq_open`（值為入口代號），某題由收合變展開一筆
 * `faq_expand`（值為 [FaqEntry.id]）。收合不打——反覆開關同一題會把它的熱度灌成假的高。
 *
 * 信的內文一定在點擊當下才組：[SupportDiagnostics.build] 要讀 DataStore 與資料庫，是
 * suspend，且 Pro 狀態與連線醫生摘要隨時會變，放在 composable 本體只會取到進頁時的舊值。
 */
@HiltViewModel
class FaqViewModel @Inject constructor(
    private val analytics: AppAnalytics,
    private val diagnostics: SupportDiagnostics,
    editionProvider: EditionProvider,
    copilotGate: CopilotGate,
    proAccess: ProAccess,
) : ViewModel() {

    /**
     * 這一版要顯示的題庫（17 §4.3）。
     *
     * 在 ViewModel 算好而不是在 Composable 判斷：畫面對版本身分一無所知，
     * 而題庫是純資料，不必每次重組再挑一次。AI 副駕駛分區看 [CopilotGate.remoteEnabled]，
     * 進頁時讀一次就好（設定頁同樣讀法），停留期間 Remote Config 改了也不必即時抽掉。
     * 直播賣什麼（17 D10、docs/28 §9.7）同樣進頁時取一次，組成 [FaqLiveOffer]：進階四項在不在收（新用戶／早期用戶）、
     * 關浮水印在不在收、是不是有憑有據的早期用戶。決定購買區放不放、「Pro 多了什麼」講哪一版、
     * 直播分區的浮水印／試用／早期用戶三題；既有功能的答案不看它（見 [FaqContent]）。
     * 直播收費狀態整次啟動只讀一次（`LivePricing`），所以停留期間不會翻面。付費版一律不賣。
     */
    val sections: List<FaqSection> = FaqContent.sections(
        edition = editionProvider.edition,
        copilotEnabled = copilotGate.remoteEnabled,
        offer = if (editionProvider.edition == AppEdition.FREE) {
            FaqLiveOffer(
                advanced = proAccess.sellsLiveAdvanced,
                watermark = proAccess.gates.requiresPro(ProFeature.LIVE_NO_WATERMARK),
                earlyAccess = proAccess.liveEarlyAccess,
            )
        } else {
            FaqLiveOffer.None
        },
    )

    /** @param source [FaqAnalytics.SOURCE_HOME] 或 [FaqAnalytics.SOURCE_SETTINGS]。 */
    fun logOpen(source: String) = analytics.log(AnalyticsEvents.FAQ_OPEN, source)

    /** @param itemId 展開的那一題的 [FaqEntry.id]，就是之後刪題與改題的依據。 */
    fun logExpand(itemId: String) = analytics.log(AnalyticsEvents.FAQ_EXPAND, itemId)

    /** 頁尾寄信卡與「怎麼回報問題」那一題共用。 */
    fun sendFeedback(context: Context, subject: String) {
        viewModelScope.launch { SupportEmail.send(context, subject, diagnostics.build()) }
    }
}
