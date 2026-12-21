package com.dylan.remotepad.home

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.prefs.DevicePreferences
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.ReviewPreferences
import com.dylan.remotepad.core.data.review.ReviewPromptRules
import com.dylan.remotepad.review.ReviewPrompter
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.media.DeviceProfile
import com.dylan.remotepad.core.media.DeviceTierRules
import com.dylan.remotepad.core.media.DeviceTierVerdict
import com.dylan.remotepad.core.net.host.HostNetworkProfiler
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.confirmedOnHostLan
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.net.local.onSameLan
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.pro.ProAccess
import com.dylan.remotepad.promo.CrossPromo
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

data class HomeUiState(
    val hosts: List<StoredHostSummary> = emptyList(),
    val selectedHostId: String? = null,
    val lastMode: AppMode = AppMode.CONTROLLER,
    /** 目前網路；VPN 開著時連線幾乎一定失敗，在按下去之前就要講（01 §4.5）。 */
    val network: NetworkStatus? = null,
    /** 相容性公告（Remote Config `compat_notice`，04 §4.6）；null＝沒有公告或使用者已關掉。 */
    val compatNotice: String? = null,
    /**
     * 遠端連線的遠端開關（Remote Config `feature_remote_psn_enabled`，04 §4.6、07 §13）。
     *
     * Sony 改了什麼導致 PSN 那條路整個不通時，後台關掉它就能讓 App 不再把人往死路帶，
     * 不必等發版（03 §9）。預設 true。
     *
     * 關掉時入口**仍然顯示、但停用**，不是整條藏起來（10 §2 P1-11）：功能昨天還在、
     * 今天整個消失，使用者會以為是自己弄壞了或被降級，而「暫時停用」一句話就講完了。
     */
    val remoteEnabled: Boolean = true,
    /** 設定頁「在家自動改走區網」：主機在同一個區網時，遠端連線改走本地串流（預設開）。 */
    val remotePreferLocal: Boolean = NetworkPreferences.DEFAULT_REMOTE_PREFER_LOCAL,
    /**
     * 裝置能力警示條要列的原因（17 D4）；空清單＝不顯示。
     *
     * 存的是原因本身而不是組好的字串：文案在畫面那一層才有 `stringResource`，而這條警示的
     * 內容就是「哪幾項不過關」，ViewModel 不該替它決定要怎麼講。
     */
    val deviceWarningReasons: List<DeviceTierVerdict.Reason> = emptyList(),
) {
    val selectedHost: StoredHostSummary? get() = hosts.firstOrNull { it.hostId == selectedHostId }

    // 遠端入口不再依 PSN 對應與否決定顯示（2026-09-14 決策：入口常駐，條件不滿足由遠端連線頁
    // 引導），所以這裡不需要 remoteHost 那類「能不能走遠端」的判斷；副標的四種現況在 HomeScreen 判。

    /** 目前不在可以跑本地連線的網路上（行動數據、或完全沒連線）。 */
    val awayFromLocalNetwork: Boolean
        get() = network != null && !network.isLocal
}

/** 主機卡這一刻選中的模式與說明行（16 §6.3）。 */
data class HostCardUi(val mode: HostCardMode, val hint: CardHint?)

/** 主按鈕按下之後、導航之前的那幾秒在做什麼。 */
enum class PlayPhase { SEARCHING, WAKING }

/** 哪一張卡在跑、跑到哪一步；同時間只會有一張。 */
data class PlayProgress(val hostId: String, val phase: PlayPhase)

/**
 * 首頁：已配對主機清單與上次使用的模式。主機資料來自 core-data，不在這裡碰會話。
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val hostRepository: HostRepository,
    private val analytics: AppAnalytics,
    private val onboarding: OnboardingPreferences,
    private val proAccess: ProAccess,
    private val remoteConfig: AppRemoteConfig,
    private val reviewPreferences: ReviewPreferences,
    private val reviewPrompter: ReviewPrompter,
    private val discovery: HostDiscovery,
    private val networkPreferences: NetworkPreferences,
    private val devicePreferences: DevicePreferences,
    private val hostNetworkProfiler: HostNetworkProfiler,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    /**
     * 遠端連線的付費牆攔截（04 §5.5 的第四個付費點）。17 D10 起遠端連線免費，收費且未購買才擋，
     * 現在一律放行、不報 paywall_trigger。
     *
     * 攔在這裡而不是遠端連線頁：Pro 狀態的唯一來源是 corekit 的 ProManager，而
     * feature 模組看不到它（04 §2.2 規則 4），所以付費牆一律在 app 這一層彈。
     *
     * @param source 付費牆來源代號；首頁主機卡傳 [HomeAnalytics.SOURCE_HOME_REMOTE]，
     * 與設定頁那顆 [ProAccess.SOURCE_REMOTE] 分開計（16 §6.3）。
     *
     * @return true 代表已解鎖（不收費或已購買），可以進遠端連線頁
     */
    fun gateRemote(source: String = ProAccess.SOURCE_REMOTE, onPaywall: (String) -> Unit): Boolean =
        proAccess.gate(ProFeature.REMOTE, onPaywall, source)

    private val manualSelection = MutableStateFlow<String?>(null)
    private val network = MutableStateFlow<NetworkStatus?>(null)
    private val compatNotice = MutableStateFlow(readCompatNotice())

    /** 裝置能力警示條（17 D4）；由 [evaluateDeviceTier] 在啟動時填一次，關掉後不再回來。 */
    private val deviceWarningReasons = MutableStateFlow<List<DeviceTierVerdict.Reason>>(emptyList())

    /** 公告的 `firmware` 欄位；公告本身一次冷啟動只讀一次，這個跟著讀一次就好。 */
    private val compatFirmware: String? = readCompatFirmware()

    private val _reviewPromptPending = MutableStateFlow(false)

    /**
     * 首頁該請求 Play 評分卡了（01 §4.9）。由首頁在畫面落定、人確實還在這頁時呼叫
     * [launchReviewPrompt]，離開就 [skipReviewPrompt]。
     */
    val reviewPromptPending: StateFlow<Boolean> = _reviewPromptPending.asStateFlow()

    /**
     * 首次進入的導流問卷要不要蓋在首頁上（21 §2）。同步讀 SharedPreferences 算初值，
     * 首幀就定案，不會先閃一下首頁再蓋上問卷；判定在 [CrossPromo.canShowWelcome]。
     * 這個行程只判一次：問卷顯示中發生的遠端開關變化不追。
     */
    private val _welcomeSurveyPending = MutableStateFlow(
        runCatching { CrossPromo.canShowWelcome(context) }.getOrDefault(false),
    )
    val welcomeSurveyPending: StateFlow<Boolean> = _welcomeSurveyPending.asStateFlow()

    // 兩層 combine 而不是一次六個：kotlinx 的具名參數版只到五個，六個要走 vararg + Array<Any?>，
    // 那等於把每一項都手動轉型一次，型別全靠人記著
    private val base: Flow<HomeUiState> = combine(
        hostRepository.observeHosts(),
        onboarding.lastHostId,
        onboarding.lastMode,
        manualSelection,
        network,
    ) { hosts, lastHostId, lastMode, manual, networkStatus ->
        val selected = listOfNotNull(manual, lastHostId)
            .firstOrNull { id -> hosts.any { it.hostId == id } }
            ?: hosts.firstOrNull()?.hostId
        HomeUiState(
            hosts = hosts,
            selectedHostId = selected,
            lastMode = lastMode,
            network = networkStatus,
            remoteEnabled = remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true),
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        base,
        compatNotice,
        networkPreferences.remotePreferLocal,
        deviceWarningReasons,
    ) { state, notice, preferLocal, deviceReasons ->
        // `firmware` 有值時只對可能受影響的已配對主機顯示；規則與 JSON 格式見 CompatNoticeFirmware.kt
        val applies = notice != null && compatNoticeApplies(
            compatFirmware,
            state.hosts.map { ConsoleFirmware(isPs5 = it.isPs5, systemVersion = it.systemVersion) },
        )
        state.copy(
            compatNotice = notice.takeIf { applies },
            remotePreferLocal = preferLocal,
            deviceWarningReasons = deviceReasons,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), HomeUiState())

    /** 這次請求是第幾次（1 或 2），只進統計。 */
    private var reviewPromptNumber = 1

    init {
        refreshNetwork()
        viewModelScope.launch { evaluateReviewPrompt() }
        viewModelScope.launch { evaluateDeviceTier() }
    }

    /**
     * 好評引導的判定（01 §4.9）：條件在之前某次使用中達成、這是之後的冷啟動、這個行程還沒進過會話、
     * 沒超過一生兩次、不在冷卻期、Remote Config 沒關。一個行程只判一次，通過才讓首頁去請求。
     */
    private suspend fun evaluateReviewPrompt() {
        val enabled = runCatching {
            remoteConfig.boolean(RemoteConfigKeys.REVIEW_PROMPT_ENABLED, RemoteConfigKeys.REVIEW_PROMPT_ENABLED_DEFAULT)
        }.getOrDefault(RemoteConfigKeys.REVIEW_PROMPT_ENABLED_DEFAULT)
        val state = runCatching { reviewPreferences.state.first() }.getOrNull() ?: return
        val allowed = ReviewPromptRules.shouldPrompt(
            state = state,
            now = System.currentTimeMillis(),
            process = reviewPreferences.processToken,
            sessionUsedThisProcess = reviewPreferences.sessionUsedThisProcess,
            policy = ReviewPromptRules.Policy(enabled = enabled),
        )
        if (!allowed || !reviewPreferences.claimPromptAttempt()) return
        reviewPromptNumber = state.promptCount + 1
        _reviewPromptPending.value = true
    }

    /** 首頁確認人還在這一頁後呼叫；計次在 Play 真的要拉卡之前落盤。 */
    fun launchReviewPrompt(activity: Activity) {
        if (!_reviewPromptPending.compareAndSet(expect = true, update = false)) return
        // 保險：等待期間若進過會話頁，effect 本該已被取消，這裡再擋一次
        if (reviewPreferences.sessionUsedThisProcess) return
        reviewPrompter.prompt(activity, reviewPromptNumber) { reviewPreferences.markPrompted() }
    }

    /** 首頁放棄這一次（離開頁面或切到背景）；留到下一次冷啟動。 */
    fun skipReviewPrompt() {
        _reviewPromptPending.value = false
    }

    /** 問卷真的畫出來了：記一次曝光。一次瀏覽只呼叫一次，旗標由問卷頁用 rememberSaveable 記。 */
    fun markWelcomeSurveyShown() {
        runCatching { CrossPromo.markShown(CrossPromo.MEDIUM_WELCOME) }
    }

    /** 問卷答了「有主機」、正要直接進精靈（docs/38 B3），等首頁整個看不到了才收問卷。 */
    private var hideSurveyWhenHidden = false

    /**
     * 問卷選「有主機」：記作答、永久終止，呼叫方接著直接進主機精靈（docs/38 B3）。
     *
     * 以前是先收問卷回首頁，人還要自己再點一次「設定主機」；卸載者 35% 最後停在精靈歡迎頁之前。
     * 問卷不在這裡收：同一幀收掉的話，問卷淡出成首頁的動畫會和精靈的進場疊在一起，看起來像首頁閃了一下。
     * 改成首頁停止（[onHomeHidden]，轉場跑完、首頁已經被精靈蓋住）時才收，回來就是首頁。
     *
     * @return false 代表這一次已經答過、正在離開（連點第二下），呼叫方不要再導航一次
     */
    fun answerWelcomeConsole(): Boolean {
        if (hideSurveyWhenHidden || !_welcomeSurveyPending.value) return false
        runCatching { CrossPromo.answer(CrossPromo.ANSWER_CONSOLE) }
        hideSurveyWhenHidden = true
        return true
    }

    /** 首頁已經看不到了（ON_STOP）：收掉答過的問卷，回到首頁時直接是首頁本體。 */
    fun onHomeHidden() {
        if (!hideSurveyWhenHidden) return
        hideSurveyWhenHidden = false
        _welcomeSurveyPending.value = false
    }

    /**
     * 問卷選了某個導流目標：先跳轉（已裝就開、沒裝去 Play），再記作答並永久終止。
     * 點過按鈕就不再問第二次，不管最後有沒有真的裝——使用者已經表態了。
     */
    fun openWelcomeTarget(activityContext: Context, target: CrossPromo.Target) {
        runCatching { CrossPromo.open(activityContext, target, CrossPromo.MEDIUM_WELCOME) }
        runCatching { CrossPromo.answer(target.analyticsValue) }
        _welcomeSurveyPending.value = false
    }

    /** 問卷略過或按返回鍵：永久終止並單獨上報。 */
    fun skipWelcomeSurvey() {
        runCatching {
            CrossPromo.dismissByUser(CrossPromo.MEDIUM_WELCOME)
            CrossPromo.hooks.report(CrossPromo.EVENT_ANSWER, CrossPromo.ANSWER_SKIP)
        }
        _welcomeSurveyPending.value = false
    }

    // ---- 首頁空狀態的「我沒有主機」（27 B1） ----

    private val _noConsoleTargets = MutableStateFlow(readNoConsoleTargets())

    /**
     * 「我沒有主機」面板要放的導流目標（[CrossPromo.homeEmptyTargets]）；空清單時那顆按鈕不畫。
     * 每次回到前景由 [refreshNoConsoleTargets] 重查：使用者可能剛從商店裝好其中一個回來。
     */
    val noConsoleTargets: StateFlow<List<CrossPromo.Target>> = _noConsoleTargets.asStateFlow()

    fun refreshNoConsoleTargets() {
        _noConsoleTargets.value = readNoConsoleTargets()
    }

    private fun readNoConsoleTargets(): List<CrossPromo.Target> =
        runCatching { CrossPromo.homeEmptyTargets(context) }.getOrDefault(emptyList())

    /**
     * 面板打開了：報一次 `cross_promo_show=<medium>`。不吃問卷的曝光額度、不終止問卷。
     *
     * @param medium 首頁空狀態的按鈕是 [CrossPromo.MEDIUM_HOME_EMPTY]；精靈帳號步的出口帶過來的是
     *   [CrossPromo.MEDIUM_WIZARD_ACCOUNT]（docs/38 B2），兩個入口分開看。
     */
    fun markNoConsoleSheetShown(medium: String = CrossPromo.MEDIUM_HOME_EMPTY) {
        runCatching { CrossPromo.reportShown(medium) }
    }

    /** 面板上點了某個目標：已裝就開、沒裝去 Play（utm_medium 跟曝光同一個），並報 `cross_promo_click`。 */
    fun openNoConsoleTarget(
        activityContext: Context,
        target: CrossPromo.Target,
        medium: String = CrossPromo.MEDIUM_HOME_EMPTY,
    ) {
        runCatching { CrossPromo.open(activityContext, target, medium) }
    }

    /** 讀 `compat_notice` 的 `firmware`（字串或字串陣列）；純文字公告或沒寫時回 null。 */
    private fun readCompatFirmware(): String? {
        val raw = runCatching { remoteConfig.string(RemoteConfigKeys.COMPAT_NOTICE, "") }.getOrDefault("").trim()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        json.optJSONArray("firmware")?.let { array ->
            return (0 until array.length()).joinToString(",") { array.optString(it) }.ifBlank { null }
        }
        return json.optString("firmware").trim().ifEmpty { null }
    }

    /**
     * 相容性公告（04 §4.6 `compat_notice`）。
     *
     * 韌體更新把某條路打斷時，這是「先講一聲」的唯一通道——不下發它就只能等發版。
     * 後台的格式是 JSON（level／title／body／firmware），但也允許直接放一段純文字：
     * 緊急時打字的人不該還要先寫對 JSON。解析不出來就整串當文字顯示。
     *
     * 關掉的紀錄用公告內容本身當 key：後台換一則新公告時會重新出現，同一則不會再煩人。
     * 存在 app 自己的 SharedPreferences 而不是 core-data 的偏好，省一次跨模組的 schema 變更。
     */
    private fun readCompatNotice(): String? {
        val raw = runCatching { remoteConfig.string(RemoteConfigKeys.COMPAT_NOTICE, "") }.getOrDefault("")
        val text = formatCompatNotice(raw) ?: return null
        return if (noticePrefs().getString(KEY_DISMISSED_NOTICE, null) == raw) null else text
    }

    /** 關掉目前這則公告；後台換新的一則時會再出現。 */
    fun dismissCompatNotice() {
        val raw = runCatching { remoteConfig.string(RemoteConfigKeys.COMPAT_NOTICE, "") }.getOrDefault("")
        noticePrefs().edit().putString(KEY_DISMISSED_NOTICE, raw).apply()
        compatNotice.value = null
    }

    private fun noticePrefs(): SharedPreferences =
        context.getSharedPreferences(NOTICE_PREFS, Context.MODE_PRIVATE)

    /**
     * 裝置能力判定（17 D4、17 §4.2）。
     *
     * 每次啟動重算一次而不是把結論存起來：換機還原、系統更新之後結論本來就可能變。存的只有
     * 兩個「只做一次」的旗標——警示條關掉過沒有、`device_tier` 報過沒有（見 `DevicePreferences`）。
     *
     * 採集要問 `ActivityManager` 與 `MediaCodecList`，後者在某些機器上要幾十毫秒，所以整段
     * 丟 IO；判定失敗就整項放棄，不顯示也不上報——寧可少一條提示，也不要因為一次例外
     * 去嚇一台其實跑得動的手機。
     */
    private suspend fun evaluateDeviceTier() {
        val verdict = withContext(Dispatchers.IO) {
            runCatching { DeviceTierRules.evaluate(DeviceProfile.detect(context)) }.getOrNull()
        } ?: return

        // 上報：每次安裝一次，OK 也要報——分母沒有 OK 就看不出 Play 排除規則漏了多少（17 §4.4）
        val reported = runCatching { devicePreferences.tierReported.first() }.getOrDefault(true)
        if (!reported) {
            analytics.log(AnalyticsEvents.DEVICE_TIER, DeviceTierRules.analyticsValue(verdict))
            runCatching { devicePreferences.setTierReported() }
        }

        if (verdict !is DeviceTierVerdict.Warn) return
        val dismissed = runCatching { devicePreferences.warningDismissed.first() }.getOrDefault(true)
        if (dismissed) return
        // 依 enum 宣告順序排，畫面上的原因排列才不會每次啟動都不一樣（Set 沒有順序保證）
        deviceWarningReasons.value = verdict.reasons.sortedBy { it.ordinal }
    }

    /** 關掉裝置能力警示條（17 D4）：一生只出現一次，關了就不再回來。 */
    fun dismissDeviceWarning() {
        deviceWarningReasons.value = emptyList()
        viewModelScope.launch { runCatching { devicePreferences.setWarningDismissed() } }
    }

    /** 每次回到前景都重量一次：使用者可能剛去關了 VPN。 */
    fun refreshNetwork() {
        network.value = runCatching { NetworkStatus.current(context) }.getOrNull()
    }

    fun selectHost(hostId: String) {
        manualSelection.value = hostId
        viewModelScope.launch { onboarding.setLastHostId(hostId) }
    }

    /**
     * 遠端連線是否被鎖：收費而且沒買（17 D10）；卡片上「遠端」那段的 PRO 徽章看它。
     * 現在遠端連線免費，恆 false。初值用目前值，首頁第一幀不閃 PRO 徽章（17 D9）。
     */
    val remoteLocked: StateFlow<Boolean> = proAccess.isPro
        .map { pro -> proAccess.gates.requiresPro(ProFeature.REMOTE) && !pro }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), proAccess.locked(ProFeature.REMOTE))

    // ---- 區網探索與主機卡（01 §4.6、16 §6.3） ----

    /**
     * 探索有沒有在跑。
     *
     * 不再是「首頁在前景就一直跑」（16 §6.2）：探索每 500ms 送一次廣播，掛在前景一整晚
     * 只為了讓一顆按鈕保持最新，對電池與 Wi-Fi 都不划算。改成有時限的一輪——進首頁跑 5 秒、
     * 按主按鈕再跑 3 秒——其餘時間畫面上顯示的是「這一輪」的結果。
     */
    private val discoveryActive = MutableStateFlow(false)
    private val discovered = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    private val quickWake = MutableStateFlow(QuickWakeStatus.IDLE)

    /** 這一輪探索還在跑；主機卡的狀態列在這段時間內會變動，不是最終結論。 */
    // 初值 true：首頁一 RESUMED 就會開第一輪，在那之前還沒問過就不該有結論——否則卡片第一幀會把
    // 連過的主機判成「不在區網」、預選跳到遠端，幾百毫秒後再跳回串流（16 §6.3）
    private val _discovering = MutableStateFlow(true)
    val discovering: StateFlow<Boolean> = _discovering.asStateFlow()

    /** 時限到了就收工的那個計時器。 */
    private var discoveryTimeout: Job? = null

    /** 已寫回資料庫的探索位址；同一個值不重寫，免得和 observeHosts 互相觸發。 */
    private val appliedAddress = mutableMapOf<String, String>()

    /**
     * 每張主機卡這一刻的探索回報；這一輪沒探到的主機不在這張表裡。
     *
     * 給的是整筆 [DiscoveredHost] 而不是只有狀態：卡片還要用它的 `runningAppName` 顯示
     * 「正在執行」（15 §2.4）。刻意**不**退回讀 `StoredHostSummary.lastRunningAppName`——
     * 那是上一次探索寫回的舊值，主機早就關了還掛著「正在執行：某遊戲」比不顯示更糟。
     */
    val hostLive: StateFlow<Map<String, DiscoveredHost>> = combine(
        hostRepository.observeHosts(),
        discovered,
    ) { hosts, found ->
        hosts.mapNotNull { host ->
            discoveredMatch(host, found)?.let { host.hostId to it }
        }.toMap()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyMap())

    // ---- 主機卡的三段模式（16 §6.3） ----

    /** 每台主機上次從卡片實際啟動的模式；冷啟動讀一次，之後由 [rememberCardMode] 同步寫。 */
    private val storedModes = MutableStateFlow(readStoredModes())

    /** 這個 ViewModel 存活期間使用者手動切過的模式；優先於自動預選。 */
    private val modeOverrides = MutableStateFlow<Map<String, HostCardMode>>(emptyMap())

    /** 剛按了串流卻沒找到、被切到遠端的主機；使用者再動一下切換就清掉。 */
    private val fellBackToRemote = MutableStateFlow<Set<String>>(emptySet())

    /** 查某台主機的起點模式：卡片紀錄優先，沒有就從舊的全域「上次模式」推（[legacyCardMode]）。 */
    private val remembered: Flow<(String) -> HostCardMode?> = combine(
        storedModes,
        onboarding.lastHostId,
        onboarding.lastMode,
    ) { stored, lastHostId, lastMode ->
        { hostId: String -> stored[hostId] ?: legacyCardMode(hostId, lastHostId, lastMode) }
    }

    /** 每張主機卡選中的模式與說明行，key 是 hostId。 */
    val cards: StateFlow<Map<String, HostCardUi>> = combine(
        combine(uiState, hostLive, discovering) { state, live, searching -> Triple(state, live, searching) },
        remembered,
        modeOverrides,
        fellBackToRemote,
    ) { (state, live, searching), memory, overrides, fellBack ->
        state.hosts.associate { host ->
            val liveState = live[host.hostId]?.state?.takeIf { it != HostState.UNKNOWN }
            val mode = overrides[host.hostId] ?: autoCardMode(
                remembered = memory(host.hostId),
                liveState = liveState,
                discovering = searching,
                host = host,
                remoteEnabled = state.remoteEnabled,
                preferLocal = state.remotePreferLocal,
            )
            host.hostId to HostCardUi(
                mode = mode,
                hint = cardHint(
                    mode = mode,
                    liveState = liveState,
                    discovering = searching,
                    host = host,
                    remoteEnabled = state.remoteEnabled,
                    preferLocal = state.remotePreferLocal,
                    fellBackToRemote = host.hostId in fellBack,
                ),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyMap())

    /** 使用者點了卡片上的某一段。 */
    fun selectCardMode(hostId: String, mode: HostCardMode) {
        if (playJob?.isActive == true) return
        modeOverrides.update { it + (hostId to mode) }
        fellBackToRemote.update { it - hostId }
        analytics.log(HomeAnalytics.EVENT_HOME_MODE, mode.storageKey)
    }

    /** 直播卡的「開播」按下去走了哪條路（[HomeAnalytics.EVENT_HOME_LIVE]）。 */
    fun logLiveEntry(outcome: String) {
        analytics.log(HomeAnalytics.EVENT_HOME_LIVE, outcome)
    }

    /** 記下這台主機實際啟動的模式；下次打開首頁卡片從這裡起算。 */
    private fun rememberCardMode(hostId: String, mode: HostCardMode) {
        storedModes.update { it + (hostId to mode) }
        modePrefs().edit().putString(hostId, mode.storageKey).apply()
    }

    private fun readStoredModes(): Map<String, HostCardMode> =
        runCatching {
            modePrefs().all.mapNotNull { (hostId, value) ->
                HostCardMode.fromStorageKey(value as? String)?.let { hostId to it }
            }.toMap()
        }.getOrDefault(emptyMap())

    /**
     * 存在 app 自己的 SharedPreferences：只有首頁卡片讀寫，和相容性公告的關閉紀錄同一個理由，
     * 省一次 core-data 的 schema 變更。主機刪掉之後殘留一筆字串，不影響任何判定。
     */
    private fun modePrefs(): SharedPreferences =
        context.getSharedPreferences(HOST_MODE_PREFS, Context.MODE_PRIVATE)

    // ---- 區網有沒有主機（27 B2）；宣告在 collectDiscovery 之前，收集開始時這兩個欄位已經初始化 ----

    /**
     * `lan_console` 報到哪一步了（[LanConsoleReport.Stage]）。冷啟動同步讀一次，之後由 [finishLanRound] 同步寫。
     *
     * 探索與問卷的關係：探索掛在 HomeScreen 最外層的 lifecycle 觀察者上，問卷蓋著時照樣跑；
     * 沒有任何已配對主機時單播位址是空的，[hostsWithUnicastRounds] 只跑廣播——兩種情況第一輪都會報。
     */
    private var lanStage: LanConsoleReport.Stage = readLanStage()

    /** 這一輪到目前為止看到的主機世代；每一輪結算後清空。只在主執行緒讀寫。 */
    private var lanSeen = LanConsoleReport.Seen()

    init {
        collectDiscovery()
    }

    /**
     * 停下時不清空結果（與之前相反）：有時限的一輪跑完就是一個結論，清掉的話卡片會在
     * 第 5 秒集體變成「不在區網」。開新的一輪時由第一筆回報覆蓋。
     *
     * 廣播之外同時對每台已配對主機的最後位址單播（19 A4），合併後才寫進 [discovered]：
     * 開著 VPN 時廣播出不去，只靠廣播的話卡片會一直說不在區網。
     * [discovered] 與位址寫回只由這一條流負責——主按鈕那一輪（[searchFor]、[wakeAndWait]）
     * 只拿結果比對，不再寫：原生探索只在清單變動時回呼，別的流整批覆寫一次，
     * 這裡不會再補發，VPN 那台就會一直顯示成沒找到。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun collectDiscovery() {
        viewModelScope.launch {
            discoveryActive
                .flatMapLatest { active ->
                    if (active) {
                        hostRepository.observeHosts()
                            .map { hosts -> unicastProbeAddresses(hosts) }
                            .distinctUntilChanged()
                            .flatMapLatest { addresses -> discovery.hostsWithUnicastRounds(addresses) }
                    } else {
                        emptyFlow()
                    }
                }
                .collect { round ->
                    discovered.value = round.merged
                    if (lanStage != LanConsoleReport.Stage.DONE) lanSeen = lanSeen.plus(round.merged)
                    writeBackAddresses(round.merged, round.broadcast)
                }
        }
    }

    /**
     * 開始或停止一輪探索。
     *
     * @param ttlMs 這一輪跑多久；null 代表跑到下一次 `setDiscoveryActive(false)` 為止。
     * 首頁 RESUMED 帶 5 秒，離開首頁時仍要呼叫 false——時限只是保險，進了會話頁就不該
     * 還有人在廣播（探索與會話搶同一組埠）。
     */
    fun setDiscoveryActive(active: Boolean, ttlMs: Long? = null) {
        discoveryTimeout?.cancel()
        discoveryTimeout = null
        // 上一輪若沒跑滿就被打斷或接上新的一輪：看到的主機照樣算數，沒看到的不算（27 B2）
        finishLanRound(completed = false)
        if (!active) {
            discoveryActive.value = false
            _discovering.value = false
            return
        }
        // 上一輪「已送出」的提示回到首頁就不再有意義，主機醒沒醒看探索結果
        quickWake.value = QuickWakeStatus.IDLE
        discoveryActive.value = true
        _discovering.value = true
        if (ttlMs == null) return
        discoveryTimeout = viewModelScope.launch {
            delay(ttlMs)
            // 首頁這一輪跑滿了，才能下「沒看到主機」的結論；主按鈕接著跑也不影響這個結論
            finishLanRound(completed = true)
            // 主按鈕正在跑自己的那一輪時不要把它關掉
            if (playJob?.isActive != true) {
                discoveryActive.value = false
                _discovering.value = false
            }
        }
    }

    /**
     * 結算一輪探索，必要時報 `lan_console`（規則見 [LanConsoleReport.decide]）。
     * 重複呼叫沒有副作用：結算過就清空，下一次是空的一輪、而且多半沒跑滿，不會報。
     */
    private fun finishLanRound(completed: Boolean) {
        val seen = lanSeen
        lanSeen = LanConsoleReport.Seen()
        if (lanStage == LanConsoleReport.Stage.DONE) return
        // 網路只有「跑滿而且沒看到」時才用得到，其餘情況不必去問 ConnectivityManager
        val network = if (completed && !seen.any) {
            runCatching { NetworkStatus.current(context) }.getOrNull()
        } else {
            null
        }
        val decision = LanConsoleReport.decide(lanStage, seen, completed, network) ?: return
        lanStage = decision.next
        runCatching { lanPrefs().edit().putString(KEY_LAN_STAGE, decision.next.storageKey).apply() }
        analytics.log(HomeAnalytics.EVENT_LAN_CONSOLE, decision.value)
    }

    private fun readLanStage(): LanConsoleReport.Stage =
        runCatching { LanConsoleReport.Stage.fromStorageKey(lanPrefs().getString(KEY_LAN_STAGE, null)) }
            // 讀不到時當作報完了：寧可少一筆，也不要每次啟動重報
            .getOrDefault(LanConsoleReport.Stage.DONE)

    /** 和其他首頁旗標同一個理由放 app 自己的 SharedPreferences：只有這裡讀寫，同步讀、不改 core-data 的 schema。 */
    private fun lanPrefs(): SharedPreferences =
        context.getSharedPreferences(LAN_CONSOLE_PREFS, Context.MODE_PRIVATE)

    /** 「先喚醒」：成功只代表封包送出，主機醒來後探索結果會自己變成就緒。 */
    fun wakeQuickHost(hostId: String) {
        if (quickWake.value == QuickWakeStatus.SENDING) return
        quickWake.value = QuickWakeStatus.SENDING
        viewModelScope.launch { sendWake(hostId) }
    }

    private suspend fun sendWake(hostId: String): Boolean {
        val host = hostRepository.loadOrNull(hostId)
        val address = discovered.value.firstOrNull { it.hostId == hostId }?.address?.takeIf { it.isNotBlank() }
            ?: host?.lastAddress
        val sent = host != null && !address.isNullOrBlank() &&
            HostWakeup.wake(address, host.registKey, host.isPs5).isSuccess
        quickWake.value = if (sent) QuickWakeStatus.SENT else QuickWakeStatus.FAILED
        return sent
    }

    // ---- 主機卡主按鈕（16 §6.3） ----

    private val _play = MutableStateFlow<PlayProgress?>(null)

    /** 主按鈕正在跑的那台主機與階段；null＝沒有人在等。 */
    val play: StateFlow<PlayProgress?> = _play.asStateFlow()

    private val _playPlan = MutableSharedFlow<ConnectPlan>(extraBufferCapacity = 1)

    /**
     * 決策結果。導航留在畫面層做：ViewModel 不該認得路由字串（04 §2.2），
     * 而且 Pro 閘門與付費牆入口也都在 app 的畫面層。
     */
    val playPlan: SharedFlow<ConnectPlan> = _playPlan.asSharedFlow()

    private var playJob: Job? = null

    /**
     * 主機卡的主按鈕，照選中的模式走（16 §6.3）。
     *
     * 串流與遠端的落點從 [playPlan] 出去；手柄不探索、也不出落點——控制器頁遇到待機主機會自己
     * 喚醒重連（WakeRetryPolicy），這裡只記模式，導航由畫面層在呼叫之後直接接上。
     */
    fun start(hostId: String, mode: HostCardMode) {
        when (mode) {
            HostCardMode.STREAM -> startStream(hostId)
            HostCardMode.REMOTE -> startRemote(hostId)
            HostCardMode.CONTROLLER -> startController(hostId)
        }
    }

    /** 僅當手柄：記下模式與主機，導航由畫面層接（控制器路由不需要付費牆）。 */
    fun startController(hostId: String) {
        rememberCardMode(hostId, HostCardMode.CONTROLLER)
        fellBackToRemote.update { it - hostId }
        analytics.log(HomeAnalytics.EVENT_HOME_PLAY, HostCardMode.CONTROLLER.storageKey)
        viewModelScope.launch {
            onboarding.setLastMode(AppMode.CONTROLLER)
            onboarding.setLastHostId(hostId)
        }
    }

    /**
     * 串流：先跑一輪最多 [PLAY_DISCOVERY_MS] 的探索（探到這台就提前結束）。
     *
     * 三秒不是憑感覺：探索廣播每 500ms 一次，待機中的主機通常一到兩輪就回，三秒給到六輪；
     * 再久使用者就會以為按鈕壞了。
     *
     * 沒找到時**不**替人連遠端（16 §6.3 決策）：遠端可能要付費、要登入，也可能根本不是他要的，
     * 只把卡片切到遠端、說明行講清楚，讓他自己再按一下。遠端被後台關掉時沒有這條退路，送醫生頁。
     */
    private fun startStream(hostId: String) = launchPlan(hostId, HostCardMode.STREAM) { host ->
        _play.value = PlayProgress(hostId, PlayPhase.SEARCHING)
        val plan = when (searchFor(host)?.state) {
            HostState.READY -> ConnectPlan.Local(hostId, wakeFirst = false)
            HostState.STANDBY -> ConnectPlan.Local(hostId, wakeFirst = true)
            HostState.UNKNOWN, null ->
                if (remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true)) {
                    modeOverrides.update { it + (hostId to HostCardMode.REMOTE) }
                    fellBackToRemote.update { it + hostId }
                    null
                } else {
                    ConnectPlan.Doctor(hostId, DoctorReason.NOT_FOUND)
                }
        }
        analytics.log(
            HomeAnalytics.EVENT_HOME_PLAY,
            "${HostCardMode.STREAM.storageKey}:${plan?.analyticsKey ?: HomeAnalytics.STREAM_NOT_FOUND}",
        )
        plan
    }

    /**
     * 遠端。
     *
     * 自動改路開著、手機又在 Wi-Fi／有線網路上時，先跑一輪和串流一樣的探索：探到這台就改走
     * 本地串流（待機就先喚醒），探不到才進遠端連線頁。行動數據下不探——區網廣播出不去，白等三秒。
     * 自動改路關掉就完全照舊，直接進遠端。帳號、對應這些前置條件由遠端連線頁自己引導。
     */
    private fun startRemote(hostId: String) = launchPlan(hostId, HostCardMode.REMOTE) { host ->
        val preferLocal = runCatching { networkPreferences.remotePreferLocal.first() }
            .getOrDefault(NetworkPreferences.DEFAULT_REMOTE_PREFER_LOCAL)
        val onLocalNetwork = runCatching { NetworkStatus.current(context).isLocal }.getOrDefault(false)
        val match = if (preferLocal && onLocalNetwork) {
            _play.value = PlayProgress(hostId, PlayPhase.SEARCHING)
            searchFor(host)
        } else {
            null
        }
        val plan = planRemoteEntry(hostId, match, preferLocal)
        val outcome = if (preferLocal) plan.analyticsKey else HomeAnalytics.REMOTE_PREFER_OFF
        analytics.log(HomeAnalytics.EVENT_HOME_PLAY, "${HostCardMode.REMOTE.storageKey}:$outcome")
        plan
    }

    /**
     * 串流與遠端共用的外殼：同時間只跑一個、有落點就記下卡片模式、走本地時視需要先喚醒、
     * 結束時收掉這一輪自己開的探索。[decide] 只負責探索與判定；回 null 代表不導航。
     */
    private fun launchPlan(
        hostId: String,
        mode: HostCardMode,
        decide: suspend (StoredHostSummary) -> ConnectPlan?,
    ) {
        if (playJob?.isActive == true) return
        playJob = viewModelScope.launch {
            try {
                val host = runCatching { hostRepository.listHosts() }.getOrDefault(emptyList())
                    .firstOrNull { it.hostId == hostId } ?: return@launch
                val plan = decide(host) ?: return@launch
                if (plan is ConnectPlan.Local || plan is ConnectPlan.Remote) {
                    // 記的是使用者選的模式：選遠端、在家被改走本地，下次卡片仍從遠端起算
                    rememberCardMode(hostId, mode)
                    fellBackToRemote.update { it - hostId }
                    onboarding.setLastHostId(hostId)
                }
                if (plan is ConnectPlan.Local) {
                    onboarding.setLastMode(AppMode.STREAM)
                    if (plan.wakeFirst) wakeAndWait(host)
                }
                _playPlan.emit(plan)
            } finally {
                _play.value = null
                // 這一輪是按鈕自己開的：首頁那個 5 秒計時器還在倒數就交給它收工，
                // 已經到期（它會為了按鈕而放過一次）就由這裡關掉，否則探索會一直跑下去
                if (discoveryTimeout?.isActive != true) {
                    discoveryActive.value = false
                    _discovering.value = false
                    finishLanRound(completed = false)
                }
            }
        }
    }

    /** 使用者按了取消。 */
    fun cancelPlay() {
        playJob?.cancel()
        playJob = null
        _play.value = null
        _discovering.value = false
    }

    /**
     * 跑一輪探索，找到這台就馬上回。
     *
     * 廣播與對這台最後位址的單播並行，總時限仍是 [PLAY_DISCOVERY_MS]（19 A4、決策 9）；
     * 對上與否一樣用 [discoveredMatch] 以 host id 判。卡片與位址寫回交給 [collectDiscovery]
     * （這裡把 [discoveryActive] 打開就會跑），理由見那邊的說明。
     */
    private suspend fun searchFor(host: StoredHostSummary): DiscoveredHost? {
        discoveryActive.value = true
        _discovering.value = true
        return try {
            withTimeoutOrNull(PLAY_DISCOVERY_MS) {
                discovery.hostsWithUnicast(unicastProbeAddresses(listOf(host)))
                    .mapNotNull { found -> discoveredMatch(host, found) }
                    .first { it.state != HostState.UNKNOWN }
            }
        } finally {
            _discovering.value = false
        }
    }

    /**
     * 待機主機：送喚醒封包，然後等它回報就緒。
     *
     * 等不到也照樣往前走——主機可能正在開機、只是還沒回探索；串流頁自己有連線逾時與
     * 失敗說明，停在首頁乾等只會讓人以為按鈕沒反應。
     */
    private suspend fun wakeAndWait(host: StoredHostSummary) {
        _play.value = PlayProgress(host.hostId, PlayPhase.WAKING)
        if (!sendWake(host.hostId)) return
        withTimeoutOrNull(WAKE_WAIT_MS) {
            // 和 searchFor 同一套：走 VPN 喚醒的主機只有單播看得到它醒來（19 A4）
            discovery.hostsWithUnicast(unicastProbeAddresses(listOf(host)))
                .mapNotNull { found -> discoveredMatch(host, found) }
                .first { it.state == HostState.READY }
        }
    }

    /**
     * 探索到的位址寫回資料庫：桌面小工具的喚醒不跑探索，只能用最後已知位址，
     * 路由器換發 IP 之後要靠這裡把新位址記下來。
     *
     * @param broadcast [found] 裡由廣播收到的那一份；判斷能不能在背景量主機網路要用（見 [profileHomeNetwork]）
     */
    private suspend fun writeBackAddresses(found: List<DiscoveredHost>, broadcast: List<DiscoveredHost>) {
        if (found.isEmpty()) return
        runCatching { hostRepository.listHosts() }.getOrDefault(emptyList()).forEach { host ->
            val match = discoveredMatch(host, found) ?: return@forEach
            val address = match.address.takeIf { it.isNotBlank() } ?: return@forEach
            profileHomeNetwork(host.hostId, address, viaBroadcast = discoveredMatch(host, broadcast) != null)
            if (address == host.lastAddress || appliedAddress[host.hostId] == address) return@forEach
            appliedAddress[host.hostId] = address
            hostRepository.updateDiscovered(
                hostId = host.hostId,
                address = address,
                systemVersion = match.systemVersion.ifBlank { host.systemVersion },
                runningAppName = match.runningAppName,
            )
        }
    }

    /**
     * 已配對主機在區網被找到了：順手在背景量一次主機那邊的家用網路（路由器 UPnP、公網位址、NAT），
     * 給連線醫生的「主機網路」區與遠端連線的判讀用。人在外面時量不到主機的網路，所以要趁在家時量。
     *
     * 走自己的 IO scope 而不是 viewModelScope：量測最多 10 秒，使用者早就按下串流離開首頁了，
     * 中途被取消只會白量。也不擋探索與首頁：失敗整個吞掉，節流交給 [HostNetworkProfiler] 的 24 小時快取，
     * 這裡另外每個行程每台只排一次（量到為止），免得探索每回報一次就開一個協程。
     *
     * 探索找到不一定代表人在家：VPN 開著時 Tailscale 子網路由能把單播探索送進家裡，主機照樣回，
     * 而手機其實站在咖啡店的 Wi-Fi 上（網段還常常跟家裡一樣是 192.168.1.0/24），量到的會是咖啡店的路由器。
     * 所以交給 [confirmedOnHostLan]：VPN 開著時只認廣播找到的，並且實體網路（[onSameLan]）要同網段。
     * 不是同一個區網、或這次沒量到（量測失敗、VPN 不給繞），就把這台放回去，這個行程內下次探索到時再試。
     */
    private fun profileHomeNetwork(hostId: String, address: String, viaBroadcast: Boolean) {
        if (!homeProfileRequested.add(hostId)) return
        homeProfileScope.launch {
            val done = try {
                val vpn = runCatching { NetworkStatus.current(context).isVpn }.getOrDefault(true)
                val sameLan = runCatching { onSameLan(context, address) }.getOrNull()
                val atHome = confirmedOnHostLan(
                    hostDiscovered = true,
                    viaBroadcast = viaBroadcast,
                    vpnActive = vpn,
                    sameLan = sameLan,
                )
                if (!atHome) {
                    false
                } else {
                    // measureHome 量不到時會退回舊的快照；比快取期限還舊就代表這次其實沒量到
                    val snapshot = hostNetworkProfiler.measureHome(hostId)
                    snapshot != null &&
                        System.currentTimeMillis() - snapshot.measuredAtMillis < HostNetworkProfiler.CACHE_TTL_MS
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!done) homeProfileRequested.remove(hostId)
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** 背景量主機網路用；跨 ViewModel 實例活著，見 [profileHomeNetwork]。 */
        val homeProfileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** 這個行程已經排過量測的主機。 */
        val homeProfileRequested: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** 按下主按鈕之後最多找幾秒（16 §6.2）。 */
        const val PLAY_DISCOVERY_MS = 3_000L

        /** 送出喚醒之後等主機回報就緒的上限；超過就照樣進串流頁。 */
        const val WAKE_WAIT_MS = 25_000L
        const val NOTICE_PREFS = "home_compat_notice"
        const val HOST_MODE_PREFS = "home_host_modes"
        const val LAN_CONSOLE_PREFS = "home_lan_console"
        const val KEY_LAN_STAGE = "stage"
        const val KEY_DISMISSED_NOTICE = "dismissed"
    }
}

/**
 * 把 `compat_notice` 的原始值整理成一行可顯示的文字；空白或解析後沒有內容時回 null。
 *
 * 抽成頂層函式而不是私有方法：它是純字串處理，之後補單測不必先造一個 ViewModel。
 */
internal fun formatCompatNotice(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return trimmed
    val title = json.optString("title").trim()
    val body = json.optString("body").trim()
    return listOf(title, body).filter { it.isNotEmpty() }.joinToString(" — ").ifEmpty { null }
}

/**
 * 廣播探索加上對 [unicastAddresses] 的單播探測，合併成一份清單（19 A4）。
 *
 * 首頁與 TV 首頁共用。每個來源各自是一個原生探索服務（各綁一個本地埠，互不干擾），
 * 任一來源有新回報就用各來源最新的一份重算 [mergeDiscovered]。
 *
 * 刻意不用 `combine`：`combine` 要等每個來源都至少回報一次才發，而原生探索只在清單變動時回呼——
 * 開著 VPN 時廣播可能從頭到尾一次都不回，單播明明找到了也發不出來。
 * 也不在開頭補一份空清單：那會讓首頁卡片在每一輪開始時先閃成「不在區網」。
 *
 * 廣播失敗照舊回一份空清單；單播失敗（例如位址格式不對）只是少一個來源，不發空清單蓋掉廣播結果。
 */
internal fun HostDiscovery.hostsWithUnicast(unicastAddresses: List<String>): Flow<List<DiscoveredHost>> =
    hostsWithUnicastRounds(unicastAddresses).map { it.merged }

/**
 * 一次探索回報：[merged] 是給卡片與位址寫回用的合併清單，[broadcast] 是其中廣播收到的那一份。
 *
 * 分開留著廣播那份，是因為「單播找得到」不代表人在家（VPN 子網路由也找得到），
 * 背景量主機網路只能信廣播（見 `HomeViewModel.profileHomeNetwork`）。
 */
internal data class DiscoveryRound(
    val merged: List<DiscoveredHost>,
    val broadcast: List<DiscoveredHost>,
)

/** [hostsWithUnicast] 的完整版，多帶廣播那一份；合併規則與發送時機完全相同。 */
internal fun HostDiscovery.hostsWithUnicastRounds(unicastAddresses: List<String>): Flow<DiscoveryRound> {
    val broadcast = hosts().catch { emit(emptyList()) }
    if (unicastAddresses.isEmpty()) return broadcast.map { DiscoveryRound(merged = it, broadcast = it) }
    val sources = listOf(broadcast) + unicastAddresses.map { address -> hosts(address).catch { } }
    return merge(*sources.mapIndexed { index, flow -> flow.map { found -> index to found } }.toTypedArray())
        .scan(emptyMap<Int, List<DiscoveredHost>>()) { latest, (index, found) -> latest + (index to found) }
        .drop(1)
        .map { latest ->
            val fromBroadcast = latest[0].orEmpty()
            DiscoveryRound(
                merged = mergeDiscovered(
                    broadcast = fromBroadcast,
                    unicast = sources.indices.drop(1).flatMap { latest[it].orEmpty() },
                ),
                broadcast = fromBroadcast,
            )
        }
}
