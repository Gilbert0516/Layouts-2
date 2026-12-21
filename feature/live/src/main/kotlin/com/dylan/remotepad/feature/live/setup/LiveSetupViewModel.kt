package com.dylan.remotepad.feature.live.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.PreflightResult
import com.dylan.remotepad.core.live.platform.DestinationProbe
import com.dylan.remotepad.core.live.platform.DestinationProber
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import com.dylan.remotepad.core.live.platform.ProbeOutcome
import com.dylan.remotepad.core.live.platform.StreamInputParser
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.feature.live.broadcast.BroadcastEditor
import com.dylan.remotepad.feature.live.broadcast.BroadcastSync
import com.dylan.remotepad.feature.live.login.LoginUi
import com.dylan.remotepad.feature.live.login.OneClickLogin
import com.dylan.remotepad.feature.live.model.AfterSave
import com.dylan.remotepad.feature.live.model.PasteRules
import com.dylan.remotepad.feature.live.model.PlanRules
import com.dylan.remotepad.feature.live.model.ResumeStep
import com.dylan.remotepad.feature.live.model.SetupEntry
import com.dylan.remotepad.feature.live.model.SetupNavigator
import com.dylan.remotepad.feature.live.model.SetupRules
import com.dylan.remotepad.feature.live.model.SetupStep
import com.dylan.remotepad.feature.live.model.StreamUrlRules
import com.dylan.remotepad.feature.live.model.UrlProblem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 金鑰在畫面狀態裡的包裝：data class 的 toString 會把每個欄位印出來，
 * 哪天有人 `Log.d(state)` 就把開播權印進 logcat 了（docs/28 §5.5）。
 */
class SecretText(val value: String = "") {
    override fun toString(): String = if (value.isEmpty()) "" else "***"
    override fun equals(other: Any?): Boolean = other is SecretText && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

/** 已存目的地在第 1 步最上面那一列。 */
data class SavedDestinationUi(
    val destination: LiveDestination,
    val platformName: String,
    val hasKey: Boolean,
    /** 目錄裡的平台；遠端目錄拿掉了這個平台時為 null。畫面用它挑顯示名（custom 那格要翻譯）。 */
    val platform: PlatformEntry? = null,
    /** 能直接開播（一鍵目的地看帳號還在不在，其餘看金鑰，[PlanRules.isReady]）。 */
    val ready: Boolean = hasKey,
    /** 一鍵目的地的帳號被登出了，點它要先重新登入。 */
    val needsLogin: Boolean = false,
)

/** 第 3 步「連線測試」一個目的地的狀態（docs/33 §4.5）。 */
sealed interface ProbeUi {
    data object Running : ProbeUi

    data class Done(val result: DestinationProbe) : ProbeUi
}

/** 第 3 步「再加一個平台」正在加的是哪一路（docs/28 §5.3）。 */
enum class ExtraSlot {
    /** 同播的第二個平台（`LivePlan.destinationIds` 第二筆）。 */
    SECOND,

    /** 雙格式的另一個方向（`LiveSettings.dualDestinationId`）。 */
    DUAL,
}

data class LiveSetupUiState(
    val entry: SetupEntry = SetupEntry.HOME,
    val step: SetupStep = SetupStep.MODE,
    val indicatorStep: Int = 1,
    val totalSteps: Int = 4,
    val canGoBack: Boolean = false,
    val platforms: List<PlatformEntry> = emptyList(),
    val saved: List<SavedDestinationUi> = emptyList(),
    /** 已登入的帳號代號（全部平台）。 */
    val accountIds: Set<String> = emptySet(),
    /** 有可用一鍵登入的平台（第 1 步的格子上標「登入就好」）。 */
    val oneClickPlatforms: Set<String> = emptySet(),
    /** 第 2 步正在設定的平台。 */
    val platform: PlatformEntry? = null,
    /** 第 2 步那個平台已登入的帳號（「以 <頻道> 繼續」）。 */
    val platformAccounts: List<PlatformAccount> = emptyList(),
    /** 第 2 步的平台有可用的一鍵登入（`PlatformConnector.available`）。 */
    val oneClick: Boolean = false,
    /** 一鍵平台，但使用者選了「改用貼金鑰」。 */
    val useKey: Boolean = false,
    /** 改的是一個帳號被登出的一鍵目的地：登入區先說一句為什麼又要登入。 */
    val relogin: Boolean = false,
    /** 改既有目的地時的 id；新增時為 null。 */
    val editingId: String? = null,
    val url: String = "",
    val key: SecretText = SecretText(),
    /** 這個目的地已經存過金鑰：金鑰欄可以留空。 */
    val keySaved: Boolean = false,
    /**
     * 平台每場換金鑰（[PlatformEntry.keyChangesEachStream]），從已存目的地進來也要貼這一場的新金鑰：
     * 金鑰欄不能留空，畫面多一句說明。
     */
    val freshKeyRequired: Boolean = false,
    val urlProblem: UrlProblem? = null,
    val keyInvalid: Boolean = false,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
    /** 剪貼簿裡像是推流位址或金鑰，問要不要用（docs/28 §4.2）。 */
    val clipboardOffer: Boolean = false,
    /** 按了「貼上」但剪貼簿裡沒有看得懂的東西。 */
    val pasteEmpty: Boolean = false,
    val guideExpanded: Boolean = true,
    /** 第 1、2 步是為了第 3 步「再加一個平台」走的；走完回到原本的第 3 步。 */
    val adding: ExtraSlot? = null,
    /** 第 3 步要推的目的地；只錄影時為 null。 */
    val destinationId: String? = null,
    val destinationLabel: String? = null,
    /** 同播的第二個目的地（Pro）。 */
    val secondId: String? = null,
    /** 第 3 步那個目的地所屬的平台（檔位上限用）。 */
    val checkPlatform: PlatformEntry? = null,
    val recordOnly: Boolean = false,
    val preflight: PreflightResult? = null,
    val preflightRunning: Boolean = false,
    /** 第二個平台或直式那一路是每場換金鑰的平台：第 3 步貼這一場的金鑰（key 是目的地 id）。 */
    val extraKeys: Map<String, SecretText> = emptyMap(),
    val extraKeyInvalid: Set<String> = emptySet(),
    val extraPasteEmpty: Set<String> = emptySet(),
    val advancedOpen: Boolean = false,
    /** 手調碼率欄位裡的字（還沒驗過）。 */
    val bitrateText: String = "",
    /** 按了「開播」，正在存金鑰、送標題。 */
    val goingLive: Boolean = false,
    val goLiveFailed: Boolean = false,
    /** 第 1、2 步是從第 3 步連線測試的「修正」進來的（目的地 id）：存好回到原本的第 3 步，計劃不動（docs/33 §4.5）。 */
    val fixing: String? = null,
    /** 第 3 步每個要推的目的地的連線測試（docs/33 §4.5）；沒測的不在裡面。 */
    val probes: Map<String, ProbeUi> = emptyMap(),
    /** 「新增目的地」（[SetupEntry.MANAGE]）存好了：畫面收到就關掉流程（docs/33 §4.7）。 */
    val finished: Boolean = false,
) {
    /** 第 2 步顯示一鍵登入，而不是貼金鑰的表單。 */
    val showLogin: Boolean get() = oneClick && !useKey
}

/**
 * 開播設定流程（docs/28 §4.2）。首頁全頁、串流頁直播面板、純淨模式導播台三處共用同一套步驟，
 * 差別只在入口（有沒有第 0 步）與完成時外層要 arm 還是直接 start，那一段交給畫面的 `onReady`。
 *
 * 一鍵平台（docs/28 §6.2）的第 2 步是登入：成功就建一筆帶 `accountId` 的目的地、直接進第 3 步，
 * 不再多按任何東西（使用者的要求：登入成功後不要再讓人多按不必要的步驟）。
 *
 * 只依賴 core-live 的契約介面（docs/28 §15.2）。
 */
@HiltViewModel
class LiveSetupViewModel @Inject constructor(
    private val controller: LiveController,
    private val catalog: PlatformCatalog,
    private val store: DestinationStore,
    private val parser: StreamInputParser,
    private val analytics: AppAnalytics,
    private val connectors: PlatformConnectors,
    private val prober: DestinationProber,
    sync: BroadcastSync,
) : ViewModel() {

    private var navigator = SetupNavigator(SetupEntry.HOME)
    private var configured: SetupEntry? = null

    private val _ui = MutableStateFlow(LiveSetupUiState())
    private val keyFlags = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** 剪貼簿原文只留在這裡，不放進畫面狀態。 */
    private var pendingClip: String? = null

    /**
     * 問過的剪貼簿內容（只記雜湊，不留原文）：回到前景會再讀一次剪貼簿（docs/33 §4.3），
     * 同一段被拒絕過、或已經帶入過，就不再問。
     */
    private val handledClips = mutableSetOf<Int>()
    private var preflightJob: Job? = null
    private var resumeJob: Job? = null
    private val probeJobs = mutableMapOf<String, Job>()

    /** [restart] 之後還沒接上次的目的地：等畫面下次打開（[configure]）再接，面板收著時不在背景測速與試連。 */
    private var resumePending = false
    private var bitrateJob: Job? = null
    private var goLiveJob: Job? = null

    val settings: StateFlow<LiveSettings> = controller.settings
    val trialStreamsLeft: StateFlow<Int?> = controller.trialStreamsLeft

    /** 第 2 步的一鍵登入。 */
    val login = OneClickLogin(viewModelScope, connectors)
    val loginState: StateFlow<LoginUi> = login.state

    /** 第 3 步的標題與分類（只對一鍵目的地）。 */
    val broadcast = BroadcastEditor(viewModelScope, sync)

    private val accounts: Flow<List<PlatformAccount>> = run {
        val flows = runCatching { connectors.all.map { it.accounts } }.getOrDefault(emptyList())
        if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { lists -> lists.toList().flatten() }
    }

    val uiState: StateFlow<LiveSetupUiState> = combine(
        _ui,
        catalog.entries,
        store.destinations,
        keyFlags,
        accounts,
    ) { ui, entries, destinations, keys, accountList ->
        val ids = accountList.map { it.id }.toSet()
        ui.copy(
            platforms = entries,
            accountIds = ids,
            oneClickPlatforms = entries.filter { it.tier == PlatformTier.ONE_CLICK && login.available(it.id) }.map { it.id }.toSet(),
            platformAccounts = ui.platform?.let { p -> accountList.filter { it.platformId == p.id } }.orEmpty(),
            saved = destinations.map { d ->
                val platform = catalog.byId(d.platformId)
                val hasKey = keys[d.id] ?: true
                SavedDestinationUi(
                    destination = d,
                    platformName = platform?.name ?: d.label,
                    hasKey = hasKey,
                    platform = platform,
                    ready = PlanRules.isReady(d, hasKey, ids),
                    needsLogin = PlanRules.needsLogin(d, ids),
                )
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LiveSetupUiState())

    init {
        // 「有沒有存金鑰」是 suspend 查詢，目的地清單一變就重查一次
        viewModelScope.launch {
            store.destinations.collect { list ->
                val flags = list.associate { d -> d.id to runCatching { store.hasKey(d.id) }.getOrDefault(false) }
                keyFlags.value = flags
            }
        }
    }

    /**
     * 畫面打開時呼叫。同一個入口重複呼叫不重置（轉螢幕、面板收起再打開時保留進度）；
     * 要從頭來（面板裡開播結束後再開一次）呼叫 [restart]。
     */
    fun configure(entry: SetupEntry) {
        if (configured == entry) {
            if (resumePending) {
                resumePending = false
                resumeLast()
            }
            return
        }
        reset(entry)
        resumeLast()
    }

    /**
     * 從頭來（面板裡開播結束後）。接上次的目的地留到畫面下次打開時（[configure]）：
     * 落在第 3 步會馬上測速與試連，面板收著的時候不該在背景做這些。
     */
    fun restart() {
        val entry = configured ?: return
        reset(entry)
        resumePending = true
    }

    private fun reset(entry: SetupEntry) {
        configured = entry
        resumePending = false
        // Remote Config 沒有變更通知、值是啟動後才 fetch 到的：精靈每次打開重讀一次遠端目錄（docs/28 §6.3）
        runCatching { catalog.refresh() }
        navigator = SetupNavigator(entry)
        login.reset()
        goLiveJob?.cancel()
        resumeJob?.cancel()
        preflightJob?.cancel()
        cancelProbes()
        pendingClip = null
        handledClips.clear()
        _ui.value = LiveSetupUiState(entry = entry).withNav()
        analytics.log(AnalyticsEvents.LIVE_WIZARD_OPEN, entry.name.lowercase())
    }

    /**
     * 面板與導播台也能照上次的開播（docs/33 §4.1）：上次的目的地都還能用就直接落在第 3 步，
     * 主平台每場換金鑰就落在第 2 步貼這一場的，其餘帶好；按返回回到平台清單。規則在 [PlanRules.resumeStep]，
     * 跟首頁確認框（`LiveHomeViewModel.quickStart`）同一套。
     *
     * 查目的地與金鑰是 suspend（app 剛啟動時清單可能還沒讀出來），查完使用者已經自己點了別的就不搶。
     */
    private fun resumeLast() {
        val entry = configured ?: return
        if (!entry.resumesLast) return
        val ids = controller.settings.value.lastDestinationIds
        if (ids.isEmpty()) return
        resumeJob?.cancel()
        resumeJob = viewModelScope.launch {
            val found = try {
                ids.mapNotNull { id -> store.find(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            val keys = found.associate { d -> d.id to runCatching { store.hasKey(d.id) }.getOrDefault(false) }
            val accounts = currentAccountIds()
            val step = PlanRules.resumeStep(
                lastIds = ids,
                found = found,
                ready = { d -> PlanRules.isReady(d, keys[d.id] == true, accounts) },
                platform = { d -> catalog.byId(d.platformId) },
            )
            if (step == ResumeStep.PLATFORM) return@launch
            if (configured != entry || navigator.canGoBack || _ui.value.adding != null) return@launch
            val primary = found.first()
            val second = found.getOrNull(1)?.id
            when (step) {
                ResumeStep.PLATFORM -> Unit
                ResumeStep.CHECK -> {
                    navigator.startAt(SetupStep.CHECK)
                    _ui.update {
                        it.copy(
                            destinationId = primary.id,
                            destinationLabel = primary.label,
                            secondId = second,
                            checkPlatform = catalog.byId(primary.platformId),
                            recordOnly = false,
                            adding = null,
                            goLiveFailed = false,
                        ).withNav()
                    }
                    refreshCheck()
                }
                ResumeStep.KEY -> {
                    // 先把這一場的計劃記好：貼完金鑰 showCheck 看到主平台沒換，就留著第二個平台
                    _ui.update { it.copy(destinationId = primary.id, destinationLabel = primary.label, secondId = second) }
                    editSaved(savedUi(primary, hasKey = keys[primary.id] == true, accounts = accounts), freshKey = true)
                }
            }
        }
    }

    private fun currentAccountIds(): Set<String> =
        runCatching { connectors.all.flatMap { it.accounts.value }.map { it.id }.toSet() }.getOrDefault(emptySet())

    /** 畫面狀態裡的 [LiveSetupUiState.saved] 只在 [uiState] 才有，VM 自己要用時現組一筆。 */
    private fun savedUi(
        d: LiveDestination,
        hasKey: Boolean = keyFlags.value[d.id] ?: true,
        accounts: Set<String> = currentAccountIds(),
    ): SavedDestinationUi {
        val platform = catalog.byId(d.platformId)
        return SavedDestinationUi(
            destination = d,
            platformName = platform?.name ?: d.label,
            hasKey = hasKey,
            platform = platform,
            ready = PlanRules.isReady(d, hasKey, accounts),
            needsLogin = PlanRules.needsLogin(d, accounts),
        )
    }

    private fun LiveSetupUiState.withNav(): LiveSetupUiState = copy(
        step = navigator.current,
        indicatorStep = navigator.indicatorStep,
        totalSteps = navigator.totalSteps,
        canGoBack = navigator.canGoBack,
    )

    private fun go(step: SetupStep, transform: (LiveSetupUiState) -> LiveSetupUiState = { it }) {
        // 離開第 3 步就停掉連線測試（docs/33 §4.5）；進第 3 步的路徑自己會重跑
        if (step != SetupStep.CHECK) cancelProbes()
        navigator.goTo(step)
        _ui.update { transform(it).withNav() }
    }

    /** @return false 代表已經在第一步，外層自己決定要不要關掉流程。 */
    fun back(): Boolean {
        if (!navigator.back()) return false
        resumeJob?.cancel()
        preflightJob?.cancel()
        cancelProbes()
        login.reset()
        pendingClip = null
        _ui.update {
            val backAtCheck = navigator.current == SetupStep.CHECK
            it.copy(
                preflightRunning = false,
                clipboardOffer = false,
                pasteEmpty = false,
                // 「再加一個平台」或「修正」走到一半按返回回到第 3 步：等於不加、不改了
                adding = if (backAtCheck) null else it.adding,
                fixing = if (backAtCheck) null else it.fixing,
            ).withNav()
        }
        if (navigator.current == SetupStep.CHECK) refreshCheck()
        return true
    }

    // ---- 第 0 步 ----

    fun chooseMode(captureMode: Boolean) {
        controller.updateSettings { it.copy(captureMode = captureMode) }
        go(SetupStep.PLATFORM)
    }

    // ---- 第 1 步 ----

    fun choosePlatform(platform: PlatformEntry) {
        analytics.log(AnalyticsEvents.LIVE_PLATFORM_SELECTED, platform.id)
        resumeJob?.cancel()
        // 這個平台已經有貼金鑰存的目的地：直接用最近的那一筆，不再多存一筆重複的（docs/33 §4.1）。
        // 真的要第二個帳號，在編輯畫面按「改成新增另一個帳號」（addAnother）
        val state = _ui.value
        val exclude = if (state.adding != null) inPlanIds() else emptySet()
        PlanRules.pastedDestinationFor(platform.id, store.destinations.value, exclude)?.let { existing ->
            val saved = savedUi(existing)
            // 「新增目的地」不開播：點了就是編輯那一筆
            if (state.entry.manageOnly) editSaved(saved) else chooseSaved(saved)
            return
        }
        pendingClip = null
        login.reset()
        // 原生直式的平台（TikTok、抖音）預設用直式畫布；沒有直式權益時不動，免得選完平台就撞付費牆。
        // 加的是第二路時、只是新增目的地時，不動主畫布的方向
        if (_ui.value.adding == null && !state.entry.manageOnly &&
            platform.preferredOrientation == LiveOrientation.PORTRAIT &&
            controller.unlocked(ProFeature.LIVE_VERTICAL)
        ) {
            controller.updateSettings { it.copy(orientation = LiveOrientation.PORTRAIT) }
        }
        go(SetupStep.KEY) {
            it.copy(
                platform = platform,
                oneClick = login.available(platform.id),
                useKey = false,
                relogin = false,
                editingId = null,
                url = platform.ingestUrl.orEmpty(),
                key = SecretText(),
                keySaved = false,
                freshKeyRequired = false,
                urlProblem = null,
                keyInvalid = false,
                saveFailed = false,
                clipboardOffer = false,
                pasteEmpty = false,
                guideExpanded = true,
                recordOnly = false,
            )
        }
    }

    /** 這一場計劃裡已經有的目的地（「再加一個平台」時不能再選到它們）。 */
    private fun inPlanIds(): Set<String> {
        val state = _ui.value
        return setOfNotNull(state.destinationId, state.secondId, controller.settings.value.dualDestinationId)
    }

    /**
     * 編輯畫面的「改成新增另一個帳號」（docs/33 §4.1）：清成新增狀態，位址回到平台的預填值、金鑰清空，
     * 存檔時會多存一筆。
     */
    fun addAnother() {
        val platform = _ui.value.platform ?: return
        pendingClip = null
        _ui.update {
            it.copy(
                editingId = null,
                url = platform.ingestUrl.orEmpty(),
                key = SecretText(),
                keySaved = false,
                freshKeyRequired = false,
                relogin = false,
                urlProblem = null,
                keyInvalid = false,
                saveFailed = false,
                clipboardOffer = false,
                pasteEmpty = false,
                guideExpanded = true,
            )
        }
    }

    /**
     * 點已存的目的地：已設定就直接到第 3 步（docs/28 §4.3 之後每次一鍵）。
     * - 每場換金鑰的平台：上次的金鑰這一場已經不能用，先到第 2 步貼新的（加第二路時改在第 3 步貼）。
     * - 一鍵目的地的帳號不見了：到第 2 步重新登入。
     */
    fun chooseSaved(saved: SavedDestinationUi) {
        resumeJob?.cancel()
        val platform = catalog.byId(saved.destination.platformId)
        val adding = _ui.value.adding
        if (saved.needsLogin) {
            editSaved(saved)
            return
        }
        if (adding != null) {
            if (saved.ready || platform?.keyChangesEachStream == true) {
                applyExtra(adding, saved.destination)
            } else {
                editSaved(saved)
            }
            return
        }
        if (PlanRules.needsFreshKey(saved.destination, platform)) {
            editSaved(saved, freshKey = true)
            return
        }
        if (!saved.ready) {
            editSaved(saved)
            return
        }
        showCheck(saved.destination, platform)
    }

    /** @param freshKey 這一場要新金鑰（每場換金鑰的平台）：不接受留空沿用舊的 */
    fun editSaved(saved: SavedDestinationUi, freshKey: Boolean = false) {
        val d = saved.destination
        val platform = catalog.byId(d.platformId)
            ?: PlatformEntry(id = d.platformId, name = d.label, tier = PlatformTier.CUSTOM)
        pendingClip = null
        login.reset()
        val oneClick = login.available(platform.id)
        go(SetupStep.KEY) {
            it.copy(
                platform = platform,
                oneClick = oneClick,
                // 貼金鑰存的目的地照舊顯示金鑰表單；一鍵目的地顯示登入
                useKey = oneClick && d.accountId == null,
                relogin = saved.needsLogin,
                editingId = d.id,
                url = d.url,
                key = SecretText(),
                keySaved = saved.hasKey && !freshKey,
                freshKeyRequired = freshKey,
                urlProblem = null,
                keyInvalid = false,
                saveFailed = false,
                clipboardOffer = false,
                pasteEmpty = false,
                // 改金鑰的人多半已經知道去哪拿，教程先收起來
                guideExpanded = false,
                recordOnly = false,
            )
        }
    }

    /**
     * 第 1 步長按刪掉已存的目的地。跟目的地頁（`LiveDestinationsViewModel.delete`）同一套：
     * 設定裡指到它的直式那一路與上次的目的地一起清掉，不然下一次開播會推向一個不存在的目的地。
     * 一鍵目的地只刪這一筆，不登出帳號（登出在目的地頁）。
     */
    fun deleteSaved(saved: SavedDestinationUi) {
        resumeJob?.cancel()
        val id = saved.destination.id
        _ui.update {
            it.copy(
                destinationId = it.destinationId?.takeIf { d -> d != id },
                secondId = it.secondId?.takeIf { d -> d != id },
            )
        }
        viewModelScope.launch {
            try {
                store.delete(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 刪除失敗時清單維持原樣，使用者看得出來沒刪成；不帶任何內容進 log
                return@launch
            }
            controller.updateSettings { s ->
                s.copy(
                    dualDestinationId = s.dualDestinationId?.takeIf { it != id },
                    lastDestinationIds = s.lastDestinationIds.filterNot { it == id },
                )
            }
        }
    }

    fun chooseRecordOnly() {
        resumeJob?.cancel()
        go(SetupStep.CHECK) {
            it.copy(destinationId = null, destinationLabel = null, secondId = null, checkPlatform = null, recordOnly = true)
        }
        refreshCheck()
    }

    // ---- 第 2 步：一鍵登入 ----

    fun signIn() {
        val platform = _ui.value.platform ?: return
        login.start(platform.id) { account -> onAccountReady(account, platform) }
    }

    /** 這個平台已經登入過的帳號：不用再授權一次。 */
    fun continueAs(account: PlatformAccount) {
        val platform = _ui.value.platform ?: return
        viewModelScope.launch {
            try {
                onAccountReady(account, platform)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _ui.update { it.copy(saveFailed = true) }
            }
        }
    }

    fun cancelLogin() = login.cancel()

    fun reopenLogin() = login.reopen()

    fun setUseKey(on: Boolean) {
        login.reset()
        _ui.update { it.copy(useKey = on) }
    }

    /**
     * 登入成功（或選了已登入的帳號）：建或更新一筆帶 `accountId` 的目的地，直接進第 3 步。
     *
     * 同一個帳號已經有目的地就沿用那一筆（重新登入、登出又登入），不會越存越多。改的是一筆貼金鑰的目的地時，
     * 換成一鍵並清掉舊金鑰：之後開播一律向平台要，那把舊金鑰留著只是多一份秘密在手機上。
     */
    private suspend fun onAccountReady(account: PlatformAccount, platform: PlatformEntry) {
        val state = _ui.value
        val all = store.destinations.value
        val existing = state.editingId?.let { id -> all.firstOrNull { it.id == id } }
            ?: all.firstOrNull { it.accountId == account.id }
        val saved = store.save(
            LiveDestination(
                id = existing?.id.orEmpty(),
                platformId = platform.id,
                label = account.displayName,
                url = existing?.url?.takeIf { it.isNotBlank() } ?: platform.ingestUrl.orEmpty(),
                orientation = existing?.orientation ?: platform.preferredOrientation,
                accountId = account.id,
                createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            ),
            streamKey = if (existing != null && existing.accountId == null) "" else null,
        )
        finishKeyStep(saved, platform)
    }

    /** 第 2 步存好之後往哪走（[SetupRules.afterSave]）。 */
    private fun finishKeyStep(destination: LiveDestination, platform: PlatformEntry?) {
        val state = _ui.value
        val adding = state.adding
        when (SetupRules.afterSave(state.entry, adding = adding != null, fixing = state.fixing != null)) {
            AfterSave.FINISH -> finishManage()
            AfterSave.BACK_TO_CHECK -> backToCheck()
            AfterSave.ATTACH_EXTRA -> if (adding != null) applyExtra(adding, destination) else showCheck(destination, platform)
            AfterSave.CHECK -> showCheck(destination, platform)
        }
    }

    /**
     * 「新增目的地」存好了（docs/33 §4.7）：不進第 3 步、不 arm、不開播。忘掉這次的入口，
     * 下次打開「新增」時 [configure] 會從頭來。
     */
    private fun finishManage() {
        login.reset()
        configured = null
        _ui.update { it.copy(finished = true) }
    }

    /** 畫面收到 [LiveSetupUiState.finished] 並關掉流程了。 */
    fun finishHandled() = _ui.update { it.copy(finished = false) }

    /** 連線測試「修正」完：回到原本的第 3 步，計劃不動，重測一次。 */
    private fun backToCheck() {
        login.reset()
        navigator.returnTo(SetupStep.CHECK)
        _ui.update { it.copy(fixing = null).withNav() }
        refreshCheck()
    }

    // ---- 第 2 步：貼金鑰 ----

    /**
     * 伺服器欄。一次多出好幾個字（貼上）而且拆得出位址＋金鑰時，位址放這欄、金鑰放金鑰欄（docs/33 §4.3）；
     * 金鑰欄已經有字時不蓋。原本只有「貼上」鍵會拆，虎牙的教程卻說貼進伺服器欄會拆。
     */
    fun onUrlChange(value: String) {
        val split = PasteRules.splitPasted(_ui.value.url, value) { raw -> runCatching { parser.parse(raw) }.getOrNull() }
        val url = split?.url
        val key = split?.streamKey
        if (url != null && key != null) {
            _ui.update {
                it.copy(
                    url = url,
                    key = if (it.key.value.isEmpty()) SecretText(key) else it.key,
                    urlProblem = null,
                    keyInvalid = false,
                    saveFailed = false,
                )
            }
            return
        }
        _ui.update { it.copy(url = value, urlProblem = null, saveFailed = false) }
    }

    fun onKeyChange(value: String) = _ui.update { it.copy(key = SecretText(value), keyInvalid = false, saveFailed = false) }

    fun toggleGuide() = _ui.update { it.copy(guideExpanded = !it.guideExpanded) }

    /**
     * 讀到剪貼簿（進第 2 步時一次；按過「開啟 X 頁面」之後回到前景再一次，docs/28 §4.2、docs/33 §4.3）。
     * 內容只拿來判斷，不顯示、不記錄；像位址或金鑰就問要不要帶入，不自動填。
     */
    fun onClipboardText(raw: String?) {
        if (raw.isNullOrBlank()) return
        if (raw.hashCode() in handledClips) return
        if (!runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)) return
        pendingClip = raw
        _ui.update { it.copy(clipboardOffer = true) }
    }

    fun acceptClipboard() {
        val raw = pendingClip
        pendingClip = null
        _ui.update { it.copy(clipboardOffer = false) }
        if (raw != null) {
            handledClips += raw.hashCode()
            applyPaste(raw)
        }
    }

    fun dismissClipboard() {
        // 拒絕過的這一段不再問（回到前景還會再讀剪貼簿）
        pendingClip?.let { handledClips += it.hashCode() }
        pendingClip = null
        _ui.update { it.copy(clipboardOffer = false) }
    }

    /** 「貼上」按鈕：整條位址會拆成位址與金鑰兩欄。 */
    fun paste(raw: String?) {
        _ui.update { it.copy(clipboardOffer = false, pasteEmpty = false) }
        pendingClip = null
        if (raw.isNullOrBlank() || !applyPaste(raw)) {
            _ui.update { it.copy(pasteEmpty = true) }
            return
        }
        handledClips += raw.hashCode()
    }

    /**
     * 掃到 QR（docs/33 §4.4）：跟貼上走同一條解析（解析器認得 `relaypad://live-key` 與 Larix Grove 的連結）。
     * 比貼上嚴：QR 裡可能是任何東西（網址、名片），不像位址或金鑰的不收。
     *
     * @return 認不認得；false 時畫面說「這個 QR 不是推流位址或金鑰」
     */
    fun onScanned(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (!runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)) return false
        pendingClip = null
        _ui.update { it.copy(clipboardOffer = false, pasteEmpty = false) }
        return applyPaste(raw)
    }

    private fun applyPaste(raw: String): Boolean {
        val parsed = runCatching { parser.parse(raw) }.getOrNull() ?: return false
        if (parsed.url == null && parsed.streamKey == null) return false
        _ui.update { state ->
            // 預填而且不讓改的位址（每個人都一樣的 ingest）不被貼上的內容蓋掉，只取金鑰
            val urlEditable = StreamUrlRules.urlEditable(state.platform)
            state.copy(
                url = parsed.url?.takeIf { urlEditable } ?: state.url,
                key = parsed.streamKey?.let { SecretText(it) } ?: state.key,
                urlProblem = null,
                keyInvalid = false,
                pasteEmpty = false,
            )
        }
        return true
    }

    /**
     * 第 2 步的「下一步」：檢查、存檔、進第 3 步。
     *
     * @param defaultLabel 新增目的地時的顯示名（畫面傳翻譯過的平台名：custom 那格不能存英文寫死的 name）
     */
    fun saveKey(defaultLabel: String? = null) {
        val state = _ui.value
        val platform = state.platform ?: return
        if (state.saving) return
        val url = state.url.trim()
        val key = state.key.value.trim()
        val urlProblem = StreamUrlRules.check(url, platform.tlsOnly)
        val keepKey = state.keySaved && key.isEmpty()
        val keyInvalid = !keepKey && !StreamUrlRules.keyOk(key)
        if (urlProblem != null || keyInvalid) {
            _ui.update { it.copy(urlProblem = urlProblem, keyInvalid = keyInvalid) }
            return
        }
        _ui.update { it.copy(saving = true, saveFailed = false) }
        viewModelScope.launch {
            val existing = state.editingId?.let { id -> store.destinations.value.firstOrNull { it.id == id } }
            val result = try {
                store.save(
                    LiveDestination(
                        id = existing?.id.orEmpty(),
                        platformId = platform.id,
                        // 一鍵目的地改成貼金鑰時，原本的頻道名留著當名稱
                        label = existing?.label ?: defaultLabel?.takeIf { it.isNotBlank() } ?: platform.name,
                        url = url,
                        orientation = existing?.orientation ?: platform.preferredOrientation,
                        // 這裡一定是貼金鑰：一鍵目的地按了「改用貼金鑰」就不再綁帳號
                        accountId = null,
                        createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
                    ),
                    streamKey = if (keepKey) null else key,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (result == null) {
                _ui.update { it.copy(saving = false, saveFailed = true) }
                return@launch
            }
            _ui.update { it.copy(saving = false, key = SecretText()) }
            finishKeyStep(result, platform)
        }
    }

    // ---- 第 3 步 ----

    private fun showCheck(destination: LiveDestination, platform: PlatformEntry?) {
        login.reset()
        go(SetupStep.CHECK) {
            it.copy(
                destinationId = destination.id,
                destinationLabel = destination.label,
                // 換了主平台：上一輪選的第二個平台不一定還合理，清掉
                secondId = it.secondId?.takeIf { s -> s != destination.id && it.destinationId == destination.id },
                checkPlatform = platform,
                recordOnly = false,
                adding = null,
                goLiveFailed = false,
            )
        }
        refreshCheck()
    }

    /** 第 1、2 步為了「再加一個平台」走完：把它掛到對的那一路，回到原本的第 3 步。 */
    private fun applyExtra(slot: ExtraSlot, destination: LiveDestination) {
        login.reset()
        navigator.returnTo(SetupStep.CHECK)
        var dual: String? = PlanRules.effectiveDual(controller.settings.value.dualDestinationId, mainIds())
        _ui.update { state ->
            when (slot) {
                ExtraSlot.SECOND -> {
                    if (dual == destination.id) dual = null
                    state.copy(secondId = destination.id.takeIf { it != state.destinationId })
                }
                ExtraSlot.DUAL -> {
                    dual = destination.id.takeIf { it != state.destinationId && it != state.secondId }
                    state
                }
            }.copy(adding = null).withNav()
        }
        val newDual = dual
        controller.updateSettings { it.copy(dualDestinationId = newDual) }
        refreshCheck(newDual)
    }

    /** 從第 3 步去加第二個平台或直式那一路：走一次第 1、2 步，走完回來。 */
    fun startAdding(slot: ExtraSlot, openPaywall: (String) -> Unit) {
        if (!extraUnlocked(slot, openPaywall)) return
        pendingClip = null
        login.reset()
        go(SetupStep.PLATFORM) { it.copy(adding = slot) }
    }

    fun setSecond(id: String, on: Boolean, openPaywall: (String) -> Unit) {
        if (on && !extraUnlocked(ExtraSlot.SECOND, openPaywall)) return
        val state = _ui.value
        val second = PlanRules.toggleSecond(state.destinationId, state.secondId, id, on)
        _ui.update { it.copy(secondId = second, goLiveFailed = false) }
        var dual = PlanRules.effectiveDual(controller.settings.value.dualDestinationId, mainIds())
        if (second != null && dual == second) {
            dual = null
            controller.updateSettings { it.copy(dualDestinationId = null) }
        }
        refreshCheck(dual)
    }

    fun setDual(id: String, on: Boolean, openPaywall: (String) -> Unit) {
        if (on && !extraUnlocked(ExtraSlot.DUAL, openPaywall)) return
        val current = controller.settings.value.dualDestinationId
        val next = when {
            on -> id.takeIf { it !in mainIds() }
            current == id -> null
            else -> current
        }
        controller.updateSettings { it.copy(dualDestinationId = next) }
        _ui.update { it.copy(goLiveFailed = false) }
        refreshCheck(next)
    }

    /** 同播要 LIVE_SIMULCAST；雙格式另外要 LIVE_VERTICAL（docs/28 §9.2）。沒解鎖就開付費牆。 */
    private fun extraUnlocked(slot: ExtraSlot, openPaywall: (String) -> Unit): Boolean {
        if (!controller.unlocked(ProFeature.LIVE_SIMULCAST)) {
            paywall(ProFeature.LIVE_SIMULCAST, openPaywall)
            return false
        }
        if (slot == ExtraSlot.DUAL && !controller.unlocked(ProFeature.LIVE_VERTICAL)) {
            paywall(ProFeature.LIVE_VERTICAL, openPaywall)
            return false
        }
        return true
    }

    private fun mainIds(): List<String> {
        val state = _ui.value
        return listOfNotNull(state.destinationId, state.secondId).distinct()
    }

    /** 主畫布＋直式那一路的目的地（一路一筆）。 */
    private fun outputIds(dual: String? = controller.settings.value.dualDestinationId): List<String> {
        if (_ui.value.recordOnly) return emptyList()
        val main = mainIds()
        return main + listOfNotNull(PlanRules.effectiveDual(dual, main))
    }

    /** 計劃一變就重跑開播前檢查、重綁標題欄。 */
    private fun refreshCheck(dual: String? = controller.settings.value.dualDestinationId) {
        val ids = outputIds(dual)
        val all = store.destinations.value
        broadcast.bind(ids.mapNotNull { id -> all.firstOrNull { it.id == id } })
        runPreflight(ids)
        runProbes(ids)
    }

    // ---- 第 3 步：連線測試（docs/33 §4.5） ----

    /**
     * 對每個要推的目的地試連一次。只當警告、不擋開播（docs/33 §6）。
     * 第二路裡第 3 步才貼這一場金鑰的那幾個不測：還沒有這一場的金鑰，測了只會報「沒有金鑰」。
     */
    private fun runProbes(ids: List<String>) {
        cancelProbes()
        val fresh = freshExtraIds().toSet()
        val targets = ids.filter { it !in fresh }.distinct()
        if (targets.isEmpty()) return
        _ui.update { it.copy(probes = targets.associateWith { ProbeUi.Running }) }
        targets.forEach(::launchProbe)
    }

    /** 「再測一次」。 */
    fun retryProbe(id: String) {
        if (navigator.current != SetupStep.CHECK) return
        _ui.update { it.copy(probes = it.probes + (id to ProbeUi.Running)) }
        launchProbe(id)
    }

    private fun launchProbe(id: String) {
        probeJobs.remove(id)?.cancel()
        probeJobs[id] = viewModelScope.launch {
            val result = try {
                prober.probe(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 測試本身壞了：當作沒測，不顯示這一列（不能讓測試的毛病變成使用者的錯）
                DestinationProbe(ProbeOutcome.SKIPPED)
            }
            // 測到一半被取消（離開第 3 步、目的地換了）時 probes 已經清掉，舊結果不會蓋上去
            _ui.update { s -> if (id in s.probes) s.copy(probes = s.probes + (id to ProbeUi.Done(result))) else s }
        }
    }

    private fun cancelProbes() {
        probeJobs.values.forEach { it.cancel() }
        probeJobs.clear()
        if (_ui.value.probes.isNotEmpty()) _ui.update { it.copy(probes = emptyMap()) }
    }

    /** 連線測試的「修正」：回第 2 步編輯那一筆，存好回到這裡（[backToCheck]），計劃不動。 */
    fun fixFromCheck(id: String) {
        val d = store.destinations.value.firstOrNull { it.id == id } ?: return
        _ui.update { it.copy(fixing = id) }
        editSaved(savedUi(d))
    }

    private fun runPreflight(ids: List<String>) {
        preflightJob?.cancel()
        _ui.update { it.copy(preflight = null, preflightRunning = true) }
        preflightJob = viewModelScope.launch {
            val result = try {
                controller.preflight(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 檢查本身失敗不擋開播：沒有建議值就照使用者的設定播，引擎的自適應碼率會接手
                null
            }
            _ui.update { it.copy(preflight = result, preflightRunning = false) }
        }
    }

    fun unlocked(feature: ProFeature): Boolean = controller.unlocked(feature)

    fun platformOf(platformId: String): PlatformEntry? = catalog.byId(platformId)

    /** 選檔位。檔位不收費（docs/28 §9.2），選了就改。 */
    fun setQuality(quality: LiveQuality) {
        controller.updateSettings { it.copy(quality = quality, autoQuality = false) }
    }

    fun useRecommended() {
        controller.updateSettings { it.copy(autoQuality = true) }
    }

    fun setOrientation(orientation: LiveOrientation, openPaywall: (String) -> Unit) {
        if (orientation == LiveOrientation.PORTRAIT && !controller.unlocked(ProFeature.LIVE_VERTICAL)) {
            paywall(ProFeature.LIVE_VERTICAL, openPaywall)
            return
        }
        controller.updateSettings { it.copy(orientation = orientation) }
    }

    fun setRecordWhileLive(on: Boolean) {
        controller.updateSettings { it.copy(recordWhileLive = on) }
    }

    fun toggleAdvanced() = _ui.update { s ->
        val text = s.bitrateText.ifEmpty { controller.settings.value.manualBitrateKbps?.toString().orEmpty() }
        s.copy(advancedOpen = !s.advancedOpen, bitrateText = text)
    }

    /** 手調碼率（不收費）。打開時先填建議值，使用者只要改數字。 */
    fun setManualBitrate(on: Boolean) {
        bitrateJob?.cancel()
        if (!on) {
            controller.updateSettings { it.copy(manualBitrateKbps = null) }
            return
        }
        val max = bitrateMax()
        val start = (_ui.value.preflight?.suggestedBitrateKbps ?: controller.settings.value.quality.defaultBitrateKbps)
            .coerceIn(PlanRules.MIN_MANUAL_KBPS, max)
        _ui.update { it.copy(bitrateText = start.toString()) }
        controller.updateSettings { it.copy(manualBitrateKbps = start) }
    }

    /** 打字時不每個字都寫設定：停手 0.6 秒、數字合法才寫。 */
    fun onBitrateText(text: String) {
        val clean = text.filter { it.isDigit() }.take(6)
        _ui.update { it.copy(bitrateText = clean) }
        bitrateJob?.cancel()
        val value = PlanRules.parseBitrate(clean, bitrateMax()) ?: return
        bitrateJob = viewModelScope.launch {
            delay(TEXT_COMMIT_DELAY_MS)
            controller.updateSettings { it.copy(manualBitrateKbps = value) }
        }
    }

    /** 手調碼率的上限：計劃裡每個平台的上限取最小（docs/28 §6.3：上限照目錄）。 */
    fun bitrateMax(): Int {
        val all = store.destinations.value
        val platforms = outputIds().mapNotNull { id -> all.firstOrNull { it.id == id }?.let { catalog.byId(it.platformId) } }
        return PlanRules.bitrateMax(platforms)
    }

    // ---- 第 3 步：每場換金鑰的第二路 ----

    fun onExtraKey(id: String, value: String) = _ui.update {
        it.copy(
            extraKeys = it.extraKeys + (id to SecretText(value)),
            extraKeyInvalid = it.extraKeyInvalid - id,
            extraPasteEmpty = it.extraPasteEmpty - id,
            goLiveFailed = false,
        )
    }

    fun pasteExtraKey(id: String, raw: String?) {
        val key = raw?.takeIf { it.isNotBlank() }
            ?.let { r -> runCatching { parser.parse(r).streamKey }.getOrNull() }
            ?.trim()?.takeIf { it.isNotEmpty() }
        if (key == null) {
            _ui.update { it.copy(extraPasteEmpty = it.extraPasteEmpty + id) }
        } else {
            onExtraKey(id, key)
        }
    }

    /** 第二路掃 QR（docs/33 §4.4）：只取金鑰（位址在第 2 步就設好了）。@return 認不認得 */
    fun scanExtraKey(id: String, raw: String): Boolean {
        if (!runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)) return false
        val key = runCatching { parser.parse(raw).streamKey }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        onExtraKey(id, key)
        return true
    }

    /** 第二路裡要貼這一場金鑰的目的地。 */
    fun freshExtraIds(state: LiveSetupUiState = _ui.value): List<String> {
        val all = store.destinations.value
        val main = listOfNotNull(state.destinationId)
        return outputIds().filter { it !in main }.filter { id ->
            val d = all.firstOrNull { it.id == id } ?: return@filter false
            PlanRules.needsFreshKey(d, catalog.byId(d.platformId))
        }
    }

    fun paywall(feature: ProFeature, openPaywall: (String) -> Unit) {
        analytics.log(AnalyticsEvents.LIVE_PAYWALL, feature.source)
        openPaywall(feature.source)
    }

    /**
     * 「開播」：先存好第二路這一場的金鑰、送出改過的標題與分類（最多等 3 秒，送不出去不擋，
     * 失敗的提示由 [BroadcastSync] 在串流頁上講），再把 [LivePlan] 交給外層。
     */
    fun goLive(onReady: (LivePlan) -> Unit) = commit(pushBroadcast = true, onDone = onReady)

    /**
     * 還沒有主機時的最後一步（docs/38 B5）：跟 [goLive] 一樣存好金鑰、記下這次的目的地
     * （[buildPlan] 寫 `lastDestinationIds`，首頁的一鍵開播就是看它），但不送標題與分類——
     * 這一場還不會開始，現在送上平台只會改到使用者別的直播。存好之後交給外層去設定主機。
     */
    fun saveForLater(onSaved: () -> Unit) = commit(pushBroadcast = false) { onSaved() }

    private fun commit(pushBroadcast: Boolean, onDone: (LivePlan) -> Unit) {
        val state = _ui.value
        if (state.goingLive) return
        val fresh = freshExtraIds(state)
        val invalid = fresh.filter { id -> !StreamUrlRules.keyOk(state.extraKeys[id]?.value.orEmpty().trim()) }.toSet()
        if (invalid.isNotEmpty()) {
            _ui.update { it.copy(extraKeyInvalid = invalid) }
            return
        }
        _ui.update { it.copy(goingLive = true, goLiveFailed = false) }
        goLiveJob = viewModelScope.launch {
            val saved = try {
                val all = store.destinations.value
                for (id in fresh) {
                    val d = all.firstOrNull { it.id == id } ?: continue
                    store.save(d, state.extraKeys[id]?.value?.trim())
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!saved) {
                _ui.update { it.copy(goingLive = false, goLiveFailed = true) }
                return@launch
            }
            if (pushBroadcast) {
                broadcast.push()?.let { pending -> withTimeoutOrNull(BroadcastSync.PUSH_TIMEOUT_MS) { pending.await() } }
            }
            // 金鑰不留在畫面狀態裡
            _ui.update { it.copy(goingLive = false, extraKeys = emptyMap()) }
            onDone(buildPlan())
        }
    }

    /**
     * 組出 [LivePlan]，並記下這次的目的地給首頁的一鍵開播用（docs/28 §4.3）。
     * 只錄影時不覆蓋上次的目的地：下次按首頁的開播，使用者要的還是那個平台。
     */
    fun buildPlan(): LivePlan {
        val state = _ui.value
        val ids = if (state.recordOnly) emptyList() else mainIds()
        if (ids.isNotEmpty()) controller.updateSettings { it.copy(lastDestinationIds = ids) }
        // 直式那一路存在設定裡、每次開播都會帶上（引擎看 LiveSettings.dualDestinationId）：
        // 只錄影時不能偷偷推到那個平台，順手關掉
        if (state.recordOnly && controller.settings.value.dualDestinationId != null) {
            controller.updateSettings { it.copy(dualDestinationId = null) }
        }
        return LivePlan(
            destinationIds = ids,
            record = state.recordOnly || controller.settings.value.recordWhileLive,
            title = broadcast.ui.value.title.trim().takeIf { it.isNotEmpty() && broadcast.ui.value.visible },
            category = broadcast.ui.value.category?.id,
        )
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val TEXT_COMMIT_DELAY_MS = 600L
    }
}
