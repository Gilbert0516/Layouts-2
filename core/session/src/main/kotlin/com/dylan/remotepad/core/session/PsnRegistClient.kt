package com.dylan.remotepad.core.session

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 免 PIN 註冊失敗的原因（16 §4）。文案不在這裡，交給精靈那一批。 */
enum class PsnRegistFailure {
    /** 遠端功能被 Remote Config 關掉（07 §13）。 */
    DISABLED,

    /** 沒有可用的 PSN 帳號，或 Account ID 解不出來。 */
    NEEDS_ACCOUNT,

    /** token 過期且刷新失敗，或這組 token 沒有 duid（07 §3.3）。 */
    NEEDS_RELOGIN,

    /** PSN 連不上。 */
    PSN_UNREACHABLE,

    /** 主機沒有回應：關機、拔網路線、或電源設定沒開網路喚醒。 */
    HOST_OFFLINE,

    /** 目前的網路打不通直連（對稱 NAT、CGNAT、一般打洞逾時都算）。失敗即退 PIN 配對。 */
    PUNCH_FAILED,

    /**
     * 洞打通了、主機也收到註冊請求，但**主機拒絕**（`QuitReason.PSN_REGIST_FAILED`）。
     *
     * 最常見的兩種：這台 PS4 不是該 PSN 帳號的主要主機（16 §4.2 最後一段），
     * 或帳號與主機上登入的不是同一個。這一種重試沒有意義，要改走 PIN 配對。
     */
    REGIST_REJECTED,

    /** 整條流程超過 [PsnRegistClient.REGISTER_TIMEOUT_MS] 還沒有結論。 */
    TIMEOUT,

    UNKNOWN,
}

/** [PsnRegistClient.register] 的結果。 */
sealed interface PsnRegistResult {

    /**
     * 註冊成功，[host] 與 PIN 配對回來的是同一個型別，可以直接走 `HostMapper` 落 Room。
     *
     * [addressHint] 是主機的區網 IP（如果拿得到）。**目前一律為 null**：唯一有這個值的
     * 地方是 `ChiakiHolepunchRegistInfo.regist_local_ip`，而 JNI 沒有把它露出來，
     * 16 §4 也交代了「沒有就回 null，不要為了它擴 JNI」。欄位先留著，之後要補時
     * 呼叫端不必改簽名。
     */
    data class Registered(val host: RegisteredHost, val addressHint: String?) : PsnRegistResult

    /** 失敗。[message] 是原生層附帶的說明，可為 null；面向使用者的文案由呼叫端決定。 */
    data class Failed(val reason: PsnRegistFailure, val message: String?) : PsnRegistResult

    /** 使用者取消，或呼叫端的協程被取消。 */
    data object Cancelled : PsnRegistResult
}

/**
 * 「打洞失敗的現場」與「會話結束的原因」各自怎麼翻成 [PsnRegistFailure]。
 *
 * 抽成純物件是為了單測：免 PIN 註冊的每一種失敗在真機上都要湊環境才重現得出來
 * （非主要主機的 PS4、關機的主機、對稱 NAT），而翻錯的代價是把「改用 PIN 配對」
 * 講成「再試一次」，使用者會原地重試到放棄（03 §3.2 的競品差評主因）。
 */
object PsnRegistFailures {

    /**
     * 會話結束原因 → 失敗分類。
     *
     * 只有在「沒收到 [SessionEvent.AutoRegistered] 就先收到 [SessionEvent.Quit]」時才會用到——
     * 註冊成功的正常結局也是 Quit（`CHIAKI_QUIT_REASON_STOPPED`，`session.c:481-486`），
     * 但那時成功事件已經先到了。所以這裡看到的 [QuitReason.STOPPED] 是「會話結束了卻沒註冊成」，
     * 沒有更多線索，只能算 [PsnRegistFailure.UNKNOWN]。
     */
    fun fromQuitReason(reason: QuitReason): PsnRegistFailure = when (reason) {
        // 主機明確拒絕：`regist_cb` 收到 CANCELED／失敗時 lib 就是設這一個（session.c:1131+）
        QuitReason.PSN_REGIST_FAILED -> PsnRegistFailure.REGIST_REJECTED

        // CTRL 走的是打通的那條 RUDP；這一段掛掉等於洞其實沒真的通
        QuitReason.CTRL_UNKNOWN,
        QuitReason.CTRL_CONNECT_FAILED,
        QuitReason.CTRL_CONNECTION_REFUSED,
        -> PsnRegistFailure.PUNCH_FAILED

        // 下面這些屬於串流階段，auto_regist 的會話在註冊完就結束、根本走不到；
        // 真的出現代表 lib 的流程變了，不要假裝知道原因
        QuitReason.SESSION_REQUEST_CONNECTION_REFUSED -> PsnRegistFailure.HOST_OFFLINE

        QuitReason.NONE,
        QuitReason.STOPPED,
        QuitReason.SESSION_REQUEST_UNKNOWN,
        QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED,
        QuitReason.SESSION_REQUEST_RP_IN_USE,
        QuitReason.SESSION_REQUEST_RP_CRASH,
        QuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH,
        QuitReason.STREAM_CONNECTION_UNKNOWN,
        QuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED,
        QuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN,
        -> PsnRegistFailure.UNKNOWN
    }

    /**
     * 打洞失敗 → 失敗分類。
     *
     * 三種 NAT 說法（對稱、CGNAT、一般逾時）在註冊這條路上合成同一種：使用者的下一步
     * 都是「改用 PIN 配對」，不像串流那樣還能去開埠猜測或跑醫生。
     *
     * [RemoteFailure.CANCELLED] 不在這裡翻——那一種要回 [PsnRegistResult.Cancelled]。
     */
    fun fromRemoteFailure(failure: RemoteFailure): PsnRegistFailure = when (failure) {
        RemoteFailure.DISABLED -> PsnRegistFailure.DISABLED
        RemoteFailure.NEEDS_ACCOUNT -> PsnRegistFailure.NEEDS_ACCOUNT
        RemoteFailure.NEEDS_RELOGIN -> PsnRegistFailure.NEEDS_RELOGIN
        RemoteFailure.PSN_UNREACHABLE -> PsnRegistFailure.PSN_UNREACHABLE
        RemoteFailure.HOST_OFFLINE -> PsnRegistFailure.HOST_OFFLINE
        RemoteFailure.NAT_SYMMETRIC,
        RemoteFailure.CGNAT,
        RemoteFailure.PUNCH_FAILED,
        // 主機端網路太嚴格、VPN 吃掉 UDP：同樣是「這條網路打不通」，註冊這條路的下一步一樣是改用 PIN
        RemoteFailure.HOST_NETWORK_STRICT,
        RemoteFailure.VPN_BLOCKING,
        -> PsnRegistFailure.PUNCH_FAILED

        // PSN 傳話逾時：洞還沒開始打（或最後一則沒送到），是 PSN 那一段太慢，等一下再試
        RemoteFailure.SIGNALING_TIMEOUT -> PsnRegistFailure.PSN_UNREACHABLE

        // 這三種是「本地主機資料」那一側的失敗，打洞這條路不會產生它們（呼叫端傳進來的
        // 是 PSN 帳號清單上的主機，本來就沒有本地金鑰）；真的出現代表呼叫端傳錯東西
        RemoteFailure.NEEDS_MATCH,
        RemoteFailure.NEEDS_PAIRING,
        RemoteFailure.HOST_REMOTE_OFF,
        RemoteFailure.CANCELLED,
        RemoteFailure.UNKNOWN,
        -> PsnRegistFailure.UNKNOWN
    }
}

/**
 * 免 PIN 註冊：對「PSN 帳號主機清單裡的一台主機」註冊，拿回與 PIN 配對相同的 [RegisteredHost]，
 * 不進串流（16 §4）。
 *
 * ## 原理
 *
 * `ChiakiConnectInfo.auto_regist = true` 時，lib 在會話執行緒用 `psn_account_id` 加上 holepunch
 * 的 regist info 對主機做一次 PSN regist（`session.c:461-486`，`pin = 0`），成功後發
 * [SessionEvent.AutoRegistered] 並以 [QuitReason.STOPPED] 結束會話，**不進串流**。
 * 也就是說「只註冊不串流」不是我們自己拼出來的流程，而是 lib 現成的一條路，
 * 桌面版的 `QmlBackend::autoRegister()` 用的就是它。
 *
 * ## 所有權（07 §3.2 的那條警告）
 *
 * 打通的 holepunch 會話一旦 [HolepunchSession.detach] 交給 `ConnectInfo.holepunchPtr`，
 * 釋放責任就是 chiaki-lib 的（`chiaki_session_init` 的失敗路徑與 `chiaki_session_fini`
 * 都會呼叫 `chiaki_holepunch_session_fini`）。所以這裡的收尾分成兩段：
 * **detach 之前**由我們 `cancel()` + `close()`；**detach 之後**只 `RemoteSession.close()`，
 * 一次都不能再碰 holepunch。
 */
@Singleton
class PsnRegistClient @Inject constructor(
    private val opener: HolepunchOpener,
) {

    /**
     * 註冊一台主機。整條流程逾時 [REGISTER_TIMEOUT_MS]。
     *
     * @param accountId PSN 帳號的 Account ID Base64 字串。
     * @param device PSN 帳號清單上的那一台（`PsnDeviceList.list()` 的結果）。
     * @param log 等待頁的即時日誌（docs/16 §9）；start／stop 由呼叫端負責，這裡只記步驟。
     * @param onStep 進度回報，沿用遠端連線的四列；最後一列的文案由 UI 改成「向主機註冊」
     *   （16 §5.4）。
     */
    suspend fun register(
        accountId: String,
        device: PsnConsoleDevice,
        log: ConnectLogRecorder? = null,
        onStep: (step: RemotePhaseStep, attempt: Int) -> Unit,
    ): PsnRegistResult {
        val result = withTimeoutOrNull(REGISTER_TIMEOUT_MS) {
            runRegister(accountId, device, log, onStep)
        }
        // 逾時的收尾由 runRegister 自己的 finally 做（見那裡的 NonCancellable 說明）
        if (result == null) log?.add(ConnectLogKind.FAILED)
        return result ?: PsnRegistResult.Failed(PsnRegistFailure.TIMEOUT, null)
    }

    private suspend fun runRegister(
        accountId: String,
        device: PsnConsoleDevice,
        log: ConnectLogRecorder?,
        onStep: (RemotePhaseStep, Int) -> Unit,
    ): PsnRegistResult {
        // 打洞會話：只在「還沒 detach」時歸我們收。detach 成功之後這個欄位必須清成 null，
        // 否則收尾會 fini 一個已經交給 lib 的指標，那就是 07 §3.2 講的 double free。
        var holepunch: HolepunchSession? = null
        var session: RemoteSession? = null
        // 打通之後的路由 lease（VPN 時 UDP 綁回實體網路）：註冊那段的 RUDP 還要用，結束時才放。
        // 失敗與取消的那幾條 opener 自己已經放掉了。
        var lease: RemoteUdpBypass.Lease? = null
        try {
            val opened = opener.open(
                accountId = accountId,
                consoleUid = device.uid,
                consoleType = device.type,
                onStep = onStep,
                onSession = { holepunch = it },
                log = log,
            )
            when (opened) {
                HolepunchOpenResult.Cancelled -> return PsnRegistResult.Cancelled
                is HolepunchOpenResult.Failed -> return PsnRegistResult.Failed(
                    PsnRegistFailures.fromRemoteFailure(opened.failure),
                    null,
                )

                is HolepunchOpenResult.Ready -> lease = opened.bypassLease
            }

            val connectInfo = ConnectInfo(
                // 遠端路徑不看 host：帶 holepunch_session 時 lib 走的是打通的 RUDP，
                // 完全不會解析這個字串（session.c:224-226）。給空字串是為了通過 JNI 的非 null 檢查。
                host = "",
                isPs5 = device.type == HolepunchConsoleType.PS5,
                // 同上：帶 holepunch_session 時 lib **不會**複製 regist_key／morning，
                // 而是等這次 PSN regist 回來的值把它們填上。所以這裡只要長度對就好。
                registKey = ByteArray(REGIST_KEY_SIZE),
                morning = ByteArray(MORNING_SIZE),
                // 只註冊不串流，畫質給最低檔：controller 模式本來就會被 lib 覆蓋成 360p
                // （session.c 的 CHIAKI_VIDEO_DISABLED 分支），這裡對齊它，不要留一個
                // 看起來像「會用 1080p 連」的參數誤導讀者。
                videoProfile = VideoProfile.preset(VideoResolution.RES_360P, VideoFps.FPS_30),
                // CONTROLLER 會關掉音視訊，也順便繞開 TV 的 Pro 硬約束——註冊不是串流，
                // 不該被付費牆擋（StreamPolicy.canStartStream 只管 STREAM）。
                mode = SessionMode.CONTROLLER,
                autoRegist = true,
                psnAccountId = opened.psnAccountId,
                holepunchPtr = opened.session.detach(),
            )
            // detach 成功 → 所有權已經是 lib 的，我們這一側放手
            holepunch = null

            val remote = RemoteSession(connectInfo)
            session = remote

            val event = coroutineScope {
                // 一定要**先訂閱再 start()**：events 是 replay = 0 的 SharedFlow，而 start()
                // 在 sessionCreate 失敗時會同步 emit 一則 Quit。先 start 後收就會漏掉那一則，
                // 然後一路等到 60 秒逾時才發現。UNDISPATCHED 讓這個子協程在目前執行緒上
                // 一路跑到 collect 真的掛上訂閱為止，才輪到下面的 start()。
                val awaiting = async(start = CoroutineStart.UNDISPATCHED) {
                    remote.events.first {
                        it is SessionEvent.AutoRegistered || it is SessionEvent.Quit
                    }
                }
                log?.add(ConnectLogKind.REGISTERING)
                remote.start()
                awaiting.await()
            }

            return when (event) {
                is SessionEvent.AutoRegistered -> {
                    log?.add(ConnectLogKind.REGISTERED, event.host.nickname.ifBlank { null })
                    onStep(RemotePhaseStep.READY, 1)
                    // addressHint 見 [PsnRegistResult.Registered] 的說明：JNI 沒露出區網 IP
                    PsnRegistResult.Registered(event.host, addressHint = null)
                }

                is SessionEvent.Quit -> {
                    log?.add(ConnectLogKind.FAILED)
                    PsnRegistResult.Failed(
                        PsnRegistFailures.fromQuitReason(event.reason),
                        event.message,
                    )
                }

                // first {} 的條件已經把其他事件濾掉，走不到；給個說法而不是 throw
                else -> {
                    log?.add(ConnectLogKind.FAILED)
                    PsnRegistResult.Failed(PsnRegistFailure.UNKNOWN, null)
                }
            }
        } finally {
            // NonCancellable：被取消（使用者返回）或逾時的時候，收尾本身還是要跑完。
            // 不這樣做的話 PSN 那邊會留下一條殘留會話，使用者下一次連線要等它逾時才連得上
            // （07 §15.2 回歸路徑第 4 條）。
            withContext(NonCancellable) {
                runCatching { session?.close() }
                val pending = holepunch
                if (pending != null && !pending.isDetached) {
                    // 順序照 10 §1.2：先 cancel 打斷可能還在跑的阻塞呼叫，再 close 做 fini。
                    // 這裡不必額外 join——走到 finally 就代表 opener 已經返回了。
                    runCatching { pending.cancel(stopThread = true) }
                    runCatching { pending.close() }
                }
                // 會話都收完才放：放得太早，收尾期間 lib 新開的 UDP socket 會走回 VPN
                lease?.release()
            }
        }
    }

    companion object {
        /**
         * 整條流程的上限（16 §4）。
         *
         * 打洞本身最壞會跑到約 30 秒 ×2 次嘗試，PSN regist 那一步 lib 自己等 10 秒
         * （`session.c:475` 的 `chiaki_cond_timedwait_pred`），所以 60 秒是「正常情況一定夠、
         * 壞掉的情況不會讓使用者盯著轉圈超過一分鐘」的折衷。
         *
         * 注意它擋不住**正在進行中的原生阻塞呼叫**：協程逾時只在下一個可取消的暫停點生效，
         * `punch_hole` 沒返回之前誰都打不斷它（10 §1.2）。所以實際回來的時間可能略超過。
         */
        const val REGISTER_TIMEOUT_MS: Long = 60_000L

        /** `ChiakiConnectInfo.regist_key` 的長度；JNI 會檢查，長度不對直接 INVALID_DATA。 */
        private const val REGIST_KEY_SIZE = 16

        /** `ChiakiConnectInfo.morning` 的長度。 */
        private const val MORNING_SIZE = 16
    }
}
