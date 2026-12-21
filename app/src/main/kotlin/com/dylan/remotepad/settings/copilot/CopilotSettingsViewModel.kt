package com.dylan.remotepad.settings.copilot

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.copilot.client.ProbeResult
import com.dylan.remotepad.core.copilot.config.ProviderConfigResolver
import com.dylan.remotepad.core.copilot.gate.CopilotGate
import com.dylan.remotepad.core.copilot.guide.GuideDepth
import com.dylan.remotepad.core.copilot.guide.GuideStore
import com.dylan.remotepad.core.copilot.key.CopilotKeyStore
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import com.dylan.remotepad.core.data.prefs.CopilotSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.YearMonth
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一家服務商的 key 狀態；[masked] 是 `••••` 加末 4 碼，沒存或解不開時為 null。 */
data class CopilotKeyStatus(val saved: Boolean, val masked: String?)

/** 「測試連線」的狀態。 */
sealed interface CopilotProbeState {
    data object Idle : CopilotProbeState
    data object Running : CopilotProbeState
    data class Ok(val latencyMs: Long, val reply: String) : CopilotProbeState
    data class Failed(val error: CopilotError) : CopilotProbeState

    /** key 有了，但 OpenAI 相容端點還缺 base URL 或模型名，沒送出請求。 */
    data class Incomplete(val field: CopilotField) : CopilotProbeState
}

enum class CopilotField { BASE_URL, MODEL }

/**
 * AI 副駕駛設定頁的整頁狀態（docs/23/06 §3.6）。
 *
 * 打字中的三個欄位（key、模型名、base URL）不在這裡，它們是 [CopilotSettingsViewModel] 上的
 * Compose state，直接同步讀寫（見那裡的說明）。
 *
 * @param provider 使用者選的服務商；還沒選過是 null。
 * @param usageCost 本月估計費用，美元、兩位小數，已格式化。
 * @param guideEnabled Remote Config `copilot_guide_enabled`；false 時整個「攻略搜尋」區不顯示。
 * @param guidePriceMicros 目前服務商每份攻略的估價（美元微單位）；沒選服務商或價目表沒列是 0。
 * @param savedGuides 本機攻略庫的份數。
 * @param showPrivacyDialog 第一次存 key 前的一次性說明。
 */
data class CopilotSettingsUiState(
    val loaded: Boolean = false,
    val remoteEnabled: Boolean = true,
    val enabled: Boolean = false,
    val provider: CopilotProvider? = null,
    val keys: Map<CopilotProvider, CopilotKeyStatus> = emptyMap(),
    val defaultModels: Map<CopilotProvider, String> = emptyMap(),
    val longPress: Boolean = CopilotPreferences.DEFAULT_LONG_PRESS,
    val tts: Boolean = CopilotPreferences.DEFAULT_TTS,
    val guideEnabled: Boolean = false,
    val guideDepth: GuideDepth = GuideDepth.fromId(CopilotPreferences.DEFAULT_GUIDE_DEPTH),
    val guideEnglish: Boolean = CopilotPreferences.DEFAULT_GUIDE_ENGLISH,
    val guidePriceMicros: Long = 0L,
    val savedGuides: Int = 0,
    val showClearGuidesDialog: Boolean = false,
    val usageCount: Int = 0,
    val usageSearches: Int = 0,
    val usageCost: String = "0.00",
    val privacyAcknowledged: Boolean = false,
    val showPrivacyDialog: Boolean = false,
    val probe: CopilotProbeState = CopilotProbeState.Idle,
) {
    /** 選了服務商且那家有 key：總開關的副標不再顯示「尚未設定」。 */
    val configured: Boolean get() = provider?.let { keys[it]?.saved == true } == true

    fun keyStatus(provider: CopilotProvider): CopilotKeyStatus = keys[provider] ?: CopilotKeyStatus(false, null)
}

/** 本頁自己持有、等 DataStore 回流的欄位；打字中的欄位不在這裡（見 [CopilotSettingsViewModel]）。 */
private data class LocalState(
    val keys: Map<CopilotProvider, CopilotKeyStatus> = emptyMap(),
    val showPrivacyDialog: Boolean = false,
    val showClearGuidesDialog: Boolean = false,
    val probe: CopilotProbeState = CopilotProbeState.Idle,
    val loaded: Boolean = false,
)

@HiltViewModel
class CopilotSettingsViewModel @Inject constructor(
    private val prefs: CopilotPreferences,
    private val keyStore: CopilotKeyStore,
    private val resolver: ProviderConfigResolver,
    private val client: CopilotClient,
    private val gate: CopilotGate,
    private val guideStore: GuideStore,
    private val analytics: AppAnalytics,
) : ViewModel() {

    private val local = MutableStateFlow(LocalState())

    /**
     * 打字中的三個欄位用 Compose state 持有，寫入是**同步**的：使用者按一個鍵，同一幀就寫進去、
     * 同一幀的組合就看得到新值。
     *
     * 不能讓它們走底下那條 `combine(...).stateIn(...)`：StateFlow 是非同步的，值繞一圈回來要一幀以上，
     * 這段時間 `BasicTextField` 手上還是舊字；整段快送（`adb shell input text`、部分密碼管理器／
     * 自動填入一次送很多鍵）時就會掉字，還會有一個字元被塞到最後一位。
     * 2026-10-11 在 Pixel 6 上重現：35 個字元只有 17 個進到偏好，且 `f` 跑到最後。
     */
    var keyInput by mutableStateOf("")
        private set

    /** 這把 key 看起來屬於另一家（依前綴猜）；只提醒，不擋儲存。 */
    var keyWarning by mutableStateOf<CopilotProvider?>(null)
        private set

    /** 使用者改過的模型名，空字串代表用 Remote Config 的預設模型。 */
    var modelInputs by mutableStateOf<Map<CopilotProvider, String>>(emptyMap())
        private set

    /** OpenAI 相容端點的 base URL。 */
    var baseUrl by mutableStateOf("")
        private set

    /** 隱私說明彈出時暫存的那一次儲存；按「我知道了」才真的寫。 */
    private var pendingSave: Pair<CopilotProvider, String>? = null
    private var probeJob: Job? = null

    private val defaultModels: Map<CopilotProvider, String> =
        CopilotProvider.entries.associateWith { resolver.defaultModel(it) }

    /** 各家目前生效模型的單次估價（美元微單位）；跟著打字即時重算，0 表示價目表裡沒有。 */
    val priceMicros: Map<CopilotProvider, Long> by derivedStateOf {
        CopilotProvider.entries.associateWith { p ->
            resolver.priceMicros(modelInputs[p]?.trim()?.takeIf { it.isNotEmpty() } ?: defaultModels[p].orEmpty())
        }
    }

    val state: StateFlow<CopilotSettingsUiState> = combine(
        prefs.settings,
        local,
        gate.guideEnabled,
        guideStore.summaries,
    ) { s, l, guideEnabled, guides -> merge(s, l, guideEnabled, guides.size) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CopilotSettingsUiState(remoteEnabled = gate.remoteEnabled))

    init {
        viewModelScope.launch {
            val settings = prefs.settings.first()
            modelInputs = CopilotProvider.entries.associateWith { prefs.model(it.id).orEmpty() }
            baseUrl = settings.baseUrl
            refreshKeys()
            local.update { it.copy(loaded = true) }
        }
    }

    private fun merge(s: CopilotSettings, l: LocalState, guideEnabled: Boolean, savedGuides: Int): CopilotSettingsUiState {
        val thisMonth = s.usageMonth == currentMonth()
        val costMicros = if (thisMonth) s.usageCostMicros else 0L
        val provider = CopilotProvider.fromId(s.providerId)
        return CopilotSettingsUiState(
            loaded = l.loaded,
            remoteEnabled = gate.remoteEnabled,
            enabled = s.enabled,
            provider = provider,
            keys = l.keys,
            defaultModels = defaultModels,
            longPress = s.longPress,
            tts = s.tts,
            guideEnabled = guideEnabled,
            guideDepth = GuideDepth.fromId(s.guideDepth),
            guideEnglish = s.guideEnglish,
            guidePriceMicros = provider?.let(resolver::guidePriceMicros) ?: 0L,
            savedGuides = savedGuides,
            showClearGuidesDialog = l.showClearGuidesDialog,
            usageCount = if (thisMonth) s.usageCount else 0,
            usageSearches = if (thisMonth) s.usageSearches else 0,
            usageCost = String.format(Locale.getDefault(), "%.2f", costMicros / 1e6),
            privacyAcknowledged = s.privacyAcknowledged,
            showPrivacyDialog = l.showPrivacyDialog,
            probe = l.probe,
        )
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setEnabled(enabled) }
    }

    /** 換服務商時清掉輸入框與測試結果：上一家的 key 草稿和結果對新的一家沒有意義。 */
    fun selectProvider(provider: CopilotProvider) {
        if (state.value.provider == provider) return
        probeJob?.cancel()
        keyInput = ""
        keyWarning = null
        local.update { it.copy(probe = CopilotProbeState.Idle) }
        viewModelScope.launch { prefs.setProvider(provider.id) }
    }

    /** 輸入框打字；名字不能叫 setKeyInput，會和 `var keyInput` 的 setter 撞 JVM 簽名。 */
    fun onKeyInput(text: String) {
        keyInput = text
        keyWarning = mismatch(state.value.provider, text)
        if (local.value.probe !is CopilotProbeState.Running) {
            local.update { it.copy(probe = CopilotProbeState.Idle) }
        }
    }

    /**
     * 存 key。第一次存而且還沒看過隱私說明時先彈說明，按「我知道了」（[acknowledgePrivacy]）才寫入。
     * 前綴看起來是別家的 key 只帶警告，照樣存：OpenAI 相容端點的 key 格式五花八門，猜錯不能擋人。
     */
    fun saveKey(provider: CopilotProvider, key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        if (!state.value.privacyAcknowledged) {
            pendingSave = provider to trimmed
            local.update { it.copy(showPrivacyDialog = true) }
            return
        }
        doSave(provider, trimmed)
    }

    fun acknowledgePrivacy() {
        val pending = pendingSave
        pendingSave = null
        local.update { it.copy(showPrivacyDialog = false) }
        viewModelScope.launch {
            prefs.setPrivacyAcknowledged()
            if (pending != null) doSave(pending.first, pending.second)
        }
    }

    fun dismissPrivacy() {
        pendingSave = null
        local.update { it.copy(showPrivacyDialog = false) }
    }

    private fun doSave(provider: CopilotProvider, key: String) {
        val warning = mismatch(provider, key)
        viewModelScope.launch {
            val ok = runCatching { keyStore.save(provider, key) }.isSuccess
            if (ok) {
                analytics.log(AnalyticsEvents.COPILOT_KEY_SET, provider.id)
                keyInput = ""
                keyWarning = warning
            }
            refreshKeys()
        }
    }

    fun clearKey(provider: CopilotProvider) {
        viewModelScope.launch {
            keyStore.clear(provider)
            keyWarning = null
            local.update { it.copy(probe = CopilotProbeState.Idle) }
            refreshKeys()
        }
    }

    fun setModel(provider: CopilotProvider, model: String) {
        modelInputs = modelInputs + (provider to model)
        viewModelScope.launch { prefs.setModel(provider.id, model.trim()) }
    }

    fun onBaseUrlInput(url: String) {
        baseUrl = url
        viewModelScope.launch { prefs.setBaseUrl(url.trim()) }
    }

    fun setLongPress(enabled: Boolean) {
        viewModelScope.launch { prefs.setLongPress(enabled) }
    }

    fun setTts(enabled: Boolean) {
        viewModelScope.launch { prefs.setTts(enabled) }
    }

    fun setGuideDepth(depth: GuideDepth) {
        viewModelScope.launch { prefs.setGuideDepth(depth.id) }
    }

    fun setGuideEnglish(enabled: Boolean) {
        viewModelScope.launch { prefs.setGuideEnglish(enabled) }
    }

    fun requestClearGuides() {
        local.update { it.copy(showClearGuidesDialog = true) }
    }

    fun dismissClearGuides() {
        local.update { it.copy(showClearGuidesDialog = false) }
    }

    /** 刪掉整個本機攻略庫；份數經 [GuideStore.summaries] 回流，列會自己變成 0 份並停用。 */
    fun confirmClearGuides() {
        local.update { it.copy(showClearGuidesDialog = false) }
        viewModelScope.launch { guideStore.clear() }
    }

    /**
     * 測試連線：輸入框裡還沒存的 key 優先，沒有就用已存的。
     * 送出前先把模型名與 base URL 寫完，resolver 讀的是偏好，不先寫會拿到打字前的舊值。
     */
    fun probe() {
        val provider = state.value.provider ?: return
        if (local.value.probe is CopilotProbeState.Running) return
        // 三個欄位是同步的 Compose state，這裡讀到的就是畫面上當下的字。
        val typedModel = modelInputs[provider].orEmpty()
        val typedBaseUrl = baseUrl
        val draftKey = keyInput.trim().takeIf { it.isNotEmpty() }
        local.update { it.copy(probe = CopilotProbeState.Running) }
        probeJob = viewModelScope.launch {
            // 初始載入還沒跑完時不要寫回偏好：那時欄位是空的，會把使用者存過的模型名／base URL 清掉。
            if (modelInputs.containsKey(provider)) prefs.setModel(provider.id, typedModel.trim())
            if (provider.fixedBaseUrl == null && state.value.loaded) prefs.setBaseUrl(typedBaseUrl.trim())

            val config = resolver.resolve(provider, typedBaseUrl, draftKey)
            if (config == null) {
                val result = when {
                    draftKey == null && !keyStore.has(provider) -> CopilotProbeState.Failed(CopilotError.NoKey)
                    provider.fixedBaseUrl == null && typedBaseUrl.isBlank() -> CopilotProbeState.Incomplete(CopilotField.BASE_URL)
                    resolver.model(provider).isBlank() -> CopilotProbeState.Incomplete(CopilotField.MODEL)
                    // 有密文但解不開（金鑰換過）：當成沒 key，請使用者重貼
                    else -> CopilotProbeState.Failed(CopilotError.NoKey)
                }
                if (result is CopilotProbeState.Failed) {
                    analytics.log(AnalyticsEvents.COPILOT_PROBE, result.error.tag)
                }
                local.update { it.copy(probe = result) }
                return@launch
            }
            val result = when (val r = client.probe(config)) {
                is ProbeResult.Ok -> {
                    analytics.log(AnalyticsEvents.COPILOT_PROBE, "ok")
                    CopilotProbeState.Ok(r.latencyMs, firstSentence(r.reply))
                }
                is ProbeResult.Failed -> {
                    analytics.log(AnalyticsEvents.COPILOT_PROBE, r.error.tag)
                    CopilotProbeState.Failed(r.error)
                }
            }
            local.update { it.copy(probe = result) }
        }
    }

    private suspend fun refreshKeys() {
        val keys = CopilotProvider.entries.associateWith { p ->
            if (!keyStore.has(p)) {
                CopilotKeyStatus(saved = false, masked = null)
            } else {
                CopilotKeyStatus(saved = true, masked = keyStore.load(p)?.let(CopilotKeyStore::masked))
            }
        }
        local.update { it.copy(keys = keys) }
    }

    private fun mismatch(selected: CopilotProvider?, key: String): CopilotProvider? {
        if (selected == null) return null
        val guess = CopilotKeyStore.guessProvider(key.trim()) ?: return null
        // DeepSeek 的 key 和 OpenAI 系一樣是 sk- 開頭，前綴分不出來：選 DeepSeek 時不當成貼錯家。
        if (selected == CopilotProvider.DEEPSEEK && guess == CopilotProvider.OPENAI_COMPAT) return null
        return guess.takeIf { it != selected }
    }

    private fun currentMonth(): String = YearMonth.now().toString()

    /** 結果列只放一句：模型偶爾會多講幾句，整段塞進一行太擠。 */
    private fun firstSentence(text: String): String {
        val line = text.trim().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        val end = line.indexOfFirst { it in SENTENCE_ENDS }
        val sentence = if (end >= 0) line.substring(0, end + 1) else line
        return if (sentence.length > MAX_REPLY_CHARS) sentence.take(MAX_REPLY_CHARS) + "…" else sentence
    }

    private companion object {
        val SENTENCE_ENDS = charArrayOf('.', '!', '?', '。', '！', '？')
        const val MAX_REPLY_CHARS = 80
    }
}
