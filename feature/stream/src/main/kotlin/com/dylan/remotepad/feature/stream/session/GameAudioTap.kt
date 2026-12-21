package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.live.audio.PcmSource

/**
 * 一個主機會話的遊戲聲分路（docs/28 §7.4 第 1 點、§8.1 第 4 點：沒開播就沒成本）。
 *
 * 生命週期歸串流頁，引擎只借用：
 * - 引擎讀 [get]（開播時、播到一半主機重連時）才開，原生熱路徑從這一刻起多寫一份；
 * - 一場直播收完（[release]）就關，下一場再讀時重開一條。`RemoteSession.openAudioTap()` 重開會讓舊的
 *   失效，所以重開本來就安全；以前一開就開到會話結束，播完一場之後熱路徑還一直多寫；
 * - 會話結束（[close]）之後再也不開。
 *
 * [release] 與引擎的讀可能同時發生（主執行緒對引擎執行緒）：直播一結束使用者馬上再開一場時，
 * 引擎可能先拿到舊的那條、主執行緒才來關，第二場就沒有遊戲聲。所以 [release] 在鎖裡再看一次
 * [liveRunning]：引擎是先把狀態設成 Preparing 才讀分路，鎖保證兩邊的先後，看得到「正在播」就不關。
 *
 * 純邏輯，不碰 Android，JVM 單測直接跑。
 */
internal class GameAudioTap(
    private val open: () -> PcmSource?,
    private val liveRunning: () -> Boolean,
) {
    private val lock = Any()
    private var source: PcmSource? = null
    private var opened = false
    private var closed = false

    /** 引擎要遊戲聲。原生層開不起來時回 null，同一場不再重試（直播只剩麥克風）。 */
    fun get(): PcmSource? = synchronized(lock) {
        if (closed) return null
        if (!opened) {
            opened = true
            source = open()
        }
        source
    }

    /**
     * 一場直播收完。引擎還在播（或已經開始下一場）就不動。
     *
     * @return 這次有沒有真的關掉一條分路（測試用）
     */
    fun release(): Boolean {
        val old = synchronized(lock) {
            if (closed || !opened || liveRunning()) return false
            opened = false
            source.also { source = null }
        }
        old?.close()
        return old != null
    }

    /** 會話結束：關掉並且之後不再開。冪等。 */
    fun close() {
        val old = synchronized(lock) {
            closed = true
            opened = true
            source.also { source = null }
        }
        old?.close()
    }
}
