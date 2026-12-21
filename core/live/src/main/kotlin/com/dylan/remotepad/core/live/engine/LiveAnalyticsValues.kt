package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LiveQuality

/**
 * 直播埋點的值（docs/28 §7.10）。全部是低基數的固定字串：不帶金鑰、位址、標題、頻道名，
 * 平台只帶目錄裡的穩定代號。
 */
internal object LiveAnalyticsValues {

    /**
     * 層級：沒在賣、已擁有、早期用戶、這一場算試用、免費。沒在賣要獨立一值：那段期間大家都能用 Pro 功能，
     * 混進 `pro` 會讓「付費用戶開播率」看起來高得離譜。早期用戶同理（進階功能免費、浮水印可能還在），
     * 也不能混進 `free`：`free` 是試用用完、真的被擋的那群人，看轉化要看的是它。
     */
    fun tier(tier: EntitlementTier): String = when (tier) {
        EntitlementTier.NOT_SELLING -> "unsold"
        EntitlementTier.OWNED -> "pro"
        EntitlementTier.EARLY -> "early"
        EntitlementTier.TRIAL -> "trial"
        EntitlementTier.FREE -> "free"
    }

    fun quality(quality: LiveQuality): String = "${quality.shortSide}p${quality.fps}"

    /** `live_start` 的值：`<tier>_<quality>_<mode>`，mode 是 `play`（邊玩邊播）或 `capture`（純淨模式）。 */
    fun start(tier: String, quality: LiveQuality, captureMode: Boolean): String =
        "${tier}_${quality(quality)}_${if (captureMode) "capture" else "play"}"

    fun error(error: LiveError): String = error.name.lowercase()

    /** 時長級距，`live_end`／`rec_end` 用。 */
    fun duration(durationMs: Long): String {
        val minutes = durationMs / 60_000
        return when {
            minutes < 1 -> "lt1m"
            minutes < 5 -> "lt5m"
            minutes < 15 -> "lt15m"
            minutes < 30 -> "lt30m"
            minutes < 60 -> "lt60m"
            minutes < 120 -> "lt120m"
            else -> "ge120m"
        }
    }

    /** `live_end` 的值：`<時長級距>|<結束原因>`，使用者自己按結束是 `user`。 */
    fun end(durationMs: Long, endedBy: LiveError?): String =
        "${duration(durationMs)}|${endedBy?.let(::error) ?: "user"}"
}
