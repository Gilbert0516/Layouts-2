package com.dylan.remotepad.feature.stream.session

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotEvent
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.config.ProviderConfigResolver
import com.dylan.remotepad.core.copilot.frame.FrameEncoder
import com.dylan.remotepad.core.copilot.frame.FrameSource
import com.dylan.remotepad.core.copilot.frame.FrameSourceRegistry
import com.dylan.remotepad.core.copilot.gate.CopilotAvailability
import com.dylan.remotepad.core.copilot.gate.CopilotGate
import com.dylan.remotepad.core.copilot.prompt.CopilotMode
import com.dylan.remotepad.core.copilot.prompt.PromptCatalog
import com.dylan.remotepad.core.copilot.prompt.PromptContext
import com.dylan.remotepad.core.copilot.session.CopilotSession
import com.dylan.remotepad.core.copilot.voice.SpeechOutput
import com.dylan.remotepad.core.copilot.voice.VoiceAction
import com.dylan.remotepad.core.copilot.voice.VoiceBindings
import com.dylan.remotepad.core.copilot.voice.VoiceCommandId
import com.dylan.remotepad.core.copilot.voice.VoiceCommandMapper
import com.dylan.remotepad.core.copilot.voice.VoiceCommandTable
import com.dylan.remotepad.core.copilot.voice.VoiceInput
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import com.dylan.remotepad.core.input.aux.AuxInputRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 串流頁上 AI 副駕駛的狀態（docs/23/06 §2.2、§3.2、§3.9）。
 *
 * - [visible]：字幕條要不要顯示（答題中、有答案或有錯誤）；[dismiss] 收掉。
 * - [answer] 是要顯示的文字：已經去掉 [PromptCatalog.GUESS_PREFIX]，[guess] 為 true 時字幕條掛「推測」標籤。
 * - [mode] 是**這一題**實際用的模式（字幕條現在只給口述畫面用，docs/23/08 §2.3）。
 * - [rounds] 是 thread 裡已經完成的輪數；大於 0 時下一題算追問。
 * - 語音（§3.7）：[voiceAvailable] 是系統有沒有辨識服務；[micDenied] 是這次會話裡拒絕過麥克風權限。
 *   兩者任一不成立時（[voiceEntry] 為 false）HUD 與提問列都不畫麥克風。
 */
data class CopilotUiState(
    val availability: CopilotAvailability = CopilotAvailability.DISABLED_REMOTE,
    val promptOpen: Boolean = false,
    /** 正在辨識：按著麥克風，或放開後等最終結果。 */
    val listening: Boolean = false,
    /** 辨識到一半的文字，[listening] 時提問列顯示它。 */
    val partialText: String = "",
    /** 上一段語音沒聽到（或辨識失敗）：提問列提示「沒聽到」，留著讓人再按一次。 */
    val noSpeech: Boolean = false,
    /** 系統有沒有語音辨識服務（[VoiceInput.available]）。 */
    val voiceAvailable: Boolean = false,
    /** 這次會話裡拒絕過麥克風權限：HUD 不畫麥克風，提問列提示麥克風沒開。 */
    val micDenied: Boolean = false,
    val visible: Boolean = false,
    val answer: String = "",
    val answering: Boolean = false,
    val error: CopilotError? = null,
    val expanded: Boolean = false,
    val guess: Boolean = false,
    val mode: CopilotMode = CopilotMode.COACH,
    val rounds: Int = 0,
    /** 偏好：長按畫面提問。 */
    val longPress: Boolean = CopilotPreferences.DEFAULT_LONG_PRESS,
    /** 每一題遞增；字幕條用它重置 8 秒淡出的計時。 */
    val answerSerial: Int = 0,
) {
    /** 串流頁該不該出現入口（HUD 兩顆鍵、快捷面板那一列）。 */
    val entryAvailable: Boolean
        get() = availability == CopilotAvailability.READY || availability == CopilotAvailability.NO_KEY

    /** 要不要畫麥克風（HUD 與提問列）。 */
    val voiceEntry: Boolean
        get() = voiceAvailable && !micDenied
}

/**
 * 語音指令裡要串流頁做的事（docs/23/06 §3.7、§3.8）。由串流頁經 [CopilotViewModel.attachVoiceHost] 掛上，
 * 離開組合時拿掉；兩個 ViewModel 不互相持有。
 */
interface CopilotVoiceHost {
    /** 辨識要開麥克風了：暫停主機麥克風的本機收音（`pauseMicrophoneForVoice`）。 */
    fun onVoiceStart()

    /** 辨識結束（不論結果）：接回主機麥克風（`resumeMicrophoneAfterVoice`）。 */
    fun onVoiceEnd()

    /** 只有串流頁做得到的指令：[VoiceAction.Screenshot]、[VoiceAction.Home]、[VoiceAction.MicToggle]。 */
    fun onVoiceAction(action: VoiceAction)
}

/**
 * AI 副駕駛的串流頁 ViewModel（docs/23/06 §3.2 到 §3.10）。
 *
 * 和 [StreamSessionViewModel] 掛在同一個導航項目上（`hiltViewModel()`），所以一次串流會話一個；
 * 被移出堆疊時 [onCleared] 丟掉 thread 與 TTS。兩個 ViewModel 不互相持有：遊戲名與主機世代
 * 由串流頁經 [setStreamContext] 轉過來，畫面經 [FrameSourceRegistry] 拿。
 */
@HiltViewModel
class CopilotViewModel @Inject constructor(
    client: CopilotClient,
    private val frames: FrameSourceRegistry,
    private val configResolver: ProviderConfigResolver,
    private val prefs: CopilotPreferences,
    gate: CopilotGate,
    private val analytics: AppAnalytics,
    private val speech: SpeechOutput,
    private val voice: VoiceInput,
    private val aux: AuxInputRegistry,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    private val session = CopilotSession(client)

    private val _uiState = MutableStateFlow(CopilotUiState())
    val uiState: StateFlow<CopilotUiState> = _uiState.asStateFlow()

    private var askJob: Job? = null

    /** 按下（打開提問列）時取的第一幀；送出時再取一幀，兩張幾乎一樣就只送後者（§3.2 兩幀規則）。 */
    private var pendingF0: Bitmap? = null
    private var f0Job: Job? = null

    private var gameName: String? = null
    private var isPs5: Boolean = true
    private var tts: Boolean = CopilotPreferences.DEFAULT_TTS
    private var entryReported = false

    // ---- 語音（§3.7、§3.8）----
    private val voiceKeywords: Map<VoiceCommandId, List<String>> = VoiceCommandTable.load(context)
    private var bindingsJson: String? = null
    private var bindings: VoiceBindings = VoiceBindings.DEFAULT
    private var mapper = VoiceCommandMapper(voiceKeywords, bindings)
    private var voiceHost: CopilotVoiceHost? = null

    /**
     * 語音沒命中指令時的去處（docs/23/08 §2.3）：串流頁掛成攻略面板的 `onVoiceText`，離開組合時清掉。
     * null（攻略關閉或還沒掛上）時只收提問列。
     */
    var onVoiceQuestion: ((String) -> Unit)? = null

    /**
     * 攻略面板開著（docs/23/08 §2.3）：語音從面板裡的按住說話鍵進來，辨識狀態由面板自己畫。
     * 這時提問列只當語音流程的內部狀態：不取第一幀（沒有要問畫面），辨識一結束就收回，
     * 不留一個看不見的提問列擋返回鍵。由串流頁跟著面板開關設定。
     */
    var panelVoice: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // 面板開關之間換了顯示的地方，上一段的「沒聽到」不帶過去
            _uiState.update { it.copy(noSpeech = false) }
        }

    /** 一段辨識進行中（[VoiceInput.start] 到 onEnd）。只在主執行緒讀寫。 */
    private var voiceActive = false

    /** 每段辨識遞增；舊會話晚到的回呼靠它丟掉。 */
    private var voiceSerial = 0

    /** 命中了要串流頁做的指令：等辨識結束、主機麥克風接回去之後再交出去。 */
    private var pendingHostAction: Pair<VoiceCommandId, VoiceAction>? = null

    /** 放開麥克風的時間（uptimeMillis），量「放開到指令送出」用；0 表示還沒放開。 */
    private var micUpAt = 0L

    init {
        _uiState.update { it.copy(voiceAvailable = voice.available) }
        viewModelScope.launch {
            gate.availability.collect { value ->
                _uiState.update { it.copy(availability = value) }
                if (value == CopilotAvailability.READY && tts) speech.prepare()
            }
        }
        viewModelScope.launch {
            prefs.settings.collect { s ->
                tts = s.tts
                if (s.voiceBindingsJson != bindingsJson) {
                    bindingsJson = s.voiceBindingsJson
                    bindings = VoiceBindings.parse(s.voiceBindingsJson)
                    mapper = VoiceCommandMapper(voiceKeywords, bindings)
                }
                _uiState.update { it.copy(longPress = s.longPress) }
            }
        }
    }

    /** 串流頁把 [StreamUiState.runningGame] 與 [StreamUiState.isPs5] 轉過來。 */
    fun setStreamContext(runningGame: String?, isPs5: Boolean) {
        gameName = runningGame
        this.isPs5 = isPs5
    }

    fun attachFrameSource(source: FrameSource) = frames.set(source)

    fun detachFrameSource(source: FrameSource) = frames.clear(source)

    /** 入口第一次出現在畫面上（每次會話一次）。 */
    fun onEntryShown() {
        if (entryReported) return
        entryReported = true
        analytics.log(AnalyticsEvents.COPILOT_ENTRY_SHOW)
    }

    // ---- 提問列 ----

    /**
     * 打開「問我什麼？」並取第一幀。沒填 key 時不開提問列，直接在字幕條講「先到設定填 key」。
     */
    fun openPrompt() {
        when (_uiState.value.availability) {
            CopilotAvailability.READY -> Unit
            CopilotAvailability.NO_KEY -> {
                showError(CopilotError.NoKey)
                return
            }
            else -> return
        }
        if (_uiState.value.promptOpen) return
        _uiState.update { it.copy(promptOpen = true, expanded = false) }
        dropF0()
        f0Job = viewModelScope.launch { pendingF0 = frames.captureBitmap() }
    }

    fun closePrompt() {
        cancelVoice()
        hidePrompt()
    }

    /** 收提問列但不碰辨識（辨識結果自己決定要不要收）。 */
    private fun hidePrompt() {
        dropF0()
        _uiState.update { it.copy(promptOpen = false, listening = false, partialText = "", noSpeech = false) }
    }

    /**
     * 語音用的提問列：READY 照 [openPrompt] 取第一幀；NO_KEY 也打開（語音指令不需要 key），
     * 只是不取幀，沒命中指令時再講「先填 key」。
     */
    private fun openVoicePrompt() {
        when (_uiState.value.availability) {
            CopilotAvailability.READY ->
                if (panelVoice) {
                    if (!_uiState.value.promptOpen) _uiState.update { it.copy(promptOpen = true, expanded = false) }
                } else {
                    openPrompt()
                }
            CopilotAvailability.NO_KEY ->
                if (!_uiState.value.promptOpen) _uiState.update { it.copy(promptOpen = true, expanded = false) }
            else -> Unit
        }
    }

    // ---- 語音 ----

    /** 串流頁掛上語音要用的三條線（暫停／接回主機麥克風、截圖等指令）。 */
    fun attachVoiceHost(host: CopilotVoiceHost) {
        voiceHost = host
    }

    /** 串流頁離開組合：辨識到一半就取消，並先把主機麥克風接回去再拿掉。 */
    fun detachVoiceHost(host: CopilotVoiceHost) {
        if (voiceHost !== host) return
        cancelVoice()
        voiceHost = null
    }

    /**
     * 麥克風鍵按下（HUD 或提問列）。呼叫端已確認有 RECORD_AUDIO 權限。
     * 打開提問列、暫停主機麥克風、開始辨識；沒有辨識服務時不動作（打字入口已移到攻略面板）。
     */
    fun onMicDown() {
        val state = _uiState.value
        if (!state.entryAvailable) return
        if (!state.voiceEntry) return
        if (voiceActive) return
        openVoicePrompt()
        if (!_uiState.value.promptOpen) return
        voiceActive = true
        micUpAt = 0L
        pendingHostAction = null
        val serial = ++voiceSerial
        _uiState.update { it.copy(listening = true, partialText = "", noSpeech = false) }
        voiceHost?.onVoiceStart()
        voice.start(
            object : VoiceInput.Listener {
                override fun onPartial(text: String) {
                    if (serial == voiceSerial && voiceActive) _uiState.update { it.copy(partialText = text) }
                }

                override fun onResult(text: String) {
                    if (serial == voiceSerial && voiceActive) onUtterance(text)
                }

                override fun onError(code: Int) {
                    if (serial == voiceSerial && voiceActive) onVoiceError(code)
                }

                override fun onEnd() {
                    if (serial == voiceSerial) finishVoice()
                }
            },
        )
    }

    /** 麥克風鍵放開：停止收音、等最終結果（「正在聽」留到結果回來）。 */
    fun onMicUp() {
        if (!voiceActive) {
            _uiState.update { it.copy(listening = false) }
            return
        }
        micUpAt = SystemClock.uptimeMillis()
        voice.stop()
    }

    /** 串流頁要權限的結果（按麥克風時還沒授權）。拒絕就在提問列換成「麥克風沒開」的提示。 */
    fun onMicPermissionResult(granted: Boolean) {
        if (!granted) _uiState.update { it.copy(micDenied = true) }
        // 面板裡要完權限不開提問列：面板自己有按住說話鍵，再按一次就好
        if (!panelVoice) openVoicePrompt()
    }

    /** 最終結果：先比指令表，命中就執行；不命中交給攻略面板（沒 key 就講要填 key）。 */
    private fun onUtterance(text: String) {
        val id = mapper.match(text)
        if (id == null) {
            analytics.log(AnalyticsEvents.COPILOT_VOICE_MISS)
            when (_uiState.value.availability) {
                CopilotAvailability.READY -> {
                    hidePrompt()
                    onVoiceQuestion?.invoke(text)
                }
                CopilotAvailability.NO_KEY -> showError(CopilotError.NoKey)
                else -> hidePrompt()
            }
            return
        }
        analytics.log(AnalyticsEvents.COPILOT_VOICE_HIT, id.id)
        when (val action = bindings.actionFor(id)) {
            is VoiceAction.Buttons -> {
                hidePrompt()
                aux.pulse(action.buttons)
                logVoiceLatency(id)
            }

            VoiceAction.Describe -> describe()

            // 截圖要等提問列收掉、主機麥克風接回去再做：放到 finishVoice
            else -> {
                hidePrompt()
                pendingHostAction = id to action
            }
        }
    }

    private fun onVoiceError(code: Int) {
        if (VoiceInput.isPermissionError(code)) {
            _uiState.update { it.copy(micDenied = true) }
            return
        }
        if (!VoiceInput.isSilence(code)) Log.i(TAG, "voice error $code")
        // 沒聽到不報錯：提問列留著，提示換成「沒聽到」
        if (_uiState.value.promptOpen) _uiState.update { it.copy(noSpeech = true) }
    }

    /** 一段辨識結束（不論結果）：接回主機麥克風，再做等著的指令。 */
    private fun finishVoice() {
        if (!voiceActive) return
        voiceActive = false
        _uiState.update { it.copy(listening = false, partialText = "") }
        // 面板情境：不論命中、未命中、沒聽到或取消都收回提問列；noSpeech 留著給面板顯示「沒聽到」
        if (panelVoice && _uiState.value.promptOpen) {
            dropF0()
            _uiState.update { it.copy(promptOpen = false) }
        }
        val host = voiceHost
        host?.onVoiceEnd()
        val pending = pendingHostAction ?: return
        pendingHostAction = null
        host?.onVoiceAction(pending.second)
        logVoiceLatency(pending.first)
    }

    /** 取消進行中的辨識（關提問列、離開頁面）；等著的指令一起丟掉。 */
    private fun cancelVoice() {
        if (!voiceActive) return
        pendingHostAction = null
        voiceSerial++
        voice.cancel()
        // 舊會話的 onEnd 被 serial 擋掉了，這裡自己收
        finishVoice()
    }

    /** §3.8：放開到指令送出的毫秒數，只記 log（目標 < 300ms，離線辨識）。 */
    private fun logVoiceLatency(id: VoiceCommandId) {
        val upAt = micUpAt
        if (upAt == 0L) {
            Log.d(VOICE_TAG, "voice ${id.id}: sent before release")
        } else {
            Log.d(VOICE_TAG, "voice ${id.id}: ${SystemClock.uptimeMillis() - upAt}ms after release")
        }
    }

    /** 「唸給我聽」：口述畫面模式，問題固定。 */
    fun describe() {
        if (_uiState.value.availability == CopilotAvailability.NO_KEY) {
            showError(CopilotError.NoKey)
            return
        }
        if (_uiState.value.availability != CopilotAvailability.READY) return
        analytics.log(AnalyticsEvents.COPILOT_DESCRIBE)
        start(PromptCatalog.DESCRIBE_QUESTION, CopilotMode.DESCRIBE)
    }

    private fun start(question: String, mode: CopilotMode) {
        askJob?.cancel()
        speech.stop()
        val f0Pending = f0Job
        f0Job = null
        val serial = _uiState.value.answerSerial + 1
        _uiState.update {
            it.copy(
                promptOpen = false,
                listening = false,
                visible = true,
                answer = "",
                answering = true,
                error = null,
                guess = false,
                mode = mode,
                answerSerial = serial,
            )
        }
        askJob = viewModelScope.launch {
            // f0 可能還在拷（打開提問列馬上送出），等它好；拿不到就當沒有
            runCatching { f0Pending?.join() }
            val f0 = pendingF0
            pendingF0 = null
            val config = configResolver.current()
            if (config == null) {
                f0?.recycle()
                fail(CopilotError.NoKey)
                return@launch
            }
            val encoded = captureFrames(f0)
            if (encoded.isEmpty()) {
                fail(CopilotError.Unknown("no_frame"))
                return@launch
            }
            val promptContext = PromptContext(
                gameName = gameName,
                isPs5 = isPs5,
                languageName = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH),
                mode = mode,
            )
            analytics.log(AnalyticsEvents.COPILOT_ASK, config.provider.id)
            if (session.rounds > 0) analytics.log(AnalyticsEvents.COPILOT_FOLLOWUP)

            val startedAt = SystemClock.elapsedRealtime()
            var firstTextAt = 0L
            val raw = StringBuilder()
            try {
                session.ask(config, promptContext, question, encoded).collect { event ->
                    when (event) {
                        is CopilotEvent.Text -> {
                            if (firstTextAt == 0L && event.delta.isNotEmpty()) firstTextAt = SystemClock.elapsedRealtime()
                            raw.append(event.delta)
                            showPartial(raw.toString())
                        }

                        is CopilotEvent.Done -> {
                            val full = event.text.ifBlank { raw.toString() }
                            val (display, guess) = splitGuess(full)
                            _uiState.update {
                                it.copy(answer = display, guess = guess, answering = false, rounds = session.rounds)
                            }
                            val doneAt = SystemClock.elapsedRealtime()
                            analytics.log(
                                AnalyticsEvents.COPILOT_ANSWER,
                                latencyBucket((if (firstTextAt > 0L) firstTextAt else doneAt) - startedAt),
                            )
                            runCatching {
                                prefs.recordAsk(monthStamp(), configResolver.priceMicros(config.model))
                            }
                            speakAnswer(display, mode)
                        }

                        is CopilotEvent.Failed -> fail(event.error)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ask failed", e)
                fail(CopilotError.Unknown(e.javaClass.simpleName))
            }
            // 串流斷在半路、沒有 Done 也沒有 Failed：當成看不懂的回覆，不要一直轉圈
            if (_uiState.value.answering && _uiState.value.answerSerial == serial) {
                fail(CopilotError.Malformed("stream ended early"))
            }
        }
    }

    /** f0 與 f1 幾乎一樣就只送 f1（§3.2）；拷不到 f1 時退回 f0。回傳順序是時間先後。 */
    private suspend fun captureFrames(f0: Bitmap?): List<CopilotFrame> {
        val f1 = runCatching { frames.captureBitmap() }.getOrNull()
        val bitmaps = when {
            f1 == null -> listOfNotNull(f0)
            f0 == null -> listOf(f1)
            FrameEncoder.similar(f0, f1) -> {
                f0.recycle()
                listOf(f1)
            }

            else -> listOf(f0, f1)
        }
        return try {
            bitmaps.map { FrameEncoder.encode(it) }
        } finally {
            bitmaps.forEach { it.recycle() }
        }
    }

    private fun showPartial(raw: String) {
        val (display, guess) = splitGuess(raw)
        _uiState.update { it.copy(answer = display, guess = guess) }
    }

    private fun fail(error: CopilotError) {
        analytics.log(AnalyticsEvents.COPILOT_ERROR, error.tag)
        if (error == CopilotError.Timeout) analytics.log(AnalyticsEvents.COPILOT_ANSWER, BUCKET_TIMEOUT)
        _uiState.update { it.copy(answering = false, error = error, visible = true, rounds = session.rounds) }
    }

    /** 不經過提問就要講的錯（沒填 key 時按入口）。 */
    private fun showError(error: CopilotError) {
        askJob?.cancel()
        _uiState.update {
            it.copy(
                promptOpen = false,
                visible = true,
                answer = "",
                answering = false,
                error = error,
                guess = false,
                answerSerial = it.answerSerial + 1,
            )
        }
    }

    // ---- 字幕條 ----

    /** 收掉字幕條（使用者點關閉、或答完 8 秒自動淡出）。答題中按關閉等於取消這一題。 */
    fun dismiss() {
        askJob?.cancel()
        speech.stop()
        _uiState.update { it.copy(visible = false, expanded = false, answering = false, error = null) }
    }

    fun expand() = _uiState.update { if (it.visible) it.copy(expanded = true) else it }

    fun collapse() = _uiState.update { it.copy(expanded = false) }

    // ---- 快捷面板 ----

    fun setEnabled(enabled: Boolean) {
        if (!enabled) dismiss()
        viewModelScope.launch { runCatching { prefs.setEnabled(enabled) } }
    }

    // ---- 生命週期 ----

    /** 串流頁離開組合（跳付費牆等）：停掉朗讀與進行中的題目，thread 留著回來還能追問。 */
    fun onScreenLeft() {
        cancelVoice()
        askJob?.cancel()
        speech.stop()
        closePrompt()
        _uiState.update { it.copy(answering = false, listening = false) }
    }

    /** 真的結束串流（按住退出、結束對話框…）：連 thread 一起丟掉。 */
    fun endSession() {
        onScreenLeft()
        session.clear()
        _uiState.update { it.copy(visible = false, expanded = false, error = null, answer = "", rounds = 0) }
    }

    override fun onCleared() {
        onVoiceQuestion = null
        cancelVoice()
        voice.shutdown()
        askJob?.cancel()
        dropF0()
        session.clear()
        speech.shutdown()
        super.onCleared()
    }

    private fun dropF0() {
        f0Job?.cancel()
        f0Job = null
        pendingF0?.recycle()
        pendingF0 = null
    }

    /**
     * 朗讀（§3.7）：整句收齊才唸。口述畫面唸全文；教練與簡化唸前 [SPEAK_LIMIT] 個字元，
     * 在那之前最後一個句末標點截斷。TalkBack 開著時不唸，字幕條的 liveRegion 已經會唸，兩個一起會疊音。
     */
    private suspend fun speakAnswer(text: String, mode: CopilotMode) {
        if (text.isBlank()) return
        val enabled = runCatching { prefs.settings.first().tts }.getOrDefault(tts)
        if (!enabled) return
        val a11y = context.getSystemService(AccessibilityManager::class.java)
        if (a11y?.isTouchExplorationEnabled == true) return
        speech.speak(if (mode == CopilotMode.DESCRIBE) text else speakableHead(text))
    }

    private companion object {
        const val TAG = "CopilotVM"
        const val VOICE_TAG = "Copilot"
        const val BUCKET_TIMEOUT = "timeout"
    }
}

/** 教練模式只唸的長度（字元）。 */
internal const val SPEAK_LIMIT = 60

private val SENTENCE_END = charArrayOf('。', '！', '？', '.', '!', '?', '…')

/** 前 [SPEAK_LIMIT] 個字元，盡量在句末截；整段沒有句末標點就硬截。 */
internal fun speakableHead(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length <= SPEAK_LIMIT) return trimmed
    val head = trimmed.substring(0, SPEAK_LIMIT)
    val cut = head.lastIndexOfAny(SENTENCE_END)
    return if (cut > 0) head.substring(0, cut + 1) else head
}

/**
 * 去掉「推測」前綴（[PromptCatalog.GUESS_PREFIX]）。串流到一半只收到前綴的開頭時先不顯示那幾個字，
 * 免得畫面上閃一下 `[gu`。
 */
internal fun splitGuess(raw: String): Pair<String, Boolean> {
    val text = raw.trimStart()
    val prefix = PromptCatalog.GUESS_PREFIX
    return when {
        text.startsWith(prefix, ignoreCase = true) -> text.substring(prefix.length).trimStart() to true
        text.isNotEmpty() && prefix.startsWith(text, ignoreCase = true) -> "" to false
        else -> text to false
    }
}

/** 延遲分桶（§3.10）：lt1s／lt3s／lt6s／ge6s。 */
internal fun latencyBucket(ms: Long): String = when {
    ms < 1_000L -> "lt1s"
    ms < 3_000L -> "lt3s"
    ms < 6_000L -> "lt6s"
    else -> "ge6s"
}

private fun monthStamp(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
