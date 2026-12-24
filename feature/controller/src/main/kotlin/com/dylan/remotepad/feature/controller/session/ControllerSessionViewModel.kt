package com.dylan.remotepad.feature.controller.session

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.prefs.ConsoleRefusalPreferences
import com.dylan.remotepad.core.data.prefs.InputPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.PadVisibility
import com.dylan.remotepad.core.data.prefs.ReviewPreferences
import com.dylan.remotepad.core.data.repo.HostLoadResult
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import com.dylan.remotepad.core.data.repo.StoredHost
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry
import com.dylan.remotepad.core.input.gamepad.GamepadInfo
import com.dylan.remotepad.core.input.gamepad.GamepadMappingStore
import com.dylan.remotepad.core.input.gamepad.GamepadRumble
import com.dylan.remotepad.core.input.gamepad.GamepadTranslator
import com.dylan.remotepad.core.input.gamepad.mergeWith
import com.dylan.remotepad.core.input.haptics.PadHaptics
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadLayoutSeeder
import com.dylan.remotepad.core.input.layout.toPadLayout
import com.dylan.remotepad.core.input.motion.MotionSource
import com.dylan.remotepad.core.input.touch.InputMerger
import com.dylan.remotepad.core.input.touch.PadEngineOutput
import com.dylan.remotepad.core.input.touch.PadLayoutSwitch
import com.dylan.remotepad.core.input.touch.VirtualPadEngine
import com.dylan.remotepad.core.media.MicrophoneCapture
import com.dylan.remotepad.core.session.ConnectInfo
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.core.session.QuitReason
import com.dylan.remotepad.core.session.RemoteSession
import com.dylan.remotepad.core.session.SessionEvent
import com.dylan.remotepad.core.session.SessionMode
import com.dylan.remotepad.core.session.SessionState
import com.dylan.remotepad.core.session.HostBusyRetry
import com.dylan.remotepad.core.session.WakeRetryPolicy
import com.dylan.remotepad.core.session.VideoCodec
import com.dylan.remotepad.core.session.VideoFps
import com.dylan.remotepad.core.session.VideoProfile
import com.dylan.remotepad.core.session.VideoResolution
import com.dylan.remotepad.feature.controller.ControllerRoutes
import com.dylan.remotepad.core.ui.input.GamepadEventSink
import com.dylan.remotepad.core.ui.pad.PadPointerEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 連線階段。 */
sealed interface ControllerPhase {
    data object Loading : ControllerPhase
    data object Connecting : ControllerPhase
    data class Waking(val attempt: Int) : ControllerPhase
    data object Connected : ControllerPhase
    data class Ended(val reason: QuitReason, val message: String?) : ControllerPhase
    data class Failed(val error: ControllerError) : ControllerPhase
}

enum class ControllerError { HOST_NOT_FOUND, HOST_NEEDS_REPAIR, HOST_NO_ADDRESS, START_FAILED }

/** 抽屜裡可選的佈局。 */
data class LayoutItem(val id: String, val name: String, val builtIn: Boolean)

data class ControllerUiState(
    val hostId: String = "",
    val hostName: String = "",
    /**
     * 這台主機是不是 PS5。
     *
     * 畫布用它決定觸控板旁那顆印 CREATE 還是 SHARE（實機回饋 一-2）；預設 true 與
     * [com.dylan.remotepad.core.input.touch.VirtualPadEngine] 的預設一致，主機資料載入前不會閃字。
     */
    val isPs5: Boolean = true,
    val phase: ControllerPhase = ControllerPhase.Loading,
    val layout: PadLayout? = null,
    val layouts: List<LayoutItem> = emptyList(),
    val remoteMode: Boolean = false,
    /**
     * 動作感應每次進頁面都從關開始，刻意不寫偏好（19 決策 3）：記住「開」的話一連上主機，
     * 手機拿的角度就直接變成視角輸入，畫面自己漂走，使用者還不知道是哪裡開的。
     */
    val gyroEnabled: Boolean = false,
    /** 按鍵震動等級；記在 [InputPreferences.buttonHapticStrength]（19 A5）。 */
    val hapticStrength: Int = InputPreferences.DEFAULT_BUTTON_HAPTIC_STRENGTH,
    /** 麥克風通道是否已開（需要錄音權限與已連線）。 */
    val micActive: Boolean = false,
    val micMuted: Boolean = true,
    val locked: Boolean = false,
    val drawerOpen: Boolean = false,
    /** 已連上的實體手柄。 */
    val gamepads: List<GamepadInfo> = emptyList(),
    /** 虛擬手柄這一刻要不要畫；由 [padVisibility] 與有沒有實體手柄共同決定。 */
    val virtualPadVisible: Boolean = true,
    /** 虛擬手柄顯示三態：自動／永遠顯示／永遠隱藏（01 §4.2）。 */
    val padVisibility: PadVisibility = PadVisibility.AUTO,
    /** 虛擬手柄透明度；跟串流頁共用同一份偏好。 */
    val padAlpha: Float = InputPreferences.DEFAULT_PAD_ALPHA,
    val loginPinRequested: Boolean = false,
    val loginPinIncorrect: Boolean = false,
    val notice: ControllerNotice? = null,
    /**
     * 要不要顯示「偵測到實體手柄」的提示。
     *
     * 控制器頁不因為接上手柄就藏起虛擬手柄：進這一頁就是要用畫面上的按鍵，藏掉整頁就空了。
     * 但接著手柄進來也可能是走錯頁（想邊看畫面邊用手柄玩），所以每次接上時提示一下，
     * 附一顆「切換到串流」。本次連線內關掉就不再出現，拔掉再插會重新提示。
     */
    val gamepadHint: Boolean = false,
)

enum class ControllerNotice { WAKE_SENT, WAKE_FAILED, SLEEP_SENT, MIC_DENIED, MIC_FAILED, MIC_NOT_CONNECTED }

/**
 * 控制器頁的狀態持有者（01 §4.2、§5.2）。
 *
 * 控制器路徑永遠不碰付費牆（04 §5.5）。輸入走 core-input 的引擎與 250Hz 合併器；
 * 主機待機時依 [WakeRetryPolicy] 自動喚醒重連。
 */
@HiltViewModel
class ControllerSessionViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val hostRepository: HostRepository,
    private val layoutRepository: PadLayoutRepository,
    private val layoutSeeder: PadLayoutSeeder,
    private val onboarding: OnboardingPreferences,
    private val haptics: PadHaptics,
    private val motionSource: MotionSource,
    private val gamepadRegistry: GamepadDeviceRegistry,
    private val gamepadMappings: GamepadMappingStore,
    private val gamepadRumble: GamepadRumble,
    private val inputPreferences: InputPreferences,
    private val reviewPreferences: ReviewPreferences,
    private val refusals: ConsoleRefusalPreferences,
) : ViewModel(), GamepadEventSink {

    private val hostId: String = savedState[ControllerRoutes.ARG_HOST] ?: ""

    private val _uiState = MutableStateFlow(ControllerUiState(hostId = hostId))
    val uiState: StateFlow<ControllerUiState> = _uiState.asStateFlow()

    private val _padOutput = MutableStateFlow(PadEngineOutput())

    /** 引擎輸出，供畫布繪製。 */
    val padOutput: StateFlow<PadEngineOutput> = _padOutput.asStateFlow()

    private var engine: VirtualPadEngine? = null
    private val merger = InputMerger()
    private val wakePolicy = WakeRetryPolicy()

    /**
     * 主機回「忙碌」時的寬限重試：從串流切過來時，串流那一場還沒在主機端釋放完，
     * 以前直接跳「主機忙碌中」（實機回饋）。
     */
    private val busyRetry = HostBusyRetry()

    private var host: StoredHost? = null
    private var session: RemoteSession? = null
    private var sessionJob: Job? = null
    private var uploadJob: Job? = null
    private var motionJob: Job? = null
    private var retryJob: Job? = null
    private var closing = false
    private var wakeAttempt = 0
    private var wakeStartedAt = 0L
    private var lastPressed: Set<Int> = emptySet()
    private var selectedLayoutId: String? = null

    /** Tombol "pindah layout saat ditahan": layout yang dipakai sebelum ditahan, untuk kembali saat dilepas. */
    private var switchHoldActive = false
    private var switchHoldBase: String? = null
    private var layoutLoadJob: Job? = null
    private var padVisibility: PadVisibility = PadVisibility.AUTO

    /** 這一頁是否已經向好評引導報過「控制器會話成功建立」。 */
    private var reviewCounted = false

    /** deviceId → 轉譯器；插拔時重建。 */
    private val translators = HashMap<Int, GamepadTranslator>()
    private var activeGamepadId: Int? = null
    private var lastEngineState: ControllerState = ControllerState.Idle
    private val microphone = MicrophoneCapture()

    init {
        viewModelScope.launch {
            val loaded = loadHost() ?: return@launch
            host = loaded
            _uiState.update { it.copy(hostName = loaded.nickname, isPs5 = loaded.isPs5) }
            layoutSeeder.seedOrRefresh()
            observeLayouts()
            observeEditorResult()
            observeGamepads()
            observePadPreferences()
            onboarding.setLastMode(AppMode.CONTROLLER)
            onboarding.setLastHostId(loaded.hostId)
            connect()
        }
    }

    private suspend fun loadHost(): StoredHost? {
        val result = runCatching { hostRepository.load(hostId) }.getOrNull()
        val error = when (result) {
            is HostLoadResult.Loaded -> if (result.host.lastAddress.isNullOrBlank()) ControllerError.HOST_NO_ADDRESS else null
            is HostLoadResult.NeedsRepair -> ControllerError.HOST_NEEDS_REPAIR
            HostLoadResult.NotFound, null -> ControllerError.HOST_NOT_FOUND
        }
        if (error != null) {
            _uiState.update { it.copy(phase = ControllerPhase.Failed(error)) }
            return null
        }
        return (result as HostLoadResult.Loaded).host
    }

    private fun observeLayouts() {
        viewModelScope.launch {
            layoutRepository.observeLayouts(LayoutOrientation.LANDSCAPE).collect { stored ->
                val items = stored.map { LayoutItem(it.layoutId, it.name, it.isBuiltIn) }
                _uiState.update { it.copy(layouts = items) }
                val wanted = selectedLayoutId ?: BuiltInLayouts.STANDARD_LANDSCAPE
                val layout = stored.firstOrNull { it.layoutId == wanted }?.toPadLayout()
                    ?: BuiltInLayouts.standardLandscape()
                applyLayout(layout, remote = false)
            }
        }
    }

    /**
     * 編輯器交回的「最後存檔的佈局 id」（19 B2c）。
     *
     * 選到的佈局只記在記憶體的 [selectedLayoutId]；在這一頁開編輯器改內建佈局時會另存成新 id，
     * 回來時 [observeLayouts] 找的還是內建 id，畫面停在改之前的樣子。導航層把新 id 寫進這一頁的
     * SavedStateHandle，這裡讀到就改選那一份並清掉，免得之後重建時又套一次。
     *
     * 選這個做法而不是「回前景時找從內建 fork 出來的副本」：副本和來源之間沒有存關聯，
     * 只能靠名稱或時間猜，猜錯會換掉使用者刻意選的佈局；導航結果是編輯器明確說的。
     */
    private fun observeEditorResult() {
        viewModelScope.launch {
            savedState.getStateFlow<String?>(ControllerRoutes.RESULT_SAVED_LAYOUT_ID, null).collect { id ->
                if (id.isNullOrBlank()) return@collect
                savedState.remove<String>(ControllerRoutes.RESULT_SAVED_LAYOUT_ID)
                selectLayout(id)
            }
        }
    }

    private fun applyLayout(layout: PadLayout, remote: Boolean) {
        selectedLayoutId = if (remote) selectedLayoutId else layout.id
        val isPs5 = host?.isPs5 ?: true
        val current = engine
        if (current == null) {
            engine = VirtualPadEngine(layout, isPs5).also { created ->
                viewModelScope.launch { created.output.collect(::onEngineOutput) }
                viewModelScope.launch { created.layoutSwitches.collect(::onLayoutSwitch) }
            }
        } else {
            current.switchLayout(layout)
        }
        _uiState.update { it.copy(layout = layout, remoteMode = remote) }
    }

    /** Permintaan pindah layout dari tombol di layar (lihat PadControlParams.switchLayoutId). */
    private fun onLayoutSwitch(event: PadLayoutSwitch) {
        val target = event.targetId
        if (target == null) {
            // Tombol "pindah saat ditahan" dilepas: kembali ke layout sebelumnya
            if (!switchHoldActive) return
            switchHoldActive = false
            val base = switchHoldBase
            switchHoldBase = null
            if (base != null) loadLayout(base)
            return
        }
        if (event.hold) {
            if (!switchHoldActive) {
                switchHoldActive = true
                switchHoldBase = selectedLayoutId ?: BuiltInLayouts.STANDARD_LANDSCAPE
            }
        } else {
            switchHoldActive = false
            switchHoldBase = null
        }
        loadLayout(target)
    }

    // ---- 會話 ----

    private fun connect() {
        val target = host ?: return
        val address = target.lastAddress ?: return
        if (closing) return
        val profile = VideoProfile.preset(VideoResolution.RES_360P, VideoFps.FPS_30, VideoCodec.H264)
        val info = ConnectInfo(
            host = address,
            isPs5 = target.isPs5,
            registKey = target.registKey,
            morning = target.rpKey,
            videoProfile = profile,
            mode = SessionMode.CONTROLLER,
        )
        val remote = RemoteSession(info)
        session = remote
        _uiState.update {
            it.copy(
                phase = if (wakeAttempt == 0) ControllerPhase.Connecting else ControllerPhase.Waking(wakeAttempt),
                loginPinRequested = false,
            )
        }
        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            launch { remote.state.collect(::onSessionState) }
            launch { remote.events.collect(::onSessionEvent) }
        }
        runCatching { remote.start() }.onFailure {
            _uiState.update { s -> s.copy(phase = ControllerPhase.Failed(ControllerError.START_FAILED)) }
        }
        startUpload(remote)
    }

    private fun onSessionState(state: SessionState) {
        if (state is SessionState.Connected) {
            wakeAttempt = 0
            busyRetry.reset()
            // 好評引導（01 §4.9）只算「這一頁成功連上過」一次：待機喚醒後的自動重連不是新的一次使用
            if (!reviewCounted) {
                reviewCounted = true
                reviewPreferences.onControllerSessionEstablished()
            }
            _uiState.update { it.copy(phase = ControllerPhase.Connected) }
            host?.let { h -> viewModelScope.launch { hostRepository.markConnected(h.hostId, address = h.lastAddress) } }
        }
    }

    private fun onSessionEvent(event: SessionEvent) {
        when (event) {
            is SessionEvent.Rumble -> {
                val handled = activeGamepadId?.let { gamepadRumble.rumble(it, event.left, event.right) } ?: false
                if (!handled) haptics.rumble(event.left, event.right)
            }
            is SessionEvent.LoginPinRequest ->
                _uiState.update { it.copy(loginPinRequested = true, loginPinIncorrect = event.pinIncorrect) }
            is SessionEvent.Quit -> onQuit(event)
            // 手柄模式沒有畫面，主機說「這段不能串流」與使用者無關：只記 log，不提示（27 A3）
            is SessionEvent.CantDisplay -> Log.i(TAG, "console cant_display=${event.cantDisplay} (controller mode, ignored)")
            else -> Unit
        }
    }

    private fun onQuit(event: SessionEvent.Quit) {
        stopUpload()
        stopMicrophone()
        // 主機因遠端遊玩沒開而拒絕時記一筆，連線醫生的「主機遠端遊玩」那一項要讀（二-12 回歸）
        if (event.reason == QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED && hostId.isNotBlank()) {
            viewModelScope.launch { runCatching { refusals.recordRemotePlayRefused(hostId) } }
        }
        if (closing) return
        busyRetry.decide(event.reason, SystemClock.uptimeMillis())?.let { delayMs ->
            scheduleBusyRetry(delayMs)
            return
        }
        val elapsed = if (wakeStartedAt == 0L) 0L else SystemClock.uptimeMillis() - wakeStartedAt
        when (val decision = wakePolicy.decide(event.reason, wakeAttempt, elapsed)) {
            is WakeRetryPolicy.Decision.WakeAndRetry -> {
                wakeStartedAt = SystemClock.uptimeMillis()
                scheduleRetry(decision.delayMs, wake = true)
            }
            is WakeRetryPolicy.Decision.Retry -> scheduleRetry(decision.delayMs, wake = false)
            WakeRetryPolicy.Decision.GiveUp ->
                _uiState.update { it.copy(phase = ControllerPhase.Ended(event.reason, event.message)) }
        }
    }

    private fun scheduleRetry(delayMs: Long, wake: Boolean) {
        wakeAttempt += 1
        _uiState.update { it.copy(phase = ControllerPhase.Waking(wakeAttempt)) }
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            if (wake) sendWake(notify = false)
            delay(delayMs)
            if (!closing) connect()
        }
    }

    /** 主機忙碌時安靜重試：不算喚醒次數，畫面留在「連線中」。 */
    private fun scheduleBusyRetry(delayMs: Long) {
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            delay(delayMs)
            if (!closing) connect()
        }
    }

    private fun startUpload(remote: RemoteSession) {
        merger.reset()
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            while (isActive) {
                val now = SystemClock.uptimeMillis()
                engine?.tick(now)
                merger.flush(now)?.let { remote.setControllerState(it) }
                delay(UPLOAD_TICK_MS)
            }
        }
    }

    private fun stopUpload() {
        uploadJob?.cancel()
        uploadJob = null
    }

    private fun onEngineOutput(output: PadEngineOutput) {
        _padOutput.value = output
        val pressed = output.visual.pressed
        if (pressed.size > lastPressed.size && _uiState.value.hapticStrength > 0) {
            haptics.buttonTap(_uiState.value.hapticStrength)
        }
        lastPressed = pressed
        lastEngineState = output.state
        pushMerged()
    }

    /** 虛擬手柄與所有實體手柄的狀態合併後經節流器上行。 */
    private fun pushMerged() {
        val remote = session ?: return
        var merged = lastEngineState
        for (translator in translators.values) merged = merged.mergeWith(translator.state.value)
        merger.offer(merged, SystemClock.uptimeMillis())?.let { remote.setControllerState(it) }
    }

    // ---- 實體手柄（01 §4.2、02 §6）----

    private fun observeGamepads() {
        viewModelScope.launch {
            gamepadRegistry.devices.collect { devices ->
                val ids = devices.map { it.deviceId }.toSet()
                translators.keys.retainAll(ids)
                for (device in devices) {
                    if (translators.containsKey(device.deviceId)) continue
                    translators[device.deviceId] = GamepadTranslator(gamepadMappings.mappingFor(device))
                }
                if (activeGamepadId !in ids) activeGamepadId = ids.firstOrNull()
                _uiState.update {
                    it.copy(
                        gamepads = devices,
                        // 從「沒有手柄」變成「有手柄」那一刻才提示；拔光就收起來
                        gamepadHint = devices.isNotEmpty() && (it.gamepadHint || it.gamepads.isEmpty()),
                    )
                }
                pushMerged()
            }
        }
    }

    override fun onGamepadKey(deviceId: Int, keyCode: Int, down: Boolean): Boolean {
        val translator = translators[deviceId] ?: return false
        val handled = translator.onKey(keyCode, down)
        if (handled) {
            activeGamepadId = deviceId
            pushMerged()
        }
        return handled
    }

    override fun onGamepadMotion(deviceId: Int, event: MotionEvent): Boolean {
        val translator = translators[deviceId] ?: return false
        translator.onAxes(GamepadDeviceRegistry.axesOf(event, translator.mapping.axes.keys))
        activeGamepadId = deviceId
        pushMerged()
        return true
    }

    /**
     * 虛擬手柄三態（01 §4.2），與串流頁共用同一份偏好。
     *
     * 控制器頁只有 [PadVisibility.HIDDEN] 會藏起虛擬手柄；[PadVisibility.AUTO] 的「接上手柄就讓開」
     * 只在串流頁生效（那裡讓開的是遊戲畫面）。實體手柄與虛擬手柄的狀態在 [pushMerged]
     * 合併後才下送，本來就支援一起按。
     */
    fun setPadVisibility(value: PadVisibility) {
        viewModelScope.launch { inputPreferences.setPadVisibility(value) }
    }

    fun setPadAlpha(value: Float) {
        _uiState.update { it.copy(padAlpha = value.coerceIn(InputPreferences.MIN_PAD_ALPHA, InputPreferences.MAX_PAD_ALPHA)) }
        viewModelScope.launch { inputPreferences.setPadAlpha(value) }
    }

    private fun observePadPreferences() {
        viewModelScope.launch {
            inputPreferences.padVisibility.collect { value ->
                padVisibility = value
                _uiState.update {
                    it.copy(
                        padVisibility = value,
                        virtualPadVisible = value != PadVisibility.HIDDEN,
                    )
                }
            }
        }
        viewModelScope.launch {
            inputPreferences.padAlpha.collect { value -> _uiState.update { it.copy(padAlpha = value) } }
        }
        // 只讀震動等級；動作感應不記，理由見 ControllerUiState.gyroEnabled（19 決策 3）
        viewModelScope.launch {
            inputPreferences.buttonHapticStrength.collect { value ->
                _uiState.update {
                    it.copy(
                        hapticStrength = value.coerceIn(
                            InputPreferences.MIN_BUTTON_HAPTIC_STRENGTH,
                            InputPreferences.MAX_BUTTON_HAPTIC_STRENGTH,
                        ),
                    )
                }
            }
        }
    }

    fun dismissGamepadHint() = _uiState.update { it.copy(gamepadHint = false) }

    // ---- 畫布 ----

    fun onCanvasSize(width: Float, height: Float) {
        engine?.setCanvasSize(width, height)
    }

    /** @return 是否被手柄控件吃掉。 */
    fun onPointer(event: PadPointerEvent): Boolean {
        if (_uiState.value.locked) return true
        val e = engine ?: return false
        return when (event) {
            is PadPointerEvent.Down -> e.onPointerDown(event.id, event.x, event.y, event.timeMs)
            // 只有綁在控件上的 pointer 才吃掉事件；沒綁的留給上層（HUD、抽屜手勢）。
            is PadPointerEvent.Move -> e.onPointerMove(event.id, event.x, event.y, event.timeMs)
            is PadPointerEvent.Up -> e.onPointerUp(event.id, event.timeMs)
            is PadPointerEvent.Cancel -> e.onPointerCancel(event.id, event.timeMs)
        }
    }

    // ---- 抽屜動作 ----

    fun setDrawerOpen(open: Boolean) = _uiState.update { it.copy(drawerOpen = open) }

    fun selectLayout(layoutId: String) {
        // Pilihan manual menggantikan perpindahan sementara dari tombol.
        switchHoldActive = false
        switchHoldBase = null
        loadLayout(layoutId)
    }

    private fun loadLayout(layoutId: String) {
        selectedLayoutId = layoutId
        // Batalkan pemuatan sebelumnya: tekan-lepas cepat tidak boleh selesai dengan urutan terbalik.
        layoutLoadJob?.cancel()
        layoutLoadJob = viewModelScope.launch {
            // 找不到就退回標準：佈局可能已在清單頁被刪掉（19 B2c），例如遠端模式關掉時要切回的那一份。
            // 以前這裡直接 return，遠端模式就關不掉
            val layout = layoutRepository.load(layoutId)?.toPadLayout()
                ?: BuiltInLayouts.byId(layoutId)
                ?: BuiltInLayouts.standardLandscape()
            applyLayout(layout, remote = false)
        }
    }

    fun toggleRemoteLayout() {
        val state = _uiState.value
        if (state.remoteMode) {
            selectLayout(selectedLayoutId ?: BuiltInLayouts.STANDARD_LANDSCAPE)
        } else {
            layoutLoadJob?.cancel()
            applyLayout(BuiltInLayouts.remoteLandscape(), remote = true)
        }
    }

    fun setGyroEnabled(enabled: Boolean) {
        _uiState.update { it.copy(gyroEnabled = enabled) }
        motionJob?.cancel()
        motionJob = null
        if (enabled && motionSource.available) {
            motionJob = viewModelScope.launch {
                motionSource.motion.collect { engine?.setMotion(it, SystemClock.uptimeMillis()) }
            }
        } else {
            engine?.setMotion(null, SystemClock.uptimeMillis())
        }
    }

    /** 按鍵震動等級：畫面立刻套用，同時寫回偏好，下次進手柄頁沿用（19 A5）。 */
    fun setHapticStrength(strength: Int) {
        val clamped = strength.coerceIn(InputPreferences.MIN_BUTTON_HAPTIC_STRENGTH, InputPreferences.MAX_BUTTON_HAPTIC_STRENGTH)
        _uiState.update { it.copy(hapticStrength = clamped) }
        viewModelScope.launch { inputPreferences.setButtonHapticStrength(clamped) }
    }

    /**
     * 開啟麥克風通道（01 §4.2）。呼叫端已取得 RECORD_AUDIO 權限；要在已連線後才開得起來。
     */
    fun enableMicrophone() {
        val remote = session ?: return
        if (_uiState.value.phase != ControllerPhase.Connected) {
            _uiState.update { it.copy(notice = ControllerNotice.MIC_NOT_CONNECTED) }
            return
        }
        if (!remote.startMicrophone(channels = 1)) {
            _uiState.update { it.copy(notice = ControllerNotice.MIC_FAILED) }
            return
        }
        val started = microphone.start(channels = 1) { frame ->
            if (!_uiState.value.micMuted) session?.sendMicrophoneFrame(frame)
        }
        if (!started) {
            remote.stopMicrophone()
            _uiState.update { it.copy(notice = ControllerNotice.MIC_FAILED) }
            return
        }
        remote.setMicrophoneMuted(false)
        _uiState.update { it.copy(micActive = true, micMuted = false) }
    }

    /** 已開通道時切換靜音；未開時回 false，讓 UI 先去要權限再呼叫 [enableMicrophone]。 */
    fun toggleMicMuted(): Boolean {
        val state = _uiState.value
        if (!state.micActive) return false
        val muted = !state.micMuted
        session?.setMicrophoneMuted(muted)
        _uiState.update { it.copy(micMuted = muted) }
        return true
    }

    fun onMicrophoneDenied() = _uiState.update { it.copy(notice = ControllerNotice.MIC_DENIED) }

    private fun stopMicrophone() {
        if (!_uiState.value.micActive && !microphone.isRunning) return
        microphone.stop()
        session?.stopMicrophone()
        _uiState.update { it.copy(micActive = false, micMuted = true) }
    }

    fun toggleLock() = _uiState.update { it.copy(locked = !it.locked, drawerOpen = false) }

    fun wakeHost() {
        viewModelScope.launch { sendWake(notify = true) }
    }

    private suspend fun sendWake(notify: Boolean) {
        val target = host ?: return
        val address = target.lastAddress ?: return
        val result = HostWakeup.wake(address, target.registKey, target.isPs5)
        if (notify) {
            _uiState.update {
                it.copy(notice = if (result.isSuccess) ControllerNotice.WAKE_SENT else ControllerNotice.WAKE_FAILED)
            }
        }
    }

    fun sleepHost() {
        session?.goToBed()
        _uiState.update { it.copy(notice = ControllerNotice.SLEEP_SENT, drawerOpen = false) }
    }

    fun goHome() {
        session?.goHome()
    }

    fun dismissNotice() = _uiState.update { it.copy(notice = null) }

    // ---- 登入 PIN ----

    fun submitLoginPin(pin: String) {
        session?.setLoginPin(pin)
        _uiState.update { it.copy(loginPinRequested = false) }
    }

    fun dismissLoginPin() = _uiState.update { it.copy(loginPinRequested = false) }

    /** 重新嘗試（主機已醒或使用者手動處理後）。 */
    fun retry() {
        wakeAttempt = 0
        wakeStartedAt = 0L
        viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            connect()
        }
    }

    /** 結束會話並釋放，之後不可再用。 */
    fun close() {
        if (closing) return
        closing = true
        retryJob?.cancel()
        stopUpload()
        microphone.stop()
        motionJob?.cancel()
        sessionJob?.cancel()
        val remote = session
        session = null
        haptics.stop()
        viewModelScope.launch { runCatching { remote?.close() } }
    }

    /** App di-pause: lepas semua input layar supaya kamera tidak nyangkut berputar. */
    fun releaseTouches() {
        engine?.reset(SystemClock.uptimeMillis())
    }

    override fun onCleared() {
        close()
        super.onCleared()
    }

    private companion object {
        const val UPLOAD_TICK_MS = 4L
        const val TAG = "RemotePadController"
    }
}
