package com.dylan.remotepad.feature.stream.session

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import com.dylan.remotepad.core.copilot.config.ProviderConfigResolver
import com.dylan.remotepad.core.copilot.frame.FrameEncoder
import com.dylan.remotepad.core.copilot.frame.FrameSourceRegistry
import com.dylan.remotepad.core.copilot.gate.CopilotAvailability
import com.dylan.remotepad.core.copilot.gate.CopilotGate
import com.dylan.remotepad.core.copilot.guide.Block
import com.dylan.remotepad.core.copilot.guide.Guide
import com.dylan.remotepad.core.copilot.guide.GuideClientRouter
import com.dylan.remotepad.core.copilot.guide.GuideDepth
import com.dylan.remotepad.core.copilot.guide.GuideEvent
import com.dylan.remotepad.core.copilot.guide.GuideMarkdown
import com.dylan.remotepad.core.copilot.guide.GuidePrompts
import com.dylan.remotepad.core.copilot.guide.GuideProtocol
import com.dylan.remotepad.core.copilot.guide.GuideRequest
import com.dylan.remotepad.core.copilot.guide.GuideSections
import com.dylan.remotepad.core.copilot.guide.GuideSession
import com.dylan.remotepad.core.copilot.guide.GuideStore
import com.dylan.remotepad.core.copilot.guide.GuideSuggestRequest
import com.dylan.remotepad.core.copilot.guide.GuideSuggestResult
import com.dylan.remotepad.core.copilot.guide.GuideSuggester
import com.dylan.remotepad.core.copilot.guide.GuideSummary
import com.dylan.remotepad.core.copilot.guide.GuideVersion
import com.dylan.remotepad.core.copilot.guide.toGuideError
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 攻略面板的狀態（docs/23/08 §2.2）。
 *
 * - 「目前顯示的 markdown」：串流中且不是追問短答時是 [streamingMarkdown]，否則是 [guide] 的第 [versionIndex] 版；
 *   [blocks] 是它的解析結果，[stepsIndex] 是步驟清單在 [blocks] 裡的位置（-1 表示沒有）。
 * - 追問進行中：[streamingIsFollowUp] 為 true 時 [streamingMarkdown] 是短答，掛在 [pendingQuestion] 底下；
 *   回應一以 `# ` 開頭就是整份新版，改顯示在攻略卡。
 */
data class GuideUiState(
    val open: Boolean = false,
    val tab: Tab = Tab.CURRENT,
    /** 入口該不該出現：READY 或 NO_KEY，且 Remote Config 的攻略開關開著。 */
    val enabled: Boolean = false,
    val availability: CopilotAvailability = CopilotAvailability.DISABLED_REMOTE,
    val gameName: String = "",
    val topic: String = "",
    val phase: Phase = Phase.IDLE,
    /** 已發出的搜尋；null 是拿不到關鍵詞的那種（Gemini），顯示通用「搜尋中…」。 */
    val searches: List<String?> = emptyList(),
    val elapsedSec: Int = 0,
    val error: CopilotError? = null,
    val guide: Guide? = null,
    val versionIndex: Int = 0,
    val streamingMarkdown: String = "",
    val streamingIsFollowUp: Boolean = false,
    /** 進行中的追問文字（短答列的「問」）。 */
    val pendingQuestion: String? = null,
    val followUpText: String = "",
    val attachFrame: Boolean = false,
    /** 目前顯示的這份有沒有搜網路；false → 攻略卡頂部「未搜尋網路」。 */
    val searched: Boolean = true,
    /** 這次研究部分搜尋失敗（只在剛完成的那次有，重開舊攻略時不顯示）。 */
    val searchIncomplete: Boolean = false,
    /** 每份估價（美元微單位）；0 表示不顯示。 */
    val priceMicros: Long = 0L,
    val recent: List<GuideSummary> = emptyList(),
    val blocks: List<Block> = emptyList(),
    val stepsIndex: Int = -1,
    /** 面板裡最近按的是哪一顆按住說話鍵：決定辨識結果去哪、「正在聽」顯示在哪一欄；null 是從面板外來的語音。 */
    val voiceTarget: VoiceTarget? = null,
    /** 看畫面認遊戲＋出預設主題的進度。 */
    val suggestPhase: SuggestPhase = SuggestPhase.IDLE,
    /** 模型給的預設主題；空的時候 UI 退回通用的那幾個。 */
    val suggestedTopics: List<String> = emptyList(),
) {
    enum class Tab { CURRENT, RECENT }

    enum class SuggestPhase { IDLE, LOADING, DONE, FAILED }

    enum class VoiceTarget { TOPIC, FOLLOW_UP }

    enum class Phase { IDLE, SEARCHING, WRITING, DONE, ERROR }

    /** 有請求在跑。 */
    val busy: Boolean get() = phase == Phase.SEARCHING || phase == Phase.WRITING

    /** 攻略卡在顯示串流中的新攻略（或新版），版本切換、來源、勾選先收起來。 */
    val streamingMain: Boolean get() = busy && !streamingIsFollowUp

    /** 目前顯示的這一版（串流中的新攻略不算）。 */
    val shownVersion: GuideVersion? get() = if (streamingMain) null else guide?.versions?.getOrNull(versionIndex)

    /** 步驟勾選只在看最新版、而且沒有在出新版時可用。 */
    val stepsEditable: Boolean
        get() = !streamingMain && guide != null && versionIndex == guide.versions.lastIndex
}

/**
 * 攻略面板的 ViewModel（docs/23/08 §2、§4）。
 *
 * 與 [CopilotViewModel]、[StreamSessionViewModel] 掛在同一個導航項目上，一次串流會話一個。
 * 面板關閉或串流頁暫時離開時**不取消**進行中的請求（花了錢），完成後攻略照樣存進 [GuideStore]；
 * 被移出堆疊（[onCleared]）時才隨 viewModelScope 一起取消。
 */
@HiltViewModel
class GuideViewModel @Inject constructor(
    private val session: GuideSession,
    private val suggester: GuideSuggester,
    private val store: GuideStore,
    private val frames: FrameSourceRegistry,
    private val configResolver: ProviderConfigResolver,
    private val prefs: CopilotPreferences,
    gate: CopilotGate,
    private val analytics: AppAnalytics,
) : ViewModel() {

    private val _uiState = MutableStateFlow(GuideUiState())
    val uiState: StateFlow<GuideUiState> = _uiState.asStateFlow()

    /** 存檔不跟 viewModelScope 走：離開串流頁的那一刻剛好在 debounce 裡，勾選也不能丟。 */
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var sections: GuideSections? = null
    private var runningGame: String? = null
    private var isPs5: Boolean = true

    /** 使用者改過遊戲名：之後 [setStreamContext] 不再覆蓋。 */
    private var gameEdited = false
    private var openReported = false

    private var researchJob: Job? = null
    private var tickerJob: Job? = null
    private var flushJob: Job? = null
    private var saveJob: Job? = null
    private var suggestJob: Job? = null

    /** 上次認遊戲＋出主題完成的時間（elapsedRealtime）；0 表示這次串流還沒做過。 */
    private var suggestedAt = 0L

    /** 模型從畫面認出的遊戲名；主機沒回報、使用者也沒填時拿來填遊戲欄。 */
    private var detectedGame: String? = null

    /** 進行中請求的累積文字；UI 經節流後的 [GuideUiState.streamingMarkdown] 拿。 */
    private val streamBuffer = StringBuilder()
    private var streamFollowUp = false
    private var lastFlushAt = 0L
    private var startedAt = 0L

    /** 首次研究開始前顯示中的攻略：取消或失敗時放回去。 */
    private var previousGuide: Guide? = null
    private var previousVersionIndex = 0

    init {
        viewModelScope.launch {
            var availability = CopilotAvailability.DISABLED_REMOTE
            var guideOn = false
            launch {
                gate.guideEnabled.collect { on ->
                    guideOn = on
                    _uiState.update { it.copy(enabled = isEnabled(availability, guideOn)) }
                }
            }
            gate.availability.collect { value ->
                availability = value
                _uiState.update { it.copy(availability = value, enabled = isEnabled(value, guideOn)) }
            }
        }
        viewModelScope.launch {
            store.summaries.collect { list -> _uiState.update { it.copy(recent = list) } }
        }
    }

    private fun isEnabled(availability: CopilotAvailability, guideOn: Boolean): Boolean =
        guideOn && (availability == CopilotAvailability.READY || availability == CopilotAvailability.NO_KEY)

    // ---- 串流頁轉過來的東西 ----

    /** 版型三節的當地語言標題；串流頁用字串資源組好傳一次（語系變了會再傳）。 */
    fun setSections(value: GuideSections) {
        sections = value
    }

    fun setStreamContext(runningGame: String?, isPs5: Boolean) {
        val gameChanged = runningGame != this.runningGame
        this.runningGame = runningGame
        this.isPs5 = isPs5
        if (gameChanged && runningGame != null) {
            // 主機回報換了遊戲：舊的判斷與主題作廢，面板開著就重新看一次
            detectedGame = null
            suggestedAt = 0L
            suggestJob?.cancel()
            _uiState.update { it.copy(suggestPhase = GuideUiState.SuggestPhase.IDLE, suggestedTopics = emptyList()) }
        }
        if (!gameEdited) _uiState.update { it.copy(gameName = runningGame ?: detectedGame.orEmpty()) }
        if (gameChanged && _uiState.value.open) maybeSuggest()
    }

    /** 串流頁離開組合（跳付費牆等）：請求照跑，只停計時；回來後下一個事件會把計時接回去。 */
    fun onScreenLeft() {
        tickerJob?.cancel()
        tickerJob = null
    }

    fun onPipChanged(inPip: Boolean) {
        if (inPip) close()
    }

    // ---- 面板 ----

    fun open() {
        if (!_uiState.value.enabled) return
        if (!openReported) {
            openReported = true
            analytics.log(AnalyticsEvents.COPILOT_GUIDE_OPEN)
        }
        _uiState.update { it.copy(open = true) }
        maybeSuggest()
    }

    fun close() = _uiState.update { it.copy(open = false, voiceTarget = null) }

    fun toggle() = if (_uiState.value.open) close() else open()

    fun setTab(tab: GuideUiState.Tab) = _uiState.update { it.copy(tab = tab) }

    fun setGameName(value: String) {
        gameEdited = true
        _uiState.update { it.copy(gameName = value) }
    }

    fun setTopic(value: String) = _uiState.update { it.copy(topic = value) }

    /** 快捷主題：填進主題欄並直接搜。字串由 UI 從資源帶進來。 */
    fun useQuickTopic(topic: String) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(topic = topic) }
        search()
    }

    // ---- 認遊戲＋預設主題 ----

    /** 面板打開時自動做一次；做過且還新（[SUGGEST_TTL_MS] 內）就不重做，失敗了下次打開再試。 */
    private fun maybeSuggest() {
        val state = _uiState.value
        if (state.suggestPhase == GuideUiState.SuggestPhase.LOADING) return
        if (state.suggestPhase == GuideUiState.SuggestPhase.DONE && suggestedAt != 0L &&
            SystemClock.elapsedRealtime() - suggestedAt < SUGGEST_TTL_MS
        ) {
            return
        }
        suggest()
    }

    /** 「重新判斷」：換了場景或主題不合用時手動再看一次畫面。 */
    fun refreshSuggestions() {
        if (_uiState.value.suggestPhase == GuideUiState.SuggestPhase.LOADING) return
        suggest()
    }

    private fun suggest() {
        val state = _uiState.value
        if (!state.enabled || state.availability != CopilotAvailability.READY) return
        suggestJob?.cancel()
        _uiState.update { it.copy(suggestPhase = GuideUiState.SuggestPhase.LOADING) }
        suggestJob = viewModelScope.launch {
            val config = configResolver.current()
            if (config == null) {
                _uiState.update { it.copy(suggestPhase = GuideUiState.SuggestPhase.FAILED) }
                return@launch
            }
            // 使用者填的遊戲名優先當提示，其次是主機回報的
            val hint = _uiState.value.gameName.trim().takeIf { it.isNotEmpty() } ?: runningGame
            val frame = captureFrame()
            if (frame == null && hint == null) {
                // 沒畫面也沒遊戲名，問了也只會拿到通用主題：省一次錢
                _uiState.update { it.copy(suggestPhase = GuideUiState.SuggestPhase.FAILED) }
                return@launch
            }
            val recentTopics = _uiState.value.recent
                .filter { hint != null && it.gameName.equals(hint, ignoreCase = true) }
                .map { it.topic }
                .take(MAX_RECENT_TOPICS)
            val result = suggester.suggest(
                GuideSuggestRequest(
                    config = config,
                    frame = frame,
                    hintGame = hint,
                    isPs5 = isPs5,
                    languageName = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH),
                    recentTopics = recentTopics,
                ),
            )
            when (result) {
                is GuideSuggestResult.Ok -> {
                    val suggestion = result.suggestion
                    suggestedAt = SystemClock.elapsedRealtime()
                    suggestion.game?.let { detectedGame = it }
                    _uiState.update {
                        it.copy(
                            suggestPhase = GuideUiState.SuggestPhase.DONE,
                            suggestedTopics = suggestion.topics,
                            // 使用者沒改過、主機也沒回報時才填；主機回報的名字比看圖準
                            gameName = if (!gameEdited && runningGame == null && suggestion.game != null) {
                                suggestion.game.orEmpty()
                            } else {
                                it.gameName
                            },
                        )
                    }
                    analytics.log(AnalyticsEvents.COPILOT_GUIDE_SUGGEST, if (suggestion.game != null) "game" else "no_game")
                    val price = configResolver.priceMicros(config.model)
                    saveScope.launch { runCatching { prefs.recordAsk(monthStamp(), price) } }
                }

                is GuideSuggestResult.Failed -> {
                    Log.w(TAG, "guide suggest failed: ${result.error.tag}")
                    analytics.log(AnalyticsEvents.COPILOT_GUIDE_SUGGEST, result.error.tag)
                    _uiState.update { it.copy(suggestPhase = GuideUiState.SuggestPhase.FAILED) }
                }
            }
        }
    }

    fun setFollowUpText(value: String) = _uiState.update { it.copy(followUpText = value) }

    fun setAttachFrame(value: Boolean) = _uiState.update { it.copy(attachFrame = value) }

    /** 面板裡的按住說話鍵按下：記住這段語音要給主題欄還是追問列。 */
    fun setVoiceTarget(target: GuideUiState.VoiceTarget) = _uiState.update { it.copy(voiceTarget = target) }

    /**
     * 語音沒命中指令（docs/23/08 §2.3）：面板開著且有攻略 → 當追問送出；
     * 否則開面板並填進主題欄，不自動搜（讓使用者確認，搜一次要錢）。
     * 面板裡按的是主題列那顆鍵（[GuideUiState.VoiceTarget.TOPIC]）時，有攻略也填主題欄。
     */
    fun onVoiceText(text: String) {
        val value = text.trim()
        if (value.isEmpty() || !_uiState.value.enabled) return
        val state = _uiState.value
        val toTopic = state.open && state.voiceTarget == GuideUiState.VoiceTarget.TOPIC
        if (!toTopic && state.open && state.guide != null && state.tab == GuideUiState.Tab.CURRENT) {
            _uiState.update { it.copy(followUpText = value) }
            if (!state.busy) sendFollowUp()
            return
        }
        open()
        _uiState.update { it.copy(tab = GuideUiState.Tab.CURRENT, topic = value) }
    }

    // ---- 研究與追問 ----

    fun search() {
        val state = _uiState.value
        val topic = state.topic.trim()
        if (topic.isEmpty() || state.busy || !state.enabled) return
        val game = state.gameName.trim().takeIf { it.isNotEmpty() }
        // 同一遊戲同一主題再搜一次＝重新研究（加一版）；換了主題就是新攻略
        val current = state.guide
        val existing = current?.takeIf { it.topic == topic && it.gameName == game }
        if (existing == null) {
            previousGuide = current
            previousVersionIndex = state.versionIndex
        }
        start(topic = topic, gameName = game, existing = existing, followUp = null, attachFrame = false)
    }

    fun sendFollowUp() {
        val state = _uiState.value
        val text = state.followUpText.trim()
        val guide = state.guide ?: return
        if (text.isEmpty() || state.busy || !state.enabled) return
        _uiState.update { it.copy(followUpText = "") }
        start(
            topic = guide.topic,
            gameName = guide.gameName,
            existing = guide,
            followUp = text,
            attachFrame = state.attachFrame,
        )
    }

    /** 取消進行中的請求：首次研究就退回原本顯示的攻略，追問與重新研究留在原攻略。 */
    fun cancel() {
        if (!_uiState.value.busy) return
        researchJob?.cancel()
        researchJob = null
        stopStreaming()
        _uiState.update { restoreAfterAbort(it).copy(error = null) }
        recomputeBlocks()
    }

    private fun start(topic: String, gameName: String?, existing: Guide?, followUp: String?, attachFrame: Boolean) {
        researchJob?.cancel()
        stopStreaming()
        streamFollowUp = followUp != null
        startedAt = SystemClock.elapsedRealtime()
        _uiState.update {
            it.copy(
                phase = GuideUiState.Phase.SEARCHING,
                searches = emptyList(),
                elapsedSec = 0,
                error = null,
                guide = existing,
                versionIndex = existing?.versions?.lastIndex ?: 0,
                streamingMarkdown = "",
                streamingIsFollowUp = followUp != null,
                pendingQuestion = followUp,
                searchIncomplete = false,
            )
        }
        recomputeBlocks()
        ensureTicker()
        researchJob = viewModelScope.launch {
            val config = configResolver.current()
            if (config == null) {
                fail(CopilotError.NoKey)
                return@launch
            }
            val searched = GuideClientRouter.protocolOf(config) != GuideProtocol.PLAIN
            _uiState.update {
                it.copy(searched = searched, priceMicros = configResolver.guidePriceMicros(config.provider))
            }
            val frame = if (followUp != null && attachFrame) captureFrame() else null
            val settings = runCatching { prefs.settings.first() }.getOrNull()
            val request = session.buildRequest(
                config = config,
                guide = existing,
                topic = topic,
                gameName = gameName,
                isPs5 = isPs5,
                languageName = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH),
                sections = sections ?: DEFAULT_SECTIONS,
                depth = GuideDepth.fromId(settings?.guideDepth),
                english = settings?.guideEnglish ?: CopilotPreferences.DEFAULT_GUIDE_ENGLISH,
                followUp = followUp,
                frame = frame,
            )
            if (followUp == null) {
                analytics.log(AnalyticsEvents.COPILOT_GUIDE_SEARCH, config.provider.id)
            } else {
                analytics.log(AnalyticsEvents.COPILOT_GUIDE_FOLLOWUP, if (frame != null) "with_frame" else "text")
            }
            var firstTextAt = 0L
            var finished = false
            try {
                session.research(request).collect { event ->
                    ensureTicker()
                    when (event) {
                        is GuideEvent.Searching -> {
                            _uiState.update { it.copy(searches = it.searches + event.query?.trim()?.takeIf(String::isNotEmpty)) }
                        }

                        is GuideEvent.Text -> {
                            if (event.delta.isEmpty()) return@collect
                            if (firstTextAt == 0L) {
                                firstTextAt = SystemClock.elapsedRealtime()
                                analytics.log(AnalyticsEvents.COPILOT_GUIDE_FIRST_TOKEN, firstTokenBucket(firstTextAt - startedAt))
                                _uiState.update { it.copy(phase = GuideUiState.Phase.WRITING) }
                            }
                            streamBuffer.append(event.delta)
                            scheduleFlush()
                        }

                        is GuideEvent.Done -> {
                            finished = true
                            onDone(config, request, existing, event)
                        }

                        is GuideEvent.Failed -> {
                            finished = true
                            fail(event.error)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "guide research failed", e)
                finished = true
                fail(e.toGuideError())
            }
            // 串流斷在半路、沒有 Done 也沒有 Failed：當成看不懂的回覆，不要一直轉圈
            if (!finished) fail(CopilotError.Malformed("stream ended early"))
        }
    }

    private fun onDone(config: ProviderConfig, request: GuideRequest, existing: Guide?, event: GuideEvent.Done) {
        val result = event.result
        // 追問期間使用者可能又勾了步驟：以畫面上最新的那份為準
        val base = _uiState.value.guide?.takeIf { existing != null && it.id == existing.id } ?: existing
        val merged = session.merge(base, request, result, System.currentTimeMillis())
        stopStreaming()
        previousGuide = null
        val index = merged.versions.lastIndex
        _uiState.update {
            it.copy(
                phase = GuideUiState.Phase.DONE,
                guide = merged,
                versionIndex = index,
                streamingMarkdown = "",
                streamingIsFollowUp = false,
                pendingQuestion = null,
                searched = merged.versions[index].searched,
                searchIncomplete = result.searchIncomplete,
                error = null,
            )
        }
        recomputeBlocks()
        saveNow(merged)
        analytics.log(AnalyticsEvents.COPILOT_GUIDE_DONE, doneBucket(SystemClock.elapsedRealtime() - startedAt))
        if (!result.searched) analytics.log(AnalyticsEvents.COPILOT_GUIDE_PLAIN)
        if (request.followUp != null && GuidePrompts.isRevision(result.markdown)) {
            analytics.log(AnalyticsEvents.COPILOT_GUIDE_REVISE)
        }
        val price = configResolver.guidePriceMicros(config.provider)
        saveScope.launch { runCatching { prefs.recordGuide(monthStamp(), price, result.searchCount) } }
    }

    private fun fail(error: CopilotError) {
        analytics.log(AnalyticsEvents.COPILOT_GUIDE_ERROR, error.tag)
        if (error == CopilotError.Timeout) analytics.log(AnalyticsEvents.COPILOT_GUIDE_DONE, BUCKET_TIMEOUT)
        stopStreaming()
        _uiState.update { restoreAfterAbort(it).copy(phase = GuideUiState.Phase.ERROR, error = error) }
        recomputeBlocks()
    }

    /** 首次研究被取消或失敗：放回原本顯示的攻略。追問與重新研究的 guide 本來就沒換。 */
    private fun restoreAfterAbort(state: GuideUiState): GuideUiState {
        val restoreGuide = if (state.guide == null) previousGuide else state.guide
        val restoreIndex = if (state.guide == null) previousVersionIndex else state.versionIndex
        previousGuide = null
        val version = restoreGuide?.versions?.getOrNull(restoreIndex)
        return state.copy(
            phase = if (restoreGuide != null) GuideUiState.Phase.DONE else GuideUiState.Phase.IDLE,
            guide = restoreGuide,
            versionIndex = restoreIndex,
            streamingMarkdown = "",
            streamingIsFollowUp = false,
            pendingQuestion = null,
            searched = version?.searched ?: state.searched,
        )
    }

    private suspend fun captureFrame(): CopilotFrame? {
        val bitmap = runCatching { frames.captureBitmap() }.getOrNull() ?: return null
        return try {
            FrameEncoder.encode(bitmap)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        } finally {
            bitmap.recycle()
        }
    }

    // ---- 串流文字節流 ----

    /** 每個 delta 都重解析太浪費：最多每 [FLUSH_INTERVAL_MS] 把累積的文字交給畫面一次。 */
    private fun scheduleFlush() {
        if (flushJob?.isActive == true) return
        val wait = (lastFlushAt + FLUSH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        flushJob = viewModelScope.launch {
            if (wait > 0) delay(wait)
            flushStreaming()
        }
    }

    private fun flushStreaming() {
        lastFlushAt = SystemClock.elapsedRealtime()
        val text = streamBuffer.toString()
        // 追問的回應以 `# ` 開頭就是整份新版：改顯示在攻略卡；只有一個 `#` 還分不出來，先不顯示
        val head = text.trimStart()
        val followUpShort = streamFollowUp && !GuidePrompts.isRevision(text)
        val shown = if (streamFollowUp && head == "#") "" else text
        _uiState.update { it.copy(streamingMarkdown = shown, streamingIsFollowUp = followUpShort) }
        recomputeBlocks()
    }

    private fun stopStreaming() {
        flushJob?.cancel()
        flushJob = null
        tickerJob?.cancel()
        tickerJob = null
        streamBuffer.setLength(0)
        lastFlushAt = 0L
    }

    private fun ensureTicker() {
        if (tickerJob?.isActive == true || !_uiState.value.busy) return
        tickerJob = viewModelScope.launch {
            while (isActive) {
                _uiState.update { it.copy(elapsedSec = ((SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()) }
                delay(1_000L)
                if (!_uiState.value.busy) break
            }
        }
    }

    /** 依目前狀態重算攻略卡要顯示的 blocks 與步驟清單位置。 */
    private fun recomputeBlocks() {
        val state = _uiState.value
        val markdown = if (state.streamingMain) state.streamingMarkdown else state.shownVersion?.markdown.orEmpty()
        val blocks = if (markdown.isBlank()) emptyList() else GuideMarkdown.parse(markdown)
        val steps = if (blocks.isEmpty()) -1 else GuideMarkdown.stepsListIndex(blocks)
        _uiState.update { it.copy(blocks = blocks, stepsIndex = steps) }
    }

    // ---- 攻略卡 ----

    fun toggleStep(index: Int) {
        val state = _uiState.value
        val guide = state.guide ?: return
        if (!state.stepsEditable) return
        val checked = if (index in guide.checkedSteps) guide.checkedSteps - index else guide.checkedSteps + index
        val updated = guide.copy(checkedSteps = checked)
        _uiState.update { it.copy(guide = updated) }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            saveJob = null
            saveNow(_uiState.value.guide ?: return@launch)
        }
    }

    fun selectVersion(index: Int) {
        val state = _uiState.value
        val guide = state.guide ?: return
        if (state.streamingMain || index !in guide.versions.indices) return
        _uiState.update { it.copy(versionIndex = index, searched = guide.versions[index].searched) }
        recomputeBlocks()
    }

    /** 「複製」：目前顯示這一版的純文字，後面附來源網址。 */
    fun copyText(): String {
        val state = _uiState.value
        val body = GuideMarkdown.plainText(state.blocks)
        val sources = state.shownVersion?.sources.orEmpty()
        if (sources.isEmpty()) return body
        return body + "\n\n" + sources.joinToString("\n") { s -> s.title?.let { "$it ${s.url}" } ?: s.url }
    }

    fun onSourceOpened() = analytics.log(AnalyticsEvents.COPILOT_GUIDE_SOURCE_OPEN)

    // ---- 攻略庫 ----

    fun openRecent(id: String) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            val guide = store.load(id) ?: return@launch
            analytics.log(AnalyticsEvents.COPILOT_GUIDE_REOPEN)
            val index = guide.versions.lastIndex
            if (guide.gameName != null) gameEdited = guide.gameName != runningGame
            _uiState.update {
                it.copy(
                    tab = GuideUiState.Tab.CURRENT,
                    phase = GuideUiState.Phase.DONE,
                    error = null,
                    guide = guide,
                    versionIndex = index,
                    topic = guide.topic,
                    gameName = guide.gameName ?: it.gameName,
                    searched = guide.versions.getOrNull(index)?.searched ?: true,
                    searchIncomplete = false,
                    streamingMarkdown = "",
                    pendingQuestion = null,
                )
            }
            recomputeBlocks()
        }
    }

    fun deleteGuide(id: String) {
        val state = _uiState.value
        if (state.guide?.id == id) {
            if (state.busy) return
            saveJob?.cancel()
            saveJob = null
            _uiState.update {
                it.copy(guide = null, phase = GuideUiState.Phase.IDLE, error = null, searchIncomplete = false)
            }
            recomputeBlocks()
        }
        saveScope.launch { runCatching { store.delete(id) } }
    }

    private fun saveNow(guide: Guide) {
        saveScope.launch {
            try {
                store.save(guide)
            } catch (e: Exception) {
                Log.w(TAG, "save guide failed", e)
            }
        }
    }

    override fun onCleared() {
        // 勾選還在 debounce 裡：立刻寫掉
        if (saveJob != null) {
            saveJob?.cancel()
            _uiState.value.guide?.let(::saveNow)
        }
        stopStreaming()
        super.onCleared()
    }

    private companion object {
        const val TAG = "GuideVM"
        const val FLUSH_INTERVAL_MS = 100L
        const val SAVE_DEBOUNCE_MS = 300L
        const val BUCKET_TIMEOUT = "timeout"

        /** 預設主題多久算舊：超過就在下次打開面板時重看一次畫面（玩家多半已經換了場景）。 */
        const val SUGGEST_TTL_MS = 10 * 60_000L

        /** 送給模型「已經查過、別重複」的主題數上限。 */
        const val MAX_RECENT_TOPICS = 8

        /** 串流頁還沒把字串資源傳進來時的保底（理論上不會發生）。 */
        val DEFAULT_SECTIONS = GuideSections("Summary", "Preparation", "Steps", "Common mistakes")
    }
}

/** 首字延遲分桶（docs/23/08 §3.7）：lt5s／lt15s／lt30s／ge30s。 */
internal fun firstTokenBucket(ms: Long): String = when {
    ms < 5_000L -> "lt5s"
    ms < 15_000L -> "lt15s"
    ms < 30_000L -> "lt30s"
    else -> "ge30s"
}

/** 完成延遲分桶：lt10s／lt30s／lt60s／ge60s。 */
internal fun doneBucket(ms: Long): String = when {
    ms < 10_000L -> "lt10s"
    ms < 30_000L -> "lt30s"
    ms < 60_000L -> "lt60s"
    else -> "ge60s"
}

private fun monthStamp(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
