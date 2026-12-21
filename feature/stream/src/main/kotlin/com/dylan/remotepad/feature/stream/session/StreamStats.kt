package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.media.DecoderStats
import com.dylan.remotepad.core.session.SessionStats

/**
 * 效能疊層的內容（01 §4.3、02 §4）。
 *
 * 分兩組看：**我們這台裝置的問題**（解碼與渲染耗時、實際 fps）與**網路的問題**
 * （RTT、實測位元率、丟包）。使用者回報「很卡」時，這兩組的組合就能指出方向：
 * 位元率遠低於設定值 → 網路；位元率正常但解碼耗時高 → 這台裝置解不動。
 */
data class StreamStats(
    val width: Int,
    val height: Int,
    val fps: Int,
    /** 實測位元率（kbps），不是我們要的檔位。 */
    val bitrateKbps: Int,
    val rttMs: Int,
    val packetLossPercent: Double,
    val packetsLost: Long,
    val decodeMs: Double,
    val renderMs: Double,
    val codec: String,
) {
    /** 疊層第一行的解析度與編碼，例如 `1920×1080 HEVC`。 */
    val format: String get() = "${width}×$height $codec"

    /** 有沒有量到渲染耗時（沒打開量測時是 0，不要顯示成「0.0 ms」讓人以為很快）。 */
    val hasRenderTime: Boolean get() = renderMs > 0.0

    companion object {
        /**
         * 從兩份統計組出疊層要的數字。
         *
         * 缺的那一份用合理預設：session 還沒起來時 RTT 與位元率是 0，畫面上會顯示成
         * 「—」而不是 0，因為「還沒量到」與「量到 0」對使用者是不同的事。
         */
        fun of(
            width: Int,
            height: Int,
            codec: String,
            decoder: DecoderStats,
            session: SessionStats?,
            fallbackFps: Int,
        ): StreamStats = StreamStats(
            width = width,
            height = height,
            // 解碼器還沒回報 fps 時用請求值：剛連上的一秒內顯示 0 fps 會以為沒畫面
            fps = if (decoder.outputFps > 0) decoder.outputFps else fallbackFps,
            bitrateKbps = session?.bitrateKbps ?: 0,
            rttMs = session?.rttMs ?: 0,
            packetLossPercent = (session?.packetLossRatio ?: 0.0) * 100.0,
            packetsLost = session?.packetsLost ?: 0L,
            decodeMs = decoder.averageDecodeMs,
            renderMs = decoder.averageRenderMs,
            codec = codec,
        )
    }
}

/**
 * 總延遲的分級（15 §2.5 第 4 點）。
 *
 * 分界不是拍腦袋：60ms 以下是「按下去就動」的區間，過了 100ms 連瞄準都會覺得黏。
 * 中間那一段大多數人玩得下去，但確實看得出來，所以給黃色而不是綠色。
 */
enum class LatencyGrade { GOOD, FAIR, POOR }

/**
 * 總延遲與分級（15 §2.5）。
 *
 * Asobi 把延遲拆成三行，我們的三個數字本來就在疊層上，缺的只是「加起來是多少」——
 * 使用者判斷「這個延遲能不能玩」看的是總和，逐項相加是他自己在心裡做的事。
 *
 * 抽成純函式是為了能在 JVM 單測驗邊界值（剛好 60、剛好 100、還沒量到渲染時要不要算）。
 */
object StreamLatency {

    /** 綠燈上限（含）。 */
    const val GOOD_MAX_MS: Int = 60

    /** 黃燈上限（含）；超過就是紅燈。 */
    const val FAIR_MAX_MS: Int = 100

    /**
     * 總延遲 ≈ RTT ＋ 解碼 ＋ 渲染，四捨五入成整數毫秒。
     *
     * 是「≈」不是「＝」：主機端的採集與編碼、螢幕本身的顯示延遲都量不到，
     * 疊層上的文字也照樣寫成約等於，不假裝這是端到端的真值。
     * 沒量到的項目（值 ≤ 0）當 0 算而不是整行不顯示：RTT 還沒回來的那一兩秒，
     * 使用者仍然該看得到解碼與渲染加起來多少。
     */
    fun totalLatencyMs(stats: StreamStats): Int {
        val rtt = stats.rttMs.coerceAtLeast(0)
        val decode = stats.decodeMs.coerceAtLeast(0.0)
        val render = stats.renderMs.coerceAtLeast(0.0)
        return Math.round(rtt + decode + render).toInt()
    }

    /** 分級：< 60 綠、60 到 100 黃、> 100 紅。 */
    fun grade(totalMs: Int): LatencyGrade = when {
        totalMs < GOOD_MAX_MS -> LatencyGrade.GOOD
        totalMs <= FAIR_MAX_MS -> LatencyGrade.FAIR
        else -> LatencyGrade.POOR
    }

    /** 三個數字一個都還沒量到時疊層顯示「—」，不顯示成 0ms 的綠燈。 */
    fun hasValue(stats: StreamStats): Boolean =
        stats.rttMs > 0 || stats.decodeMs > 0.0 || stats.renderMs > 0.0
}

/**
 * 疊層數值的格式化。
 *
 * 抽出來是為了能在 JVM 單測驗邊界：位元率在 1000 以下要用 kbps 而不是「0.8 Mbps」，
 * 丟包率為 0 時不該顯示成「0.0%」讓人以為一定沒問題——那兩個都是實機上才看得出來的細節。
 */
object StreamStatsFormat {

    /** 位元率：1 Mbps 以上用小數一位，以下用整數 kbps。 */
    fun bitrate(kbps: Int): String = when {
        kbps <= 0 -> "—"
        kbps >= 1000 -> String.format(java.util.Locale.US, "%.1f Mbps", kbps / 1000.0)
        else -> "$kbps kbps"
    }

    /** 丟包率：一位小數；0 的時候特別標示，因為「沒有遺失」是好消息。 */
    fun loss(percent: Double): String = when {
        percent <= 0.0 -> "0%"
        percent < 0.1 -> "<0.1%"
        else -> String.format(java.util.Locale.US, "%.1f%%", percent)
    }

    /** 毫秒：一位小數。 */
    fun millis(value: Double): String =
        if (value <= 0.0) "—" else String.format(java.util.Locale.US, "%.1f ms", value)

    /** RTT：整數毫秒，太短的時候不假裝精確。 */
    fun rtt(ms: Int): String = if (ms <= 0) "—" else "$ms ms"

    fun fps(value: Int): String = if (value <= 0) "—" else "$value"
}
