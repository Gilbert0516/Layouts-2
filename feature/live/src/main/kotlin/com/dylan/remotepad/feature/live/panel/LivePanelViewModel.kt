package com.dylan.remotepad.feature.live.panel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.chat.LiveChatHub
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.api.LiveUiSignals
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.engine.LayoutCatalog
import com.dylan.remotepad.core.live.engine.SceneSketch
import com.dylan.remotepad.core.live.engine.LayoutTemplate
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.StreamInputParser
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.feature.live.broadcast.BroadcastEditor
import com.dylan.remotepad.feature.live.broadcast.BroadcastSync
import com.dylan.remotepad.feature.live.model.CameraPlacement
import com.dylan.remotepad.feature.live.model.PlanRules
import com.dylan.remotepad.core.live.background.LiveBackgroundControl
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 「存片段」的結果。 */
sealed interface ClipUi {
    data object Saving : ClipUi

    /** @param contentUri 相簿裡那一筆；寫在 app 目錄（Android 9 以下、MediaStore 建不了項目）時為 null，只說存在哪 */
    data class Saved(val contentUri: String?) : ClipUi

    data object Failed : ClipUi
}

/**
 * 直播面板、膠囊、總結卡與導播台共用的 ViewModel（docs/28 §4.4、§4.5）。
 *
 * 掛鉤是 Hilt 單例，自己沒有 NavBackStackEntry；但它的 Content 是在串流頁的組合裡呼叫的，
 * `LocalViewModelStoreOwner` 就是串流頁的那個 entry，所以直接 `hiltViewModel()`，
 * 生命週期跟著串流頁走（引擎本身是 app 單例，離開串流頁直播照樣在，docs/28 §15.2）。
 *
 * 只依賴契約介面；所有「改設定」都走 [LiveController.updateSettings]，直播中即時生效。
 */
@HiltViewModel
class LivePanelViewModel @Inject constructor(
    private val controller: LiveController,
    private val signals: LiveUiSignals,
    private val catalog: PlatformCatalog,
    private val destinationStore: DestinationStore,
    private val parser: StreamInputParser,
    private val layouts: LayoutCatalog,
    private val analytics: AppAnalytics,
    private val background: LiveBackgroundControl,
    private val sync: BroadcastSync,
    connectors: PlatformConnectors,
    chatHub: LiveChatHub,
) : ViewModel() {

    /** 聊天分頁與聊天疊加要不要畫（[LiveChatHub.chatAvailable]）。Remote Config 冷啟動才變，建一次就好。 */
    val chatAvailable: Boolean = runCatching { chatHub.chatAvailable() }.getOrDefault(false)

    val state: StateFlow<LiveState> = controller.state
    val stats: StateFlow<LiveStats> = controller.stats
    val settings: StateFlow<LiveSettings> = controller.settings
    val effective: StateFlow<LiveSettings> = controller.effective
    val trialStreamsLeft: StateFlow<Int?> = controller.trialStreamsLeft
    val panelOpen: StateFlow<Boolean> = signals.panelOpen
    val destinations: StateFlow<List<LiveDestination>> = destinationStore.destinations

    private val accountIds: StateFlow<Set<String>> = run {
        val flows = runCatching { connectors.all.map { it.accounts } }.getOrDefault(emptyList())
        val merged = if (flows.isEmpty()) flowOf(emptySet()) else combine(flows) { lists -> lists.flatMap { l -> l.map { it.id } }.toSet() }
        merged.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    }

    /**
     * 上次的目的地（導播台的大「開播」鍵用）；有任何一個不見了、或一鍵目的地的帳號被登出了，
     * 就當沒有，交給設定流程（那裡會請使用者重新登入）。
     */
    val lastDestinations: StateFlow<List<LiveDestination>> =
        combine(controller.settings, destinationStore.destinations, accountIds) { s, all, accounts ->
            val found = s.lastDestinationIds.mapNotNull { id -> all.firstOrNull { it.id == id } }
            val complete = found.size == s.lastDestinationIds.size && found.none { PlanRules.needsLogin(it, accounts) }
            if (complete) found else emptyList()
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    // ---- 標題與分類（直播中也能改，docs/28 L6） ----

    val broadcast = BroadcastEditor(viewModelScope, sync)

    /** 送標題失敗的提示（開播前從精靈或首頁送的，失敗時那一頁已經不在了）。 */
    val broadcastFailure: StateFlow<Long?> = sync.failure

    fun clearBroadcastFailure() = sync.clearFailure()

    // ---- 熄屏繼續直播（docs/28 §7.8 第二段、L9） ----

    val backgroundAvailable: StateFlow<Boolean> = background.available
    val backgroundEnabled: StateFlow<Boolean> = background.userEnabled
    val needsNotificationPermission: StateFlow<Boolean> = background.needsNotificationPermission

    fun setBackgroundEnabled(on: Boolean) = background.setUserEnabled(on)

    fun onNotificationPermissionResult(granted: Boolean) = background.onNotificationPermissionResult(granted)

    // ---- 精彩回放（docs/28 §5.3，LIVE_REPLAY） ----

    private val _clip = MutableStateFlow<ClipUi?>(null)

    /** 「存片段」的結果，面板與導播台的快捷動作底下顯示。 */
    val clip: StateFlow<ClipUi?> = _clip.asStateFlow()
    private var clipJob: Job? = null

    init {
        // 直播中標題欄綁的是這一場真的在推的一鍵目的地
        viewModelScope.launch {
            combine(controller.state, destinationStore.destinations) { state, all ->
                val ids = (state as? LiveState.Active)?.outputs?.map { it.destinationId }.orEmpty()
                ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
            }.distinctUntilChanged().collect { broadcast.bind(it) }
        }
    }

    fun platform(id: String): PlatformEntry? = catalog.byId(id)

    fun unlocked(feature: ProFeature): Boolean = controller.unlocked(feature)

    /**
     * 觀眾看到的畫面示意（[SceneSketchView]）。
     *
     * @param effective 過了權益之後的設定：鏡頭沒解鎖時不該出現在示意裡
     */
    fun sketch(effective: LiveSettings, orientation: LiveOrientation): SceneSketch =
        layouts.sketch(effective, orientation, watermarkForced = !unlocked(ProFeature.LIVE_NO_WATERMARK))

    fun templates(orientation: LiveOrientation): List<LayoutTemplate> =
        runCatching { layouts.templates(orientation) }.getOrDefault(emptyList())

    // ---- 面板開關 ----

    fun openPanel() = signals.openPanel()

    fun closePanel() = signals.closePanel()

    /** 串流頁的疊層進出組合：App 根部的總結卡（[LiveGlobalHost]）在疊層在場時讓位。 */
    fun overlayShown() = signals.onStreamOverlayShown()

    fun overlayHidden() = signals.onStreamOverlayHidden()

    // ---- 開播與結束 ----

    fun start(plan: LivePlan) {
        if (plan.destinationIds.isNotEmpty()) {
            controller.updateSettings { it.copy(lastDestinationIds = plan.destinationIds) }
        }
        controller.start(plan)
    }

    /**
     * 導播台的「開播」：用上次的目的地直接開（docs/28 §4.5）。
     * 回 false 時畫面改開設定流程：沒有上次的目的地，或其中有每場換金鑰的平台（上次的金鑰已經不能用，
     * 要先在設定流程裡貼這一場的，[PlatformEntry.keyChangesEachStream]）。
     */
    fun startWithLast(): Boolean {
        val last = lastDestinations.value
        if (last.isEmpty()) return false
        if (last.any { PlanRules.needsFreshKey(it, catalog.byId(it.platformId)) }) return false
        // 直式那一路也是每場換金鑰的平台時，同樣要先貼這一場的
        val dual = PlanRules.effectiveDual(controller.settings.value.dualDestinationId, last.map { it.id })
        val dualDest = dual?.let { id -> destinations.value.firstOrNull { it.id == id } }
        if (dualDest != null && PlanRules.needsFreshKey(dualDest, catalog.byId(dualDest.platformId))) return false
        val ids = last.map { it.id }
        controller.start(LivePlan(destinationIds = ids, record = controller.settings.value.recordWhileLive))
        return true
    }

    fun cancelStart() {
        when (controller.state.value) {
            is LiveState.Armed -> controller.disarm()
            LiveState.Preparing -> controller.end()
            else -> Unit
        }
    }

    fun end() = controller.end()

    // ---- 直播中修一路（docs/33 §4.6） ----

    fun parseInput(raw: String): ParsedStreamInput? = runCatching { parser.parse(raw) }.getOrNull()

    fun looksLikeInput(raw: String): Boolean = runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)

    /** 只重連這一路（重新讀位址與金鑰）；其他平台與錄影不受影響。 */
    fun retryOutput(destinationId: String) = controller.retryOutput(destinationId)

    /**
     * 錯誤列的修正對話框存檔：存好位址或金鑰，再讓那一路重連。被拒的那一路不會自己重試，不叫 [retryOutput] 就一直停著。
     * @param url 改過才帶；[key] 為 null 表示不動存著的金鑰
     */
    fun fixOutput(destinationId: String, url: String?, key: String?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                val destination = destinationStore.find(destinationId)
                if (destination == null) {
                    false
                } else {
                    destinationStore.save(if (url != null) destination.copy(url = url) else destination, key)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 存檔失敗：對話框說一句，金鑰不進 log
                false
            }
            if (ok) controller.retryOutput(destinationId)
            onDone(ok)
        }
    }

    fun acknowledgeEnd() = controller.acknowledgeEnd()

    // ---- 快捷動作 ----

    fun setScene(scene: SceneKind) = controller.setScene(scene)

    fun toggleBrb() {
        val active = controller.state.value as? LiveState.Active ?: return
        controller.setScene(if (active.scene == SceneKind.BRB) SceneKind.LIVE else SceneKind.BRB)
    }

    fun setPrivacy(on: Boolean) = controller.setPrivacyCover(on, muteAudio = true)

    /**
     * 畫面拿到 RECORD_AUDIO（或本來就有）。轉告串流頁補開麥克風（`LiveUiSignals.micPermissionTick`）：
     * 直播早就要麥克風、只是之前沒權限時，設定不會再變，串流頁不會自己想到要再開一次。
     */
    fun onMicPermissionGranted() = signals.notifyMicPermissionGranted()

    /** 麥克風進直播。第一次開要 RECORD_AUDIO，權限由畫面先拿到才呼叫這裡。 */
    fun setMicToLive(on: Boolean) = controller.updateSettings {
        it.copy(audio = it.audio.copy(micToLive = on, micMuted = if (on) false else it.audio.micMuted))
    }

    fun setMicMuted(muted: Boolean) = controller.updateSettings { it.copy(audio = it.audio.copy(micMuted = muted)) }

    fun setGameGain(gain: Float) = controller.updateSettings { it.copy(audio = it.audio.copy(gameGain = gain.coerceIn(0f, 2f))) }

    fun setMicGain(gain: Float) = controller.updateSettings { it.copy(audio = it.audio.copy(micGain = gain.coerceIn(0f, 2f))) }

    fun setNoiseSuppression(on: Boolean) = controller.updateSettings { it.copy(audio = it.audio.copy(noiseSuppression = on)) }

    /**
     * 開關鏡頭。權限與 Pro 由畫面先處理。
     * 橫式全畫面版面沒有鏡頭的位置：開鏡頭時順手換到「鏡頭角落」，不然開了看不到，使用者會以為壞了。
     */
    fun setCameraEnabled(on: Boolean) = controller.updateSettings { s ->
        val layoutId = if (on && s.orientation == LiveOrientation.LANDSCAPE && s.layoutId == LAYOUT_FULL &&
            templates(LiveOrientation.LANDSCAPE).any { it.id == LAYOUT_PIP }
        ) {
            LAYOUT_PIP
        } else {
            s.layoutId
        }
        s.copy(camera = s.camera.copy(enabled = on), layoutId = layoutId)
    }

    fun setCameraFront(front: Boolean) = controller.updateSettings {
        // 前鏡頭預設鏡像、後鏡頭不鏡像：這是大家用自拍與一般相機的習慣
        it.copy(camera = it.camera.copy(front = front, mirror = front))
    }

    fun setCameraMirror(on: Boolean) = controller.updateSettings { it.copy(camera = it.camera.copy(mirror = on)) }

    fun setCameraShape(shape: CameraShape) = controller.updateSettings { it.copy(camera = it.camera.copy(shape = shape)) }

    fun setCameraBorder(on: Boolean) = controller.updateSettings { it.copy(camera = it.camera.copy(border = on)) }

    /** 改目前方向那一份鏡頭位置（docs/28 §7.5：橫直各存一份）。 */
    fun setCameraRect(orientation: LiveOrientation, rect: NormRect) = controller.updateSettings {
        val camera = when (orientation) {
            LiveOrientation.LANDSCAPE -> it.camera.copy(rectLandscape = rect)
            LiveOrientation.PORTRAIT -> it.camera.copy(rectPortrait = rect)
        }
        it.copy(camera = camera)
    }

    fun snapCamera(orientation: LiveOrientation, corner: Corner) {
        val current = cameraRect(controller.settings.value, orientation)
        setCameraRect(orientation, CameraPlacement.snap(current, corner, orientation))
    }

    fun resizeCamera(orientation: LiveOrientation, width: Float) {
        val current = cameraRect(controller.settings.value, orientation)
        setCameraRect(orientation, CameraPlacement.resize(current, width, orientation))
    }

    fun setLayout(id: String) = controller.updateSettings { it.copy(layoutId = id) }

    fun setWatermark(enabled: Boolean) = controller.updateSettings { it.copy(watermarkEnabled = enabled) }

    fun setWatermarkCorner(corner: Corner) = controller.updateSettings { it.copy(watermarkCorner = corner) }

    fun setSceneText(scene: SceneKind, text: String) = controller.updateSettings {
        val value = text.takeIf { t -> t.isNotBlank() }
        val cards = when (scene) {
            SceneKind.STARTING -> it.sceneCards.copy(startingText = value)
            SceneKind.BRB -> it.sceneCards.copy(brbText = value)
            SceneKind.ENDED -> it.sceneCards.copy(endedText = value)
            SceneKind.LIVE -> it.sceneCards
        }
        it.copy(sceneCards = cards)
    }

    fun setCaptureMode(on: Boolean) = controller.updateSettings { it.copy(captureMode = on) }

    // ---- 聊天疊加與 alert（docs/28 §5.1，LIVE_OVERLAYS；權益由畫面先處理） ----

    fun setChatOverlay(on: Boolean) = controller.updateSettings { it.copy(chatOverlay = it.chatOverlay.copy(enabled = on)) }

    fun setChatOpacity(opacity: Float) = controller.updateSettings {
        it.copy(chatOverlay = it.chatOverlay.copy(opacity = opacity.coerceIn(CHAT_OPACITY_MIN, 1f)))
    }

    fun setChatRect(orientation: LiveOrientation, rect: NormRect) = controller.updateSettings {
        val overlay = when (orientation) {
            LiveOrientation.LANDSCAPE -> it.chatOverlay.copy(rectLandscape = rect)
            LiveOrientation.PORTRAIT -> it.chatOverlay.copy(rectPortrait = rect)
        }
        it.copy(chatOverlay = overlay)
    }

    fun snapChat(orientation: LiveOrientation, corner: Corner) {
        val current = chatRect(controller.settings.value, orientation)
        setChatRect(orientation, CameraPlacement.snap(current, corner, orientation))
    }

    fun resizeChat(orientation: LiveOrientation, width: Float) {
        val current = chatRect(controller.settings.value, orientation)
        setChatRect(orientation, CameraPlacement.resize(current, width, orientation, CameraPlacement.chatWidthRange(orientation)))
    }

    fun setAlerts(on: Boolean) = controller.updateSettings { it.copy(alertsEnabled = on) }

    /** 精彩回放的緩衝（Pro）。直播中打開會從這一刻開始累積。 */
    fun setReplay(on: Boolean, open: (String) -> Unit) {
        if (on && !controller.unlocked(ProFeature.LIVE_REPLAY)) {
            paywall(ProFeature.LIVE_REPLAY, open)
            return
        }
        controller.updateSettings { it.copy(replayBuffer = on) }
    }

    /**
     * 存最近 30 秒。`saveReplay` 成功時回傳位置字串：`content://` 開頭是相簿裡那一筆，給「打開／分享」；
     * 否則是 app 目錄裡的檔案路徑，只說存在哪。結果顯示一會兒自己收起來。
     */
    fun saveClip() {
        if (_clip.value == ClipUi.Saving) return
        clipJob?.cancel()
        _clip.value = ClipUi.Saving
        clipJob = viewModelScope.launch {
            val path = try {
                controller.saveReplay()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            _clip.value = if (path == null) {
                ClipUi.Failed
            } else {
                ClipUi.Saved(path.takeIf { it.startsWith(CONTENT_SCHEME) })
            }
            delay(CLIP_RESULT_MS)
            _clip.value = null
        }
    }

    fun dismissClip() {
        clipJob?.cancel()
        _clip.value = null
    }

    /** 沒解鎖的項目：開付費牆、不改設定（docs/28 §9.7）。 */
    fun paywall(feature: ProFeature, open: (String) -> Unit) {
        analytics.log(AnalyticsEvents.LIVE_PAYWALL, feature.source)
        open(feature.source)
    }

    fun paywallSource(source: String, open: (String) -> Unit) {
        analytics.log(AnalyticsEvents.LIVE_PAYWALL, source)
        open(source)
    }

    companion object {
        const val LAYOUT_FULL = "full"
        const val LAYOUT_PIP = "pip"
        private const val STOP_TIMEOUT_MS = 5_000L

        fun cameraRect(settings: LiveSettings, orientation: LiveOrientation): NormRect = when (orientation) {
            LiveOrientation.LANDSCAPE -> settings.camera.rectLandscape
            LiveOrientation.PORTRAIT -> settings.camera.rectPortrait
        }

        fun chatRect(settings: LiveSettings, orientation: LiveOrientation): NormRect = when (orientation) {
            LiveOrientation.LANDSCAPE -> settings.chatOverlay.rectLandscape
            LiveOrientation.PORTRAIT -> settings.chatOverlay.rectPortrait
        }

        /** 疊加的底色再淡也要留一點，不然白字壓在亮的遊戲畫面上讀不出來。 */
        const val CHAT_OPACITY_MIN = 0.2f
        private const val CLIP_RESULT_MS = 12_000L
        private const val CONTENT_SCHEME = "content://"
    }
}
