package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveHostPort
import com.dylan.remotepad.core.live.api.LiveSessionHost
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveVideoTap
import com.dylan.remotepad.core.live.audio.PcmSource
import com.dylan.remotepad.core.live.audio.SessionPcmSource
import com.dylan.remotepad.core.media.VideoSize
import com.dylan.remotepad.core.session.RemoteSession
import kotlinx.coroutines.flow.StateFlow

/**
 * 串流頁與直播引擎之間的接線（docs/28 §7.2、§7.4、§7.8）。
 *
 * 只做「轉述」：把主機那一路的狀態交給 [LiveHostPort]，把引擎的要求（麥克風、本地靜音、純淨模式）
 * 整理成串流頁好用的樣子。解碼器怎麼切、麥克風怎麼開仍由 [StreamSessionViewModel] 自己做——
 * 那些物件是它的，搬進來只會讓兩邊互相伸手。
 *
 * 沒開直播時這裡只剩幾次 StateFlow 的 `.value` 讀取與一次 `attachSession`，不碰解碼與上行的熱路徑。
 * 除了 [pushMicFrame]（擷取執行緒）之外都在主執行緒呼叫。
 */
internal class LiveBridge(private val controller: LiveController) {

    private val host: LiveHostPort get() = controller.host

    val videoTap: StateFlow<LiveVideoTap?> get() = host.videoTap
    val wantsMicrophone: StateFlow<Boolean> get() = host.wantsMicrophone
    val wantsLocalAudioMuted: StateFlow<Boolean> get() = host.wantsLocalAudioMuted
    val captureMode: StateFlow<Boolean> get() = host.captureMode

    /** 現在掛著的主機會話；同一個 [RemoteSession] 不重複 attach。 */
    private var attached: AttachedSession? = null

    /** 最近一次主機回報的「不能顯示」；attach 時補送，引擎才不會漏掉連線階段就亮起的那一次。 */
    private var lastCantDisplay = false

    /** 上一次真的套到會話上的本地靜音（[syncLocalMute]）。沒開直播時恆為 false，從不呼叫原生。 */
    private var appliedLocalMute = false

    /**
     * 使用者自己的本地靜音。串流頁目前沒有這個開關（遊戲聲一律照播），恆為 false；
     * 先把合併規則寫在這裡：任一方要靜音就靜音，直播不要了就回到使用者原本的選擇（docs/28 §4.5）。
     */
    private val userLocalMute = false

    // ---- 會話 ----

    /** 有畫面了（第一幀）。換了一個會話物件時先收掉舊的再接新的。 */
    fun attach(session: RemoteSession, isRemote: Boolean, isPs5: Boolean, videoSize: VideoSize?) {
        if (attached?.session === session) return
        detach()
        val created = AttachedSession(session, isRemote, isPs5)
        attached = created
        host.attachSession(created)
        videoSize?.let { host.onGameVideoSize(it.width, it.height) }
        if (lastCantDisplay) host.onCantDisplay(true)
    }

    /**
     * 主機會話斷了（重連中、換畫質重連、停在結束頁），人還在串流頁上。冪等：沒接著時什麼都不做。
     *
     * 直播不停：引擎切「馬上回來」並倒數（docs/28 §7.6），主機回來時 [attach] 接上新會話。
     * 使用者主動離開串流頁要走 [leave]，不是這裡。
     */
    fun detach() {
        val current = attached ?: return
        attached = null
        // 先讓引擎停讀，再關分路；兩邊同時發生也沒事（AudioTap 的讀與關共用一把鎖）
        host.detachSession()
        current.audio.close()
    }

    /**
     * 使用者主動離開串流頁（返回確認、結束會話、關掉子母畫面、切手把模式、ViewModel 清掉）。
     *
     * docs/28 §7.8 第一版：直播跟著串流頁走，離開就結束。只 [detach] 的話引擎會以為主機斷線，
     * 在一個看不到膠囊的地方倒數 3 分鐘、繼續推「馬上回來」。Armed（從首頁精靈進來還沒連上）
     * 也要取消，否則下一次普通串流一出畫面就自動開播。
     *
     * 要 disarm 還是 end 由引擎在自己的執行緒上判斷（[LiveHostPort.hostLeft]），這裡不讀 `state.value`：
     * 主執行緒讀到 Armed 的那一刻，引擎佇列裡可能已經排著把它變成 Preparing 的 attachSession，那時送 disarm
     * 會被忽略。hostLeft 排在 detachSession 前面：引擎已經在收尾，之後的 detachSession 不會再切 BRB 場景。
     * 沒開直播時 hostLeft 在引擎那邊只是清掉會話（跟緊接著的 detachSession 做的一樣）。
     * 背景直播（L9 前景服務）不走這裡：退到背景不是離開頁面，ViewModel 也還在。
     */
    fun leave() {
        host.hostLeft()
        detach()
    }

    /**
     * 引擎狀態變了（主執行緒）。一場直播收完（Ended／Failed／Idle）就把遊戲聲分路關掉，
     * 下一場引擎讀 [LiveSessionHost.gameAudio] 時再開（[GameAudioTap]）。
     */
    fun onLiveState(state: LiveState) {
        if (isRunning(state)) return
        attached?.audio?.release()
    }

    fun onGameVideoSize(size: VideoSize) {
        if (attached != null) host.onGameVideoSize(size.width, size.height)
    }

    fun onCantDisplay(blocked: Boolean) {
        if (blocked == lastCantDisplay) return
        lastCantDisplay = blocked
        if (attached != null) host.onCantDisplay(blocked)
    }

    // ---- 麥克風 ----

    /** 擷取執行緒上每 10 ms 一次。直播不要麥克風時只多一次 `.value` 讀取。 */
    fun pushMicFrame(frame: ShortArray) {
        if (host.wantsMicrophone.value) host.pushMicFrame(frame)
    }

    // ---- 本地靜音 ----

    /**
     * 把合併後的本地靜音套到 [session]。值沒變就不呼叫原生（沒開直播時永遠走這條，一次都不呼叫）。
     *
     * @param newSession true 代表這是剛建好的會話：原生那一側從「不靜音」開始，只要合併值是 true 就要補一次
     */
    fun syncLocalMute(session: RemoteSession?, newSession: Boolean = false) {
        val wanted = userLocalMute || host.wantsLocalAudioMuted.value
        if (newSession) {
            appliedLocalMute = wanted
            if (wanted) session?.setAudioMuted(true)
            return
        }
        if (wanted == appliedLocalMute) return
        appliedLocalMute = wanted
        session?.setAudioMuted(wanted)
    }

    // ---- 編碼 ----

    /**
     * 這次連線要不要強制 SDR（docs/28 §7.2 第 7 點：合成器不做 tone map）。
     *
     * 從首頁精靈進來時是 [LiveState.Armed]；已經在播（[LiveState.Active]／[LiveState.Preparing]）時
     * 面板上「重新連線套用畫質」也走這裡，免得換個檔位就把 HDR 換回來。其餘狀態一律不動。
     */
    fun forcesSdr(): Boolean = when (controller.state.value) {
        is LiveState.Armed, LiveState.Preparing, is LiveState.Active -> true
        else -> false
    }

    // ---- 生命週期 ----

    fun onHostBackgrounded() = host.onHostBackgrounded()

    fun onHostForegrounded() = host.onHostForegrounded()

    /**
     * 交給引擎的主機會話。遊戲聲分路只在引擎讀 [gameAudio] 時才開（docs/28 §8.1 第 4 點：
     * 沒開播就沒成本），一場直播收完就關（[onLiveState]），detach 之後不再開新的。
     */
    private inner class AttachedSession(
        val session: RemoteSession,
        override val isRemote: Boolean,
        override val isPs5: Boolean,
    ) : LiveSessionHost {

        val audio = GameAudioTap(
            open = { session.openAudioTap()?.let { SessionPcmSource(it) } },
            liveRunning = { isRunning(controller.state.value) },
        )

        override val gameAudio: PcmSource? get() = audio.get()
    }

    private companion object {
        /** 引擎可能正在讀遊戲聲的狀態：Preparing 起就會讀（先設狀態才讀，見 [GameAudioTap]），Ending 途中才放掉。 */
        fun isRunning(state: LiveState): Boolean = when (state) {
            LiveState.Preparing, is LiveState.Active, LiveState.Ending -> true
            else -> false
        }
    }
}
