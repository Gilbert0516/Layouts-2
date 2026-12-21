package com.dylan.remotepad.core.live.engine

import android.view.Surface
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LiveHostPort
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.LiveSessionHost
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.api.LiveSummary
import com.dylan.remotepad.core.live.api.LiveVideoTap
import com.dylan.remotepad.core.live.api.OutputStatus
import com.dylan.remotepad.core.live.api.PreflightResult
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.live.audio.AudioEncoderCallback
import com.dylan.remotepad.core.live.audio.LiveAudioPipeline
import com.dylan.remotepad.core.live.audio.LiveAudioPipelineFactory
import com.dylan.remotepad.core.live.audio.PcmSource
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.LiveRecorder
import com.dylan.remotepad.core.live.output.LiveRecorderFactory
import com.dylan.remotepad.core.live.output.MediaSink
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.RecordingResult
import com.dylan.remotepad.core.live.output.ReplayBuffer
import com.dylan.remotepad.core.live.output.ReplayBufferFactory
import com.dylan.remotepad.core.live.output.RtmpPublisher
import com.dylan.remotepad.core.live.output.RtmpPublisherFactory
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.engine.scene.LiveLayouts
import com.dylan.remotepad.core.live.video.DisplayMode
import com.dylan.remotepad.core.live.video.LiveCompositor
import com.dylan.remotepad.core.live.video.LiveCompositorFactory
import com.dylan.remotepad.core.live.video.LiveVideoEncoder
import com.dylan.remotepad.core.live.video.LiveVideoEncoderFactory
import com.dylan.remotepad.core.live.video.VideoEncodeSpec
import com.dylan.remotepad.core.live.video.VideoEncoderCallback
import com.dylan.remotepad.core.session.ProFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * 直播引擎（docs/28 §7.6 推流狀態機、§7.8 生命週期、§8 效能、§7.10 埋點）。
 *
 * App 單例，同時是畫面那一面的 [LiveController] 與串流頁那一面的 [LiveHostPort]。
 * 它只負責把各塊串起來：合成器、編碼器、混音、publisher、錄影、回放、場景、鏡頭都透過契約介面注入。
 *
 * ## 執行緒
 * 所有狀態只在 [EngineScheduler] 那一條執行緒上讀寫；對外方法只是丟任務進去，所以狀態轉移之間
 * 沒有鎖。例外只有熱路徑，刻意不經引擎執行緒：
 * - 編碼後的影音由編碼器／混音執行緒直接進 [SinkFanout] 分給各 sink；
 * - 麥克風幀由擷取執行緒直接進混音器（[micTarget]）；
 * - 螢幕 Surface 由主執行緒直接交給合成器（[Tap]），因為 `surfaceDestroyed` 返回之後 Surface 就失效，
 *   不能等引擎執行緒排到。
 *
 * ## 一場直播（[Run]）
 * `Preparing`：查目的地 → 建合成器 → 建主畫布編碼器 → 發出 [videoTap] → 混音 → publisher 連線 →
 * 錄影／回放 → `Active`。任何一步失敗就收掉已經建好的部分，進 `Failed`。
 *
 * 與 brief 的順序差一點：**先查目的地、再建合成器**。全部目的地都查不到又不錄影時直接失敗，
 * 不必先把解碼器切到合成器再切回來（串流頁會閃一下）。
 *
 * `Ending`：斷資料 → 關 publisher → 停錄影（收尾丟到 [LiveBlockingIo]）→ 停混音 → 移除編碼輸出 →
 * 合成器放開螢幕 → 發出 `videoTap = null` → 等串流頁把解碼器接回原路徑 → 釋放合成器；錄影收尾也做完了才
 * 填總結進 `Ended`。這段期間新的 start 一律不理。
 */
@Singleton
class LiveEngine @Inject constructor(
    private val compositorFactory: LiveCompositorFactory,
    private val encoderFactory: LiveVideoEncoderFactory,
    private val audioFactory: LiveAudioPipelineFactory,
    private val publisherFactory: RtmpPublisherFactory,
    private val recorderFactory: LiveRecorderFactory,
    private val replayFactory: ReplayBufferFactory,
    private val platformCatalog: PlatformCatalog,
    private val destinationStore: DestinationStore,
    private val sceneComposer: SceneComposer,
    private val layoutCatalog: LayoutCatalog,
    private val camera: LiveCamera,
    private val entitlements: LiveEntitlements,
    overlayFeeds: Set<@JvmSuppressWildcards OverlayFeed>,
    private val analytics: AppAnalytics,
    private val scheduler: EngineScheduler,
    private val device: LiveDeviceMonitor,
    private val settingsStore: LiveSettingsStore,
    private val logger: EngineLog,
    private val blockingIo: LiveBlockingIo,
) : LiveController, LiveHostPort {

    private val dispatcher = EngineDispatcher(scheduler)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** 聊天室疊加與 alert 的來源（L7）；多個時取第一個。 */
    private val overlayFeed: OverlayFeed? = overlayFeeds.firstOrNull()

    // ---- 對外的 StateFlow（引擎執行緒寫，任何執行緒讀） ----

    private val _state = MutableStateFlow<LiveState>(LiveState.Idle)
    override val state: StateFlow<LiveState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(LiveStats())
    override val stats: StateFlow<LiveStats> = _stats.asStateFlow()

    private val _settings = MutableStateFlow(LiveSettings())
    override val settings: StateFlow<LiveSettings> = _settings.asStateFlow()

    private val _effective = MutableStateFlow(LiveSettings())
    override val effective: StateFlow<LiveSettings> = _effective.asStateFlow()

    override val trialStreamsLeft: StateFlow<Int?> get() = entitlements.trialStreamsLeft

    override val host: LiveHostPort get() = this

    private val _videoTap = MutableStateFlow<LiveVideoTap?>(null)
    override val videoTap: StateFlow<LiveVideoTap?> = _videoTap.asStateFlow()

    private val _wantsMicrophone = MutableStateFlow(false)
    override val wantsMicrophone: StateFlow<Boolean> = _wantsMicrophone.asStateFlow()

    private val _wantsLocalAudioMuted = MutableStateFlow(false)
    override val wantsLocalAudioMuted: StateFlow<Boolean> = _wantsLocalAudioMuted.asStateFlow()

    private val _captureMode = MutableStateFlow(false)
    override val captureMode: StateFlow<Boolean> = _captureMode.asStateFlow()

    // ---- 引擎執行緒上的狀態 ----

    private var settingsLoad = SettingsLoad.PENDING

    /**
     * 存檔讀到之前的改動。PENDING 時只排隊；PROVISIONAL（讀檔逾時、先讓畫面能動）時已經套在記憶體裡，
     * 這裡留一份，真正的存檔晚到時以它為底重放一次（見 [onSettingsLoaded]）。
     */
    private val pendingTransforms = ArrayList<(LiveSettings) -> LiveSettings>()
    private var watermarkForced = true
    private var session: LiveSessionHost? = null
    private var gameWidth = 0
    private var gameHeight = 0
    private var gameBlocked = false
    private var hostBackgrounded = false
    private var inCall = false
    private var lastPreflight: CachedPreflight? = null
    private var run: Run? = null
    private var composePending = false

    /** 麥克風幀的去處；擷取執行緒直接讀，不經引擎執行緒。 */
    @Volatile
    private var micTarget: LiveAudioPipeline? = null

    /**
     * 背景直播（docs/28 §7.8）：true 時退到背景不倒數結束。L9 的前景服務起來後設成 true，
     * 第一版沒有前景服務，維持 false：App 離開前景又不在子母畫面 15 秒就結束。
     * 唯一的寫入端是 app 的 `LiveBackgroundCoordinator`（服務真的進了前景才設 true、服務停了設回 false）；
     * Remote Config `live_background_enabled` 關著時它根本不碰引擎，這裡恆為 false。
     */
    @Volatile
    var backgroundAllowed: Boolean = false
        set(value) {
            field = value
            scheduler.post {
                val current = run ?: return@post
                if (value) {
                    current.backgroundTimer?.cancel()
                    current.backgroundTimer = null
                } else if (hostBackgrounded) {
                    armBackgroundTimer(current)
                }
            }
        }

    init {
        settingsStore.load { loaded -> scheduler.post { onSettingsLoaded(loaded) } }
        // 存檔一直讀不出來（DataStore 卡住）也不能讓畫面的改動永遠排隊：3 秒後先用預設值讓畫面能動，
        // 但不存檔——真正的值晚到時還要以它為底（onSettingsLoaded），先存的話會把使用者的存檔蓋成預設值
        scheduler.postDelayed(SETTINGS_LOAD_TIMEOUT_MS) { onSettingsLoadTimeout() }
        // 權益一變（買、退款、試用場數）就重算生效設定；看 revision 不看 trialStreamsLeft，理由見 LiveEntitlements.revision
        scope.launch { entitlements.revision.collect { recomputeEffective() } }
    }

    // =====================================================================================
    // LiveController
    // =====================================================================================

    override fun updateSettings(transform: (LiveSettings) -> LiveSettings) {
        scheduler.post {
            when (settingsLoad) {
                SettingsLoad.PENDING -> pendingTransforms += transform
                SettingsLoad.PROVISIONAL -> {
                    pendingTransforms += transform
                    applyTransform(transform, persist = false)
                }
                SettingsLoad.LOADED -> applyTransform(transform, persist = true)
            }
        }
    }

    override suspend fun preflight(destinationIds: List<String>): PreflightResult = withContext(dispatcher) {
        val eff = _effective.value
        val network = device.network()
        val battery = device.battery()
        val result = QualityPlanner.preflight(
            requested = eff.quality,
            autoQuality = eff.autoQuality,
            manualKbps = eff.manualBitrateKbps,
            caps = destinationIds.mapNotNull { capsFor(platformIdOf(it)) },
            device = QualityPlanner.DeviceSnapshot(
                uplinkHintKbps = network.uplinkHintKbps,
                batteryPercent = battery.percent,
                charging = battery.charging,
                thermal = device.thermal(),
                cellular = network.cellular,
                remoteSession = session?.isRemote == true,
            ),
        )
        lastPreflight = CachedPreflight(result, scheduler.nowMs())
        result
    }

    override fun arm(plan: LivePlan) {
        scheduler.post {
            if (!canStartFrom(_state.value)) return@post
            if (session != null) beginRun(plan) else setState(LiveState.Armed(plan))
        }
    }

    override fun disarm() {
        scheduler.post {
            if (_state.value is LiveState.Armed) setState(LiveState.Idle)
        }
    }

    override fun start(plan: LivePlan) {
        scheduler.post {
            if (!canStartFrom(_state.value)) return@post
            if (session == null) {
                // 不是主機斷了，是根本還沒連主機：畫面要說「先連主機」而不是「主機斷線太久」
                analytics.log(AnalyticsEvents.LIVE_START_FAILED, LiveAnalyticsValues.error(LiveError.NO_HOST))
                setState(LiveState.Failed(LiveError.NO_HOST))
                return@post
            }
            beginRun(plan)
        }
    }

    override fun end() {
        scheduler.post {
            if (_state.value is LiveState.Armed) {
                setState(LiveState.Idle)
                return@post
            }
            val current = run ?: return@post
            endRun(current, endedBy = null)
        }
    }

    override fun retryOutput(destinationId: String) {
        scheduler.post {
            val current = run?.takeIf { it.phase == RunPhase.ACTIVE } ?: return@post
            val out = current.outputs.firstOrNull { it.destinationId == destinationId } ?: return@post
            // 連點兩下只重取一次
            if (out.phase == PublishPhase.PUBLISHING || out.refreshing) return@post
            out.refreshing = true
            // 一鍵平台要向平台重新要位址（會走網路），模板平台要解密金鑰：都不能卡引擎執行緒
            current.scope.launch {
                val endpoint = try {
                    endpointOf(destinationId)
                } finally {
                    out.refreshing = false
                }
                if (run !== current || current.phase != RunPhase.ACTIVE) return@launch
                restartOutput(current, out, endpoint)
            }
        }
    }

    override fun acknowledgeEnd() {
        scheduler.post {
            val s = _state.value
            if (s is LiveState.Ended || s is LiveState.Failed) setState(LiveState.Idle)
        }
    }

    override fun setScene(scene: SceneKind) {
        scheduler.post {
            val current = run?.takeIf { it.phase == RunPhase.ACTIVE } ?: return@post
            current.userPickedScene = true
            current.startingTimer?.cancel()
            current.startingTimer = null
            // 使用者在主機斷線期間自己選了場景，主機回來時就不要再蓋掉他的選擇
            current.sceneBeforeHostLoss = null
            if (current.scene == scene) return@post
            current.scene = scene
            publishActive(current)
            requestCompose()
        }
    }

    override fun setPrivacyCover(on: Boolean, muteAudio: Boolean) {
        scheduler.post {
            val current = run?.takeIf { it.phase == RunPhase.ACTIVE } ?: return@post
            current.privacyCover = on
            current.privacyMutesAudio = muteAudio
            applyGains(current)
            publishActive(current)
            requestCompose()
        }
    }

    override suspend fun saveReplay(): String? {
        val replay = withContext(dispatcher) {
            run?.takeIf { it.phase == RunPhase.ACTIVE }?.replay
        } ?: return null
        // 寫 MP4 會阻塞到寫完（ReplayBuffer.save 的約定），不能在引擎執行緒上做
        return withContext(Dispatchers.IO) {
            try {
                // 有 content URI 就給它（打開、分享都要它）；只寫在 app 目錄時才給路徑（契約 saveReplay）
                replay.save(baseName("Relaypad_replay"))?.let { it.contentUri ?: it.path }
            } catch (e: Exception) {
                logger.log("replay save failed: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    override fun unlocked(feature: ProFeature): Boolean = entitlements.allows(feature)

    // =====================================================================================
    // LiveHostPort
    // =====================================================================================

    override fun attachSession(session: LiveSessionHost) {
        scheduler.post {
            val previous = this.session
            this.session = session
            val current = run
            when {
                _state.value is LiveState.Armed -> beginRun((_state.value as LiveState.Armed).plan)
                current != null && current.phase != RunPhase.ENDING -> {
                    if (previous !== session || current.gameSource == null) {
                        dropGameSource(current)
                        attachGameSource(current, session)
                    }
                    if (current.phase == RunPhase.ACTIVE && !current.hostConnected) onHostBack(current)
                }
            }
            refreshDerived()
        }
    }

    override fun detachSession() {
        scheduler.post {
            session = null
            // 下一個會話會自己回報；留著舊值會讓重連回來的第一幀還是提示卡
            gameBlocked = false
            val current = run
            if (current != null && current.phase != RunPhase.ENDING) {
                dropGameSource(current)
                if (current.phase == RunPhase.ACTIVE) onHostLost(current)
            }
            refreshDerived()
        }
    }

    override fun hostLeft() {
        scheduler.post {
            // 在引擎執行緒上看當下的狀態：主執行緒讀到 Armed 的那一刻，佇列裡可能已經有 attachSession
            // 把它變成 Preparing，那時再送 disarm 會被忽略，直播就在看不到膠囊的地方推「馬上回來」
            val current = run
            when {
                _state.value is LiveState.Armed -> setState(LiveState.Idle)
                current != null && current.phase != RunPhase.ENDING -> endRun(current, endedBy = null)
            }
            // 頁面走了，主機會話跟著走；之後的 detachSession 只是重複一次
            session = null
            gameBlocked = false
            refreshDerived()
        }
    }

    override fun onGameVideoSize(width: Int, height: Int) {
        scheduler.post {
            gameWidth = width
            gameHeight = height
            run?.compositor?.setGameVideoSize(width, height)
        }
    }

    override fun onCantDisplay(blocked: Boolean) {
        scheduler.post {
            if (gameBlocked == blocked) return@post
            gameBlocked = blocked
            requestCompose()
        }
    }

    override fun pushMicFrame(frame: ShortArray) {
        micTarget?.pushMicFrame(frame)
    }

    override fun onHostBackgrounded() {
        scheduler.post {
            hostBackgrounded = true
            run?.takeIf { it.phase != RunPhase.ENDING }?.let(::armBackgroundTimer)
        }
    }

    override fun onHostForegrounded() {
        scheduler.post {
            hostBackgrounded = false
            run?.let {
                it.backgroundTimer?.cancel()
                it.backgroundTimer = null
                // 背景直播（L9）：熄屏期間鏡頭被系統收走（有些機型不管前景服務類型照收）會走 onStopped
                // 把鏡頭封鎖起來，回到前景再試一次，不必等使用者去改鏡頭設定。只在背景直播開著時做：
                // 第一版（backgroundAllowed 恆為 false）的行為一點都不變
                if (backgroundAllowed && it.phase == RunPhase.ACTIVE && it.cameraSuppressed) {
                    it.cameraSuppressed = false
                    reconcileCamera(it)
                }
            }
        }
    }

    // =====================================================================================
    // 設定與權益
    // =====================================================================================

    /** 讀檔逾時：先以預設值加上排隊的改動讓畫面能動，但不存檔，等真正的值（[onSettingsLoaded]）。 */
    private fun onSettingsLoadTimeout() {
        if (settingsLoad != SettingsLoad.PENDING) return
        logger.log("settings load timed out; running on defaults until it arrives")
        settingsLoad = SettingsLoad.PROVISIONAL
        // 排隊的改動留在 pendingTransforms 裡：真正的值到了還要重放一次
        pendingTransforms.forEach { applyTransform(it, persist = false) }
        recomputeEffective()
    }

    /**
     * 存檔讀到了（沒存過為 null）。以它為底重放讀到之前的所有改動——包括逾時之後已經先套在預設值上的那些——
     * 有改到才存一次。逾時後才到的值照樣套用，不丟掉。
     */
    private fun onSettingsLoaded(loaded: LiveSettings?) {
        if (settingsLoad == SettingsLoad.LOADED) return
        settingsLoad = SettingsLoad.LOADED
        val base = loaded ?: LiveSettings()
        val queued = pendingTransforms.toList()
        pendingTransforms.clear()
        var next = base
        for (transform in queued) {
            next = try {
                transform(next)
            } catch (e: Exception) {
                logger.log("settings transform threw: ${e.javaClass.simpleName}")
                next
            }
        }
        _settings.value = next
        if (next != base) settingsStore.save(next)
        recomputeEffective()
    }

    /** @param persist 存檔讀到之前（逾時的暫時狀態）為 false：只改記憶體，不寫檔 */
    private fun applyTransform(transform: (LiveSettings) -> LiveSettings, persist: Boolean) {
        val next = try {
            transform(_settings.value)
        } catch (e: Exception) {
            logger.log("settings transform threw: ${e.javaClass.simpleName}")
            return
        }
        if (next == _settings.value) return
        _settings.value = next
        if (persist) settingsStore.save(next)
        recomputeEffective()
    }

    private fun recomputeEffective() {
        val result = EffectiveSettings.resolve(
            settings = _settings.value,
            allows = entitlements::allows,
            layouts = { orientation ->
                try {
                    layoutCatalog.templates(orientation)
                } catch (e: Exception) {
                    emptyList()
                }
            },
        )
        val watermarkChanged = watermarkForced != result.watermarkForced
        watermarkForced = result.watermarkForced
        val previous = _effective.value
        if (result.settings != previous) {
            _effective.value = result.settings
            onEffectiveChanged(previous, result.settings)
        } else if (watermarkChanged) {
            requestCompose()
        }
        refreshDerived()
    }

    /** 直播中改設定即時套用（docs/28 LiveController.updateSettings）。檔位、方向、目的地等結構性的不動。 */
    private fun onEffectiveChanged(previous: LiveSettings, next: LiveSettings) {
        val current = run?.takeIf { it.phase == RunPhase.ACTIVE } ?: return
        applyGains(current)
        // 鏡頭設定改了才解除「鏡頭放棄過」的封鎖；版面改了也要重對（版面沒有鏡頭位置就不開）
        if (previous.camera != next.camera) current.cameraSuppressed = false
        reconcileCamera(current)
        if (previous.manualBitrateKbps != next.manualBitrateKbps) {
            current.canvases.forEach { canvas ->
                canvas.targetKbps = QualityPlanner.targetBitrateKbps(canvas.quality, next.manualBitrateKbps, canvas.caps)
            }
            applyBitrate(current)
        }
        if (previous.replayBuffer != next.replayBuffer) toggleReplay(current, next.replayBuffer)
        requestCompose()
    }

    // =====================================================================================
    // 開始
    // =====================================================================================

    private fun canStartFrom(state: LiveState): Boolean =
        state is LiveState.Idle || state is LiveState.Armed || state is LiveState.Ended || state is LiveState.Failed

    private fun beginRun(plan: LivePlan) {
        val current = Run(plan, SupervisorJob(scope.coroutineContext[Job]), dispatcher)
        run = current
        setState(LiveState.Preparing)

        // 試用：先登記這一場，allows() 才會在這一場放行 Pro 功能（docs/28 §9.2）
        current.usedTrial = entitlements.onStreamStarted()
        recomputeEffective()
        val eff = _effective.value

        val maxMain = if (entitlements.allows(ProFeature.LIVE_SIMULCAST)) MAX_SIMULCAST else 1
        val mainIds = plan.destinationIds.distinct().take(maxMain)
        val dualId = eff.dualDestinationId?.takeIf { it !in mainIds }
        if (mainIds.isEmpty() && dualId == null && !plan.record) {
            endRun(current, LiveError.DESTINATION_MISSING)
            return
        }

        current.scope.launch {
            val endpoints = mainIds.map { it to endpointOf(it) }
            val dualEndpoint = dualId?.let { endpointOf(it) }
            if (run !== current || current.phase != RunPhase.PREPARING) return@launch
            buildPipeline(current, eff, endpoints, dualId, dualEndpoint)
        }
    }

    private suspend fun endpointOf(destinationId: String): StreamEndpoint? = try {
        destinationStore.endpoint(destinationId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 只記類別：例外訊息可能帶位址
        logger.log("endpoint lookup failed: ${e.javaClass.simpleName}")
        null
    }

    private fun buildPipeline(
        current: Run,
        eff: LiveSettings,
        endpoints: List<Pair<String, StreamEndpoint?>>,
        dualId: String?,
        dualEndpoint: StreamEndpoint?,
    ) {
        val plan = current.plan
        val anyEndpoint = endpoints.any { it.second != null } || dualEndpoint != null
        if (!anyEndpoint && !plan.record) {
            endRun(current, LiveError.DESTINATION_MISSING)
            return
        }

        // ---- 檔位：使用者設定 → 開播前檢查的建議 → 各平台上限 ----
        val mainCaps = endpoints.filter { it.second != null }.mapNotNull { capsFor(platformIdOf(it.first)) }
        var requested = eff.quality
        val cached = lastPreflight
        if (eff.autoQuality && cached != null && scheduler.nowMs() - cached.atMs <= PREFLIGHT_FRESH_MS) {
            requested = QualityPlanner.min(requested, cached.result.suggestedQuality)
        }
        val mainQuality = QualityPlanner.pick(requested, mainCaps)
        current.ladder = DegradeLadder(
            // 只錄影沒有上行要顧，不用從 70% 爬
            rampUp = endpoints.any { it.second != null },
            resolutionReduced = mainQuality.ordinal < eff.quality.ordinal,
        )

        // ---- 合成器 ----
        val compositor = try {
            compositorFactory.create()
        } catch (e: Exception) {
            logger.log("compositor create threw: ${e.javaClass.simpleName}")
            null
        }
        if (compositor == null) {
            endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            return
        }
        current.compositor = compositor
        compositor.onError = { message ->
            logger.log("compositor error: $message")
            scheduler.post { if (run === current) endRun(current, LiveError.PIPELINE_UNAVAILABLE) }
        }
        // 單一輸出壞了：第二張畫布只收那一張，主畫布才整場結束（onCanvasBroken）
        compositor.onOutputError = { outputId, message ->
            logger.log("compositor output $outputId error: $message")
            scheduler.post { if (run === current) onCanvasBroken(current, outputId) }
        }
        if (gameWidth > 0 && gameHeight > 0) compositor.setGameVideoSize(gameWidth, gameHeight)

        // ---- 主畫布 ----
        val main = buildCanvas(current, MAIN_OUTPUT_ID, eff.orientation, mainQuality, mainCaps, eff.manualBitrateKbps)
        if (main == null) {
            endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            return
        }

        // 主畫布起來了才把解碼器拉過來：建不起來時串流頁完全不受影響
        val tap = Tap(compositor)
        current.tap = tap
        tap.setMode(displayModeFor(eff))
        _videoTap.value = tap

        // ---- 音訊 ----
        val audio = try {
            audioFactory.create(QualityPlanner.AUDIO_KBPS)
        } catch (e: Exception) {
            logger.log("audio create threw: ${e.javaClass.simpleName}")
            endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            return
        }
        current.audio = audio
        session?.let { attachGameSource(current, it) }
        applyGains(current)
        try {
            audio.start(AudioCallback(current))
        } catch (e: Exception) {
            logger.log("audio start threw: ${e.javaClass.simpleName}")
            endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            return
        }
        micTarget = audio

        // ---- 推流 ----
        for ((id, endpoint) in endpoints) {
            current.outputs += OutputRt(
                destinationId = id,
                platformId = platformIdOf(id),
                endpoint = endpoint,
                canvasId = MAIN_OUTPUT_ID,
                phase = if (endpoint == null) PublishPhase.FAILED else PublishPhase.CONNECTING,
            ).also { if (endpoint == null) it.error = PublishError.MISSING_KEY }
        }
        if (dualId != null) {
            val dualOut = OutputRt(
                destinationId = dualId,
                platformId = platformIdOf(dualId),
                endpoint = dualEndpoint,
                canvasId = SECOND_OUTPUT_ID,
                phase = if (dualEndpoint == null) PublishPhase.FAILED else PublishPhase.CONNECTING,
            ).also { if (dualEndpoint == null) it.error = PublishError.MISSING_KEY }
            current.outputs += dualOut
            if (dualEndpoint != null && !buildSecondCanvas(current, eff, mainQuality, dualOut)) {
                // 要有錯誤碼，畫面才講得出「這一路怎麼了」
                dualOut.phase = PublishPhase.FAILED
                dualOut.error = PublishError.UNKNOWN
            }
        }

        // ---- 錄影與回放（都只接主畫布） ----
        if (plan.record) {
            if (startRecorder(current, main)) {
                current.recordingStartedMs = scheduler.nowMs()
            } else if (!anyEndpoint) {
                endRun(current, LiveError.STORAGE_FULL)
                return
            }
        }
        if (eff.replayBuffer) toggleReplay(current, true)

        for (out in current.outputs) {
            val canvas = current.canvas(out.canvasId) ?: continue
            if (out.endpoint != null && out.phase == PublishPhase.CONNECTING) connectOutput(current, canvas, out)
        }
        main.encoder?.requestKeyFrame()

        // 準備途中就同步失敗的輸出（第二張畫布建不起來、publisher 建不出來）不會經過 checkAllOutputsFailed
        // （它只在 Active 生效）。全滅又沒在錄影就別進「直播中」：那會是一個什麼都沒推出去的空殼
        startupFailure(current)?.let { error ->
            endRun(current, error)
            return
        }

        activate(current, eff, mainQuality)
    }

    /**
     * 開播前最後一關：所有推流都已經失敗、而且沒在錄影時回傳要以哪個錯誤結束；還有東西在跑回 null。
     * 主目的地全都是沒金鑰（或根本沒有主目的地），只剩雙格式那一路而它又起不來，對使用者來說就是
     * 「目的地沒設好」，講 DESTINATION_MISSING 比 ALL_OUTPUTS_FAILED 準。
     */
    private fun startupFailure(current: Run): LiveError? {
        if (current.recorder != null || current.outputs.isEmpty()) return null
        if (!current.outputs.all { it.phase == PublishPhase.FAILED }) return null
        val mainMissing = current.outputs.filter { it.canvasId == MAIN_OUTPUT_ID }.all { it.error == PublishError.MISSING_KEY }
        return if (mainMissing) LiveError.DESTINATION_MISSING else LiveError.ALL_OUTPUTS_FAILED
    }

    /**
     * 開一個錄影檔並接到主畫布。開不了回 false，那個實例已經收掉（開到一半可能留了 MediaStore 的 pending 項目，
     * stop 會把它刪掉；丟到 IO 做）。第二段起（[LiveRecorder.ERROR_SIZE_LIMIT] 續錄）檔名加 `_partN`，免得同一秒撞名。
     */
    private fun startRecorder(current: Run, main: CanvasRt): Boolean {
        val recorder = try {
            recorderFactory.create()
        } catch (e: Exception) {
            logger.log("recorder create threw: ${e.javaClass.simpleName}")
            return false
        }
        val segment = ++current.recordingSegments
        val name = baseName("Relaypad").let { if (segment == 1) it else "${it}_part$segment" }
        val started = try {
            recorder.start(name)
        } catch (e: Exception) {
            logger.log("recorder start threw: ${e.javaClass.simpleName}")
            false
        }
        if (!started) {
            stopRecorderAsync(current, recorder, segment, keepResult = false)
            return false
        }
        recorder.onError = { message ->
            logger.log("recorder error: $message")
            scheduler.post { if (run === current) onRecorderError(current, recorder, message) }
        }
        current.recorder = recorder
        current.recorderSegment = segment
        main.fanout.add(recorder)
        // 錄影要從關鍵影格開始寫（契約 MediaSink）；開播時外面會再要一次，續錄時靠這一張
        runCatching { main.encoder?.requestKeyFrame() }
        return true
    }

    /**
     * 錄影收尾（寫 moov、公開 MediaStore 項目）丟到 IO 執行緒，做完回引擎執行緒記結果。呼叫前 sink 要先從
     * fanout 拿掉（不再有資料進來）。結束一場時 [endRun] 會等所有這種收尾做完才進最終狀態（[awaitIo]）。
     *
     * 結果只留段號最大的那一個：續錄時舊檔的收尾可能比新檔晚做完，總結要填的是最後一個檔。
     */
    private fun stopRecorderAsync(current: Run, recorder: LiveRecorder, segment: Int, keepResult: Boolean = true) {
        current.ioPending++
        val task = {
            val result = try {
                recorder.stop()
            } catch (e: Exception) {
                logger.log("recorder stop threw: ${e.javaClass.simpleName}")
                null
            }
            scheduler.post {
                if (keepResult && result != null && segment >= current.recordingResultSegment) {
                    current.recordingResult = result
                    current.recordingResultSegment = segment
                }
                current.ioPending--
                if (current.ioPending == 0) {
                    val waiting = current.onIoIdle
                    current.onIoIdle = null
                    waiting?.invoke()
                }
            }
        }
        try {
            blockingIo.execute(task)
        } catch (e: Exception) {
            // 丟不出去（執行緒池收了）就只好在這裡做：慢一點總比漏掉收尾、留一個壞檔好
            logger.log("blocking io rejected: ${e.javaClass.simpleName}")
            task()
        }
    }

    /** 這一場所有丟去 IO 的收尾都做完時呼叫 [then]（沒有在做的就馬上呼叫）。 */
    private fun awaitIo(current: Run, then: () -> Unit) {
        if (current.ioPending == 0) {
            then()
            return
        }
        val waiting = current.onIoIdle
        current.onIoIdle = {
            waiting?.invoke()
            then()
        }
    }

    /** 建一張畫布：編碼器 → 掛到合成器。失敗回 null，已經建的部分自己收掉。 */
    private fun buildCanvas(
        current: Run,
        id: String,
        orientation: LiveOrientation,
        quality: LiveQuality,
        caps: List<PlatformCaps>,
        manualKbps: Int?,
    ): CanvasRt? {
        val compositor = current.compositor ?: return null
        val target = QualityPlanner.targetBitrateKbps(quality, manualKbps, caps)
        val canvas = CanvasRt(
            id = id,
            orientation = orientation,
            quality = quality,
            size = quality.canvas(orientation),
            caps = caps,
            targetKbps = target,
            fanout = SinkFanout { sink, error -> onSinkError(current, sink, error) },
        )
        canvas.currentKbps = (target * current.ladder.output.bitrateRatio).roundToInt()
        canvas.fps = if (current.ladder.output.fpsHalved) quality.fps / 2 else quality.fps
        // 編碼器的幀率要等於合成器實際餵的（熱降級中重建第二張畫布時就是減半後的值）：
        // VideoTrackConfig.fps 與 onMetaData 的 framerate 都從這裡來。直播中再減半不重建，見 applyLadder
        val spec = VideoEncodeSpec(size = canvas.size, fps = canvas.fps, bitrateKbps = canvas.currentKbps)
        val encoder = try {
            encoderFactory.create(spec, EncoderCallback(current, canvas))
        } catch (e: Exception) {
            logger.log("encoder create threw: ${e.javaClass.simpleName}")
            null
        } ?: return null
        canvas.encoder = encoder
        // 先進清單再補音訊設定：音訊執行緒是照清單分發的，反過來做會在兩步之間漏掉一份新設定
        current.canvases += canvas
        current.audioConfig?.let(canvas.fanout::onAudioConfig)
        try {
            encoder.start()
            compositor.addOutput(id, encoder.inputSurface, canvas.size, canvas.fps) {
                canvas.compositorDropped.incrementAndGet()
            }
        } catch (e: Exception) {
            logger.log("canvas $id start threw: ${e.javaClass.simpleName}")
            current.canvases -= canvas
            runCatching { compositor.removeOutput(id) }
            runCatching { encoder.stop() }
            return null
        }
        return canvas
    }

    /** 雙格式的第二張畫布：另一個方向，檔位不超過主畫布也不超過它自己平台的上限。 */
    private fun buildSecondCanvas(current: Run, eff: LiveSettings, mainQuality: LiveQuality, out: OutputRt): Boolean {
        val orientation = if (eff.orientation == LiveOrientation.LANDSCAPE) LiveOrientation.PORTRAIT else LiveOrientation.LANDSCAPE
        val caps = listOfNotNull(capsFor(out.platformId))
        val quality = QualityPlanner.pick(mainQuality, caps)
        val main = current.canvas(MAIN_OUTPUT_ID)
        val mainSpec = main?.encoder?.spec ?: return false
        val secondSpec = VideoEncodeSpec(quality.canvas(orientation), quality.fps, QualityPlanner.targetBitrateKbps(quality, eff.manualBitrateKbps, caps))
        if (!encoderFactory.supportsConcurrent(mainSpec, secondSpec)) {
            logger.log("device cannot run two encoders for dual format")
            return false
        }
        current.secondSpec = SecondSpec(orientation, quality, caps)
        return buildCanvas(current, SECOND_OUTPUT_ID, orientation, quality, caps, eff.manualBitrateKbps) != null
    }

    private fun activate(current: Run, eff: LiveSettings, mainQuality: LiveQuality) {
        val now = scheduler.nowMs()
        current.phase = RunPhase.ACTIVE
        current.startedAtMs = now
        current.lastTickMs = now
        current.scene = SceneKind.STARTING
        current.hostConnected = session != null
        // 開播倒數（docs/28 §5.4）：先推 3 秒「即將開始」再自動切到直播中；使用者手動切過就不再自動切
        current.startingTimer = scheduler.postDelayed(STARTING_SCENE_MS) { onStartingElapsed(current) }
        current.tickTimer = scheduler.postDelayed(TICK_MS) { tick(current) }

        device.startCallWatch { inCallNow ->
            scheduler.post {
                if (inCall == inCallNow) return@post
                inCall = inCallNow
                run?.takeIf { it.phase == RunPhase.ACTIVE }?.let(::applyGains)
            }
        }

        val main = current.canvas(MAIN_OUTPUT_ID)
        overlayFeed?.let { feed ->
            runCatching { feed.onLiveStarted(current.outputs.map { it.destinationId }, main?.size ?: mainQuality.canvas(eff.orientation)) }
            current.scope.launch { feed.chat.collect { requestCompose() } }
            current.scope.launch { feed.alert.collect { requestCompose() } }
        }

        if (!current.hostConnected) onHostLost(current, force = true)
        if (hostBackgrounded) armBackgroundTimer(current)

        publishActive(current)
        reconcileCamera(current)
        requestCompose()

        // 層級直接問權益（docs/28 §7.10）：只看 allows() 分不出「沒在賣所以放行」與「買過了」
        val tier = LiveAnalyticsValues.tier(runCatching { entitlements.tier }.getOrDefault(EntitlementTier.FREE))
        analytics.log(AnalyticsEvents.LIVE_START, LiveAnalyticsValues.start(tier, mainQuality, eff.captureMode))
        if (current.recorder != null) analytics.log(AnalyticsEvents.REC_START, LiveAnalyticsValues.quality(mainQuality))
    }

    private fun onStartingElapsed(current: Run) {
        current.startingTimer = null
        if (run !== current || current.phase != RunPhase.ACTIVE || current.userPickedScene) return
        if (!current.hostConnected) {
            // 主機在倒數中斷了：畫面維持「馬上回來」，但主機回來時要回到「直播中」而不是「即將開始」
            if (current.sceneBeforeHostLoss == SceneKind.STARTING) current.sceneBeforeHostLoss = SceneKind.LIVE
            return
        }
        if (current.scene != SceneKind.STARTING) return
        current.scene = SceneKind.LIVE
        publishActive(current)
        requestCompose()
    }

    // =====================================================================================
    // 推流與重連
    // =====================================================================================

    private fun connectOutput(current: Run, canvas: CanvasRt, out: OutputRt) {
        val endpoint = out.endpoint ?: return
        val publisher = try {
            publisherFactory.create()
        } catch (e: Exception) {
            logger.log("publisher create threw: ${e.javaClass.simpleName}")
            out.phase = PublishPhase.FAILED
            out.error = PublishError.UNKNOWN
            return
        }
        out.publisher = publisher
        out.closing = false
        // 發送佇列丟到下一張關鍵影格時要一張新的，不然觀眾那邊要黑到下一個 GOP（最多 2 秒）。
        // 回呼在編碼器的輸出執行緒上，而 requestKeyFrame 跟編碼器 stop 共用一把鎖：丟回引擎執行緒做，
        // 不在別人的執行緒上碰編碼器；佇列一直堆時會連續要，一秒內只送一次
        publisher.onKeyFrameWanted = {
            scheduler.post {
                if (run !== current || current.phase == RunPhase.ENDING || out.publisher !== publisher) return@post
                val now = scheduler.nowMs()
                if (now - out.lastKeyFrameWantedMs < KEY_FRAME_WANTED_MIN_GAP_MS) return@post
                out.lastKeyFrameWantedMs = now
                current.canvas(out.canvasId)?.encoder?.let { runCatching { it.requestKeyFrame() } }
            }
        }
        canvas.fanout.add(publisher)
        out.statusJob = current.scope.launch {
            publisher.status.collect { status ->
                if (out.publisher === publisher) onPublishStatus(current, out, publisher, status)
            }
        }
        try {
            publisher.connect(endpoint)
        } catch (e: Exception) {
            logger.log("publisher connect threw: ${e.javaClass.simpleName}")
            onPublishStatus(current, out, publisher, PublishStatus(PublishPhase.FAILED, PublishError.UNKNOWN))
        }
    }

    private fun onPublishStatus(current: Run, out: OutputRt, publisher: RtmpPublisher, status: PublishStatus) {
        if (run !== current || current.phase == RunPhase.ENDING || out.publisher !== publisher) return
        when (status.phase) {
            PublishPhase.IDLE -> return
            PublishPhase.CONNECTING ->
                out.phase = if (out.attempt > 0) PublishPhase.RECONNECTING else PublishPhase.CONNECTING
            PublishPhase.RECONNECTING -> out.phase = PublishPhase.RECONNECTING
            PublishPhase.PUBLISHING -> {
                if (out.attempt > 0) analytics.log(AnalyticsEvents.LIVE_RECONNECT, RECONNECT_OK)
                out.phase = PublishPhase.PUBLISHING
                out.error = null
                out.attempt = 0
                out.streakStartMs = null
                out.everPublished = true
                out.rejectedRetries = 0
                // publisher 要從關鍵影格開始送；不要等編碼器的 2 秒週期，連上就要一張
                current.canvas(out.canvasId)?.encoder?.requestKeyFrame()
            }
            PublishPhase.FAILED -> onOutputFailed(current, out, status.error)
            // 不是我們關的卻關了：當成平台斷線
            PublishPhase.CLOSED -> if (!out.closing) onOutputFailed(current, out, PublishError.CLOSED_BY_SERVER)
        }
        if (current.phase == RunPhase.ACTIVE) publishActive(current)
    }

    private fun onOutputFailed(current: Run, out: OutputRt, error: PublishError?) {
        retirePublisher(current, out)
        // 這一路推成功過的話，重連被拒多半是平台還沒放掉上一條連線（ReconnectPolicy.retryable）
        val retry = ReconnectPolicy.retryable(error, out.everPublished, out.rejectedRetries)
        out.rejectedRetries = if (error == PublishError.REJECTED && retry) out.rejectedRetries + 1 else 0
        if (retry) {
            val now = scheduler.nowMs()
            val streakStart = out.streakStartMs ?: now.also { out.streakStartMs = it }
            val delay = ReconnectPolicy.next(out.attempt, streakStart, now)
            if (delay != null) {
                out.attempt++
                out.phase = PublishPhase.RECONNECTING
                out.error = error
                out.retryTimer = scheduler.postDelayed(delay) {
                    out.retryTimer = null
                    if (run !== current || current.phase == RunPhase.ENDING) return@postDelayed
                    // 第二張畫布被熱降級關掉了：等它回來時再連
                    val canvas = current.canvas(out.canvasId) ?: return@postDelayed
                    connectOutput(current, canvas, out)
                    publishActive(current)
                }
                return
            }
            analytics.log(AnalyticsEvents.LIVE_RECONNECT, RECONNECT_GAVE_UP)
        }
        out.phase = PublishPhase.FAILED
        out.error = error ?: PublishError.UNKNOWN
        out.attempt = 0
        out.streakStartMs = null
        checkAllOutputsFailed(current)
    }

    /**
     * [retryOutput] 的後半（docs/33 §4.6）：拿到新的位址金鑰後，這一路從頭來過。
     *
     * 只動這一路的 publisher 與重連計數。編碼器、合成器、其他輸出、錄影都不碰：publisher 只是畫布 fanout 上的
     * 一個 sink，跟一般重連（[onOutputFailed] 的退避）走同一條 [connectOutput]，連上時會向編碼器要一張關鍵影格。
     *
     * 重取期間那一路可能自己重連成功了（退避計時器到了）：已經在 PUBLISHING 就不打斷。
     */
    private fun restartOutput(current: Run, out: OutputRt, endpoint: StreamEndpoint?) {
        if (out.phase == PublishPhase.PUBLISHING) return
        val canvas = current.canvas(out.canvasId)
        // 第二張畫布被熱降級收掉時，記下新位址、標成 CLOSED，畫布回來時 restoreSecondCanvas 會連（它只連 CLOSED 的）。
        // 畫布壞掉或根本沒建起來（裝置跑不了兩個編碼器）就沒有地方可以接，維持原狀
        val waitForCanvas = canvas == null && current.ladder.output.secondCanvasOff && current.secondSpec != null
        if (canvas == null && !waitForCanvas) {
            logger.log("retry output skipped: canvas ${out.canvasId} is gone")
            return
        }
        out.retryTimer?.cancel()
        out.retryTimer = null
        retirePublisher(current, out)
        out.attempt = 0
        out.streakStartMs = null
        out.rejectedRetries = 0
        if (endpoint == null) {
            out.phase = PublishPhase.FAILED
            out.error = PublishError.MISSING_KEY
            publishActive(current)
            checkAllOutputsFailed(current)
            return
        }
        out.endpoint = endpoint
        out.error = null
        if (canvas == null) {
            out.phase = PublishPhase.CLOSED
        } else {
            out.phase = PublishPhase.CONNECTING
            connectOutput(current, canvas, out)
        }
        publishActive(current)
    }

    /** 換掉或收掉一條 publisher。斷資料要在 close 之前，close 之後的樣本只會被它丟掉。 */
    private fun retirePublisher(current: Run, out: OutputRt) {
        val publisher = out.publisher ?: return
        out.publisher = null
        out.closing = true
        publisher.onKeyFrameWanted = null
        out.statusJob?.cancel()
        out.statusJob = null
        current.canvas(out.canvasId)?.fanout?.remove(publisher)
        current.retiredPublisherDrops += runCatching { publisher.stats.value.droppedFrames }.getOrDefault(0)
        try {
            publisher.close()
        } catch (e: Exception) {
            logger.log("publisher close threw: ${e.javaClass.simpleName}")
        }
    }

    /** 所有推流都失敗而且沒在錄影 → 結束（docs/28 LiveError.ALL_OUTPUTS_FAILED）。 */
    private fun checkAllOutputsFailed(current: Run) {
        if (current.phase != RunPhase.ACTIVE) return
        if (current.outputs.isEmpty() || current.recorder != null) return
        if (current.outputs.all { it.phase == PublishPhase.FAILED }) endRun(current, LiveError.ALL_OUTPUTS_FAILED)
    }

    /**
     * 錄影停止寫入（[LiveRecorder.onError]）。先把 sink 拿掉再丟去 IO 收尾。
     *
     * [LiveRecorder.ERROR_SIZE_LIMIT] 不是壞掉：舊系統 MediaMuxer 的 4GB 上限到了。這個檔正常收尾，另開一個新檔
     * 接著錄（新的 recorder、要一張關鍵影格），總結填最後一個檔。新檔開不起來才照真正的寫入失敗處理：
     * 還有推流就只停錄影，只錄影就以 STORAGE_FULL 結束。
     */
    private fun onRecorderError(current: Run, recorder: LiveRecorder, message: String) {
        if (current.recorder !== recorder || current.phase == RunPhase.ENDING) return
        val main = current.canvas(MAIN_OUTPUT_ID)
        main?.fanout?.remove(recorder)
        current.recorder = null
        stopRecorderAsync(current, recorder, current.recorderSegment)
        if (message == LiveRecorder.ERROR_SIZE_LIMIT && current.phase == RunPhase.ACTIVE && main != null) {
            if (startRecorder(current, main)) {
                logger.log("recording rolled over to segment ${current.recorderSegment}")
                publishActive(current)
                return
            }
            logger.log("recording rollover failed")
        }
        analytics.log(AnalyticsEvents.REC_END, REC_ERROR)
        if (current.phase != RunPhase.ACTIVE) return
        if (current.outputs.isEmpty() || current.outputs.all { it.phase == PublishPhase.FAILED }) {
            endRun(current, LiveError.STORAGE_FULL)
            return
        }
        publishActive(current)
    }

    private fun toggleReplay(current: Run, on: Boolean) {
        val main = current.canvas(MAIN_OUTPUT_ID) ?: return
        if (on && current.replay == null) {
            val replay = try {
                replayFactory.create(REPLAY_SECONDS)
            } catch (e: Exception) {
                logger.log("replay create threw: ${e.javaClass.simpleName}")
                return
            }
            current.replay = replay
            main.fanout.add(replay)
            main.encoder?.requestKeyFrame()
        } else if (!on) {
            val replay = current.replay ?: return
            current.replay = null
            main.fanout.remove(replay)
            runCatching { replay.clear() }
        }
    }

    // =====================================================================================
    // 主機那一路與前景背景
    // =====================================================================================

    private fun attachGameSource(current: Run, host: LiveSessionHost) {
        val source = try {
            host.gameAudio
        } catch (e: Exception) {
            null
        }
        current.gameSource = source
        current.audio?.setGameSource(source)
    }

    /**
     * 混音器放掉遊戲聲來源。**不 close**：分路的生命週期歸串流頁（它在 detach 時自己關），
     * 引擎關了的話，同一場會話第二次開播就沒有遊戲聲。
     */
    private fun dropGameSource(current: Run) {
        if (current.gameSource == null) return
        current.gameSource = null
        current.audio?.setGameSource(null)
    }

    /**
     * 主機斷線：直播不停，切「馬上回來」並開始 3 分鐘倒數（docs/28 §7.6）。
     *
     * @param force 開播那一刻就沒有主機（Preparing 途中斷了）：hostConnected 已經是 false，照樣要切
     */
    private fun onHostLost(current: Run, force: Boolean = false) {
        if (!current.hostConnected && !force) return
        current.hostConnected = false
        if (current.scene != SceneKind.BRB) {
            current.sceneBeforeHostLoss = current.scene
            current.scene = SceneKind.BRB
        }
        current.hostGoneTimer?.cancel()
        current.hostGoneTimer = scheduler.postDelayed(HOST_GONE_TIMEOUT_MS) {
            current.hostGoneTimer = null
            if (run === current && current.phase == RunPhase.ACTIVE && !current.hostConnected) {
                endRun(current, LiveError.HOST_GONE)
            }
        }
        publishActive(current)
        requestCompose()
    }

    private fun onHostBack(current: Run) {
        current.hostGoneTimer?.cancel()
        current.hostGoneTimer = null
        current.hostConnected = true
        val restore = current.sceneBeforeHostLoss
        current.sceneBeforeHostLoss = null
        if (current.scene == SceneKind.BRB && restore != null) current.scene = restore
        // 解碼器換了新會話：遊戲畫面要等新的關鍵影格，順便讓編碼端也出一張，觀眾那邊早點回來
        current.canvases.forEach { it.encoder?.requestKeyFrame() }
        publishActive(current)
        requestCompose()
    }

    private fun armBackgroundTimer(current: Run) {
        if (backgroundAllowed || current.backgroundTimer != null) return
        current.backgroundTimer = scheduler.postDelayed(BACKGROUND_TIMEOUT_MS) {
            current.backgroundTimer = null
            if (run === current && current.phase != RunPhase.ENDING && hostBackgrounded && !backgroundAllowed) {
                endRun(current, LiveError.BACKGROUNDED)
            }
        }
    }

    // =====================================================================================
    // 鏡頭、場景、混音、螢幕
    // =====================================================================================

    /**
     * 鏡頭該不該開、要用什麼設定開（docs/28 §7.5）。
     *
     * 要開的條件：Active、使用者開了鏡頭、裝置有鏡頭與權限、沒有被熱降級關掉，而且**至少一張畫布的版面
     * 有鏡頭位置**（`full` 沒有）。版面放不下就不開，省掉相機的耗電與發熱。
     *
     * 關鏡頭正在等相機放掉 Surface 時（[Run.cameraClosing]）先不動，關完會再呼叫一次這裡。
     */
    private fun reconcileCamera(current: Run) {
        val compositor = current.compositor ?: return
        if (current.cameraClosing) return
        val eff = _effective.value
        val ladder = current.ladder.output
        val want = current.phase == RunPhase.ACTIVE && !ladder.cameraOff && cameraEligible(current, eff)
        val running = current.cameraConfig
        if (!want) {
            if (running != null) stopCamera(current)
            return
        }
        val wanted = CameraConfig(front = eff.camera.front, lowFps = ladder.cameraLowFps)
        if (running == wanted) return
        // 前後鏡頭切換、降幀都是重開：CameraX 換鏡頭本來就要重新 bind。等舊的放掉 Surface 再開新的
        if (running != null) {
            stopCamera(current)
            return
        }
        val token = ++current.cameraToken
        current.cameraConfig = wanted
        try {
            camera.start(
                front = wanted.front,
                lowFps = wanted.lowFps,
                // 螢幕轉向時鏡頭會帶新角度再要一次；合成器重複呼叫會回同一個 Surface 並更新角度
                surfaceProvider = { width, height, rotation -> compositor.openCameraInput(width, height, rotation) },
                onStopped = {
                    scheduler.post {
                        if (run !== current || current.cameraToken != token || current.cameraConfig == null) return@post
                        // 鏡頭真的放棄了（權限被拔、裝置錯誤；被別的 app 暫時搶走時 CameraX 會自己等，
                        // 不會走到這裡）。不自動重開，否則會一直開開關關；使用者改鏡頭設定時才再試
                        current.cameraConfig = null
                        current.cameraSuppressed = true
                        runCatching { compositor.closeCameraInput() }
                        requestCompose()
                    }
                },
            )
        } catch (e: Exception) {
            logger.log("camera start threw: ${e.javaClass.simpleName}")
            current.cameraConfig = null
            current.cameraSuppressed = true
            runCatching { compositor.closeCameraInput() }
        }
        requestCompose()
    }

    /**
     * 鏡頭「該開」（不看熱降級與 phase）：使用者開了、至少一張畫布的版面有鏡頭位置、沒有放棄過、裝置有鏡頭與權限。
     * [reconcileCamera] 與降級階梯的 `cameraWanted` 共用這一個判斷：版面沒有鏡頭位置時階梯若當成有鏡頭，
     * 會空走「鏡頭降幀、關鏡頭」兩階（每階 30 秒），畫面還說鏡頭被關了。裝置查詢放最後，前面不成立就不問。
     */
    private fun cameraEligible(current: Run, eff: LiveSettings): Boolean =
        eff.camera.enabled && !current.cameraSuppressed &&
            current.canvases.any { LiveLayouts.hasCameraSlot(eff.layoutId, it.orientation) } &&
            runCatching { camera.available() }.getOrDefault(false)

    /**
     * 關鏡頭。順序：`LiveCamera.stop()` → 等 `running` 變 false（相機真的放掉 Surface，最多約 1.5 秒，
     * 逾時 2 秒）→ `closeCameraInput()`。先關輸入的話 CameraX 會往一個已經不存在的 Surface 送畫面。
     *
     * 場景立刻拿掉鏡頭圖層（[Run.cameraConfig] 變 null），不用等相機放完。關好之後再對一次
     * [reconcileCamera]：重開（換鏡頭、降幀）就是這樣接上的，等待期間使用者又改了設定也會在這裡跟上。
     */
    private fun stopCamera(current: Run) {
        if (current.cameraConfig == null) return
        current.cameraToken++
        current.cameraConfig = null
        current.cameraClosing = true
        runCatching { camera.stop() }
        requestCompose()
        val compositor = current.compositor
        val deadline = scheduler.nowMs() + CAMERA_RELEASE_TIMEOUT_MS
        fun finish() {
            compositor?.let { runCatching { it.closeCameraInput() } }
            current.cameraClosing = false
            val waiting = current.onCameraClosed
            current.onCameraClosed = null
            waiting?.invoke()
            if (run === current && current.phase == RunPhase.ACTIVE) reconcileCamera(current)
        }
        fun poll() {
            val released = !runCatching { camera.running.value }.getOrDefault(false)
            if (released || scheduler.nowMs() >= deadline) {
                if (!released) logger.log("camera did not release its surface in time")
                finish()
            } else {
                scheduler.postDelayed(CAMERA_RELEASE_POLL_MS) { poll() }
            }
        }
        poll()
    }

    /** 同一輪訊息迴圈裡的多次變動只組一次場景（docs/28 §8.1 第 3 點：不變的東西不重畫）。 */
    private fun requestCompose() {
        if (run == null || composePending) return
        composePending = true
        scheduler.post {
            composePending = false
            composeNow()
        }
    }

    private fun composeNow() {
        val current = run?.takeIf { it.phase == RunPhase.ACTIVE } ?: return
        val compositor = current.compositor ?: return
        val eff = _effective.value
        val feed = overlayFeed
        val chat = if (eff.chatOverlay.enabled) feed?.chat?.value else null
        val alert = if (eff.alertsEnabled) feed?.alert?.value else null
        // running 暫時變 false（被別的 app 搶走）不算停：鏡頭真的放棄時會走 onStopped 把 cameraConfig 清掉
        val cameraActive = current.cameraConfig != null
        for (canvas in current.canvases) {
            // 雙格式的第二張畫布是另一個方向，版面要換成那個方向的對應版面
            val layoutId = LiveLayouts.resolve(eff.layoutId, canvas.orientation)
            val input = SceneInput(
                settings = if (layoutId == eff.layoutId) eff else eff.copy(layoutId = layoutId),
                canvas = canvas.size,
                orientation = canvas.orientation,
                scene = current.scene,
                privacyCover = current.privacyCover,
                gameBlocked = gameBlocked,
                hostConnected = current.hostConnected,
                cameraActive = cameraActive,
                watermarkForced = watermarkForced,
                chat = chat,
                alert = alert,
            )
            val snapshot = try {
                sceneComposer.compose(input)
            } catch (e: Exception) {
                logger.log("scene compose threw: ${e.javaClass.simpleName}")
                continue
            }
            compositor.setScene(canvas.id, snapshot)
        }
    }

    private fun applyGains(current: Run) {
        val audio = current.audio ?: return
        val mix = _effective.value.audio
        val privacyMute = current.privacyCover && current.privacyMutesAudio
        val game = if (mix.gameMuted || privacyMute) 0f else mix.gameGain
        // 通話中只靜音麥克風那一路（docs/28 §5.5 來電處理），遊戲聲照常
        val mic = if (!mix.micToLive || mix.micMuted || privacyMute || inCall) 0f else mix.micGain
        audio.setGains(game.coerceIn(0f, MAX_GAIN), mic.coerceIn(0f, MAX_GAIN))
    }

    private fun displayModeFor(eff: LiveSettings): DisplayMode =
        if (eff.captureMode) DisplayMode.PROGRAM else DisplayMode.GAME_ONLY

    /** 串流頁要看的三個旗標，以及螢幕的顯示模式。狀態、設定、會話任一變動後呼叫。 */
    private fun refreshDerived() {
        val eff = _effective.value
        val state = _state.value
        val live = when (state) {
            is LiveState.Armed, LiveState.Preparing, is LiveState.Active -> true
            else -> false
        }
        // 純淨模式只在真的要播時生效：設定開著但沒在播時，串流頁照常顯示虛擬手把
        val capture = live && eff.captureMode
        _captureMode.value = capture
        _wantsLocalAudioMuted.value = capture && session != null
        // 麥克風只在真的開始準備之後才要：Armed 只是「等畫面到了再開播」，那段時間收音沒有去處，
        // 還會讓系統的麥克風指示燈在使用者以為還沒開播時就亮起來
        val streaming = state is LiveState.Preparing || state is LiveState.Active
        _wantsMicrophone.value = streaming && eff.audio.micToLive && !eff.audio.micMuted
        run?.takeIf { it.phase != RunPhase.ENDING }?.tap?.setMode(displayModeFor(eff))
    }

    // =====================================================================================
    // 每秒：統計、自適應碼率、降級
    // =====================================================================================

    private fun tick(current: Run) {
        if (run !== current || current.phase != RunPhase.ACTIVE) return
        current.tickTimer = scheduler.postDelayed(TICK_MS) { tick(current) }

        val now = scheduler.nowMs()
        val dt = (now - current.lastTickMs).coerceAtLeast(1)
        current.lastTickMs = now
        val main = current.canvas(MAIN_OUTPUT_ID) ?: return

        val videoBytes = main.fanout.videoBytes.get()
        val audioBytes = main.fanout.audioBytes.get()
        val frames = main.fanout.videoFrames.get()
        val encodedFps = (frames - current.lastFrames) * 1000f / dt
        val encodedKbps = ((videoBytes + audioBytes - current.lastBytes) * 8 / dt).toInt()
        current.lastFrames = frames
        current.lastBytes = videoBytes + audioBytes

        var maxQueued = 0
        var sentOfMax: Int? = null
        var mainSent = 0
        var anyPublishing = false
        var publisherDrops = current.retiredPublisherDrops
        for (out in current.outputs) {
            val publisher = out.publisher ?: continue
            val s = runCatching { publisher.stats.value }.getOrNull() ?: continue
            publisherDrops += s.droppedFrames
            if (out.phase != PublishPhase.PUBLISHING) continue
            anyPublishing = true
            if (out.canvasId == MAIN_OUTPUT_ID) mainSent = maxOf(mainSent, s.sentKbps)
            if (s.queuedMs >= maxQueued) {
                maxQueued = s.queuedMs
                sentOfMax = s.sentKbps
            }
        }

        val thermal = device.thermal()
        val previous = current.ladder.output
        val next = current.ladder.tick(
            DegradeLadder.Input(
                nowMs = now,
                queuedMs = maxQueued,
                sentKbps = sentOfMax,
                targetKbps = main.targetKbps,
                thermal = thermal,
                encodedFps = encodedFps,
                targetFps = main.fps,
                cameraWanted = cameraEligible(current, _effective.value),
                hasSecondCanvas = current.canvas(SECOND_OUTPUT_ID) != null,
            ),
        )
        applyLadder(current, previous, next)
        forceKeyFramesWhenSlowed(current, now)

        val viewers = overlayFeed?.viewers?.value
        if (viewers != null) current.peakViewers = maxOf(current.peakViewers ?: 0, viewers)
        val levels = current.audio?.let { runCatching { it.levels() }.getOrNull() }
        val compositorDrops = current.allCanvases().sumOf { it.compositorDropped.get() }
        _stats.value = LiveStats(
            bitrateKbps = if (anyPublishing && mainSent > 0) mainSent else encodedKbps,
            targetBitrateKbps = main.currentKbps,
            encodedFps = encodedFps,
            targetFps = main.fps,
            droppedFrames = compositorDrops + publisherDrops,
            queuedMs = maxQueued,
            effectiveQuality = main.quality,
            thermal = thermal ?: ThermalLevel.NORMAL,
            degradeStep = next.step,
            degradeCause = next.cause,
            viewers = viewers,
            gameLevel = levels?.game ?: 0f,
            micLevel = levels?.mic ?: 0f,
        )
    }

    private fun applyLadder(current: Run, previous: DegradeLadder.Output, next: DegradeLadder.Output) {
        if (previous.step != next.step) logger.log("degrade ${previous.step} -> ${next.step} (${next.cause})")
        applyBitrate(current)
        val compositor = current.compositor
        for (canvas in current.canvases) {
            val fps = if (next.fpsHalved) canvas.quality.fps / 2 else canvas.quality.fps
            if (fps != canvas.fps) {
                // 只改合成器的節拍，不重建編碼器：它的 spec.fps 留在開播時的值。各家編碼器對「設定 30、實際 15」的
                // 碼率控制反應不一（有的每幀照 30 fps 配位元、實際碼率掉一半），補償要真機量過才知道怎麼做
                canvas.fps = fps
                compositor?.setOutputFps(canvas.id, fps)
            }
        }
        if (previous.cameraLowFps != next.cameraLowFps || previous.cameraOff != next.cameraOff) reconcileCamera(current)
        if (next.secondCanvasOff && !previous.secondCanvasOff) {
            current.canvas(SECOND_OUTPUT_ID)?.let { teardownCanvas(current, it, PublishPhase.CLOSED) }
            publishActive(current)
            requestCompose()
        } else if (!next.secondCanvasOff && previous.secondCanvasOff) {
            restoreSecondCanvas(current)
        }
    }

    private fun applyBitrate(current: Run) {
        val ratio = current.ladder.output.bitrateRatio
        for (canvas in current.canvases) {
            val kbps = (canvas.targetKbps * ratio).roundToInt()
            if (kbps == canvas.currentKbps) continue
            canvas.currentKbps = kbps
            runCatching { canvas.encoder?.setBitrateKbps(kbps) }
        }
    }

    /**
     * 幀率減半時補關鍵影格。編碼器的關鍵影格間隔是用「秒 × 設定的幀率」換成幀數的實作不少，
     * 合成器把幀率砍半後間隔就變 4 秒，超過 Twitch／YouTube 要的 2 秒；所以自己每 2 秒要一張。
     */
    private fun forceKeyFramesWhenSlowed(current: Run, now: Long) {
        if (!current.ladder.output.fpsHalved) return
        if (now - current.lastForcedKeyMs < KEY_FRAME_INTERVAL_MS) return
        current.lastForcedKeyMs = now
        current.canvases.forEach { runCatching { it.encoder?.requestKeyFrame() } }
    }

    private fun restoreSecondCanvas(current: Run) {
        val spec = current.secondSpec ?: return
        if (current.canvas(SECOND_OUTPUT_ID) != null) return
        val canvas = buildCanvas(current, SECOND_OUTPUT_ID, spec.orientation, spec.quality, spec.caps, _effective.value.manualBitrateKbps)
            ?: return
        for (out in current.outputs) {
            if (out.canvasId != SECOND_OUTPUT_ID || out.endpoint == null || out.phase != PublishPhase.CLOSED) continue
            out.attempt = 0
            out.streakStartMs = null
            out.phase = PublishPhase.CONNECTING
            connectOutput(current, canvas, out)
        }
        publishActive(current)
        requestCompose()
    }

    /** 收掉一張畫布：它的推流改成 [outputsPhase]，資料先斷，再移除合成器輸出、停編碼器。 */
    /**
     * 一張畫布壞了（它的編碼器報錯，或合成器那一路輸出壞了 `LiveCompositor.onOutputError`）。
     * 主畫布壞了整場以 PIPELINE_UNAVAILABLE 結束；雙格式的第二張只收掉那一張（走 [teardownCanvas]），
     * 那一路標 FAILED＋UNKNOWN，而且不再由熱降級重建（[Run.secondSpec] 清掉）。
     *
     * @param expected 非 null 時只在現在掛著的就是它才收（舊物件晚到的錯不算）
     */
    private fun onCanvasBroken(current: Run, canvasId: String, expected: CanvasRt? = null) {
        if (current.phase == RunPhase.ENDING) return
        if (canvasId == MAIN_OUTPUT_ID) {
            endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            return
        }
        val canvas = current.canvas(canvasId)?.takeIf { expected == null || it === expected } ?: return
        teardownCanvas(current, canvas, PublishPhase.FAILED)
        current.outputs.filter { it.canvasId == canvasId }.forEach { it.error = PublishError.UNKNOWN }
        current.secondSpec = null
        checkAllOutputsFailed(current)
        publishActive(current)
    }

    private fun teardownCanvas(current: Run, canvas: CanvasRt, outputsPhase: PublishPhase) {
        for (out in current.outputs) {
            if (out.canvasId != canvas.id) continue
            out.retryTimer?.cancel()
            out.retryTimer = null
            retirePublisher(current, out)
            if (out.phase != PublishPhase.FAILED) out.phase = outputsPhase
            out.attempt = 0
        }
        canvas.fanout.clear()
        current.canvases -= canvas
        current.retiredCanvases += canvas
        runCatching { current.compositor?.removeOutput(canvas.id) }
        runCatching { canvas.encoder?.stop() }
    }

    // =====================================================================================
    // 結束
    // =====================================================================================

    /**
     * 收掉一場直播。Active 時進 `Ending` 最後到 `Ended(summary)`；還在 Preparing 時是開不起來
     * （[endedBy] 非 null → `Failed`）或使用者取消（null → `Idle`）。
     */
    private fun endRun(current: Run, endedBy: LiveError?) {
        if (current.phase == RunPhase.ENDING) return
        val wasActive = current.phase == RunPhase.ACTIVE
        current.phase = RunPhase.ENDING
        if (wasActive) setState(LiveState.Ending)
        val now = scheduler.nowMs()

        listOf(current.startingTimer, current.tickTimer, current.hostGoneTimer, current.backgroundTimer)
            .forEach { it?.cancel() }
        current.job.cancel()
        if (wasActive) device.stopCallWatch()
        stopCamera(current)

        // 1. 斷資料、關推流。先記下結束當下還壞著的那幾路：下面一關就看不出來了，總結頁要講是哪個平台、為什麼（docs/33 §4.6）
        current.failedAtEnd = current.outputs
            .filter { it.phase == PublishPhase.FAILED && it.error != null }
            .map { OutputStatus(destinationId = it.destinationId, platformId = it.platformId, phase = it.phase, error = it.error) }
        micTarget = null
        for (out in current.outputs) {
            out.retryTimer?.cancel()
            out.retryTimer = null
            retirePublisher(current, out)
        }
        // 2. 停錄影、清回放。錄影先從 fanout 拿掉（不再有資料進來）才丟去 IO 收尾：MediaMuxer 寫 moov、
        //    公開 MediaStore 項目可能要一秒，不能卡住引擎執行緒；結果回來前停在 Ending，新的 start 照樣擋
        current.recorder?.let { recorder ->
            current.canvas(MAIN_OUTPUT_ID)?.fanout?.remove(recorder)
            current.recorder = null
            stopRecorderAsync(current, recorder, current.recorderSegment)
            val recordedMs = now - current.recordingStartedMs
            analytics.log(AnalyticsEvents.REC_END, LiveAnalyticsValues.duration(recordedMs))
        }
        current.replay?.let { replay ->
            current.canvas(MAIN_OUTPUT_ID)?.fanout?.remove(replay)
            current.replay = null
            runCatching { replay.clear() }
        }
        // 3. 停混音、放掉遊戲聲來源（來源由串流頁自己關）
        current.audio?.let { runCatching { it.stop() } }
        dropGameSource(current)
        // 4. 移除編碼輸出、停編碼器
        current.canvases.toList().forEach { teardownCanvas(current, it, PublishPhase.CLOSED) }

        val durationMs = if (wasActive) now - current.startedAtMs else 0L
        if (wasActive) runCatching { overlayFeed?.onLiveEnded() }
        runCatching { entitlements.onStreamEnded(durationMs) }

        when {
            wasActive -> analytics.log(AnalyticsEvents.LIVE_END, LiveAnalyticsValues.end(durationMs, endedBy))
            endedBy != null -> analytics.log(AnalyticsEvents.LIVE_START_FAILED, LiveAnalyticsValues.error(endedBy))
        }

        // 5. 合成器放開螢幕 → videoTap 設回 null → 等串流頁接回原路徑 → 釋放合成器；同時等錄影收尾做完。
        //    兩件都好了才填總結（要錄影的位置）並進最終狀態
        var waiting = 2
        val finish = {
            waiting--
            if (waiting == 0) {
                val summary = if (wasActive) summarize(current, durationMs, endedBy) else null
                val finalState: LiveState = when {
                    summary != null -> LiveState.Ended(summary)
                    endedBy != null -> LiveState.Failed(endedBy)
                    else -> LiveState.Idle
                }
                if (run === current) run = null
                _stats.value = LiveStats()
                setState(finalState)
            }
        }
        releaseCompositor(current) { finish() }
        // 收尾卡死（MediaMuxer 停不下來）也不能讓引擎永遠停在 Ending、之後都開不了播：逾時就不等了，
        // 總結裡沒有這個檔；收尾真的做完時結果寫進已經結束的 Run，沒有人會再看
        var ioDone = false
        val ioFinished = {
            if (!ioDone) {
                ioDone = true
                finish()
            }
        }
        awaitIo(current) { ioFinished() }
        if (!ioDone) {
            scheduler.postDelayed(IO_FINISH_TIMEOUT_MS) {
                if (!ioDone) logger.log("recording finalize timed out")
                ioFinished()
            }
        }
    }

    /**
     * 合成器最後一段的先後順序是硬要求（docs/28 LiveCompositor.release 的 KDoc）：
     *
     * 1. 先讓合成器放開螢幕的 Surface（[Tap.detach]，`setDisplay(null)` 是同步的）。串流頁收到 null
     *    會把解碼器接回那個 Surface，一個 Surface 同時只能有一個 producer，EGL 還連著的話解碼器
     *    connect 會失敗、畫面全黑。
     * 2. 發出 `videoTap = null`。串流頁立刻把解碼器從 [LiveCompositor.gameInputSurface] 解開，
     *    約 150 ms 後才接回原路徑。
     * 3. 隔 [TAP_RELEASE_GRACE_MS]（至少要 300 ms）才 release：解碼器還綁著 `gameInputSurface` 時就釋放
     *    SurfaceTexture，解碼器的輸出佇列會被 abandon，舊的 MediaCodec 會在串流頁重建前報錯。
     *    鏡頭還在放 Surface（[stopCamera] 最多等 2 秒）時也要等它放完，否則 CameraX 會往一個已釋放的
     *    SurfaceTexture 送畫面。
     *
     * 契約沒有「串流頁已經解綁」的回報，所以只能用時間等。
     */
    private fun releaseCompositor(current: Run, then: () -> Unit) {
        val compositor = current.compositor
        val tap = current.tap
        current.compositor = null
        current.tap = null
        if (compositor == null) {
            then()
            return
        }
        val release = {
            runCatching { compositor.release() }
            runCatching { sceneComposer.release() }
            then()
        }
        val finish = {
            val waiting = current.onCameraClosed
            if (current.cameraClosing) {
                current.onCameraClosed = {
                    waiting?.invoke()
                    release()
                }
            } else {
                release()
            }
        }
        val published = tap != null && _videoTap.value === tap
        tap?.detach()
        if (!published) {
            finish()
            return
        }
        _videoTap.value = null
        scheduler.postDelayed(TAP_RELEASE_GRACE_MS) { finish() }
    }

    private fun summarize(current: Run, durationMs: Long, endedBy: LiveError?): LiveSummary {
        val main = current.allCanvases().firstOrNull { it.id == MAIN_OUTPUT_ID }
        val bytes = (main?.fanout?.videoBytes?.get() ?: 0L) + (main?.fanout?.audioBytes?.get() ?: 0L)
        val frames = main?.fanout?.videoFrames?.get() ?: 0L
        val compositorDrops = main?.compositorDropped?.get() ?: 0L
        val dropped = compositorDrops + current.retiredPublisherDrops
        val denominator = (frames + compositorDrops).coerceAtLeast(1)
        return LiveSummary(
            durationMs = durationMs,
            averageBitrateKbps = if (durationMs > 0) (bytes * 8 / durationMs).toInt() else 0,
            droppedFrameRatio = (dropped.toFloat() / denominator).coerceIn(0f, 1f),
            peakViewers = current.peakViewers,
            degradeSteps = current.ladder.downgrades,
            recordingPath = current.recordingResult?.path,
            endedBy = endedBy,
            usedTrial = current.usedTrial,
            recordingContentUri = current.recordingResult?.contentUri,
            // 看計劃不看結果：要推的目的地全失敗而錄影撐著的那場仍是「直播」，總結頁要講推流怎麼了
            recordOnly = current.outputs.isEmpty() && current.plan.record,
            failedOutputs = current.failedAtEnd,
        )
    }

    // =====================================================================================
    // 小工具
    // =====================================================================================

    private fun setState(state: LiveState) {
        _state.value = state
        refreshDerived()
    }

    private fun publishActive(current: Run) {
        if (current.phase != RunPhase.ACTIVE || run !== current) return
        setState(
            LiveState.Active(
                startedAtElapsedMs = current.startedAtMs,
                outputs = current.outputs.map {
                    OutputStatus(
                        destinationId = it.destinationId,
                        platformId = it.platformId,
                        phase = it.phase,
                        error = it.error,
                        reconnectAttempt = it.attempt,
                    )
                },
                recording = current.recorder != null,
                scene = current.scene,
                privacyCover = current.privacyCover,
                hostConnected = current.hostConnected,
            ),
        )
    }

    private fun platformIdOf(destinationId: String): String =
        destinationStore.destinations.value.firstOrNull { it.id == destinationId }?.platformId ?: CUSTOM_PLATFORM

    private fun capsFor(platformId: String): PlatformCaps? =
        runCatching { platformCatalog.byId(platformId) }.getOrNull()?.let(PlatformCaps::of)

    private fun baseName(prefix: String): String =
        prefix + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(System.currentTimeMillis()))

    private fun onSinkError(current: Run, sink: MediaSink, error: Exception) {
        if (current.reportedSinkErrors.add(sink)) {
            logger.log("sink ${sink.javaClass.simpleName} threw ${error.javaClass.simpleName}")
        }
    }

    // =====================================================================================
    // 回呼（在編碼器／混音執行緒上）
    // =====================================================================================

    private inner class EncoderCallback(private val current: Run, private val canvas: CanvasRt) : VideoEncoderCallback {
        override fun onConfig(config: VideoTrackConfig) = canvas.fanout.onVideoConfig(config)

        override fun onSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) =
            canvas.fanout.onVideoSample(data, ptsUs, keyFrame)

        override fun onError(message: String) {
            logger.log("encoder ${canvas.id} error: $message")
            scheduler.post {
                // 只認還掛著的那一張：熱降級收掉又重建的第二張畫布是新的物件，舊編碼器晚到的錯不能收掉它
                if (run === current) onCanvasBroken(current, canvas.id, expected = canvas)
            }
        }
    }

    private inner class AudioCallback(private val current: Run) : AudioEncoderCallback {
        override fun onConfig(config: AudioTrackConfig) {
            current.audioConfig = config
            for (canvas in current.canvases) canvas.fanout.onAudioConfig(config)
        }

        override fun onSample(data: ByteBuffer, ptsUs: Long) {
            for (canvas in current.canvases) canvas.fanout.onAudioSample(data, ptsUs)
        }

        override fun onError(message: String) {
            logger.log("audio error: $message")
            scheduler.post {
                if (run === current && current.phase != RunPhase.ENDING) endRun(current, LiveError.PIPELINE_UNAVAILABLE)
            }
        }
    }

    /**
     * 給串流頁的那一面。螢幕 Surface 直接交給合成器（任何執行緒都可以呼叫合成器），不經引擎執行緒：
     * `surfaceDestroyed` 返回後 Surface 就失效，排隊等引擎執行緒會來不及。
     */
    private inner class Tap(private val compositor: LiveCompositor) : LiveVideoTap {
        private val lock = Any()
        private var surface: Surface? = null
        private var mode = DisplayMode.GAME_ONLY
        private var detached = false

        /**
         * 建構時就存下來，不每次經合成器的 getter：收播後串流頁可能晚一點才讀（它只靠固定時間等解綁，
         * [TAP_RELEASE_GRACE_MS]），那時合成器已經釋放，getter 有權丟例外。存下來的就是同一個物件。
         */
        override val inputSurface: Surface = compositor.gameInputSurface

        override fun setDisplaySurface(surface: Surface?) {
            synchronized(lock) {
                if (detached) return
                this.surface = surface
                apply()
            }
        }

        fun setMode(mode: DisplayMode) {
            synchronized(lock) {
                if (detached || this.mode == mode) return
                this.mode = mode
                if (surface != null) apply()
            }
        }

        /** 放開螢幕；之後串流頁再呼叫 [setDisplaySurface] 都不理（它可能還沒收到 null）。 */
        fun detach() {
            synchronized(lock) {
                if (detached) return
                detached = true
                surface = null
                runCatching { compositor.setDisplay(null, mode, null) }
            }
        }

        private fun apply() {
            val programId = if (mode == DisplayMode.PROGRAM) MAIN_OUTPUT_ID else null
            runCatching { compositor.setDisplay(surface, mode, programId) }
        }
    }

    // =====================================================================================
    // 一場直播的狀態
    // =====================================================================================

    private enum class RunPhase { PREPARING, ACTIVE, ENDING }

    /** 設定存檔的讀取：還沒讀到、讀檔逾時先用預設值（不存檔）、讀到了。 */
    private enum class SettingsLoad { PENDING, PROVISIONAL, LOADED }

    private data class CameraConfig(val front: Boolean, val lowFps: Boolean)

    private data class SecondSpec(val orientation: LiveOrientation, val quality: LiveQuality, val caps: List<PlatformCaps>)

    private class CachedPreflight(val result: PreflightResult, val atMs: Long)

    private class CanvasRt(
        val id: String,
        val orientation: LiveOrientation,
        val quality: LiveQuality,
        val size: CanvasSize,
        val caps: List<PlatformCaps>,
        var targetKbps: Int,
        val fanout: SinkFanout,
    ) {
        var encoder: LiveVideoEncoder? = null
        var currentKbps = targetKbps
        var fps = quality.fps
        val compositorDropped = AtomicLong()
    }

    private class OutputRt(
        val destinationId: String,
        val platformId: String,
        /** 開播時查到的位址金鑰；[retryOutput] 重新查過會換掉（docs/33 §4.6）。 */
        var endpoint: StreamEndpoint?,
        val canvasId: String,
        var phase: PublishPhase,
    ) {
        var error: PublishError? = null
        /** [retryOutput] 正在重新查位址金鑰。 */
        var refreshing = false
        var publisher: RtmpPublisher? = null
        var statusJob: Job? = null
        var closing = false
        /** 這一輪連續重連第幾次（1 起算；0 表示沒在重連）。 */
        var attempt = 0
        /** 這一場曾經推成功過（到過 PUBLISHING）；決定重連時被 REJECTED 要不要再試（[ReconnectPolicy.retryable]）。 */
        var everPublished = false
        /** 因為 REJECTED 連續重試了幾次。 */
        var rejectedRetries = 0
        var streakStartMs: Long? = null
        var retryTimer: Cancellable? = null
        /** 上一次因為 publisher 要求（[RtmpPublisher.onKeyFrameWanted]）向編碼器要關鍵影格的時間。 */
        var lastKeyFrameWantedMs = Long.MIN_VALUE / 2
    }

    /** @param scope 這一場的協程（收 publisher 狀態、查目的地），跑在引擎執行緒上，結束時整個取消 */
    private class Run(val plan: LivePlan, val job: Job, dispatcher: CoroutineDispatcher) {
        val scope = CoroutineScope(job + dispatcher)
        var phase = RunPhase.PREPARING
        var usedTrial = false
        var compositor: LiveCompositor? = null
        var tap: LiveEngine.Tap? = null
        val canvases = CopyOnWriteArrayList<CanvasRt>()
        /** 被熱降級或錯誤收掉的畫布：總結頁還要它的累計數字。 */
        val retiredCanvases = ArrayList<CanvasRt>()
        val outputs = ArrayList<OutputRt>()
        var secondSpec: SecondSpec? = null

        var audio: LiveAudioPipeline? = null

        @Volatile
        var audioConfig: AudioTrackConfig? = null
        var gameSource: PcmSource? = null

        var recorder: LiveRecorder? = null
        var recordingStartedMs = 0L
        var recordingResult: RecordingResult? = null
        /** 結束當下停在 FAILED 的推流（[endRun] 關推流之前記的），總結用。 */
        var failedAtEnd: List<OutputStatus> = emptyList()
        var replay: ReplayBuffer? = null

        /** 開過幾個錄影檔（4GB 上限續錄時會多於一個）；[recorderSegment] 是現在這個的段號。 */
        var recordingSegments = 0
        var recorderSegment = 0
        /** [recordingResult] 來自第幾段：收尾的先後不一定照段號，只留最後一段的。 */
        var recordingResultSegment = 0

        /** 丟到 IO 還沒做完的收尾數（[stopRecorderAsync]），歸零時呼叫 [onIoIdle]。 */
        var ioPending = 0
        var onIoIdle: (() -> Unit)? = null

        /** sink 丟例外：每個 sink 只記一次，熱路徑上不要每幀刷 log。可能在編碼器／混音執行緒上寫。跟著這一場收掉。 */
        val reportedSinkErrors: MutableSet<MediaSink> = Collections.newSetFromMap(ConcurrentHashMap())

        lateinit var ladder: DegradeLadder

        var startedAtMs = 0L
        var scene = SceneKind.STARTING
        var userPickedScene = false
        var sceneBeforeHostLoss: SceneKind? = null
        var privacyCover = false
        var privacyMutesAudio = true
        var hostConnected = true

        var startingTimer: Cancellable? = null
        var tickTimer: Cancellable? = null
        var hostGoneTimer: Cancellable? = null
        var backgroundTimer: Cancellable? = null

        var cameraToken = 0
        var cameraConfig: CameraConfig? = null
        var cameraSuppressed = false

        /** 鏡頭已經 stop、正在等相機放掉 Surface。 */
        var cameraClosing = false

        /** 鏡頭輸入關好之後要做的事（結束時釋放合成器要排在它後面）。 */
        var onCameraClosed: (() -> Unit)? = null

        var lastTickMs = 0L
        var lastBytes = 0L
        var lastFrames = 0L
        var lastForcedKeyMs = 0L
        var retiredPublisherDrops = 0L
        var peakViewers: Int? = null

        fun canvas(id: String): CanvasRt? = canvases.firstOrNull { it.id == id }

        fun allCanvases(): List<CanvasRt> = canvases + retiredCanvases
    }

    private companion object {
        const val MAIN_OUTPUT_ID = "main"
        const val SECOND_OUTPUT_ID = "second"
        const val CUSTOM_PLATFORM = "custom"
        const val MAX_SIMULCAST = 2
        const val REPLAY_SECONDS = 30
        const val MAX_GAIN = 2f

        const val TICK_MS = 1_000L
        const val STARTING_SCENE_MS = 3_000L
        const val HOST_GONE_TIMEOUT_MS = 3 * 60_000L
        const val BACKGROUND_TIMEOUT_MS = 15_000L
        const val SETTINGS_LOAD_TIMEOUT_MS = 3_000L
        const val PREFLIGHT_FRESH_MS = 10 * 60_000L
        const val KEY_FRAME_INTERVAL_MS = 2_000L
        const val KEY_FRAME_WANTED_MIN_GAP_MS = 1_000L
        const val TAP_RELEASE_GRACE_MS = 500L
        const val IO_FINISH_TIMEOUT_MS = 15_000L
        const val CAMERA_RELEASE_TIMEOUT_MS = 2_000L
        const val CAMERA_RELEASE_POLL_MS = 50L

        const val RECONNECT_OK = "ok"
        const val RECONNECT_GAVE_UP = "gave_up"
        const val REC_ERROR = "error"
    }
}
