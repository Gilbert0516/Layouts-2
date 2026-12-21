package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.NativeQuitReason

/** 會話結束原因。 */
enum class QuitReason(val nativeValue: Int) {
    NONE(NativeQuitReason.NONE),
    STOPPED(NativeQuitReason.STOPPED),
    SESSION_REQUEST_UNKNOWN(NativeQuitReason.SESSION_REQUEST_UNKNOWN),
    SESSION_REQUEST_CONNECTION_REFUSED(NativeQuitReason.SESSION_REQUEST_CONNECTION_REFUSED),
    SESSION_REQUEST_RP_IN_USE(NativeQuitReason.SESSION_REQUEST_RP_IN_USE),
    SESSION_REQUEST_RP_CRASH(NativeQuitReason.SESSION_REQUEST_RP_CRASH),
    SESSION_REQUEST_RP_VERSION_MISMATCH(NativeQuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH),
    CTRL_UNKNOWN(NativeQuitReason.CTRL_UNKNOWN),
    CTRL_CONNECT_FAILED(NativeQuitReason.CTRL_CONNECT_FAILED),
    CTRL_CONNECTION_REFUSED(NativeQuitReason.CTRL_CONNECTION_REFUSED),
    STREAM_CONNECTION_UNKNOWN(NativeQuitReason.STREAM_CONNECTION_UNKNOWN),
    STREAM_CONNECTION_REMOTE_DISCONNECTED(NativeQuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED),
    STREAM_CONNECTION_REMOTE_SHUTDOWN(NativeQuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN),
    PSN_REGIST_FAILED(NativeQuitReason.PSN_REGIST_FAILED),

    /**
     * 主機上「啟用遠端遊玩」關著，會話請求直接被拒。
     *
     * chiaki-ng 不認得這個碼、會給 [SESSION_REQUEST_UNKNOWN]，由 JNI 旁聽 log 補分出來
     * （`jni_log.c`）。不重試：主機醒著、只是不讓連，等多久都一樣。
     */
    SESSION_REQUEST_REMOTE_PLAY_DISABLED(NativeQuitReason.REMOTE_PLAY_DISABLED),
    ;

    /** 是否為錯誤（正常結束與遠端主動關閉不算）。需要原生層，不能在 JVM 單測裡呼叫。 */
    val isError: Boolean get() = ChiakiNative.quitReasonIsError(nativeValue)

    /** 主機系統版本與 app 內建的協定版本不符，需要等 app 更新（02 §15）。 */
    val isRpVersionMismatch: Boolean get() = this == SESSION_REQUEST_RP_VERSION_MISMATCH

    companion object {
        fun fromNative(value: Int): QuitReason = entries.firstOrNull { it.nativeValue == value } ?: NONE
    }
}

/**
 * 會話事件。全部先進 Kotlin 端的緩衝再對外，收事件的一方不會在原生執行緒上。
 */
sealed interface SessionEvent {

    /** 會話已建立。 */
    data object Connected : SessionEvent

    /** 主機要求輸入登入 PIN；[pinIncorrect] 為 true 代表上一次輸錯。 */
    data class LoginPinRequest(val pinIncorrect: Boolean) : SessionEvent

    /** 會話結束，之後不再有事件。 */
    data class Quit(val reason: QuitReason, val message: String?) : SessionEvent

    /** 震動，左右馬達強度 0..255。 */
    data class Rumble(val left: Int, val right: Int) : SessionEvent

    /** 自適應扳機效果（M2 才會用到）。 */
    class TriggerEffects(
        val typeLeft: Int,
        val typeRight: Int,
        val left: ByteArray,
        val right: ByteArray,
    ) : SessionEvent

    /** 手柄燈條顏色。 */
    data class LedColor(val red: Int, val green: Int, val blue: Int) : SessionEvent

    /** 玩家編號（1 起算，主機指派）。 */
    data class PlayerIndex(val index: Int) : SessionEvent

    /** 主機要求重設動作感應基準。 */
    data object MotionReset : SessionEvent

    /** 觸覺與扳機強度等級（0..3）。 */
    data class Intensity(val haptic: Int, val trigger: Int) : SessionEvent

    /** 主機暱稱。 */
    data class Nickname(val nickname: String) : SessionEvent

    /** FEC 修復失敗的影格。 */
    data class VideoFecFailure(val frameIndex: Int, val idrRequestSent: Boolean) : SessionEvent

    /** 音訊格式確定（播放本身在原生層完成）。 */
    data class AudioSettings(val channels: Int, val sampleRate: Int) : SessionEvent

    /**
     * DATA 通道的打洞進度：`finished = false` 是開始打，`true` 是打通。
     *
     * CTRL 通道不會產生這個事件——那一段在 [HolepunchSession.connect] 裡，由
     * [HolepunchStage] 表達。到這裡已經是「[4/4] 建立直連」的後半。
     */
    data class HolepunchProgress(val finished: Boolean) : SessionEvent

    /**
     * 免 PIN 註冊成功（16 §4）。
     *
     * 只有 [ConnectInfo.autoRegist] 為 true 的會話才會發：lib 在 PSN regist 成功後送出這個事件，
     * 緊接著就以 [QuitReason.STOPPED] 結束會話、**不進串流**（`session.c:481-486`）。
     * 所以它與 [Quit] 是一對——收到它代表註冊成功，後面那則 Quit 只是收尾；只收到 Quit
     * 代表註冊失敗（原因看 [Quit.reason]，多半是 [QuitReason.PSN_REGIST_FAILED]）。
     *
     * [host] 與 PIN 配對的結果同型別（[PairingClient.pair] 的回傳值），可以直接落 Room。
     */
    data class AutoRegistered(val host: RegisteredHost) : SessionEvent

    /**
     * 主機畫面暫時不能串流（`cantDisplay = true`）或已經恢復（`false`），27 A3。
     *
     * 主機正在顯示不允許遠端遊玩的內容（受保護的影片 app 之類），會話本身照常，由主機決定送不送畫面。
     * 連線回應帶 `RP-Prohibit` 時這一則比 [Connected] 還早，畫面晚訂閱就會漏掉；
     * 要「現在是不是」請讀 [RemoteSession.cantDisplay]，那是會話層保存的狀態。
     */
    data class CantDisplay(val cantDisplay: Boolean) : SessionEvent
}

/** 會話狀態。 */
sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState
    data object Connected : SessionState
    data class Stopped(val reason: QuitReason, val message: String? = null) : SessionState
}
