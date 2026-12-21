package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.CreateResult
import com.dylan.remotepad.core.session.jni.NativeConnectInfo
import com.dylan.remotepad.core.session.jni.NativeDisableAv
import com.dylan.remotepad.core.session.jni.NativeRegisteredHost
import com.dylan.remotepad.core.session.jni.NativeSessionCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/** 會話用途。控制器模式不收音視訊，省頻寬也省電。 */
enum class SessionMode {
    /** 只當手柄用：關閉音訊與視訊。 */
    CONTROLLER,

    /** 完整串流。 */
    STREAM,
    ;

    internal val disableAudioVideo: Int
        get() = if (this == CONTROLLER) NativeDisableAv.AUDIO_VIDEO else NativeDisableAv.NONE
}

/**
 * 建立會話所需的全部參數。
 *
 * [registKey] 與 [morning] 來自配對結果（[RegisteredHost.rpRegistKey] 與 [RegisteredHost.rpKey]），
 * 各 16 bytes。
 */
data class ConnectInfo(
    val host: String,
    val isPs5: Boolean,
    val registKey: ByteArray,
    val morning: ByteArray,
    val videoProfile: VideoProfile,
    val mode: SessionMode,
    val enableDualSense: Boolean = false,
    val autoRegist: Boolean = false,
    val psnAccountId: ByteArray? = null,
    /** 超過這個丟包率就自動降畫質（需 [videoProfileAutoDowngrade]）。 */
    val packetLossMax: Double = DEFAULT_PACKET_LOSS_MAX,
    val enableIdrOnFecFailure: Boolean = true,
    /**
     * 已經打通 CTRL 通道的 `ChiakiHolepunchSession` 指標；0 表示走區網直連（07 §3.2）。
     *
     * **這是所有權的交接點**：值傳進來之後由 chiaki-lib 負責釋放，Kotlin 端不能再 fini
     * （見 [HolepunchSession.detach] 與 `native/jni/jni_holepunch.c` 的檔頭說明）。
     */
    val holepunchPtr: Long = 0L,
    val videoProfileAutoDowngrade: Boolean = true,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ConnectInfo) return false
        return host == other.host &&
            isPs5 == other.isPs5 &&
            registKey.contentEquals(other.registKey) &&
            morning.contentEquals(other.morning) &&
            videoProfile == other.videoProfile &&
            mode == other.mode &&
            enableDualSense == other.enableDualSense &&
            autoRegist == other.autoRegist &&
            (psnAccountId?.contentEquals(other.psnAccountId ?: ByteArray(0)) ?: (other.psnAccountId == null)) &&
            packetLossMax == other.packetLossMax &&
            enableIdrOnFecFailure == other.enableIdrOnFecFailure &&
            videoProfileAutoDowngrade == other.videoProfileAutoDowngrade &&
            holepunchPtr == other.holepunchPtr
    }

    override fun hashCode(): Int {
        var result = host.hashCode()
        result = 31 * result + isPs5.hashCode()
        result = 31 * result + registKey.contentHashCode()
        result = 31 * result + morning.contentHashCode()
        result = 31 * result + videoProfile.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + (psnAccountId?.contentHashCode() ?: 0)
        return result
    }

    companion object {
        const val DEFAULT_PACKET_LOSS_MAX: Double = 0.05
    }
}

/**
 * 一次遠端會話（控制器或串流）。
 *
 * 執行緒規則：所有原生回呼先進 [events] / [state] 的緩衝，外部只在自己的 dispatcher 上收；
 * 唯一的例外是視訊樣本，它必須同步回傳布林值，因此直接轉給 [VideoSink]。
 *
 * 生命週期：[start] → 收事件 → [close]。一個實例只能用一次。
 *
 * @param proState 免費層畫質硬約束的來源；建構時就把 profile 夾好（02 §9、04 §5.5）。
 * @param formFactor 裝置形態。TV 串流收費且未購買時會話建不起來（01 §3、06 §9）；
 *   控制器模式不看這個值——TV 本來就沒有控制器入口，手機的控制器也一直是免費的。
 * @param gates 功能目錄（17 D10）：畫質與 TV 串流收不收費由它決定；預設 [ProGates.Current]，現在都免費。
 * @throws ProRequiredException TV 串流收費且未購買卻要建串流會話。
 */
class RemoteSession(
    connectInfo: ConnectInfo,
    private val videoSink: VideoSink? = null,
    proState: ProStateProvider = ProStateProvider.Free,
    freeTierCap: FreeTierCap = FreeTierCap.Default,
    formFactor: FormFactor = FormFactor.PHONE,
    gates: ProGates = ProGates.Current,
) {

    init {
        // 放在所有欄位之前：丟出去的時候還沒碰到任何原生資源，呼叫端不必收拾半個物件
        if (connectInfo.mode == SessionMode.STREAM && !StreamPolicy.canStartStream(formFactor, proState, gates)) {
            throw ProRequiredException(PaywallSource.TV)
        }
    }

    /** 實際生效的畫質，已經過 [StreamPolicy.enforce]。 */
    val videoProfile: VideoProfile = StreamPolicy.enforce(connectInfo.videoProfile, proState, freeTierCap, gates)

    private val connectInfo: ConnectInfo = connectInfo.copy(videoProfile = videoProfile)

    private val lock = Any()
    private var ptr: Long = 0L
    private var closed = false

    @Volatile
    private var lastControllerState: ControllerState? = null

    // 遊戲聲分路（docs/28 §7.4）。activeTap 只在 lock 裡寫（讀 ptr 前也在 lock 裡讀），
    // volatile 是給 sampleRate／channels 的 getter 不拿鎖用；格式由 onAudioSettings 寫、任何執行緒讀
    @Volatile
    private var activeTap: AudioTapImpl? = null

    @Volatile
    private var audioChannels: Int = 0

    @Volatile
    private var audioSampleRate: Int = 0

    private val _events = MutableSharedFlow<SessionEvent>(
        replay = 0,
        extraBufferCapacity = EVENT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 會話事件流。 */
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)

    /** 會話狀態。 */
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _cantDisplay = MutableStateFlow(false)

    /**
     * 主機這一刻是不是在顯示不能串流的內容（27 A3）。
     *
     * 與 [SessionEvent.CantDisplay] 同源，但這是狀態：`RP-Prohibit` 那一次發生在連線階段、
     * 比 [SessionEvent.Connected] 還早，晚一步訂閱 [events] 的畫面會漏掉，讀這裡不會。
     * 會話結束（含建立失敗）時歸零；新的 [RemoteSession] 從 false 開始，重連自然歸零。
     */
    val cantDisplay: StateFlow<Boolean> = _cantDisplay.asStateFlow()

    /** 原生回呼的唯一實作；internal 給單測直接餵回呼，不必載入原生庫。 */
    internal val callback: NativeSessionCallback = object : NativeSessionCallback {
        override fun onConnected() {
            _state.value = SessionState.Connected
            emit(SessionEvent.Connected)
        }

        override fun onLoginPinRequest(pinIncorrect: Boolean) =
            emit(SessionEvent.LoginPinRequest(pinIncorrect))

        override fun onQuit(reason: Int, reasonString: String?) {
            val quitReason = QuitReason.fromNative(reason)
            // 先歸零再報結束：收到 Quit 的一方讀 cantDisplay 時不會看到上一場留下的 true
            _cantDisplay.value = false
            _state.value = SessionState.Stopped(quitReason, reasonString)
            emit(SessionEvent.Quit(quitReason, reasonString))
        }

        override fun onRumble(left: Int, right: Int) = emit(SessionEvent.Rumble(left, right))

        override fun onTriggerEffects(typeLeft: Int, typeRight: Int, left: ByteArray, right: ByteArray) =
            emit(SessionEvent.TriggerEffects(typeLeft, typeRight, left, right))

        override fun onLedColor(r: Int, g: Int, b: Int) = emit(SessionEvent.LedColor(r, g, b))

        override fun onPlayerIndex(index: Int) = emit(SessionEvent.PlayerIndex(index))

        override fun onMotionReset() = emit(SessionEvent.MotionReset)

        override fun onIntensity(haptic: Int, trigger: Int) = emit(SessionEvent.Intensity(haptic, trigger))

        override fun onNicknameReceived(nickname: String) = emit(SessionEvent.Nickname(nickname))

        override fun onVideoFecFailure(frameIndex: Int, idrRequestSent: Boolean) =
            emit(SessionEvent.VideoFecFailure(frameIndex, idrRequestSent))

        override fun onVideoSample(
            buffer: ByteBuffer,
            size: Int,
            framesLost: Int,
            frameRecovered: Boolean,
        ): Boolean {
            val sink = videoSink ?: return false
            val length = minOf(size, buffer.capacity())
            if (length <= 0) return false
            buffer.clear()
            buffer.limit(length)
            return sink.onVideoSample(buffer, framesLost, frameRecovered)
        }

        override fun onAudioSettings(channels: Int, sampleRate: Int) {
            // 先記格式再發事件：分路的 sampleRate／channels 從這裡來（openAudioTap 的 KDoc）
            audioSampleRate = sampleRate
            audioChannels = channels
            emit(SessionEvent.AudioSettings(channels, sampleRate))
        }

        override fun onHolepunch(finished: Boolean) = emit(SessionEvent.HolepunchProgress(finished))

        override fun onAutoRegistered(host: NativeRegisteredHost) =
            emit(SessionEvent.AutoRegistered(host.toPublic()))

        override fun onCantDisplay(cantDisplay: Boolean) {
            _cantDisplay.value = cantDisplay
            emit(SessionEvent.CantDisplay(cantDisplay))
        }
    }

    private fun emit(event: SessionEvent) {
        _events.tryEmit(event)
    }

    /**
     * 建立並啟動會話。失敗時狀態轉為 [SessionState.Stopped] 並補一則 [SessionEvent.Quit]。
     */
    fun start() {
        // 本地串流（沒有打洞會話）：清掉遠端連線可能留下的 UDP 綁定與信令代理。
        // 遠端那一輪的 lease 如果沒被放掉，這個行程的 UDP 還綁在實體網路上；Tailscale 這類 VPN 上的
        // 本地串流走的正是 VPN 介面，被綁回 Wi-Fi 就連不上主機（RemoteUdpBypass）。
        if (connectInfo.holepunchPtr == 0L) RemoteUdpBypass.clearForLocalSession()
        synchronized(lock) {
            if (closed || ptr != 0L) return
            _state.value = SessionState.Connecting
            val result = CreateResult()
            ChiakiNative.sessionCreate(result, connectInfo.toNative(), callback)
            if (result.ptr == 0L) {
                failed(result.errorCode)
                return
            }
            ptr = result.ptr
            // 會話還沒起來就先開了分路：在音訊開始流之前補開原生那一側
            if (activeTap != null) ChiakiNative.sessionSetAudioTapEnabled(ptr, true)
            val error = ChiakiNative.sessionStart(ptr)
            if (error != ERROR_SUCCESS) {
                ChiakiNative.sessionFree(ptr)
                ptr = 0L
                failed(error)
            }
        }
    }

    private fun failed(errorCode: Int) {
        val message = runCatching { ChiakiNative.errorCodeToString(errorCode) }.getOrElse { "error $errorCode" }
        _cantDisplay.value = false
        _state.value = SessionState.Stopped(QuitReason.NONE, message)
        emit(SessionEvent.Quit(QuitReason.NONE, message))
    }

    /** 要求結束會話；實際結束以 [SessionEvent.Quit] 為準。 */
    fun stop() {
        withPtr { ChiakiNative.sessionStop(it) }
    }

    /** 停止、等原生執行緒收尾、釋放。可重複呼叫。 */
    suspend fun close() {
        val running = synchronized(lock) {
            if (closed) return
            closed = true
            // 分路的讀取端之後一律讀到 ptr == 0；sessionFree 才會釋放原生的環
            activeTap = null
            val value = ptr
            ptr = 0L
            value
        }
        if (running != 0L) {
            withContext(Dispatchers.IO) {
                ChiakiNative.sessionStop(running)
                ChiakiNative.sessionJoin(running)
                ChiakiNative.sessionFree(running)
            }
        }
        videoSink?.onStreamStopped()
    }

    /**
     * 上送手柄狀態。與上一次完全相同時不下送（原生層也會再比一次，這裡先擋掉 JNI 呼叫）。
     */
    fun setControllerState(state: ControllerState) {
        val normalized = state.normalized()
        if (normalized == lastControllerState) return
        lastControllerState = normalized
        val (touches, motion) = normalized.toNativeArgs()
        withPtr {
            ChiakiNative.sessionSetControllerState(
                it,
                normalized.buttons,
                normalized.l2,
                normalized.r2,
                normalized.leftX,
                normalized.leftY,
                normalized.rightX,
                normalized.rightY,
                touches,
                motion,
            )
        }
    }

    /** 回應 [SessionEvent.LoginPinRequest]。 */
    fun setLoginPin(pin: String) {
        withPtr { ChiakiNative.sessionSetLoginPin(it, pin) }
    }

    /** 要求主機重送關鍵影格。 */
    fun requestIdr() {
        withPtr { ChiakiNative.sessionRequestIdr(it) }
    }

    /** 讓主機進入待機。 */
    fun goToBed() {
        withPtr { ChiakiNative.sessionGoToBed(it) }
    }

    /** 回到主機主畫面。 */
    fun goHome() {
        withPtr { ChiakiNative.sessionGoHome(it) }
    }

    /** 靜音原生層的音訊輸出，不影響會話本身。 */
    fun setAudioMuted(muted: Boolean) {
        withPtr { ChiakiNative.sessionSetAudioMuted(it, muted) }
    }

    /**
     * 開一條遊戲聲的 PCM 分路給直播用（docs/28 §7.4）：原生層在本地靜音與 Oboe 之前多寫一份，
     * 所以 [setAudioMuted] 不影響這裡讀到的東西。
     *
     * - 只有串流會話有；控制器模式、或會話已經 [close] 時回 null。
     * - **同一時間只有一條**：再開一次會讓舊的那條失效（舊的 [AudioTap.read] 之後一律回 0、
     *   [AudioTap.close] 變成沒事做），新的從空的環開始。這樣忘了關的呼叫端不會把下一次開播卡死。
     * - 格式：還沒收到主機的 audio settings 時也回物件，但 [AudioTap.sampleRate]／[AudioTap.channels]
     *   是 0、[AudioTap.read] 回 0；收到之後才有值。主機中途換格式時兩個值會跟著變，所以讀取端
     *   每次讀之前都要重看一次，不要只在開頭讀。
     * - 會話還沒 [start] 就先開也可以，原生那一側在 start 時補開。
     * - 會話結束後物件還在，[AudioTap.read] 回 0；釋放後不會碰到原生記憶體（讀取跟 [close] 共用 lock）。
     */
    fun openAudioTap(): AudioTap? = synchronized(lock) {
        if (closed || connectInfo.mode != SessionMode.STREAM) return null
        val tap = AudioTapImpl()
        activeTap = tap
        val running = ptr
        // 已經在開的時候再開一次也走這裡：原生端會清空環，舊的那條在 Kotlin 這側已經失效
        if (running != 0L) ChiakiNative.sessionSetAudioTapEnabled(running, true)
        tap
    }

    /**
     * 遊戲聲分路的讀取端（[openAudioTap]）。PCM16 little-endian、聲道交錯。
     *
     * 單讀：[read] 只能由同一條執行緒呼叫（直播的混音執行緒）。
     */
    interface AudioTap {
        /** 0 表示還沒收到格式。 */
        val sampleRate: Int

        /** 0 表示還沒收到格式。 */
        val channels: Int

        /**
         * 不阻塞。把現有的資料寫進 [dst]（從 position 寫到 limit），position 往後推，回傳寫了幾個位元組，
         * 一定是 `2 * channels` 的倍數。沒資料、分路已失效或會話已結束回 0。
         * 給 direct buffer 省一次拷貝；heap buffer 也可以，內部會經一塊暫存。
         */
        fun read(dst: ByteBuffer): Int

        /** 關掉分路，原生熱路徑不再多寫一份。冪等。 */
        fun close()
    }

    private inner class AudioTapImpl : AudioTap {
        // heap buffer 用的暫存，第一次用到才配
        private var scratch: ByteBuffer? = null

        override val sampleRate: Int get() = if (isActive()) audioSampleRate else 0
        override val channels: Int get() = if (isActive()) audioChannels else 0

        private fun isActive(): Boolean = activeTap === this

        override fun read(dst: ByteBuffer): Int {
            val max = dst.remaining()
            if (max <= 0) return 0
            val n = synchronized(lock) {
                val running = ptr
                if (activeTap !== this || running == 0L) return 0
                if (dst.isDirect) {
                    ChiakiNative.sessionReadAudioTap(running, dst, dst.position(), max)
                } else {
                    val buf = scratch?.takeIf { it.capacity() >= max }
                        ?: ByteBuffer.allocateDirect(max).also { scratch = it }
                    val got = ChiakiNative.sessionReadAudioTap(running, buf, 0, max)
                    if (got > 0) {
                        buf.clear()
                        buf.limit(got)
                        dst.duplicate().put(buf)
                    }
                    got
                }
            }
            if (n > 0) dst.position(dst.position() + n)
            return n
        }

        override fun close() {
            synchronized(lock) {
                if (activeTap !== this) return
                activeTap = null
                val running = ptr
                if (running != 0L) ChiakiNative.sessionSetAudioTapEnabled(running, false)
            }
        }
    }

    /**
     * 開啟麥克風通道（01 §4.2）。要在 [SessionState.Connected] 之後呼叫；
     * 之後以 [sendMicrophoneFrame] 每 10ms 送 480 × channels 個樣本。
     */
    fun startMicrophone(channels: Int = 1): Boolean {
        var ok = false
        withPtr { ok = ChiakiNative.sessionMicrophoneStart(it, channels) == ERROR_SUCCESS }
        return ok
    }

    fun sendMicrophoneFrame(pcm: ShortArray) {
        withPtr { ChiakiNative.sessionMicrophoneFrame(it, pcm) }
    }

    fun stopMicrophone() {
        withPtr { ChiakiNative.sessionMicrophoneStop(it) }
    }

    fun setMicrophoneMuted(muted: Boolean) {
        withPtr { ChiakiNative.sessionSetMicrophoneMuted(it, muted) }
    }

    /**
     * 讀一次會話統計（02 §4 的效能疊層）。
     *
     * **有副作用**：原生的封包計數讀完就重置，所以兩次呼叫之間隔多久，就是那一段區間的長度。
     * 呼叫端要固定頻率問（串流頁每秒一次）。回傳 null 代表會話還沒起來。
     */
    fun readStats(): SessionStats? {
        val running = synchronized(lock) { ptr.takeIf { it != 0L } } ?: return null
        val values = runCatching { ChiakiNative.sessionStats(running) }.getOrNull() ?: return null
        if (values.size < 4) return null
        return SessionStats(
            rttMs = (values[0] / 1000L).toInt(),
            bitrateKbps = values[1].toInt(),
            packetsReceived = values[2],
            packetsLost = values[3],
        )
    }

    private fun withPtr(block: (Long) -> Unit) {
        synchronized(lock) {
            val running = ptr
            if (running != 0L) block(running)
        }
    }

    private fun ConnectInfo.toNative(): NativeConnectInfo = NativeConnectInfo(
        ps5 = isPs5,
        host = host,
        registKey = registKey,
        morning = morning,
        width = videoProfile.width,
        height = videoProfile.height,
        maxFps = videoProfile.maxFps,
        bitrate = videoProfile.bitrateKbps,
        codec = videoProfile.codec.nativeValue,
        videoProfileAutoDowngrade = videoProfileAutoDowngrade,
        enableDualSense = enableDualSense,
        disableAudioVideo = mode.disableAudioVideo,
        autoRegist = autoRegist,
        psnAccountId = psnAccountId,
        packetLossMax = packetLossMax,
        enableIdrOnFecFailure = enableIdrOnFecFailure,
        holepunchPtr = holepunchPtr,
    )

    private companion object {
        const val EVENT_BUFFER = 64
    }
}
