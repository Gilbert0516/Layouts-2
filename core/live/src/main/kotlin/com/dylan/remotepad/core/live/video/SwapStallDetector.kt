package com.dylan.remotepad.core.live.video

/**
 * 編碼器那一路的 `eglSwapBuffers` 是不是卡住了（docs/28 §7.2 第 3 點「編碼器來不及就丟這一幀，絕不擋螢幕」）。
 * 純邏輯，時間一律是奈秒。
 *
 * 合成器靠 swap interval 0 讓 BufferQueue 進 async 模式，編碼器還沒消化完的那張直接被新的取代、
 * swap 不會等。但 `Surface::setSwapInterval(0)` 底下的 `setAsyncMode(true)` 要多一個 buffer 槽位，
 * 槽位不夠時只回錯誤碼、EGL 不會告訴我們，BufferQueue 就停在同步模式：編碼器慢的時候 swap 會等到
 * 有空槽才回來，整條 GL 執行緒（連同螢幕）跟著卡。
 *
 * 所以每一路量自己的 swap 耗時：連續 [streakToSkip] 次超過 [thresholdNs]，就讓那一路跳過下一拍
 * （記成掉幀）。跳過之後連續計數不歸零，下一次 swap 若還是慢就再跳一拍，卡住的期間那一路約剩一半
 * 幀率、GL 執行緒讓出一半的等待時間給螢幕；swap 一快回來立刻恢復。
 */
internal class SwapStallDetector(
    private val thresholdNs: Long = DEFAULT_THRESHOLD_NS,
    private val streakToSkip: Int = DEFAULT_STREAK,
) {
    private var slowStreak = 0

    /** 目前連續幾次 swap 偏慢。 */
    val streak: Int get() = slowStreak

    /**
     * 每次 swap 之後呼叫。
     *
     * @return true 表示這一路下一拍要跳過
     */
    fun onSwap(durationNs: Long): Boolean {
        if (durationNs > thresholdNs) {
            if (slowStreak < Int.MAX_VALUE) slowStreak++
        } else {
            slowStreak = 0
        }
        return slowStreak >= streakToSkip
    }

    companion object {
        /**
         * async 模式的 swap 只是 queueBuffer，正常在 1–2 ms 內；同步模式卡住時是等編碼器放出一個
         * buffer，常是十幾毫秒。8 ms 是 120 Hz 螢幕的一格，超過就已經會讓螢幕掉格。
         */
        const val DEFAULT_THRESHOLD_NS = 8_000_000L

        /** 偶爾一次慢（GPU 頻率切換、背景 GC）不算，連續三次才當作真的卡住。 */
        const val DEFAULT_STREAK = 3
    }
}
