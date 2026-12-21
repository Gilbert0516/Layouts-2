package com.dylan.remotepad.core.live.output.mp4

/**
 * 精彩回放的環形緩衝本體（docs/28 §7.6），純邏輯、不碰 Android。
 *
 * 影音分兩條 deque：音訊通常比對應的視訊早到（視訊編碼有延遲），如果混在一條裡依到達順序修剪，
 * 會把「PTS 在關鍵影格之後、但比它早到」的音訊一起剪掉，存出來的片段開頭沒聲音。
 *
 * 不變式：視訊 deque 不是空的就一定從關鍵影格開始；音訊只留 PTS 不早於視訊開頭的。
 *
 * 保留長度：時間上留「最後一張 PTS ≤ 最新 − [windowUs] 的關鍵影格」起的資料，所以實際長度在
 * window 到 window＋一個 GOP 之間。記憶體超過 [maxBytes] 時一次丟一個 GOP（等於縮短保留時間）。
 *
 * 不是執行緒安全的，呼叫端持鎖。
 */
class ReplayRing(
    private val windowUs: Long,
    private val maxBytes: Long,
) {
    class Sample(val video: Boolean, val data: ByteArray, val ptsUs: Long, val keyFrame: Boolean)

    private val videoQ = ArrayDeque<Sample>()
    private val audioQ = ArrayDeque<Sample>()

    /** 視訊 deque 裡每張關鍵影格的 PTS，依序。 */
    private val keyPts = ArrayDeque<Long>()
    private var newestUs = Long.MIN_VALUE

    var bytes: Long = 0
        private set

    /** 目前緩衝的長度（微秒）。 */
    val spanUs: Long
        get() {
            val head = videoQ.firstOrNull()?.ptsUs ?: audioQ.firstOrNull()?.ptsUs ?: return 0
            return newestUs - head
        }

    fun add(sample: Sample) {
        if (sample.video) {
            // 沒有關鍵影格當頭的非關鍵影格解不出來，不收
            if (videoQ.isEmpty() && !sample.keyFrame) return
            videoQ.addLast(sample)
            if (sample.keyFrame) keyPts.addLast(sample.ptsUs)
        } else {
            audioQ.addLast(sample)
        }
        bytes += sample.data.size
        newestUs = maxOf(newestUs, sample.ptsUs)
        trim()
    }

    /**
     * 從最早的關鍵影格起、依 PTS 交錯的樣本清單；還沒有關鍵影格回 null。
     * 回傳的 [Sample.data] 不會再被改（排進來時就是拷貝），可以在鎖外寫檔。
     */
    fun snapshot(): List<Sample>? {
        val head = videoQ.firstOrNull() ?: return null
        val video = ArrayList(videoQ)
        val audio = audioQ.filter { it.ptsUs >= head.ptsUs }
        val out = ArrayList<Sample>(video.size + audio.size)
        var i = 0
        var j = 0
        while (i < video.size || j < audio.size) {
            out += when {
                j >= audio.size -> video[i++]
                i >= video.size -> audio[j++]
                audio[j].ptsUs < video[i].ptsUs -> audio[j++]
                else -> video[i++]
            }
        }
        return out
    }

    fun clear() {
        videoQ.clear()
        audioQ.clear()
        keyPts.clear()
        bytes = 0
        newestUs = Long.MIN_VALUE
    }

    private fun trim() {
        while (keyPts.size >= 2 && keyPts[1] <= newestUs - windowUs) dropOldestGop()
        while (bytes > maxBytes && keyPts.size >= 2) dropOldestGop()
        trimAudio()
        // 單一個 GOP 就超過上限（不該發生，碼率異常）：整個清掉，不讓記憶體失控
        if (bytes > maxBytes) clear()
    }

    private fun dropOldestGop() {
        keyPts.removeFirst()
        val target = keyPts.first()
        while (true) {
            val h = videoQ.first()
            if (h.keyFrame && h.ptsUs == target) break
            bytes -= videoQ.removeFirst().data.size
        }
    }

    private fun trimAudio() {
        val cutoff = videoQ.firstOrNull()?.ptsUs ?: (newestUs - windowUs)
        while (audioQ.isNotEmpty() && audioQ.first().ptsUs < cutoff) bytes -= audioQ.removeFirst().data.size
    }
}
