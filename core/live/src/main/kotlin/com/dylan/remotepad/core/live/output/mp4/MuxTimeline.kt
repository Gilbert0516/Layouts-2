package com.dylan.remotepad.core.live.output.mp4

/**
 * MP4 的時間軸（docs/28 §7.6）：從第一張關鍵影格起算零點，影音同一個零點，每軌嚴格遞增。
 *
 * MediaMuxer（MPEG4Writer）遇到同一軌時間戳不遞增會直接丟例外或寫出播不了的檔，
 * 而編碼器的 PTS 偶爾會重複（同一個 eglPresentationTime 被用兩次、音訊錨點校正時回退一點），
 * 所以不遞增的就 +1 微秒，比丟幀或讓整支錄影失敗好。
 *
 * 不是執行緒安全的，呼叫端持鎖。
 */
class MuxTimeline {

    private var baseUs = Long.MIN_VALUE
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L

    val started: Boolean get() = baseUs != Long.MIN_VALUE

    /** 寫到現在的長度（兩軌最後一筆的較大者）。 */
    val durationUs: Long get() = maxOf(lastVideoUs, lastAudioUs, 0L)

    /** 視訊樣本的相對時間；回 -1 表示丟掉（還沒起點而且不是關鍵影格）。 */
    fun video(ptsUs: Long, keyFrame: Boolean): Long {
        if (!started) {
            if (!keyFrame) return -1
            baseUs = ptsUs
        }
        var t = maxOf(0L, ptsUs - baseUs)
        if (t <= lastVideoUs) t = lastVideoUs + 1
        lastVideoUs = t
        return t
    }

    /** 音訊樣本的相對時間；回 -1 表示丟掉（還沒起點，或早於起點）。 */
    fun audio(ptsUs: Long): Long {
        if (!started || ptsUs < baseUs) return -1
        var t = ptsUs - baseUs
        if (t <= lastAudioUs) t = lastAudioUs + 1
        lastAudioUs = t
        return t
    }
}
