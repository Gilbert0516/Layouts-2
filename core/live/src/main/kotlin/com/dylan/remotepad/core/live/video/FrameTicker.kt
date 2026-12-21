package com.dylan.remotepad.core.live.video

/**
 * 編碼器輸出的固定節拍（docs/28 §7.2 第 4 點）。純數學，不碰 Handler，時間一律是 `System.nanoTime()`。
 *
 * **抗漂移**：第 k 拍的目標時間是 `anchor + k * 1e9 / fps`，每次從錨點重算，不是上一拍加一個 period。
 * 每次 `postDelayed(period)` 會把 Handler 的延遲、毫秒捨入、這一拍自己畫了多久全部累加進去，
 * 30 分鐘下來輸出幀率會明顯低於目標，平台的 ingest 會報「幀率不穩」。
 *
 * **來不及就跳過**：真正醒來時已經晚了一整個 period 以上，中間錯過的那幾拍不補畫（補了只會讓
 * GL 執行緒更忙、擋到螢幕），直接跳到「現在該畫的最新一拍」，並回報跳過幾拍。
 *
 * 畫出來的那一拍用它的目標時間當 presentation time，而不是實際醒來的時間：時間戳等距，編碼器的
 * 碼率控制與播放端都比較穩。目標時間與實際醒來的差距最多一個 period 內，對影音同步可以忽略。
 */
internal class FrameTicker(fps: Int, startNs: Long) {

    var fps: Int = fps.coerceAtLeast(1)
        private set

    private var anchorNs = startNs
    private var index = 0L

    /** 下一拍的目標時間。 */
    val nextTargetNs: Long get() = targetOf(index)

    /** 最近一次 [onTick] 決定要畫的那一拍的目標時間（presentation time）。 */
    var lastFrameNs: Long = Long.MIN_VALUE
        private set

    /** 最近一次 [onTick] 跳過幾拍。 */
    var lastSkipped: Int = 0
        private set

    /**
     * 定時器醒來時呼叫。
     *
     * @return true 表示這一拍要畫（時間戳在 [lastFrameNs]、跳過幾拍在 [lastSkipped]）；
     *   false 表示醒得太早（Handler 的毫秒時鐘與 nanoTime 不是同一把尺），什麼都不用做，照
     *   [nextTargetNs] 再排一次。
     */
    fun onTick(nowNs: Long): Boolean {
        val target = targetOf(index)
        lastSkipped = 0
        if (nowNs + EARLY_TOLERANCE_NS < target) return false
        // 落後幾整拍：例如 30 fps 晚了 70 ms，第 index、index+1 兩拍都錯過，畫 index+2
        val late = nowNs - target
        val behind = if (late <= 0) 0L else late * fps / NANOS_PER_SECOND
        val drawIndex = index + behind
        lastSkipped = behind.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        lastFrameNs = targetOf(drawIndex)
        index = drawIndex + 1
        return true
    }

    /**
     * 改幀率（發熱降級）。從下一拍原本的目標時間重新起算，已經排好的那一拍時間不變，
     * 時間戳也就不會倒退或擠在一起。
     */
    fun setFps(newFps: Int) {
        val fpsValue = newFps.coerceAtLeast(1)
        if (fpsValue == fps) return
        anchorNs = targetOf(index)
        index = 0
        fps = fpsValue
    }

    private fun targetOf(k: Long): Long = anchorNs + k * NANOS_PER_SECOND / fps

    companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** Handler 用毫秒排程、四捨五入後可能早醒一點點；兩毫秒內當作準時。 */
        const val EARLY_TOLERANCE_NS = 2_000_000L

        /** 換算 Handler 要等幾毫秒：無條件進位，寧可晚醒不早醒。 */
        fun delayMillis(targetNs: Long, nowNs: Long): Long {
            val delta = targetNs - nowNs
            if (delta <= 0) return 0
            return (delta + 999_999L) / 1_000_000L
        }
    }
}
