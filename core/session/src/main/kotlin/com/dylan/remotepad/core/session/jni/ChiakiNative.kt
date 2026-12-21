package com.dylan.remotepad.core.session.jni

import java.nio.ByteBuffer

/*
 * ============================================================================
 *  JNI 契約（Kotlin ⇄ native/jni）
 * ============================================================================
 *
 * 這個檔案是 Kotlin 與 C 之間唯一的介面。C 端的函式名由 JNI 命名規則決定：
 *   Java_com_dylan_remotepad_core_session_jni_ChiakiNative_<methodName>
 * 回呼類別由 native 以 FindClass / GetMethodID 反射取得，所以：
 *   1. 這個 package 下所有類別與方法都在 consumer-rules.pro 被 keep，不得改名。
 *   2. 改任何簽章都要同步改 native/jni 對應的 C 程式碼，反之亦然。
 *   3. 回呼一律在 native 執行緒上被呼叫（探索執行緒、會話執行緒、視訊接收執行緒）。
 *      實作方必須自行切執行緒，不可在回呼裡直接動 UI，也不可長時間阻塞
 *      （視訊回呼阻塞會直接拖慢串流）。
 *
 * 所有整數常數對應 chiaki-ng lib/include/chiaki 下各個 header 的 enum，值不可改。
 */

/** 建立 native 物件的回傳槽：errorCode 為 ChiakiErrorCode，ptr 為 native 指標（0 表示失敗）。 */
internal class CreateResult(
    @JvmField var errorCode: Int = 0,
    @JvmField var ptr: Long = 0L,
)

/** ChiakiTarget（common.h）。 */
internal object NativeTarget {
    const val PS4_UNKNOWN = 0
    const val PS4_8 = 800
    const val PS4_9 = 900
    const val PS4_10 = 1000
    const val PS5_UNKNOWN = 1_000_000
    const val PS5_1 = 1_000_100
}

/** ChiakiCodec（common.h）。 */
internal object NativeCodec {
    const val H264 = 0
    const val H265 = 1
    const val H265_HDR = 2
}

/** ChiakiVideoResolutionPreset / ChiakiVideoFPSPreset（session.h）。 */
internal object NativeVideoPreset {
    const val RES_360P = 1
    const val RES_540P = 2
    const val RES_720P = 3
    const val RES_1080P = 4
    const val FPS_30 = 30
    const val FPS_60 = 60
}

/** ChiakiDisableAudioVideo（takion.h）。 */
internal object NativeDisableAv {
    const val NONE = 0
    const val AUDIO = 1
    const val VIDEO = 2
    const val AUDIO_VIDEO = 3
}

/** ChiakiDiscoveryHostState（discovery.h）。 */
internal object NativeHostState {
    const val UNKNOWN = 0
    const val READY = 1
    const val STANDBY = 2
}

/** ChiakiQuitReason（session.h），順序即值。 */
internal object NativeQuitReason {
    const val NONE = 0
    const val STOPPED = 1
    const val SESSION_REQUEST_UNKNOWN = 2
    const val SESSION_REQUEST_CONNECTION_REFUSED = 3
    const val SESSION_REQUEST_RP_IN_USE = 4
    const val SESSION_REQUEST_RP_CRASH = 5
    const val SESSION_REQUEST_RP_VERSION_MISMATCH = 6
    const val CTRL_UNKNOWN = 7
    const val CTRL_CONNECT_FAILED = 8
    const val CTRL_CONNECTION_REFUSED = 9
    const val STREAM_CONNECTION_UNKNOWN = 10
    const val STREAM_CONNECTION_REMOTE_DISCONNECTED = 11
    const val STREAM_CONNECTION_REMOTE_SHUTDOWN = 12
    const val PSN_REGIST_FAILED = 13

    /**
     * 不在 chiaki-ng 的 enum 裡：JNI 看到主機回 Application Reason 0x80108b12（遠端遊玩沒開）時
     * 把 SESSION_REQUEST_UNKNOWN 換成這個值（`jni_common.h` 的 RP_QUIT_REASON_REMOTE_PLAY_DISABLED）。
     */
    const val REMOTE_PLAY_DISABLED = 100
}

/** ChiakiRegistEventType（regist.h）。 */
internal object NativeRegistStatus {
    const val CANCELED = 0
    const val FAILED = 1
    const val SUCCESS = 2
}

/** ChiakiHolepunchConsoleType（remote/holepunch.h）。 */
internal object NativeHolepunchConsoleType {
    const val PS4 = 0
    const val PS5 = 1
}

/** ChiakiHolepunchPortType（remote/holepunch.h）。 */
internal object NativeHolepunchPortType {
    const val CTRL = 0
    const val DATA = 1
}

/** ChiakiHolepunchDeviceInfo.device_uid 的長度（holepunch.h:73）。 */
internal const val NATIVE_CONSOLE_UID_SIZE: Int = 32

/**
 * PSN 上的一台主機（ChiakiHolepunchDeviceInfo）。
 *
 * [name] 是主機暱稱，**不是識別碼**：同名主機會撞，使用者在主機上改名也會讓對應失效。
 * [uid] 才是 `holepunchSessionStart` 要的 32 bytes。
 */
internal class NativeHolepunchDevice(
    @JvmField val type: Int,
    @JvmField val name: String,
    @JvmField val uid: ByteArray,
    @JvmField val remotePlayEnabled: Boolean,
)

/** ChiakiLogLevel（log.h）位元遮罩。 */
internal object NativeLogLevel {
    const val ERROR = 1 shl 0
    const val WARNING = 1 shl 1
    const val INFO = 1 shl 2
    const val VERBOSE = 1 shl 3
    const val DEBUG = 1 shl 4
    const val ALL = (1 shl 5) - 1
}

/** ChiakiControllerButton（controller.h）位元。 */
internal object NativeButton {
    const val CROSS = 1 shl 0
    const val MOON = 1 shl 1
    const val BOX = 1 shl 2
    const val PYRAMID = 1 shl 3
    const val DPAD_LEFT = 1 shl 4
    const val DPAD_RIGHT = 1 shl 5
    const val DPAD_UP = 1 shl 6
    const val DPAD_DOWN = 1 shl 7
    const val L1 = 1 shl 8
    const val R1 = 1 shl 9
    const val L3 = 1 shl 10
    const val R3 = 1 shl 11
    const val OPTIONS = 1 shl 12
    const val SHARE = 1 shl 13
    const val TOUCHPAD = 1 shl 14
    const val PS = 1 shl 15

    /** 觸控板座標空間（chiaki controller.c 使用的 DualShock 4 解析度）。 */
    const val TOUCHPAD_WIDTH = 1920
    const val TOUCHPAD_HEIGHT = 942
    /** CHIAKI_CONTROLLER_TOUCHES_MAX */
    const val TOUCHES_MAX = 2
}

// ---------------------------------------------------------------------------
// 回呼介面：由 core-session 內部實作，native 持 global ref 直到對應物件被 free。
// ---------------------------------------------------------------------------

/** 全域 log 出口。native 同時也會寫 logcat（tag "RemotePadNative"）。 */
internal interface NativeLogSink {
    fun onLog(level: Int, message: String)
}

/**
 * 探索結果。native 以建構子
 *   (ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)V
 * 建立。欄位順序與 ChiakiDiscoveryHost 一致；字串可為 null。
 */
internal class NativeDiscoveredHost(
    @JvmField val state: Int,
    @JvmField val hostAddr: String?,
    @JvmField val systemVersion: String?,
    @JvmField val deviceDiscoveryProtocolVersion: String?,
    @JvmField val hostName: String?,
    @JvmField val hostType: String?,
    @JvmField val hostId: String?,
    @JvmField val runningAppTitleId: String?,
    @JvmField val runningAppName: String?,
    @JvmField val hostRequestPort: Int,
)

internal interface NativeDiscoveryCallback {
    /** 每次 ping 週期後回報目前所有已知主機（含剛消失前的）。 */
    fun onHostsUpdated(hosts: Array<NativeDiscoveredHost>)
}

/**
 * 配對成功的主機。native 以建構子
 *   (ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[BLjava/lang/String;[BI[BI)V
 * 建立。rpRegistKey 固定 16 bytes（含尾端 0 填充）、rpKey 固定 16 bytes、serverMac 6 bytes。
 */
internal class NativeRegisteredHost(
    @JvmField val target: Int,
    @JvmField val apSsid: String,
    @JvmField val apBssid: String,
    @JvmField val apKey: String,
    @JvmField val apName: String,
    @JvmField val serverMac: ByteArray,
    @JvmField val serverNickname: String,
    @JvmField val rpRegistKey: ByteArray,
    @JvmField val rpKeyType: Int,
    @JvmField val rpKey: ByteArray,
    @JvmField val consolePin: Int,
)

internal interface NativeRegistCallback {
    /** status 為 [NativeRegistStatus]；只有 SUCCESS 時 host 非 null。呼叫後 native 不再引用此回呼。 */
    fun onRegistFinished(status: Int, host: NativeRegisteredHost?)
}

/**
 * 會話連線參數。native 以 GetFieldID 讀取（欄位名與型別不可改）。
 * registKey 與 morning 各 16 bytes；psnAccountId 為 8 bytes 或 null（僅 autoRegist 需要）。
 */
internal class NativeConnectInfo(
    @JvmField val ps5: Boolean,
    @JvmField val host: String,
    @JvmField val registKey: ByteArray,
    @JvmField val morning: ByteArray,
    @JvmField val width: Int,
    @JvmField val height: Int,
    @JvmField val maxFps: Int,
    /** kbps，與 chiaki_connect_video_profile_preset 一致（720p 預設 10000）。 */
    @JvmField val bitrate: Int,
    /** [NativeCodec] */
    @JvmField val codec: Int,
    @JvmField val videoProfileAutoDowngrade: Boolean,
    @JvmField val enableDualSense: Boolean,
    /** [NativeDisableAv]；控制器模式傳 AUDIO_VIDEO。 */
    @JvmField val disableAudioVideo: Int,
    @JvmField val autoRegist: Boolean,
    @JvmField val psnAccountId: ByteArray?,
    @JvmField val packetLossMax: Double,
    @JvmField val enableIdrOnFecFailure: Boolean,
    /**
     * 已經打通 CTRL 通道的 `ChiakiHolepunchSession` 指標（0 表示區網直連）。
     *
     * **交出這個指標等於交出所有權**：chiaki_session_init 與 chiaki_session_fini 都會自己
     * 呼叫 `chiaki_holepunch_session_fini`（session.c:279、297），所以 Kotlin 端交出之後
     * 不能再 fini 一次。相關約定見 [com.dylan.remotepad.core.session.HolepunchSession.detach]。
     */
    @JvmField val holepunchPtr: Long = 0L,
)

/**
 * 會話事件與媒體回呼。所有方法都在 native 執行緒上呼叫。
 */
internal interface NativeSessionCallback {
    fun onConnected()
    fun onLoginPinRequest(pinIncorrect: Boolean)
    /** reason 為 [NativeQuitReason]；reasonString 為主機附帶的原因，可為 null。之後不再有任何回呼。 */
    fun onQuit(reason: Int, reasonString: String?)
    fun onRumble(left: Int, right: Int)
    /** typeLeft / typeRight 為 DualSense 扳機效果類型，left / right 各 10 bytes 參數。 */
    fun onTriggerEffects(typeLeft: Int, typeRight: Int, left: ByteArray, right: ByteArray)
    fun onLedColor(r: Int, g: Int, b: Int)
    fun onPlayerIndex(index: Int)
    fun onMotionReset()
    /** 觸覺與扳機強度（0 到 3 的等級，見 ChiakiDualSenseEffectIntensity）。 */
    fun onIntensity(haptic: Int, trigger: Int)
    fun onNicknameReceived(nickname: String)
    fun onVideoFecFailure(frameIndex: Int, idrRequestSent: Boolean)

    /**
     * 一個完整視訊存取單元（可能含多個 NAL，Annex-B 起始碼）。
     * [buffer] 是 direct ByteBuffer，包住 native 記憶體，只在本次呼叫期間有效，離開前必須拷貝。
     * 回傳 false 代表沒送進解碼器，native 會回報 corrupt frame 並請求 IDR。
     */
    fun onVideoSample(buffer: ByteBuffer, size: Int, framesLost: Int, frameRecovered: Boolean): Boolean

    /**
     * 音訊格式確定（串流開始或變更時一次）。音訊播放本身在 native 以 libopus + Oboe 完成，
     * 這裡只是通知，Kotlin 不需要處理 PCM。
     */
    fun onAudioSettings(channels: Int, sampleRate: Int)

    /**
     * DATA 通道的打洞進度。chiaki-lib 在打之前（finished = false）與打之後（finished = true）
     * 各回報一次（session.c:571-589），這是「[4/4] 建立直連」唯一的進度來源。
     *
     * CTRL 通道不會走這裡：那一段是我們自己呼叫 punchHole 完成的。
     */
    fun onHolepunch(finished: Boolean)

    /**
     * 免 PIN 註冊成功（16 §4）。
     *
     * 只有 [NativeConnectInfo.autoRegist] 為 true 的會話才會收到：lib 用 `psnAccountId` 加上
     * holepunch 的 regist info 對主機做一次 PSN regist（`session.c:461-486`，`pin = 0`），
     * 成功後發這個事件，緊接著以 `CHIAKI_QUIT_REASON_STOPPED` 結束會話、不進串流。
     *
     * 帶回來的是與 PIN 配對完全相同的 [NativeRegisteredHost]。
     */
    fun onAutoRegistered(host: NativeRegisteredHost)

    /**
     * 主機回報畫面上的內容不允許遠端遊玩（`cantDisplay = true`）或已經恢復（`false`），27 A3。
     *
     * 來自 ctrl 的 display sink（`ctrl.c:995`、`1005`、`1467`），在 ctrl 執行緒上呼叫。
     * 連線回應帶 `RP-Prohibit` 時那一次 true 發生在 [onConnected] **之前**；
     * 串流中切到受保護的 app（例如影片串流 app）是 DISPLAYB，回到可串流的畫面是 DISPLAYA 的 false。
     * 恢復不一定會報：chiaki 只在 DISPLAYA 的條件成立時才送 false。
     */
    fun onCantDisplay(cantDisplay: Boolean)
}

// ---------------------------------------------------------------------------
// native 進入點
// ---------------------------------------------------------------------------

internal object ChiakiNative {

    init {
        System.loadLibrary("remotepad-jni")
    }

    // ---- lib ----

    /** ChiakiErrorCode → 文字。 */
    @JvmStatic external fun errorCodeToString(code: Int): String

    /** 原生 libcurl 用的 CA 檔路徑（PEM）；要在任何 PSN 呼叫之前設好（NativeTrustStore）。 */
    @JvmStatic external fun setCurlCaBundlePath(path: String?)
    @JvmStatic external fun quitReasonToString(reason: Int): String
    @JvmStatic external fun quitReasonIsError(reason: Int): Boolean
    /** chiaki_rp_version_string(target)，供 02 §3 對照與日後 Remote Config 比對；未知 target 回 null。 */
    @JvmStatic external fun rpVersionString(target: Int): String?
    /** chiaki_connect_video_profile_preset → [width, height, maxFps, bitrateKbps]。 */
    @JvmStatic external fun videoProfilePreset(resolutionPreset: Int, fpsPreset: Int): IntArray
    /** 設定全域 log 出口與等級遮罩（[NativeLogLevel]）；sink 傳 null 只寫 logcat。 */
    @JvmStatic external fun setLogSink(sink: NativeLogSink?, levelMask: Int)

    /**
     * VERBOSE 旁聽開關（jni_log.c）：打開時在 [setLogSink] 的遮罩上額外疊 VERBOSE，那些行只轉給 sink、
     * 永遠不寫 logcat。VERBOSE 帶著 token 與金鑰，只能由 `NativeLog.captureVerbose` 經手。
     */
    @JvmStatic external fun setVerboseCapture(enabled: Boolean)

    // ---- 遠端路由（rp_curl_ca.c、rp_net_bypass.c）----

    /**
     * PSN 信令代理（libcurl 代理字串，如 `socks5h://127.0.0.1:7890`）；null 或空字串＝清除。
     * 只影響之後才建立的 curl handle。由 `RemoteUdpBypass` 跟著 lease 設與清。
     */
    @JvmStatic external fun setSignalProxy(proxy: String?)

    /**
     * 之後建立的 UDP socket 要綁的網路（`Network.getNetworkHandle()`），0＝關掉；[ifName] 是那個網路的
     * 介面名稱，用來把它排到 getifaddrs 的最前面。打開時計數歸零。由 `RemoteUdpBypass` 呼叫。
     */
    @JvmStatic external fun setUdpBypassNetwork(handle: Long, ifName: String?)

    /**
     * 連往私有網段的 TCP（本地會話請求、控制通道、配對）要不要也綁到 [setUdpBypassNetwork] 的網路。
     * 只有 debug 的本地區網直連會開；沒設網路時沒有作用。由 `RemoteUdpBypass` 呼叫。
     */
    @JvmStatic external fun setLanTcpBypass(enabled: Boolean)

    /** `[成功綁定次數, 失敗次數, 最後一次失敗的 errno]`。 */
    @JvmStatic external fun udpBypassStats(): IntArray

    // ---- discovery（chiaki_discovery_service）----

    /**
     * 建立並啟動探索服務。sendAddr 一般為 "255.255.255.255"（廣播；native 會同時送 PS4 987 與 PS5 9302），
     * 或指定主機 IP 做單播探測。hostsMax 建議 16，hostDropPings 3，pingMs 500。
     */
    @JvmStatic external fun discoveryServiceCreate(
        result: CreateResult,
        hostsMax: Int,
        hostDropPings: Long,
        pingMs: Long,
        sendAddr: String,
        callback: NativeDiscoveryCallback,
    )
    @JvmStatic external fun discoveryServiceFree(ptr: Long)
    /**
     * 送喚醒封包（chiaki_discovery_wakeup，一次性，不需要服務）。
     * userCredential 為 rp_regist_key 前 8 bytes 以十六進位字串解讀成的 64 位整數。回傳 ChiakiErrorCode。
     */
    @JvmStatic external fun discoveryWakeup(host: String, userCredential: Long, ps5: Boolean): Int

    // ---- regist（配對）----

    /**
     * 開始配對。target 為 [NativeTarget]；psnOnlineId 非 null 時用 Online ID（舊 PS4 韌體），
     * 否則用 psnAccountId（8 bytes，PS4 8.0+ 與 PS5 必須）。pin 為 8 位數 PIN；
     * consolePin 為主機設有開機密碼時的 4 位數主機密碼，沒有就傳 0。
     * 結果由 callback.onRegistFinished 回報；成功或失敗後仍須呼叫 registFree 釋放。
     */
    @JvmStatic external fun registStart(
        result: CreateResult,
        target: Int,
        host: String,
        broadcast: Boolean,
        psnOnlineId: String?,
        psnAccountId: ByteArray?,
        pin: Int,
        consolePin: Int,
        callback: NativeRegistCallback,
    )
    @JvmStatic external fun registStop(ptr: Long)
    @JvmStatic external fun registFree(ptr: Long)

    // ---- holepunch（遠端連線的打洞，07 §3.2）----
    //
    // 這一組全部是阻塞呼叫，而且 sessionCreate／sessionStart／punchHole 的逾時分別是
    // 30s / 30s / 20 次重試（07 §7.3），必須在 IO dispatcher 上跑。
    // 呼叫順序、取消與生命週期在 HolepunchSession 裡，不要在別的地方重新拼一次。

    /**
     * 建立打洞會話。token 必須是**帶 duid 授權**換來的、而且剛刷新過（holepunch.h:177-186）。
     * 這個呼叫不驗 token，token 有問題要等 [holepunchSessionCreate] 打 PSN 時才會回報錯誤碼。
     */
    @JvmStatic external fun holepunchSessionInit(result: CreateResult, token: String)

    /**
     * 釋放打洞會話。**只有在指標還沒交給 sessionCreate 時才能呼叫**——
     * 交出去之後由 chiaki_session_fini 負責（檔頭的生命週期說明）。
     */
    @JvmStatic external fun holepunchSessionFini(ptr: Long)

    /** 埠猜測開關（07 §3.6）；預設關，只在探測到隨機埠分配或首次失敗後打開。 */
    @JvmStatic external fun holepunchSetPortGuessing(ptr: Long, enabled: Boolean)

    /** 猜測埠數量；0 維持原生預設 75。 */
    @JvmStatic external fun holepunchSetPortGuessingPorts(ptr: Long, count: Int)

    /** 同時開幾個本地 socket；0 維持原生預設 250。低階裝置上調小可以省資源。 */
    @JvmStatic external fun holepunchSetPortGuessingSocks(ptr: Long, count: Int)

    /**
     * 列出 PSN 帳號下可以遠端遊玩的主機；失敗回 null。
     *
     * [errorOut] 至少要 1 個元素，原生端把 ChiakiErrorCode 寫進 `errorOut[0]`（成功寫 0）。
     * 這個出參是 10 §1.4 加的：只看 null 分不出「token 被拒」（`HTTP_NONOK`）與「連不上 PSN」
     * （`NETWORK`），呼叫端就只能一律叫使用者重新登入。
     *
     * 原生端在同一次呼叫裡就把 C 陣列釋放掉，回來的 Java 陣列是獨立的一份，
     * 所以不需要（也沒有）對應的 free 函式。
     */
    @JvmStatic external fun holepunchListDevices(
        errorOut: IntArray,
        token: String,
        consoleType: Int,
    ): Array<NativeHolepunchDevice>?

    /** 順手試 UPnP；失敗不致命（後面還有打洞與手動埠轉發）。回傳 ChiakiErrorCode。 */
    @JvmStatic external fun holepunchUpnpDiscover(ptr: Long): Int

    /**
     * 同 [holepunchUpnpDiscover]，但回傳有沒有找到閘道：1 找到、0 沒找到、-1 不知道
     * （呼叫失敗、同時有別的探索、或 log 等級聽不到）。判斷方式見 jni_holepunch.c。
     */
    @JvmStatic external fun holepunchUpnpDiscoverGateway(ptr: Long): Int

    /** 在 PSN 上建立遠端會話。 */
    @JvmStatic external fun holepunchSessionCreate(ptr: Long): Int

    /** CTRL 通道的 OFFER 訊息；DATA 通道那一次由 chiaki-lib 內部自己做。 */
    @JvmStatic external fun holepunchCreateOffer(ptr: Long): Int

    /**
     * 指定要連哪一台主機。[consoleUid] 必須是 32 bytes，而且是 **PSN 上的主機識別碼**
     * （來自 holepunchListDevices），不是客戶端的 duid。傳錯的症狀是 session_start 逾時。
     */
    @JvmStatic external fun holepunchSessionStart(
        ptr: Long,
        consoleUid: ByteArray,
        consoleType: Int,
    ): Int

    /** portType 為 [NativeHolepunchPortType]。 */
    @JvmStatic external fun holepunchPunchHole(ptr: Long, portType: Int): Int

    /** 中斷正在進行的建立會話／打洞（使用者按取消）。stopThread 為 true 時該會話之後不能再使用。 */
    @JvmStatic external fun holepunchCancel(ptr: Long, stopThread: Boolean)

    /**
     * 取回打洞過程中量到的埠分配行為：`out[0]` 是增量，`outRandom[0]` 是否隨機。
     * 回傳 false 代表會話指標無效，兩個輸出陣列不會被寫入。
     */
    @JvmStatic external fun holepunchGetStunAllocation(
        ptr: Long,
        out: IntArray,
        outRandom: BooleanArray,
    ): Boolean

    // ---- UPnP 埠映射（07 §4.1）----
    //
    // 「有沒有 UPnP」不是錯誤而是一種常見狀態（行動網路、公司網路、多數 CGNAT 都沒有），
    // 所以 discover 一律回一個 handle，閘道狀態用 upnpIgdStatus 讀；回傳 0 才是配置失敗。

    /** 找路由器並取得 IGD。回傳 UPNP_GetValidIGD 的狀態：0 找不到、1 可用。 */
    @JvmStatic external fun upnpDiscover(result: CreateResult)
    @JvmStatic external fun upnpIgdStatus(ptr: Long): Int

    /** 路由器在區網這一側的位址。 */
    @JvmStatic external fun upnpLanAddress(ptr: Long): String?

    /** 路由器自己回報的 WAN 位址；與 STUN 結果不同就是 CGNAT 的第二個訊號（07 §6.2）。 */
    @JvmStatic external fun upnpWanAddress(ptr: Long): String?

    /** 實際查詢目前對外的 IP；失敗或路由器也沒拿到時回 null。 */
    @JvmStatic external fun upnpExternalIp(ptr: Long): String?

    /**
     * 加一條埠映射。leaseSeconds 是租期秒數（不要傳 0，那是永久映射）。
     * 回傳 UPNP_AddPortMapping 的原始錯誤碼，0 是成功；718 是埠被佔用、725 是路由器不吃租期。
     */
    @JvmStatic external fun upnpAddMapping(
        ptr: Long,
        protocol: String,
        externalPort: Int,
        internalPort: Int,
        internalClient: String,
        description: String,
        leaseSeconds: Int,
    ): Int

    /** 撤銷一條映射；回傳原始錯誤碼，0 是成功。 */
    @JvmStatic external fun upnpDeleteMapping(ptr: Long, protocol: String, externalPort: Int): Int

    @JvmStatic external fun upnpFree(ptr: Long)

    // ---- session（控制器會話與串流會話共用；差別只在 disableAudioVideo）----

    @JvmStatic external fun sessionCreate(result: CreateResult, info: NativeConnectInfo, callback: NativeSessionCallback)
    /** 必須在 sessionStop 之後、sessionJoin 回來之後呼叫；會釋放 callback 的 global ref。 */
    @JvmStatic external fun sessionFree(ptr: Long)
    @JvmStatic external fun sessionStart(ptr: Long): Int

    /**
     * 會話統計 `[rttUs, bitrateKbps, packetsReceived, packetsLost]`（02 §4 的效能疊層）。
     *
     * 封包數是**自上次呼叫以來**的區間值（原生端讀完就重置），所以呼叫端要固定頻率問，
     * 例如每秒一次。回傳 null 代表指標無效。
     */
    @JvmStatic external fun sessionStats(ptr: Long): LongArray?
    @JvmStatic external fun sessionStop(ptr: Long): Int
    @JvmStatic external fun sessionJoin(ptr: Long): Int

    /**
     * 設定完整控制器狀態（native 會與上一次比較，只在有變化時上行）。
     * buttons 為 [NativeButton] 位元遮罩；l2 / r2 0..255；搖桿 -32768..32767（Y 軸向下為正，與 DualShock 一致）。
     * touches 長度 6：[id0, x0, y0, id1, x1, y1]，id 為 -1 表示無觸點；座標在 TOUCHPAD_WIDTH × TOUCHPAD_HEIGHT 空間。
     * motion 長度 10：[gyroX, gyroY, gyroZ, accelX, accelY, accelZ, orientX, orientY, orientZ, orientW]；
     * 沒有感測器時傳 [0,0,0, 0,1,0, 0,0,0,1]。
     */
    @JvmStatic external fun sessionSetControllerState(
        ptr: Long,
        buttons: Int,
        l2: Int,
        r2: Int,
        leftX: Int,
        leftY: Int,
        rightX: Int,
        rightY: Int,
        touches: IntArray,
        motion: FloatArray,
    )
    @JvmStatic external fun sessionSetLoginPin(ptr: Long, pin: String): Int
    @JvmStatic external fun sessionRequestIdr(ptr: Long): Int
    /** 讓主機進入休眠（chiaki_session_goto_bed）。 */
    @JvmStatic external fun sessionGoToBed(ptr: Long): Int
    /** 回主機主畫面（chiaki_session_go_home）。 */
    @JvmStatic external fun sessionGoHome(ptr: Long): Int
    /** 音訊輸出靜音（native Oboe 端），不影響會話。 */
    @JvmStatic external fun sessionSetAudioMuted(ptr: Long, muted: Boolean)

    // ---- 直播的遊戲聲分路（docs/28 §7.4；native/jni/audio_tap.*）----

    /**
     * 開關遊戲聲分路。打開時清空環；回傳 false 表示這個會話沒有音訊（控制器模式）。
     * 必須跟 [sessionReadAudioTap] 與 [sessionFree] 互斥（RemoteSession 的 lock）。
     */
    @JvmStatic external fun sessionSetAudioTapEnabled(ptr: Long, enabled: Boolean): Boolean

    /**
     * 不阻塞地取走分路裡的 PCM16（LE、聲道交錯），寫到 direct [buffer] 的 [offset] 起、最多 [maxBytes]。
     * 回傳拷了幾個位元組（`2 * channels` 的倍數）；沒開、沒資料回 0。不動 buffer 的 position。
     * 單讀：同一時間只能有一條執行緒呼叫。
     */
    @JvmStatic external fun sessionReadAudioTap(ptr: Long, buffer: ByteBuffer, offset: Int, maxBytes: Int): Int

    // ---- 麥克風（02 §5：48kHz、480 樣本一幀，Opus 編碼在原生層）----

    /**
     * 開啟麥克風通道：建立 opus encoder 並向主機送 connect microphone。
     * 只能在會話已連線後呼叫；channels 為 1 或 2。回傳 ChiakiErrorCode。
     */
    @JvmStatic external fun sessionMicrophoneStart(ptr: Long, channels: Int): Int
    /** 送一幀 PCM16：長度必須是 480 × channels 個樣本，交錯排列；未開啟時忽略。 */
    @JvmStatic external fun sessionMicrophoneFrame(ptr: Long, pcm: ShortArray)
    @JvmStatic external fun sessionMicrophoneStop(ptr: Long)
    /** 告訴主機麥克風靜音狀態（主機端顯示用），不影響是否送幀。 */
    @JvmStatic external fun sessionSetMicrophoneMuted(ptr: Long, muted: Boolean): Int
}
