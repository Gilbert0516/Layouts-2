package com.dylan.remotepad.core.live.output.rtmp

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 排隊中的一筆已編碼樣本。[data] 是拷出來的，排進來後不再改。 */
class MediaPacket(
    val video: Boolean,
    val data: ByteArray,
    val ptsUs: Long,
    val keyFrame: Boolean,
    /** 排進來當下這一軌的設定版本（0 表示那時還沒有設定）。發送端靠它決定要不要先補 sequence header。 */
    val configVersion: Int,
)

/**
 * RTMP 的發送佇列（docs/28 §7.6）：影音各一條 FIFO，[poll] 依 PTS 交錯取出。
 *
 * **丟棄策略**（契約 `RtmpPublisher` 的 KDoc）：佇列裡最舊與最新樣本的時間差超過 [maxSpanUs] 時，
 * 丟掉最舊的一組 GOP：視訊從頭丟到下一張關鍵影格為止（不含），音訊丟到同一個時間點，影音才不會錯位。
 * 佇列裡沒有下一張關鍵影格時視訊全丟，之後進來的非關鍵影格也直接丟到下一張關鍵影格為止，
 * 並呼叫 [onKeyFrameWanted] 讓引擎提早要一張。丟掉的視訊幀累計在 [droppedVideoFrames]。
 *
 * **交錯**：視訊編碼有幾十毫秒延遲，音訊通常先到。直接照到達順序送，同一條 RTMP 上的時間戳會前後跳，
 * ffmpeg 的 flv muxer 與部分 ingest 會報 non-monotonic DTS。所以兩條都有東西時取 PTS 小的；
 * 只有一條有東西時，等另一軌跟上（另一軌最後見過的 PTS 已經超過它），或者它已經比全佇列最新的樣本舊
 * [interleaveWaitUs]（另一軌停了），才放行。
 *
 * 執行緒：生產端（編碼器回呼）呼叫 offer，發送執行緒呼叫 [take]；內部一把鎖，持鎖時間只有幾個指標操作。
 */
class RtmpSendQueue(
    private val maxSpanUs: Long = 3_000_000,
    private val interleaveWaitUs: Long = 300_000,
    private val onKeyFrameWanted: (() -> Unit)? = null,
) {
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val videoQ = ArrayDeque<MediaPacket>()
    private val audioQ = ArrayDeque<MediaPacket>()
    private var lastVideoPts = Long.MIN_VALUE
    private var lastAudioPts = Long.MIN_VALUE
    private var waitingKeyFrame = false
    private var queuedBytes = 0L
    private var dropped = 0L
    private var woken = false

    val droppedVideoFrames: Long get() = lock.withLock { dropped }

    val bytes: Long get() = lock.withLock { queuedBytes }

    /** 佇列裡最舊與最新樣本的時間差（微秒）。 */
    val spanUs: Long get() = lock.withLock { spanLocked() }

    val size: Int get() = lock.withLock { videoQ.size + audioQ.size }

    fun offer(packet: MediaPacket) {
        var wantKey = false
        lock.withLock {
            if (packet.video) {
                if (waitingKeyFrame) {
                    if (!packet.keyFrame) {
                        dropped++
                        lastVideoPts = maxOf(lastVideoPts, packet.ptsUs)
                        return
                    }
                    waitingKeyFrame = false
                }
                videoQ.addLast(packet)
                lastVideoPts = maxOf(lastVideoPts, packet.ptsUs)
            } else {
                audioQ.addLast(packet)
                lastAudioPts = maxOf(lastAudioPts, packet.ptsUs)
            }
            queuedBytes += packet.data.size
            while (spanLocked() > maxSpanUs) {
                if (dropOldestGopLocked()) wantKey = true
            }
            notEmpty.signal()
        }
        if (wantKey) onKeyFrameWanted?.invoke()
    }

    /**
     * 依 PTS 交錯取下一筆；目前不該放行時阻塞最多 [timeoutMs]，逾時或被 [wake] 叫醒回 null。
     */
    fun take(timeoutMs: Long): MediaPacket? = lock.withLock {
        var remainingNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            pollLocked()?.let { return it }
            if (woken) {
                woken = false
                return null
            }
            if (remainingNs <= 0) return null
            remainingNs = notEmpty.awaitNanos(remainingNs)
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    /** 不阻塞的版本。 */
    fun poll(): MediaPacket? = lock.withLock { pollLocked() }

    /** 叫醒卡在 [take] 的發送執行緒（要關閉、或設定到了）。 */
    fun wake() = lock.withLock {
        woken = true
        notEmpty.signalAll()
    }

    /**
     * 開始送之前呼叫：只留最後一張關鍵影格之後的東西，連線期間排進來的舊畫面不補送
     * （補送等於一開播就落後幾秒）。這裡丟的不算 [droppedVideoFrames]，它們本來就不屬於這一場。
     */
    fun trimToLatestKeyFrame() = lock.withLock {
        val keyIndex = videoQ.indexOfLast { it.keyFrame }
        if (keyIndex < 0) {
            // 還沒有關鍵影格：視訊全清，音訊留著讓發送端依起點判斷
            for (p in videoQ) queuedBytes -= p.data.size
            videoQ.clear()
            return@withLock
        }
        repeat(keyIndex) { queuedBytes -= videoQ.removeFirst().data.size }
        val cut = videoQ.first().ptsUs
        while (audioQ.isNotEmpty() && audioQ.first().ptsUs < cut) queuedBytes -= audioQ.removeFirst().data.size
    }

    fun clear() = lock.withLock {
        videoQ.clear()
        audioQ.clear()
        queuedBytes = 0
    }

    private fun pollLocked(): MediaPacket? {
        val v = videoQ.firstOrNull()
        val a = audioQ.firstOrNull()
        val pick: MediaPacket = when {
            v != null && a != null -> if (a.ptsUs < v.ptsUs) a else v
            v != null -> if (v.ptsUs <= lastAudioPts || newestLocked() - v.ptsUs >= interleaveWaitUs) v else return null
            a != null -> if (a.ptsUs <= lastVideoPts || newestLocked() - a.ptsUs >= interleaveWaitUs) a else return null
            else -> return null
        }
        if (pick.video) videoQ.removeFirst() else audioQ.removeFirst()
        queuedBytes -= pick.data.size
        return pick
    }

    private fun newestLocked(): Long = maxOf(lastVideoPts, lastAudioPts)

    private fun spanLocked(): Long {
        val oldest = minOf(videoQ.firstOrNull()?.ptsUs ?: Long.MAX_VALUE, audioQ.firstOrNull()?.ptsUs ?: Long.MAX_VALUE)
        if (oldest == Long.MAX_VALUE) return 0
        val newest = maxOf(videoQ.lastOrNull()?.ptsUs ?: Long.MIN_VALUE, audioQ.lastOrNull()?.ptsUs ?: Long.MIN_VALUE)
        return newest - oldest
    }

    /** @return true 表示佇列裡已經沒有可接續的關鍵影格，要等新的一張 */
    private fun dropOldestGopLocked(): Boolean {
        var needKey = false
        if (videoQ.isNotEmpty()) {
            // 頭本身是關鍵影格也要整組丟：從第 1 個開始找下一張
            var next = -1
            for (i in 1 until videoQ.size) if (videoQ[i].keyFrame) {
                next = i
                break
            }
            val cut: Long
            if (next > 0) {
                cut = videoQ[next].ptsUs
                repeat(next) { queuedBytes -= videoQ.removeFirst().data.size }
                dropped += next
            } else {
                cut = Long.MAX_VALUE
                dropped += videoQ.size
                for (p in videoQ) queuedBytes -= p.data.size
                videoQ.clear()
                waitingKeyFrame = true
                needKey = true
            }
            while (audioQ.isNotEmpty() && audioQ.first().ptsUs < cut && spanAfterAudioDropOk(cut)) {
                queuedBytes -= audioQ.removeFirst().data.size
            }
        }
        // 只剩音訊（或視訊丟完還是太長）：從頭丟音訊到時間差回到上限內
        if (videoQ.isEmpty()) {
            while (audioQ.size > 1 && spanLocked() > maxSpanUs) queuedBytes -= audioQ.removeFirst().data.size
        }
        return needKey
    }

    /** 視訊全丟（cut = MAX）時音訊不要一起全清，交給後面的「只剩音訊」那段依時間差修剪。 */
    private fun spanAfterAudioDropOk(cut: Long): Boolean = cut != Long.MAX_VALUE
}
