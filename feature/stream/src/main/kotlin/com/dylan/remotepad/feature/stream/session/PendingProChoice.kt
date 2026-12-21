package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamResolution

/**
 * 串流快捷面板上被付費牆擋下的選擇（19 D1）。
 *
 * 以前被擋時只開付費牆就返回，選了什麼沒記下來；買完回到串流頁，面板上只少了 PRO 標籤，
 * 使用者得再點一次同一個檔位。畫質設定頁早就這樣記（`QualityViewModel.pendingProChoice`），
 * 這裡補上同一個行為。
 *
 * 三項各自記、可以同時存在：付費牆路由是 launchSingleTop，轉場期間連點 1080p 與 60fps
 * 只會開一次付費牆，兩個選擇都要留著。
 */
internal data class PendingProChoice(
    val resolution: StreamResolution? = null,
    val fps: StreamFps? = null,
    /** 效能疊層被擋下時要開啟。 */
    val performanceOverlay: Boolean = false,
) {
    val isEmpty: Boolean get() = resolution == null && fps == null && !performanceOverlay
}

/** 回到串流頁時對待套用選擇的處置。 */
internal sealed interface PendingProOutcome {
    /** 沒有待套用的東西。 */
    data object None : PendingProOutcome

    /** 還沒解鎖（關掉付費牆、付款還在處理）：丟掉，免得之後某次回到頁面才突然套用。 */
    data object Discard : PendingProOutcome

    /**
     * 已解鎖（不收費或已購買，17 D10）：寫入設定。
     *
     * @param applyQualityNow 寫完之後要不要就地重連套用。只有改了畫質、而且這一場能就地重連
     *   （本地會話）時才是 true；遠端會話沿用面板既有的「下次連線生效」說明。
     *   真正要不要重連還要看新設定與正在跑的是否不同，那是執行期狀態，由呼叫端判斷。
     */
    data class Apply(
        val resolution: StreamResolution?,
        val fps: StreamFps?,
        val enablePerformanceOverlay: Boolean,
        val applyQualityNow: Boolean,
    ) : PendingProOutcome
}

internal object PendingProResolver {

    /**
     * @param unlocked 這一刻被擋的功能是否已解鎖：不收費，或已購買（17 D10；付費牆購買成功後會自己退回，
     *   回到頁面時已經是 true）。現在既有功能全部免費，pending 根本不會被記下。
     * @param canApplyInPlace 這一場能不能就地重連（遠端打洞會話不行）。
     */
    fun resolve(pending: PendingProChoice?, unlocked: Boolean, canApplyInPlace: Boolean): PendingProOutcome {
        if (pending == null || pending.isEmpty) return PendingProOutcome.None
        if (!unlocked) return PendingProOutcome.Discard
        val qualityChanged = pending.resolution != null || pending.fps != null
        return PendingProOutcome.Apply(
            resolution = pending.resolution,
            fps = pending.fps,
            enablePerformanceOverlay = pending.performanceOverlay,
            applyQualityNow = qualityChanged && canApplyInPlace,
        )
    }
}
