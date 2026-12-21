package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.platform.AdviceAction
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PublishErrorAdvice

/**
 * 直播中輸出錯誤列的按鈕（docs/33 §4.6）。說明文字與動作清單以 core 的 [PublishErrorAdvice] 為準，
 * 這裡只把它調成這個畫面做得到的樣子；原本 feature 層自己的一套（PublishErrorRules／PublishFix）已經收掉。
 */
object OutputFixRules {

    /**
     * @param oneClick 一鍵目的地（金鑰每次向平台要）：沒有金鑰或位址可以貼，「重貼金鑰／改位址」換成「再試一次」，
     *   重來時引擎會重新向平台要
     * @param hasRequirementText 門檻文字取得到（字串資源或 fallbackNote）；取不到就不給「看資格門檻」
     * @return 依重要程度排序、不重複，第一個是主按鈕；可能是空的
     */
    fun actions(
        error: PublishError,
        platform: PlatformEntry?,
        oneClick: Boolean,
        hasRequirementText: Boolean,
    ): List<AdviceAction> = PublishErrorAdvice.of(error, platform).actions
        .map { action ->
            when (action) {
                AdviceAction.REPASTE_KEY, AdviceAction.EDIT_SERVER -> if (oneClick) AdviceAction.RETRY else action
                AdviceAction.CHECK_NETWORK, AdviceAction.SEE_REQUIREMENTS, AdviceAction.RETRY -> action
            }
        }
        .filter { it != AdviceAction.SEE_REQUIREMENTS || hasRequirementText }
        .distinct()

    /** 主按鈕是在 app 裡修（開對話框）的動作。 */
    fun opensFixDialog(action: AdviceAction): Boolean = when (action) {
        AdviceAction.REPASTE_KEY, AdviceAction.EDIT_SERVER -> true
        AdviceAction.CHECK_NETWORK, AdviceAction.SEE_REQUIREMENTS, AdviceAction.RETRY -> false
    }
}
