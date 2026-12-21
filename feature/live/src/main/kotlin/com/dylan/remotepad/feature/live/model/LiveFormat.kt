package com.dylan.remotepad.feature.live.model

import java.util.Locale
import kotlin.math.roundToInt

/** 數字的顯示格式。純函式，單位字串由畫面另外給（kbps、fps 這類不翻譯詞）。 */
object LiveFormat {

    /** 時長：一小時以內 `12:34`，超過 `1:02:03`。負值當 0。 */
    fun duration(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.ROOT, "%d:%02d", m, s)
        }
    }

    /**
     * 碼率：膠囊上寬度很緊，1000 kbps 以上換成 Mbps 一位小數。
     * @return 數字與是不是 Mbps；單位字串交給畫面
     */
    fun bitrate(kbps: Int, locale: Locale): Pair<String, Boolean> =
        if (kbps >= 1000) {
            String.format(locale, "%.1f", kbps / 1000f) to true
        } else {
            kbps.coerceAtLeast(0).toString() to false
        }

    /** 0 到 1 的比例轉百分比，一位小數（掉幀通常是 0.3% 這種量級，四捨五入到整數會全變 0）。 */
    fun percent(ratio: Float, locale: Locale): String =
        String.format(locale, "%.1f", (ratio.coerceIn(0f, 1f) * 100f))

    /** 增益（0 到 2）轉成滑桿旁邊的百分比整數。 */
    fun gainPercent(gain: Float): Int = (gain.coerceIn(0f, 2f) * 100f).roundToInt()
}
