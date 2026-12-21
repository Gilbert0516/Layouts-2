package com.dylan.remotepad.core.live.api

import android.view.Surface
import com.dylan.remotepad.core.live.audio.PcmSource
import com.dylan.remotepad.core.session.ProFeature
import kotlinx.coroutines.flow.StateFlow

/**
 * 直播引擎對畫面的門面（docs/28 §7.1、§15.2）。
 *
 * App 層級的單例：串流頁、直播面板、純淨模式的導播台、首頁的開播精靈都只是它的畫面。
 * 引擎活得比串流頁久，主機斷線時直播才能繼續推「馬上回來」（docs/28 §7.6）。
 *
 * 所有方法都可以在主執行緒呼叫，不阻塞；結果從 [state] 出來。
 */
interface LiveController {

    val state: StateFlow<LiveState>
    val stats: StateFlow<LiveStats>

    /** 使用者存下來的設定。 */
    val settings: StateFlow<LiveSettings>

    /**
     * 實際生效的設定：[settings] 過了權益（強制浮水印、進階功能的圖層與版面）與
     * 裝置能力之後的樣子。畫面要顯示「現在觀眾看到什麼」時讀這個。
     */
    val effective: StateFlow<LiveSettings>

    /** 改設定並存檔；直播中改會即時套用到畫面與混音。 */
    fun updateSettings(transform: (LiveSettings) -> LiveSettings)

    /** 開播前檢查：測上行、看電量與溫度，建議檔位（docs/28 §4.2）。 */
    suspend fun preflight(destinationIds: List<String>): PreflightResult

    /**
     * 記下要播什麼，等串流頁把遊戲畫面接上來就自動開始（[LiveState.Armed]）。
     * 已經有主機會話時等同 [start]。
     */
    fun arm(plan: LivePlan)

    /** 取消 [arm]。 */
    fun disarm()

    /** 立刻開始。沒有主機會話時回 [LiveState.Failed]。 */
    fun start(plan: LivePlan)

    /** 結束直播與錄影，進 [LiveState.Ended]。 */
    fun end()

    /**
     * 直播中讓某一路輸出重來一次（docs/33 §4.6）：重新向目的地要位址與金鑰（一鍵平台重新向平台要），
     * 重連計數歸零、立刻連。給「金鑰被拒（REJECTED）、使用者重貼金鑰之後」用：被拒的那一路不會自己重連。
     *
     * 不在直播中、[destinationId] 不在這一場、或那一路正在 PUBLISHING 時什麼都不做。其他輸出與錄影不受影響。
     * 重新取到的目的地沒有金鑰時，那一路變成 FAILED＋MISSING_KEY。結果從 [state] 的 [OutputStatus] 出來。
     *
     * 注意：所有推流都失敗而且沒在錄影時，整場已經以 [LiveError.ALL_OUTPUTS_FAILED] 結束，那時就沒有「這一路」可以重來了。
     */
    fun retryOutput(destinationId: String)

    /** 看完總結頁或失敗提示後回到 [LiveState.Idle]。 */
    fun acknowledgeEnd()

    fun setScene(scene: SceneKind)

    /** 隱私遮罩：遊戲畫面蓋掉，[muteAudio] 決定聲音要不要一起靜音（docs/28 §5.1）。 */
    fun setPrivacyCover(on: Boolean, muteAudio: Boolean = true)

    /**
     * 把最近 30 秒存成片段；沒開回放緩衝、還沒資料或寫檔失敗時回 null。
     *
     * 成功時回傳的是**位置字串**：寫進 MediaStore（API 29 起）時是 `content://` 開頭的 content URI，
     * 打開與分享直接用它；寫在 app 專屬目錄（API 26 到 28）時是檔案的絕對路徑，只能拿來顯示存在哪裡。
     */
    suspend fun saveReplay(): String?

    /**
     * 這個功能現在能不能用（不收費、已購買、舊付費用戶，或進階功能還在試用額度內；關浮水印不吃試用）。
     * 畫面用它決定掛不掛 PRO 標籤；真正擋人的是 [effective]。
     */
    fun unlocked(feature: ProFeature): Boolean

    /** 試用還剩幾場（docs/28 §9.2）；已是 Pro，或進階功能這次啟動不收費（早期用戶）時為 null。 */
    val trialStreamsLeft: StateFlow<Int?>

    /** 給串流頁接線用的那一半，畫面不要碰。 */
    val host: LiveHostPort
}

/**
 * 串流頁（`StreamSessionViewModel`）與引擎之間的接線（docs/28 §7.2、§7.4）。
 *
 * 串流頁負責的只有四件事：把解碼器接到 [videoTap]、把麥克風幀分一份過來、回報主機那一路的
 * 狀態、依 [wantsMicrophone]／[wantsLocalAudioMuted] 調整自己。
 */
interface LiveHostPort {

    /**
     * 非 null 時，串流頁要把解碼器的輸出接到 [LiveVideoTap.inputSurface]，螢幕的 Surface 交給
     * [LiveVideoTap.setDisplaySurface]，並且不走直出與 FSR 路徑。變回 null 時接回原本的路徑。
     *
     * 值一變串流頁就重跑一次 `rebindSurface()`；解碼器換輸出後自己會補參數集、要關鍵影格。
     */
    val videoTap: StateFlow<LiveVideoTap?>

    /**
     * 主機會話建立（有畫面了）。串流頁每次出畫面都會呼叫，不管有沒有開播：
     * 引擎在 Idle 時只記下來、不建任何東西（docs/28 §8.1 第 4 點：沒開播就沒成本）。
     */
    fun attachSession(session: LiveSessionHost)

    /** 主機會話結束或斷線。引擎切到「馬上回來」並開始倒數（docs/28 §7.6）。 */
    fun detachSession()

    /**
     * 使用者主動離開串流頁（返回確認、結束會話、關掉子母畫面、切手把模式、ViewModel 清掉；docs/28 §7.8
     * 第一版：直播跟著頁面走）。
     *
     * 在引擎執行緒上依**當下**的狀態判斷：Armed 回 Idle、正在準備或直播中就結束，最後清掉主機會話。
     * 呼叫端不要自己讀 [LiveController.state] 再選 disarm 或 end：主執行緒讀到 Armed 時，引擎佇列裡可能已經
     * 排著會把它變成 Preparing 的 [attachSession]，那時送出的 disarm 會被忽略。
     */
    fun hostLeft()

    /** 解碼器實際輸出的尺寸。 */
    fun onGameVideoSize(width: Int, height: Int)

    /** 主機回報畫面不允許顯示（`RemoteSession.cantDisplay`），引擎換成提示卡。 */
    fun onCantDisplay(blocked: Boolean)

    /**
     * 麥克風幀，48 kHz 單聲道 PCM16，每幀 480 樣本（`MicrophoneCapture` 的格式）。
     * 在擷取執行緒上呼叫，陣列會被重用，引擎要在返回前拷走。
     */
    fun pushMicFrame(frame: ShortArray)

    /** 直播需要麥克風：就算使用者沒開主機語音，串流頁也要啟動擷取（但不送主機）。 */
    val wantsMicrophone: StateFlow<Boolean>

    /** 純淨模式：手機本地不播遊戲聲（電視在播）。 */
    val wantsLocalAudioMuted: StateFlow<Boolean>

    /** 純淨模式是否開著：串流頁依此換成導播台版面、收掉虛擬手把（docs/28 §4.5）。 */
    val captureMode: StateFlow<Boolean>

    /** Activity 離開前景且不在子母畫面（docs/28 §7.8 第一版：直播跟著頁面走）。 */
    fun onHostBackgrounded()

    fun onHostForegrounded()
}

/** 合成器給解碼器與螢幕的那一面。 */
interface LiveVideoTap {

    /** 解碼器綁這個（合成器的遊戲畫面輸入）。 */
    val inputSurface: Surface

    /**
     * 螢幕的 Surface；null 表示目前沒有可畫的螢幕（退到背景、Surface 被銷毀）。
     * 邊玩邊播時這裡只畫遊戲畫面；純淨模式畫的是觀眾看到的合成結果。
     *
     * **傳 null 時是同步的**：返回前合成器已經放掉舊的螢幕 Surface（EGL window surface 已銷毀）。
     * 一個 Surface 同時只能有一個生產者，收播時串流頁要馬上把解碼器或 FSR 接回同一個 Surface，
     * 非同步放掉會撞上。傳非 null 不必同步。
     */
    fun setDisplaySurface(surface: Surface?)
}

/** 引擎需要主機會話提供的東西，由串流頁實作。 */
interface LiveSessionHost {

    /** 遊戲聲的 PCM 分路；原生層開不起來時為 null（直播只剩麥克風）。 */
    val gameAudio: PcmSource?

    /** 是不是外網連線（開播前檢查用）。 */
    val isRemote: Boolean

    /** 主機是 PS5 還是 PS4，埋點用。 */
    val isPs5: Boolean
}
