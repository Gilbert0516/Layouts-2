package com.dylan.remotepad.feature.hosts.wizard

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.net.psn.PsnAccount
import com.dylan.remotepad.core.session.AccountId
import com.dylan.remotepad.core.session.ConsoleTarget
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.core.session.PairingClient
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.core.session.PsnCredential
import com.dylan.remotepad.core.session.ConnectLogRecorder
import com.dylan.remotepad.core.session.ConnectLogSnapshot
import com.dylan.remotepad.core.session.PsnRegistClient
import com.dylan.remotepad.core.session.PsnRegistFailure
import com.dylan.remotepad.core.session.PsnRegistResult
import com.dylan.remotepad.core.session.RemotePhaseStep
import com.dylan.remotepad.feature.hosts.HostsRoutes
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.account.AccountLinkResult
import com.dylan.remotepad.feature.hosts.account.AccountLinker
import com.dylan.remotepad.feature.hosts.account.AccountPath
import com.dylan.remotepad.feature.hosts.account.AccountPathAvailability
import com.dylan.remotepad.feature.hosts.account.AccountUiState
import com.dylan.remotepad.feature.hosts.account.DeviceUidProvider
import com.dylan.remotepad.feature.hosts.account.PickerGroup
import com.dylan.remotepad.feature.hosts.account.WebFailure
import com.dylan.remotepad.feature.hosts.account.onlineIdLookupEnabled
import com.dylan.remotepad.feature.hosts.analytics.HostsAnalytics
import com.dylan.remotepad.feature.hosts.analytics.LoginResults
import com.dylan.remotepad.feature.hosts.analytics.RegisterMethods
import com.dylan.remotepad.feature.hosts.analytics.RegistResults
import com.dylan.remotepad.feature.hosts.analytics.RegistSources
import com.dylan.remotepad.feature.hosts.data.toStoredHost
import com.dylan.remotepad.feature.hosts.psn.HostCandidate
import com.dylan.remotepad.feature.hosts.psn.HostCandidates
import com.dylan.remotepad.feature.hosts.psn.PsnDeviceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** PSN 主機清單這一趟為什麼沒有結果（16 §5.3）。兩種的下一步完全不同。 */
enum class PsnListError {
    /** token 過期或沒有 duid：要重新登入（10 §1.4）。 */
    RELOGIN,

    /** 網路或 PSN 服務沒回應：等一下再試。 */
    UNREACHABLE,
}

/**
 * 選主機步的狀態（16 §5.3）。
 *
 * 區網探索與 PSN 清單是兩條獨立的來源，任一方先回就先畫，另一方回來之後合併
 * （[HostCandidates.merge]）。所以兩個 loading 旗標分開。
 */
data class DiscoveryUiState(
    val scanning: Boolean = false,
    /**
     * 掃描前先量一次網路（01 §4.5）。VPN 開著時探索封包出不去，等掃不到才講已經來不及；
     * null 表示還沒量到。
     */
    val network: NetworkStatus? = null,
    val hosts: List<DiscoveredHost> = emptyList(),
    /** 合併後的候選主機清單，畫面上畫的就是這一份。 */
    val candidates: List<HostCandidate> = emptyList(),
    val psnLoading: Boolean = false,
    val psnError: PsnListError? = null,
    val manualAddress: String = "",
    val manualError: Boolean = false,
    /** 「手動輸入 IP」的展開區（16 §5.3：清單底部兩顆之一）。 */
    val manualExpanded: Boolean = false,
    @param:StringRes val messageRes: Int? = null,
    val waking: Boolean = false,
)

/** PIN 配對步的狀態。 */
data class PairingUiState(
    val running: Boolean = false,
    @param:StringRes val errorRes: Int? = null,
)

/** 註冊步的狀態：方式選擇、免 PIN 進度與 PIN 表單上方的說明（16 §5.4）。 */
data class RegisterUiState(
    /** 還在補拉帳號主機清單，要等它回來才知道免 PIN 能不能走。 */
    val checking: Boolean = false,
    /**
     * 正在讓使用者選「配對碼／免配對碼」（[RegisterChoices]）。免 PIN 失敗或取消之後也回到這裡，
     * 兩條路並排，重試免 PIN 或改抄碼都是一下。
     */
    val picking: Boolean = false,
    /** PIN 表單是從方式選擇點進來的，「換一種方式」回得去；從清單直接點配對碼進來的不算。 */
    val fromPicker: Boolean = false,
    val running: Boolean = false,
    /** 四列進度目前跑到哪一列；null 是還沒開始。 */
    val step: RemotePhaseStep? = null,
    /** 這一輪免 PIN 為什麼失敗；有值時方式選擇上方要說明原因。 */
    val failure: PsnRegistFailure? = null,
    /** 使用者自己取消了免 PIN，不是失敗。 */
    val cancelled: Boolean = false,
    /** 沒有嘗試免 PIN 就落到 PIN 表單的原因；有值時 PIN 表單上方要說明。 */
    val pinReason: PinReason? = null,
    /** 免 PIN 這一輪的即時日誌；沒在跑、也沒跑過時為 null。 */
    val log: ConnectLogSnapshot? = null,
)

/** 精簡體檢的狀態（01 §4.1 第 5 步）。 */
data class CheckUiState(
    val network: NetworkStatus? = null,
    val consoleState: HostState? = null,
    val expandedRow: Int = -1,
)

data class WizardUiState(
    val flow: WizardFlowState = WizardFlowState(),
    val account: AccountUiState = AccountUiState(),
    val discovery: DiscoveryUiState = DiscoveryUiState(),
    val pairing: PairingUiState = PairingUiState(),
    val register: RegisterUiState = RegisterUiState(),
    val check: CheckUiState = CheckUiState(),
    /** 已配對且已存在本機的主機 id。 */
    val savedHostId: String? = null,
    val finished: Boolean = false,
    /** 完成後要去的頁面；搭配 [finished] 使用（二-10）。 */
    val finishDestination: WizardFinish = WizardFinish.HOME,
    /**
     * 起始步還沒決定（[HostsRoutes.setupHost]，要等帳號清單讀回來）。這段期間畫面不畫任何步驟，
     * 否則歡迎頁會先閃一下再滑走。
     */
    val entryPending: Boolean = false,
) {
    /** 選主機步與體檢步能不能喚醒：要有配對過的金鑰（01 §4.1）。 */
    val canWake: Boolean get() = wakeHostId != null

    /** 目前選定的帳號摘要；免 PIN 的兩個前置條件之一就看它的 `remoteReady`。 */
    val selectedAccount: StoredAccountSummary?
        get() = flow.accountId?.let { id -> account.accounts.firstOrNull { it.accountId == id } }

    /** 註冊步上兩種方式各自能不能用（[WizardRules.registerChoicesFor]）。 */
    val registerChoices: RegisterChoices
        get() = WizardRules.registerChoicesFor(flow.candidate, selectedAccount, flow.address)

    /**
     * 使用者是從方式選擇點進 PIN 表單的：返回要先回到選擇，不是整步退掉。
     * 從清單上直接點「配對碼」進來的，方式就在上一步選，返回照常退回清單。
     */
    val inPinFormFromPicker: Boolean
        get() = flow.step == WizardStep.REGISTER &&
            !flow.paired &&
            register.fromPicker &&
            !register.picking &&
            !register.running &&
            registerChoices.needsPicker

    /**
     * 喚醒要用哪一台已配對主機的金鑰。
     *
     * 由狀態直接推出來，不另外存：以前是 data class 本體裡的一個 var，任何一次 `copy()` 都會把它
     * 歸零，選主機步點完主機緊接著的 `refreshConsoleState` 就把它洗掉了（19 C2 接喚醒鈕時發現）。
     * 順序：清單上選中的是已存主機 → 這一輪剛配對存下來的（體檢步）→ 重新配對帶進來的。
     */
    internal val wakeHostId: String?
        get() = flow.candidate?.stored?.hostId
            ?: savedHostId?.takeIf { flow.address != null }
            ?: flow.repairHostId?.takeIf { flow.address != null }
}

/**
 * 首次設定精靈（01 §4.1、§5.1、16 §5）。
 * 四步的狀態機在 [WizardFlowState]，這裡只負責網路、儲存與埋點。
 */
@HiltViewModel
class WizardViewModel @Inject constructor(
    private val hosts: HostRepository,
    private val accounts: AccountRepository,
    private val onboarding: OnboardingPreferences,
    private val linker: AccountLinker,
    private val analytics: HostsAnalytics,
    private val deviceUid: DeviceUidProvider,
    private val psnDevices: PsnDeviceRepository,
    private val registClient: PsnRegistClient,
    private val remoteConfig: AppRemoteConfig,
    @param:ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val discovery = HostDiscovery()
    private val pairingClient = PairingClient()

    private var discoveryJob: Job? = null
    private var psnJob: Job? = null
    private var countdownJob: Job? = null
    private var pairJob: Job? = null
    private var registerJob: Job? = null

    /** 這一次帳號步裡已經報過的 Account ID 輸入提示（docs/38 B1）；進帳號步時清空。 */
    private val reportedLookalikes: MutableSet<AccountIdInputKind> = mutableSetOf()

    /** Account ID 欄停手後才分類並報埋點（[WizardRules.ACCOUNT_ID_SETTLE_MS]）；每打一個字重來。 */
    private var accountIdSettleJob: Job? = null

    /** 內嵌登入這一輪走到哪（[onWebStage]）：最近的網址與有沒有看過登入頁，取消時分類成階段。 */
    private val embeddedStage = LoginStageTracker()

    /**
     * 第幾輪免 PIN 註冊。日誌的最終快照是在上一輪的收尾（NonCancellable）裡寫的，
     * 使用者取消後馬上重試時，舊的收尾可能晚於新一輪開始才跑到；拿輪次比對才不會把舊日誌蓋回去。
     */
    private var registerRun = 0

    /** 三個合併來源各自的最新值（合併規則在 [HostCandidates.merge]）。 */
    private var discoveredHosts: List<DiscoveredHost> = emptyList()
    private var psnConsoles: List<PsnConsoleDevice> = emptyList()
    private var storedHosts: List<StoredHostSummary> = emptyList()

    private val _uiState = MutableStateFlow(
        WizardUiState(account = AccountUiState(onlineIdLookupEnabled = remoteConfig.onlineIdLookupEnabled())),
    )
    val uiState: StateFlow<WizardUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            accounts.observeAccounts().collect { list ->
                // 帳號清單是非同步載入的：進入帳號步時可能還是空的，載回來之後才補上預設值
                // （沒有預設值的話 Next 是灰的，使用者以為「已存的帳號不能用」，二-8）
                update { state -> withDefaultAccount(state.copy(account = state.account.copy(accounts = list))) }
                // 從「管理主機 → 新增」進來是直接落在選主機步的（HostsRoutes.addHost），
                // 那個入口假設帳號已經有了。帳號被刪光之後再走同一條路會停在一個
                // 沒有帳號可用、PIN 也送不出去的清單上，所以退回帳號步補一次。
                if (list.isEmpty() && _uiState.value.flow.step == WizardStep.CONSOLES) {
                    update { it.copy(flow = it.flow.copy(step = WizardStep.ACCOUNT, entryAtConsoles = false)) }
                    enterStep(WizardStep.ACCOUNT)
                }
            }
        }
        viewModelScope.launch {
            // 精靈第一次進來就要備好 duid：帳號步的授權 URL 沒有它等於白走一趟授權（07 §3.3）
            val duid = deviceUid.obtain()
            update { it.copy(account = it.account.copy(duid = duid)) }
        }
        viewModelScope.launch {
            hosts.observeHosts().collect { list ->
                storedHosts = list
                recomputeCandidates()
            }
        }
        val stepArg = savedStateHandle.get<String>(HostsRoutes.ARG_STEP)?.toIntOrNull() ?: 0
        val step = WizardStep.ofIndicator(stepArg)
        val hostId = savedStateHandle.get<String>(HostsRoutes.ARG_HOST)?.takeIf { it.isNotBlank() }
        when {
            hostId != null -> viewModelScope.launch { restoreForRepair(hostId, step) }
            stepArg == HostsRoutes.AUTO_STEP -> resolveEntryStep()
            else -> {
                if (step == WizardStep.CONSOLES) update { it.copy(flow = it.flow.copy(entryAtConsoles = true)) }
                enterStep(step)
            }
        }
    }

    /**
     * [HostsRoutes.setupHost] 的起始步：已經有帳號（登入過或手動加過）就跳過歡迎頁與帳號步，
     * 直接掃描主機，和設定裡「新增主機」同一個起點；沒有帳號才從歡迎頁開始。
     */
    private fun resolveEntryStep() {
        update { it.copy(entryPending = true) }
        viewModelScope.launch {
            val list = accounts.observeAccounts().first()
            // 預設帳號先落地再進步驟：選主機步一進來就要拿它去拉 PSN 主機清單
            update { state ->
                withDefaultAccount(
                    state.copy(
                        flow = state.flow.copy(entryAtConsoles = list.isNotEmpty()),
                        entryPending = false,
                        account = state.account.copy(accounts = list),
                    ),
                )
            }
            enterStep(if (list.isNotEmpty()) WizardStep.CONSOLES else WizardStep.WELCOME)
        }
    }

    override fun onCleared() {
        discoveryJob?.cancel()
        psnJob?.cancel()
        countdownJob?.cancel()
        pairJob?.cancel()
        registerJob?.cancel()
    }

    // ---- 步驟移動 -------------------------------------------------------

    fun goNext() {
        val next = _uiState.value.flow.next()
        if (next.step == _uiState.value.flow.step) return
        update { it.copy(flow = next) }
        enterStep(next.step)
    }

    fun goBack() {
        var back = _uiState.value.flow.back()
        if (back.step == _uiState.value.flow.step) return
        if (back.step == WizardStep.CONSOLES) {
            // 退回選主機步時不留選中：這一步是「點一下就走」，留著一張打勾的卡只會讓人以為
            // 要再按 Next（實機回饋）
            back = back.copy(candidate = null, address = null)
        }
        update { it.copy(flow = back) }
        enterStep(back.step)
    }

    private fun enterStep(step: WizardStep) {
        update { it.copy(flow = it.flow.copy(step = step)) }
        analytics.wizardStep(step.indicator)
        // 「同一次帳號步裡同一種提示只報一次」：每次進帳號步重新算
        if (step == WizardStep.ACCOUNT) reportedLookalikes.clear()
        when (step) {
            WizardStep.ACCOUNT -> syncAccountStep()
            WizardStep.CONSOLES -> startConsoleSearch()
            WizardStep.REGISTER -> enterRegisterStep()
            WizardStep.CHECK -> runCheck()
            else -> Unit
        }
    }

    // ---- 手動輸入 IP 分支的世代（TV 的主機類型步也用這兩個，docs/11 D3） ----

    fun selectGeneration(generation: ConsoleGeneration) {
        update { it.copy(flow = it.flow.selectGeneration(generation)) }
    }

    fun selectFirmware(firmware: ConsoleFirmware) {
        update { it.copy(flow = it.flow.selectFirmware(firmware)) }
    }

    // ---- 步 1 Account ID ------------------------------------------------

    /**
     * 進 Account 步時：依世代與韌體決定 Online ID 那條路開不開（02 §3.2），
     * 並把已存下來的帳號預設選好（二-8）。
     *
     * Online ID 的遠端開關也在這裡重讀一次（27 A2）：Remote Config 的抓取可能在精靈開啟之後才生效。
     */
    private fun syncAccountStep() {
        update { state ->
            withDefaultAccount(
                state.copy(
                    account = state.account.copy(
                        onlineIdAllowed = state.flow.offersOnlineId,
                        onlineIdLookupEnabled = remoteConfig.onlineIdLookupEnabled(),
                    ),
                ),
            )
        }
    }

    /**
     * 把帳號步的預設人選落地（規則在 [WizardRules.defaultAccountId]）。
     *
     * 兩個欄位一定要一起寫：`flow.accountId` 決定配對時用哪一組，`account.selectedAccountId`
     * 決定清單上哪一列標「使用中」。只寫前者的話 NEXT 亮了、卻沒有任何一列有標示，
     * 使用者不知道接下來會用哪一個帳號（實機回饋 二-8）。
     */
    private fun withDefaultAccount(state: WizardUiState): WizardUiState {
        val flowSet = !state.flow.accountId.isNullOrBlank()
        val selectedSet = !state.account.selectedAccountId.isNullOrBlank()
        if (flowSet && selectedSet) return state
        val id = WizardRules.defaultAccountId(
            state.account.selectedAccountId,
            state.account.accounts,
        ) ?: return state
        return state.copy(
            flow = if (flowSet) state.flow else state.flow.copy(accountId = id),
            account = if (selectedSet) state.account else state.account.copy(selectedAccountId = id),
        )
    }

    fun selectAccountPath(path: AccountPath?) {
        // 使用者自己退出一條路徑也是一種結果；沒有它，埋點上「開了登入頁就沒有下文」
        // 會和「登入頁白屏」長得一模一樣（docs/16 §1.2）
        val leaving = _uiState.value.account.path
        if (path == null && leaving != null) {
            // 內嵌登入另外帶上停在哪一頁（docs/38 B4）：載入中、帳密頁、二階段驗證、同意頁
            val result = if (leaving == AccountPath.EMBEDDED) {
                LoginResults.cancelled(embeddedStage.stage())
            } else {
                LoginResults.CANCELLED
            }
            analytics.loginResult(leaving.key, result)
        }
        // 新開一個內嵌登入頁：上一輪的網址不算數
        if (path == AccountPath.EMBEDDED && leaving != AccountPath.EMBEDDED) embeddedStage.reset()
        update {
            it.copy(
                account = it.account.copy(
                    path = path,
                    errorRes = null,
                    suggestFallback = false,
                    webFailure = null,
                    // 自己挑路徑就不再是「被導過來重登」，提示要收掉（二-4）
                    relogin = false,
                ),
            )
        }
    }

    /** 展開／收起選擇器上的一張大卡；同一張再點一次收起（docs/16 §1.2）。 */
    fun selectAccountGroup(group: PickerGroup?) {
        update { it.copy(account = it.account.copy(pickerGroup = group)) }
    }

    /** 展開／收起「僅本地設定」裡的進階摺疊。 */
    fun toggleAccountAdvanced() {
        update { it.copy(account = it.account.copy(advancedExpanded = !it.account.advancedExpanded)) }
    }

    fun onPastedChange(text: String) {
        update { it.copy(account = it.account.copy(pasted = text, errorRes = null)) }
    }

    fun onOnlineIdChange(text: String) {
        update { it.copy(account = it.account.copy(onlineId = text, errorRes = null)) }
    }

    fun onAccountIdChange(text: String) {
        update { it.copy(account = it.account.copy(accountIdInput = text, errorRes = null)) }
        // 畫面上的提示由 Composable 自己用同一個規則判斷；埋點放這裡，免得重組一次就報一次（docs/38 B1）。
        // 停手後才判斷：逐字判斷時打到一半的 Account ID、還沒打出 @ 的 email 都會被當成 Online ID 多報一次
        accountIdSettleJob?.cancel()
        accountIdSettleJob = viewModelScope.launch {
            delay(WizardRules.ACCOUNT_ID_SETTLE_MS)
            val kind = WizardRules.classifyAccountIdInput(text)
            val reason = when (kind) {
                AccountIdInputKind.LOOKS_ONLINE_ID -> WizardRules.ACCOUNT_ID_LOOKS_ONLINE_ID_REASON
                AccountIdInputKind.LOOKS_EMAIL -> WizardRules.ACCOUNT_ID_LOOKS_EMAIL_REASON
                else -> null
            }
            if (reason != null && reportedLookalikes.add(kind)) {
                analytics.wizardResult(WizardStep.ACCOUNT.indicator, false, reason)
            }
        }
    }

    /**
     * 內嵌登入頁最近一次的網址（docs/38 B4）。只在取消時拿來分類成階段，不上報、不寫 log。
     * WebView 被銷毀前可能還會回呼一次，所以只收「現在還在內嵌登入」時的。
     */
    fun onWebStage(url: String?) {
        if (_uiState.value.account.path != AccountPath.EMBEDDED) return
        embeddedStage.record(url)
    }

    fun submitPasted() {
        val code = PsnAccount.extractCode(_uiState.value.account.pasted)
        if (code == null) {
            failAccount(
                R.string.hosts_account_error_no_code,
                WizardRules.NO_CODE_REASON,
                AccountPath.BROWSER,
                keepPath = true,
            )
            return
        }
        submitCode(code)
    }

    fun submitCode(code: String) {
        val path = _uiState.value.account.path ?: AccountPath.EMBEDDED
        runAccountLink(path) { linker.linkWithCode(code, path) }
    }

    fun submitOnlineId() {
        val onlineId = _uiState.value.account.onlineId.trim()
        if (onlineId.isBlank()) return
        runAccountLink(AccountPath.ONLINE_ID) { linker.linkWithOnlineId(onlineId) }
    }

    /**
     * 手動輸入的 Account ID（TV 帳號步 docs/11 D3；手機在「僅本地設定 → 進階」裡）。
     *
     * 自 docs/16 §1.2 起有自己的 [AccountPath.ACCOUNT_ID]，不再借用 Online ID 那一條：
     * 兩者的失敗原因與可用條件都不一樣，借用會讓埋點與「灰掉的原因」都對不上。
     */
    fun submitAccountId(accountId: String) {
        if (accountId.isBlank()) return
        runAccountLink(AccountPath.ACCOUNT_ID) { linker.linkWithAccountId(accountId) }
    }

    /**
     * 內嵌登入頁載不起來（docs/16 §2.3 第 7 條）。
     *
     * 留在原路徑：失敗區已經有「重試」與「改用瀏覽器登入」兩顆鈕。
     */
    fun onWebFailure(failure: WebFailure) {
        val path = _uiState.value.account.path ?: AccountPath.EMBEDDED
        analytics.loginResult(path.key, LoginResults.of(failure))
        analytics.wizardResult(WizardStep.ACCOUNT.indicator, false, "login_page")
        update { it.copy(account = it.account.copy(busy = false, webFailure = failure)) }
    }

    fun selectExistingAccount(accountId: String) {
        val summary = _uiState.value.account.accounts.firstOrNull { it.accountId == accountId }
        val expired = summary != null && WizardRules.isAccountExpired(summary)
        // 過期重登走原路徑（09 二-4、docs/16 §1.2）：使用者當初選過一次，第二次不該再問一遍。
        // v4 以前存的帳號沒有記錄路徑，退回瀏覽器——那是 M1 上架時的建議路徑。
        // Online ID 收掉時（27 A2）不能把人送回一條畫面上沒有、而且一定失敗的路
        val reloginPath = AccountPath.of(summary?.loginMethod)
            ?.takeIf { AccountPathAvailability.isOffered(it, _uiState.value.account.onlineIdLookupEnabled) }
            ?: AccountPath.BROWSER
        if (expired && reloginPath == AccountPath.EMBEDDED) embeddedStage.reset()
        update {
            it.copy(
                flow = it.flow.copy(accountId = accountId),
                account = it.account.copy(
                    selectedAccountId = accountId,
                    errorRes = null,
                    suggestFallback = false,
                    webFailure = null,
                    relogin = expired,
                    path = if (expired) reloginPath else it.account.path,
                    // 過期帳號要重新登入，先把上一輪的登入輸入清掉，再預填這個帳號自己的欄位
                    pasted = if (expired) "" else it.account.pasted,
                    onlineId = if (expired) summary?.onlineId.orEmpty() else it.account.onlineId,
                    accountIdInput = if (expired) accountId else it.account.accountIdInput,
                ),
            )
        }
        // 過期的帳號帶著走只會在配對或連線時才炸，而且錯誤碼看不出原因：先重登再前進
        // （實機回饋 二-4）。沒過期的就直接往下走，帳號步的用意是「有帳號就別再登入一次」（二-8）。
        if (!expired) goNext()
    }

    /**
     * 內嵌登入頁重新開一次（實機回饋 二-4）。
     *
     * 授權碼過期時 WebView 還停在舊的 redirect 頁上，沒有任何入口能重來；這裡把錯誤清掉並
     * 遞增 [AccountUiState.loginAttempt]，由畫面端用它當 key 重新 loadUrl 授權網址。
     */
    fun retryEmbeddedLogin() {
        // 重開會從授權網址重新載一次，上一輪停在哪一頁不算數
        embeddedStage.reset()
        update {
            it.copy(
                account = it.account.copy(
                    path = AccountPath.EMBEDDED,
                    busy = false,
                    errorRes = null,
                    suggestFallback = false,
                    webFailure = null,
                    relogin = false,
                    loginAttempt = it.account.loginAttempt + 1,
                ),
            )
        }
    }

    private fun runAccountLink(
        path: AccountPath,
        block: suspend () -> AccountLinkResult,
    ) {
        if (_uiState.value.account.busy) return
        update { it.copy(account = it.account.copy(busy = true, errorRes = null, suggestFallback = false)) }
        viewModelScope.launch {
            when (val result = block()) {
                is AccountLinkResult.Success -> {
                    analytics.loginResult(path.key, LoginResults.OK)
                    analytics.wizardResult(WizardStep.ACCOUNT.indicator, true, null)
                    update {
                        it.copy(
                            flow = it.flow.copy(accountId = result.accountId),
                            account = it.account.copy(
                                busy = false,
                                path = null,
                                pasted = "",
                                onlineId = "",
                                accountIdInput = "",
                                selectedAccountId = result.accountId,
                                relogin = false,
                                webFailure = null,
                            ),
                        )
                    }
                    goNext()
                }

                is AccountLinkResult.Failure -> {
                    analytics.loginResult(path.key, LoginResults.ofReason(result.reason, path))
                    failAccount(
                        result.messageRes,
                        result.reason,
                        path,
                        keepPath = WizardRules.keepAccountPath(path),
                    )
                }
            }
        }
    }

    private fun failAccount(
        @StringRes messageRes: Int,
        reason: String,
        path: AccountPath,
        keepPath: Boolean,
    ) {
        analytics.wizardResult(WizardStep.ACCOUNT.indicator, false, reason)
        update {
            it.copy(
                account = it.account.copy(
                    busy = false,
                    path = if (keepPath) it.account.path else null,
                    errorRes = messageRes,
                    suggestFallback = WizardRules.suggestFallback(reason, path),
                    // Online ID 查詢的服務沒回應（27 A2）：回到選擇器時直接把「登入 PSN」攤開，
                    // 下一步就在眼前，不必再自己去點那張大卡
                    pickerGroup = if (WizardRules.opensSignInAfterFailure(reason, path)) {
                        PickerGroup.SIGN_IN
                    } else {
                        it.account.pickerGroup
                    },
                ),
            )
        }
    }

    // ---- 步 2 選主機 ----------------------------------------------------

    /** 重新量一次網路狀態；進步驟時、以及從系統設定回來時都要呼叫。 */
    fun refreshNetwork() {
        val status = runCatching { NetworkStatus.current(context) }.getOrNull()
        update { it.copy(discovery = it.discovery.copy(network = status)) }
    }

    /** 兩條來源一起發車（16 §5.3）：任一方先回就先畫。 */
    private fun startConsoleSearch() {
        startDiscovery()
        loadPsnDevices()
    }

    /** 「重新掃描」：兩條來源都重來一次。 */
    fun rescanConsoles() {
        discoveryJob?.cancel()
        psnJob?.cancel()
        startConsoleSearch()
    }

    /**
     * 區網探索，收 [DISCOVERY_WINDOW_MS] 就停（16 §5.3）。
     *
     * 以前是無限期收著，畫面上的轉圈永遠不會停；現在給時限，停下來之後清單底部那顆
     * 「重新掃描」才是使用者唯一要記得的動作。
     */
    private fun startDiscovery() {
        refreshNetwork()
        if (discoveryJob?.isActive == true) return
        update { it.copy(discovery = it.discovery.copy(scanning = true, messageRes = null)) }
        discoveryJob = viewModelScope.launch {
            withTimeoutOrNull(DISCOVERY_WINDOW_MS) {
                discovery.hosts()
                    .catch {
                        update { state ->
                            state.copy(
                                discovery = state.discovery.copy(
                                    scanning = false,
                                    messageRes = R.string.hosts_discovery_failed,
                                ),
                            )
                        }
                    }
                    .collect { list ->
                        discoveredHosts = list
                        update { state -> state.copy(discovery = state.discovery.copy(hosts = list)) }
                        recomputeCandidates()
                        refreshConsoleState()
                    }
            }
            update { it.copy(discovery = it.discovery.copy(scanning = false)) }
        }
    }

    /**
     * 帳號下的 PSN 主機清單（16 §5.3）。
     *
     * 沒有 token 的帳號不算失敗，只是這一半沒有東西可畫——路徑 C（只有 Account ID）的
     * 使用者本來就只能走 PIN。要分開講的是 [PsnListError] 那兩種。
     */
    private fun loadPsnDevices() {
        if (psnJob?.isActive == true) return
        psnJob = viewModelScope.launch { fetchPsnDevices() }
    }

    private suspend fun fetchPsnDevices() {
        val accountId = _uiState.value.flow.accountId
        update { it.copy(discovery = it.discovery.copy(psnLoading = true, psnError = null)) }
        val result = runCatching { psnDevices.loadForRequest(accountId) }.getOrNull()
        val error = when (result) {
            is PsnDeviceRepository.Result.Loaded -> {
                psnConsoles = result.devices
                null
            }

            PsnDeviceRepository.Result.NeedsRelogin -> PsnListError.RELOGIN
            PsnDeviceRepository.Result.Unreachable -> PsnListError.UNREACHABLE
            // 沒有帳號或帳號沒有 token：這一半不該出現任何錯誤字
            PsnDeviceRepository.Result.NoAccount, null -> null
        }
        update { it.copy(discovery = it.discovery.copy(psnLoading = false, psnError = error)) }
        recomputeCandidates()
    }

    /** 三個來源合成一份清單，並把選中的那一台換成同一個 key 的最新版本。 */
    private fun recomputeCandidates() {
        val merged = HostCandidates.merge(discoveredHosts, psnConsoles, storedHosts)
        update { state ->
            val selected = state.flow.candidate
                ?.let { current -> merged.firstOrNull { it.key == current.key } ?: current }
            state.copy(
                flow = if (selected == null) state.flow else state.flow.copy(candidate = selected),
                discovery = state.discovery.copy(candidates = merged),
            )
        }
    }

    /**
     * 手機清單上一張主機卡的「配對碼」或「免配對碼」：選中並帶著方式進註冊步。
     *
     * 以前是掃到第一台已開機的主機就自動跳走、進註冊步再自動開始免 PIN；現在方式在清單上就選好，
     * 自動跳轉一併拿掉——它會把人從做選擇的這一頁帶走（實機回饋）。
     */
    fun pickCandidate(candidate: HostCandidate, method: RegisterMode) {
        val state = _uiState.value
        val choices = WizardRules.registerChoicesFor(candidate, state.selectedAccount, candidate.address)
        if (choices.psn && choices.pin) {
            analytics.registerMethod(
                method = if (method == RegisterMode.PSN) RegisterMethods.PSN else RegisterMethods.PIN,
                recommended = choices.recommended == method,
                source = registSource(),
            )
        }
        requestedMethod = method
        selectCandidate(candidate)
        goNext()
    }

    /** 清單上點的是哪一種方式；進註冊步時由 [decideRegisterMode] 取用一次。 */
    private var requestedMethod: RegisterMode? = null

    /** 手機的「使用這個位址」：位址與世代都齊了就直接進註冊步。TV 的找主機步仍用 [useManualAddress]。 */
    fun useManualAddressAndContinue() {
        useManualAddress()
        val flow = _uiState.value.flow
        if (!flow.address.isNullOrBlank() && flow.target != null) goNext()
    }

    /** 點清單上的一列。 */
    fun selectCandidate(candidate: HostCandidate) {
        update {
            it.copy(
                flow = it.flow.copy(candidate = candidate, address = candidate.address),
                discovery = it.discovery.copy(manualError = false, messageRes = null),
            )
        }
        refreshConsoleState()
    }

    /**
     * TV 的找主機步仍然直接給 [DiscoveredHost]（docs/11 D3，那一頁不畫候選清單）。
     * 包成一筆只有區網來源的候選，後面的流程與手機共用。
     */
    fun selectDiscoveredHost(host: DiscoveredHost) {
        val merged = _uiState.value.discovery.candidates
        val match = merged.firstOrNull { it.discovered?.address == host.address }
        selectCandidate(match ?: HostCandidates.merge(listOf(host), emptyList(), storedHosts).first())
    }

    fun onManualAddressChange(text: String) {
        update { it.copy(discovery = it.discovery.copy(manualAddress = text, manualError = false)) }
    }

    /** 展開／收起「手動輸入 IP」。 */
    fun toggleManualAddress() {
        update { it.copy(discovery = it.discovery.copy(manualExpanded = !it.discovery.manualExpanded)) }
    }

    /**
     * 手動輸入的 IP：格式合法就當成選中的主機。
     *
     * 這條分支沒有候選主機可以帶世代，所以世代（第四代還要加韌體區間）在同一個表單裡問，
     * 存在 [WizardFlowState.generation]／`firmware`（16 §5.1）。
     */
    fun useManualAddress() {
        val text = _uiState.value.discovery.manualAddress.trim()
        if (!WizardRules.isAddressValid(text)) {
            update { it.copy(discovery = it.discovery.copy(manualError = true)) }
            return
        }
        update { it.copy(flow = it.flow.copy(candidate = null, address = text)) }
    }

    fun wakeSelectedHost() {
        val hostId = _uiState.value.wakeHostId ?: return
        val address = _uiState.value.flow.address ?: return
        update { it.copy(discovery = it.discovery.copy(waking = true, messageRes = null)) }
        viewModelScope.launch {
            val stored = hosts.loadOrNull(hostId)
            val result = if (stored == null) {
                Result.failure(IllegalStateException("no key"))
            } else {
                HostWakeup.wake(address, stored.registKey, stored.isPs5)
            }
            update {
                it.copy(
                    discovery = it.discovery.copy(
                        waking = false,
                        messageRes = if (result.isSuccess) {
                            R.string.hosts_wake_sent
                        } else {
                            R.string.hosts_wake_failed
                        },
                    ),
                )
            }
        }
    }

    // ---- 步 3 註冊（免 PIN 或 PIN） --------------------------------------

    /**
     * 進註冊步：能免 PIN 就先讓使用者在兩種方式之間選，否則直接落到 PIN 表單（16 §5.4）。
     *
     * 以前免 PIN 是進來就自動開始，省一次點擊；但它實測要等半分鐘以上，主機已經開著的人
     * 用配對碼幾秒就好，替使用者選了反而更慢（實機回饋）。
     */
    private fun enterRegisterStep() {
        val state = _uiState.value
        val candidate = state.flow.candidate
        // 重新配對是直接跳進這一步的，PSN 清單還沒拉過：這台主機明明綁著 uid 卻只剩 PIN 可走，
        // 對使用者來說就是「同一台主機，昨天免 PIN、今天要抄碼」。先補一次清單再決定。
        val needsLookup = candidate != null &&
            candidate.psn == null &&
            candidate.stored?.psnDeviceUid != null &&
            state.selectedAccount?.remoteReady == true
        // 使用者在帳號清單回來之前就自己點了主機（或手動按了下一步）：先等清單，
        // 否則這台主機身上還沒有 PSN 資訊，會被誤判成只能 PIN
        val pending = psnJob?.takeIf { it.isActive && candidate?.psn == null }
        if (!needsLookup && pending == null) {
            decideRegisterMode()
            return
        }
        update { it.copy(register = RegisterUiState(checking = true)) }
        // 這一趟是「拉清單」而不是「註冊」，所以掛在 psnJob 上，和免 PIN 的 registerJob 分開
        psnJob = viewModelScope.launch {
            if (needsLookup) {
                pending?.cancel()
                fetchPsnDevices()
            } else {
                pending?.join()
            }
            decideRegisterMode()
        }
    }

    private fun decideRegisterMode() {
        val state = _uiState.value
        // 補拉清單的那一趟回來時，使用者可能已經退回選主機步了
        if (state.flow.step != WizardStep.REGISTER) return
        val choices = state.registerChoices
        val reason = WizardRules.pinReasonFor(
            state.flow.candidate,
            state.selectedAccount,
            state.discovery.psnError,
        )
        if (reason != null) analytics.psnRegist(RegistResults.skipped(reason), registSource())
        val requested = requestedMethod
        requestedMethod = null
        when {
            // 清單上點的方式到這裡還走得通就照辦；走不通（補拉清單之後情況變了）才退回下面的判斷
            requested == RegisterMode.PSN && choices.psn -> startPsnRegister()

            requested == RegisterMode.PIN && choices.pin -> update {
                it.copy(
                    flow = it.flow.copy(registerMode = RegisterMode.PIN),
                    register = RegisterUiState(pinReason = reason),
                )
            }

            // 重新配對直接跳進來、沒有在清單上選過：免 PIN 能走就兩條並排讓使用者選
            else -> update {
                it.copy(
                    flow = it.flow.copy(registerMode = if (choices.psn) RegisterMode.PSN else RegisterMode.PIN),
                    register = RegisterUiState(picking = choices.needsPicker, pinReason = reason),
                )
            }
        }
    }

    /** 方式選擇上點「配對碼」：換成 PIN 表單。 */
    fun choosePinMethod() {
        val state = _uiState.value
        val choices = state.registerChoices
        if (!choices.pin || state.register.running) return
        analytics.registerMethod(
            RegisterMethods.PIN,
            recommended = choices.recommended == RegisterMode.PIN,
            source = registSource(),
        )
        update {
            it.copy(
                flow = it.flow.copy(registerMode = RegisterMode.PIN),
                register = RegisterUiState(fromPicker = true),
                pairing = PairingUiState(),
            )
        }
    }

    /** 方式選擇上點「免配對碼」：開始（或重試）免 PIN 註冊。 */
    fun choosePsnMethod() {
        val choices = _uiState.value.registerChoices
        if (!choices.psn) return
        analytics.registerMethod(
            RegisterMethods.PSN,
            recommended = choices.recommended == RegisterMode.PSN,
            source = registSource(),
        )
        startPsnRegister()
    }

    /**
     * PIN 表單上的「換一種方式」與返回：回到方式選擇。
     *
     * 倒數與填到一半的碼一起清掉：主機端那組碼回來再用也多半過期了，留著只會讓人以為還有效。
     */
    fun backToRegisterMethods() {
        val state = _uiState.value
        if (state.pairing.running || !state.registerChoices.needsPicker) return
        countdownJob?.cancel()
        update {
            it.copy(
                flow = it.flow.copy(
                    registerMode = RegisterMode.PSN,
                    countdownStarted = false,
                    secondsLeft = 0,
                    pin = "",
                ),
                pairing = PairingUiState(),
                register = RegisterUiState(picking = true),
            )
        }
    }

    /** 免 PIN 註冊；失敗或取消都留在同一頁、回到方式選擇。 */
    private fun startPsnRegister() {
        if (registerJob?.isActive == true) return
        val state = _uiState.value
        val candidate = state.flow.candidate ?: return
        val device = candidate.psn ?: return
        val accountId = state.flow.accountId ?: return
        val source = registSource()
        update {
            it.copy(
                flow = it.flow.copy(registerMode = RegisterMode.PSN),
                register = RegisterUiState(running = true, step = RemotePhaseStep.PREPARING),
            )
        }
        val run = ++registerRun
        registerJob = viewModelScope.launch {
            // 等待頁的即時日誌（docs/16 §9）：每一輪一個新的 recorder，跑的時候即時刷進 register.log，
            // 結束（含失敗、取消）後留著最後一份讓使用者還能展開看；新的一輪開始時才清掉。
            val recorder = ConnectLogRecorder().also { it.start() }
            val logJob = launch {
                recorder.snapshot.collect { snapshot -> publishRegisterLog(run, snapshot) }
            }
            try {
                runPsnRegister(accountId, device, candidate, source, recorder)
            } finally {
                withContext(NonCancellable) {
                    recorder.stop()
                    logJob.cancel()
                    publishRegisterLog(run, recorder.snapshot.value)
                }
            }
        }
    }

    /** 只寫這一輪的日誌；已經有新的一輪開始就不動。 */
    private fun publishRegisterLog(run: Int, snapshot: ConnectLogSnapshot) {
        if (run != registerRun) return
        update { it.copy(register = it.register.copy(log = snapshot)) }
    }

    private suspend fun runPsnRegister(
        accountId: String,
        device: PsnConsoleDevice,
        candidate: HostCandidate,
        source: String,
        recorder: ConnectLogRecorder,
    ) {
        val result = registClient.register(accountId, device, log = recorder) { step, _ ->
            update { it.copy(register = it.register.copy(step = step)) }
        }
        when (result) {
            is PsnRegistResult.Registered -> {
                analytics.psnRegist(RegistResults.OK, source)
                saveRegistered(result, candidate, device)
            }

            is PsnRegistResult.Failed -> {
                analytics.psnRegist(RegistResults.of(result.reason), source)
                analytics.wizardResult(
                    WizardStep.REGISTER.indicator,
                    false,
                    RegistResults.of(result.reason),
                )
                update {
                    it.copy(
                        // 日誌留著：失敗之後使用者還要能展開看卡在哪一步
                        register = RegisterUiState(picking = true, failure = result.reason, log = it.register.log),
                    )
                }
            }

            PsnRegistResult.Cancelled -> markPsnRegisterCancelled(source)
        }
    }

    /**
     * 使用者取消進行中的免 PIN 註冊（16 §5.4）。
     *
     * 狀態要在這裡就寫好：協程被取消之後 [startPsnRegister] 裡的 `when` 不會再跑到，
     * 光靠那邊的分支畫面會永遠停在轉圈。收尾（holepunch 的 fini）在 `PsnRegistClient`
     * 自己的 NonCancellable finally 裡，這裡不必等它。
     */
    fun cancelPsnRegister() {
        if (!_uiState.value.register.running) return
        markPsnRegisterCancelled(registSource())
        registerJob?.cancel()
        registerJob = null
    }

    private fun markPsnRegisterCancelled(source: String) {
        analytics.psnRegist(RegistResults.CANCELLED, source)
        update { it.copy(register = RegisterUiState(picking = true, cancelled = true, log = it.register.log)) }
    }

    /** 免 PIN 成功：與 PIN 配對走同一條落地路徑，外加把 PSN 識別碼綁上去（16 §4.2）。 */
    private suspend fun saveRegistered(
        result: PsnRegistResult.Registered,
        candidate: HostCandidate,
        device: PsnConsoleDevice,
    ) {
        // 註冊回來的 MAC 要等於探索的 host-id，才能把區網這台的位址與資訊一起存進去；
        // 對不上表示暱稱對應猜錯了（HostCandidates 同名規則），這時只存註冊到的那台，不混進區網資料
        val discovered = candidate.discovered?.takeIf { lan ->
            lan.hostId?.equals(result.host.serverMac.toHexString(), ignoreCase = true) == true
        }
        val stored = result.host.toStoredHost(
            address = result.addressHint ?: discovered?.address ?: candidate.stored?.lastAddress,
            discovered = discovered,
            accountId = _uiState.value.flow.accountId,
        )
        hosts.save(stored)
        // 綁定要用註冊回來的 hostId：探索看得到這台時是 host-id，看不到時是 regist 回來的 MAC，
        // 兩種都是同一台，所以免 PIN 註冊完就等於順手把 07 §3.5 的主機對應也做掉了
        hosts.linkPsnDevice(
            hostId = stored.hostId,
            uid = device.uid,
            remotePlayEnabled = device.remotePlayEnabled,
        )
        onboarding.setLastHostId(stored.hostId)
        analytics.wizardResult(WizardStep.REGISTER.indicator, true, null)
        update {
            it.copy(
                flow = it.flow.copy(paired = true, registerMode = RegisterMode.PSN),
                register = it.register.copy(running = false, step = RemotePhaseStep.READY),
                savedHostId = stored.hostId,
            )
        }
        goNext()
    }

    private fun registSource(): String =
        if (_uiState.value.flow.repairHostId != null) RegistSources.REPAIR else RegistSources.WIZARD

    // ---- 步 3 的 PIN 分支 -----------------------------------------------

    fun onPinChange(text: String) {
        update {
            it.copy(
                flow = it.flow.copy(pin = WizardRules.digits(text, WizardRules.PIN_LENGTH)),
                pairing = it.pairing.copy(errorRes = null),
            )
        }
    }

    fun onConsolePinChange(text: String) {
        update {
            it.copy(
                flow = it.flow.copy(
                    consolePin = WizardRules.digits(text, WizardRules.CONSOLE_PIN_LENGTH),
                ),
            )
        }
    }

    /**
     * 中止進行中的配對（返回鍵用）。
     *
     * 主機端的 PIN 還會有效到自己逾時，所以倒數一起收掉，回來要重新取一次 PIN 比較不會誤會。
     */
    fun cancelPairing() {
        if (!_uiState.value.pairing.running) return
        pairJob?.cancel()
        pairJob = null
        countdownJob?.cancel()
        analytics.pairResult(false, "cancelled")
        update {
            it.copy(
                flow = it.flow.copy(countdownStarted = false, secondsLeft = 0),
                pairing = PairingUiState(running = false),
            )
        }
    }

    fun startPairing() {
        val flow = _uiState.value.flow
        if (_uiState.value.pairing.running || !flow.canStartPairing) return
        val address = flow.address ?: return
        val target = flow.target ?: return
        val accountId = flow.accountId?.let(AccountId::decodeOrNull)
        if (accountId == null) {
            update { it.copy(pairing = it.pairing.copy(errorRes = R.string.hosts_pair_error_account)) }
            return
        }
        update {
            it.copy(
                flow = it.flow.startCountdown().copy(registerMode = RegisterMode.PIN),
                pairing = PairingUiState(running = true),
            )
        }
        startCountdown()
        pairJob = viewModelScope.launch {
            val result = runCatching {
                pairingClient.pair(
                    target = target,
                    host = address,
                    credential = PsnCredential.AccountId(accountId),
                    pin = flow.pin.toInt(),
                    consolePin = flow.consolePin.toIntOrNull() ?: 0,
                )
            }
            result.onSuccess { registered ->
                val stored = registered.toStoredHost(
                    address = address,
                    discovered = flow.candidate?.discovered,
                    accountId = flow.accountId,
                )
                hosts.save(stored)
                onboarding.setLastHostId(stored.hostId)
                countdownJob?.cancel()
                analytics.pairResult(true, null)
                analytics.wizardResult(WizardStep.REGISTER.indicator, true, null)
                update {
                    it.copy(
                        flow = it.flow.copy(paired = true, countdownStarted = false),
                        pairing = PairingUiState(running = false),
                        savedHostId = stored.hostId,
                    )
                }
                goNext()
            }.onFailure {
                analytics.pairResult(false, "regist_failed")
                analytics.wizardResult(WizardStep.REGISTER.indicator, false, "regist_failed")
                update {
                    it.copy(
                        pairing = PairingUiState(
                            running = false,
                            errorRes = R.string.hosts_pair_error_failed,
                        ),
                    )
                }
            }
        }
    }

    fun retryPairing() {
        pairJob?.cancel()
        countdownJob?.cancel()
        update {
            it.copy(
                flow = it.flow.copy(countdownStarted = false, secondsLeft = 0, pin = ""),
                pairing = PairingUiState(),
            )
        }
    }

    private fun startCountdown() {
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            while (_uiState.value.flow.secondsLeft > 0) {
                delay(SECOND_MS)
                update { it.copy(flow = it.flow.tick()) }
            }
        }
    }

    // ---- 步 4 精簡體檢 --------------------------------------------------

    private fun runCheck() {
        update {
            it.copy(
                check = it.check.copy(network = NetworkStatus.current(context)),
                // 體檢步也會顯示這條提示（喚醒鈕，19 C2）：選主機步留下的舊訊息不能帶過來
                discovery = it.discovery.copy(messageRes = null),
            )
        }
        refreshConsoleState()
    }

    fun toggleCheckRow(index: Int) {
        update {
            it.copy(check = it.check.copy(expandedRow = if (it.check.expandedRow == index) -1 else index))
        }
    }

    private fun refreshConsoleState() {
        val address = _uiState.value.flow.address ?: return
        val state = _uiState.value.discovery.hosts.firstOrNull { it.address == address }?.state
        update { it.copy(check = it.check.copy(consoleState = state)) }
    }

    /**
     * 完成精靈。
     *
     * [destination] 決定離開後去哪裡：配對成功的使用者下一步通常是直接開控制器或看串流，
     * 不該只能回到首頁再自己找一次（實機回饋 二-10）。
     */
    fun finish(destination: WizardFinish = WizardFinish.HOME) {
        viewModelScope.launch {
            onboarding.setCompleted(true)
            analytics.wizardResult(WizardStep.CHECK.indicator, true, null)
            update { it.copy(finished = true, finishDestination = destination) }
        }
    }

    // ---- 重新配對 -------------------------------------------------------

    /**
     * 從主機管理進來重新配對：直接以那台主機為候選進註冊步（16 §5.1）。
     *
     * 不經過選主機清單——使用者已經在主機詳情頁上指名了是哪一台，再讓他從清單裡挑一次
     * 只會多一個挑錯的機會。沒有上次位址、也沒有 PSN 綁定時才退回清單找它。
     */
    private suspend fun restoreForRepair(hostId: String, step: WizardStep) {
        val summary = hosts.observeHost(hostId).first()
        if (summary == null) {
            enterStep(WizardStep.WELCOME)
            return
        }
        val target = ConsoleTarget.fromNative(summary.target)
        val candidate = HostCandidate(
            key = summary.hostId,
            name = summary.nickname,
            isPs5 = summary.isPs5,
            discovered = null,
            // PSN 那一半等這一步的清單拉回來才補得上（uid 有了也還要 device 物件才能註冊）
            psn = null,
            stored = summary,
        )
        update {
            it.copy(
                flow = it.flow.copy(
                    candidate = candidate,
                    generation = if (target.isPs5) ConsoleGeneration.GEN5 else ConsoleGeneration.GEN4,
                    firmware = firmwareOf(target),
                    accountId = summary.accountId,
                    address = summary.lastAddress,
                    repairHostId = hostId,
                ),
                account = it.account.copy(selectedAccountId = summary.accountId),
            )
        }
        // 位址與 PSN 綁定都沒有的話，這一台現在什麼都註冊不了，回清單重新找
        val canRegister = !summary.lastAddress.isNullOrBlank() || summary.psnDeviceUid != null
        enterStep(if (canRegister) step else WizardStep.CONSOLES)
    }

    private fun firmwareOf(target: ConsoleTarget): ConsoleFirmware? = when {
        target.isPs5 -> null
        target == ConsoleTarget.PS4_10 -> ConsoleFirmware.MODERN
        target == ConsoleTarget.PS4_9 -> ConsoleFirmware.LEGACY
        else -> ConsoleFirmware.ANCIENT
    }

    private inline fun update(block: (WizardUiState) -> WizardUiState) {
        _uiState.value = block(_uiState.value)
    }

    private companion object {
        const val SECOND_MS = 1_000L

        /** 區網探索一輪收多久（16 §5.3）。 */
        const val DISCOVERY_WINDOW_MS = 5_000L
    }
}

private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
