package com.dylan.remotepad.feature.stream.remote

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.RemoteAccountChoice
import com.dylan.remotepad.core.data.repo.RemoteAccountPicker
import com.dylan.remotepad.core.net.host.HostNetworkProfileStore
import com.dylan.remotepad.core.session.ConnectLogKind
import com.dylan.remotepad.core.session.ConnectLogRecorder
import com.dylan.remotepad.core.session.ConnectLogSnapshot
import com.dylan.remotepad.core.session.ConsoleNetworkObservation
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.HolepunchOpenResult
import com.dylan.remotepad.core.session.HolepunchOpener
import com.dylan.remotepad.core.session.HolepunchSession
import com.dylan.remotepad.core.session.HolepunchSessionHolder
import com.dylan.remotepad.core.session.HolepunchStage
import com.dylan.remotepad.core.session.PendingHolepunch
import com.dylan.remotepad.core.session.RemoteDiagnostics
import com.dylan.remotepad.core.session.RemoteFailure
import com.dylan.remotepad.core.session.RemotePlaySwitchCheck
import com.dylan.remotepad.core.session.RemotePhaseStep
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.feature.stream.StreamRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface RemotePhase {
    data class Working(val step: RemotePhaseStep, val attempt: Int = 1) : RemotePhase
    data class Failed(val failure: RemoteFailure) : RemotePhase
    data object Ready : RemotePhase
}

data class RemoteConnectUiState(
    val phase: RemotePhase = RemotePhase.Working(RemotePhaseStep.PREPARING),
    /** 這一輪連線的即時日誌；還沒開始時為 null。 */
    val log: ConnectLogSnapshot? = null,
) {
    val working: RemotePhase.Working? get() = phase as? RemotePhase.Working
    val failure: RemoteFailure? get() = (phase as? RemotePhase.Failed)?.failure
}

/**
 * 遠端連線的編排（07 §3.2、§9.1、§9.3）。
 *
 * 打洞的完整序列（刷 token、NAT 探測、兩次嘗試、失敗歸因）在 core-session 的 [HolepunchOpener]，
 * 這裡只剩三件事：**挑哪一台主機與哪一個帳號、把進度翻成畫面、把打通的會話交接出去**。
 * 序列會住在 core-session 是因為 16 §4 的免 PIN 註冊要跑一模一樣的一段，而 04 §2.2 規則 1
 * 不允許 feature-hosts 依賴 feature-stream。
 *
 * 打通之後把會話連同 PSN Account ID 包成 [PendingHolepunch] 放進 [HolepunchSessionHolder]，
 * 由串流頁取走並 detach 給 `RemoteSession`——這是 07 §7.3 那條所有權約定的落地方式：
 * 指標只有一個交接點。Account ID 要一起帶過去，因為遠端路徑的 regist 是由 lib 自己對主機做的，
 * 它吃的是 `connect_info.psn_account_id` 而不是本地 regist key（10 §1.1）。
 *
 * 生命週期見 [RemoteConnectScope]：連線 job 與收尾都跑在 app 級 scope 上，不在 `viewModelScope`。
 *
 * 付費牆不在這裡：Pro 的唯一來源是 app 模組的 `ProAccess`（04 §2.2 規則 4），
 * 遠端入口在那裡就會被擋掉，走到這個 ViewModel 代表已經有權限。
 */
@HiltViewModel
class RemoteConnectViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val hosts: HostRepository,
    private val accounts: AccountRepository,
    private val holder: HolepunchSessionHolder,
    private val opener: HolepunchOpener,
    private val analytics: AppAnalytics,
    private val remoteScope: RemoteConnectScope,
    private val remoteConfig: AppRemoteConfig,
    private val hostProfiles: HostNetworkProfileStore,
) : ViewModel() {

    /** 導航用；UI 打通之後要帶著它去串流頁。 */
    val hostId: String = savedState[StreamRoutes.ARG_HOST] ?: ""

    private val _uiState = MutableStateFlow(RemoteConnectUiState())
    val uiState: StateFlow<RemoteConnectUiState> = _uiState.asStateFlow()

    // 這三個欄位會被兩邊碰到：連線 job（RemoteConnectScope 的 Default 執行緒）與取消／onCleared
    // （主執行緒）。所以要 volatile，否則取消時可能讀到還沒可見的 session 而漏收尾。
    @Volatile
    private var job: Job? = null

    @Volatile
    private var session: HolepunchSession? = null

    /** 已經放進 holder 的那一個不能由這裡關掉（所有權在串流頁）。 */
    @Volatile
    private var handedOff = false

    /** 收尾只能有一條在跑：cancel() 與 onCleared() 會在按返回時幾乎同時被呼叫。 */
    @Volatile
    private var cancelling = false

    /**
     * 第幾輪連線。日誌的最終快照在上一輪的收尾（NonCancellable）裡寫，按重試時舊的收尾
     * 可能晚於新一輪開始才跑到；拿輪次比對才不會把舊日誌蓋回新一輪上。
     */
    @Volatile
    private var connectRun = 0

    init {
        // 行動數據首次彈窗已拿掉（19 A1）：降 720p 預設開，使用者到設定頁改，進頁直接開工
        start()
    }

    override fun onCleared() {
        // 沒交出去的要收掉，否則 PSN 那邊的會話要等到逾時才消失，使用者下次連線會撞到殘留
        if (handedOff) return
        if (job?.isActive == true) {
            // 還在連線中就被清掉（例如系統返回鍵直接 pop）：走跟 cancel() 一樣的
            // 「cancel → join → close」，只是不記埋點（這不是使用者主動取消的按鈕行為）
            teardownAsync(logCancel = false, publishFailure = false)
            return
        }
        // job 已經結束但會話還在（例如打通後還沒交接就被清掉）：只要 fini，不必等 join
        val current = session
        session = null
        if (current != null) {
            remoteScope.scope.launch { runCatching { current.close() } }
        }
    }

    fun start() {
        if (job?.isActive == true) return
        // 上一次的收尾還沒跑完就重按重試，會讓新舊兩個會話交錯（舊的 fini 收掉新的狀態）
        if (cancelling) return
        // 上一次若已經交接出去，那個會話的所有權在串流頁：這裡只放掉引用，絕不能把它關掉
        if (handedOff) {
            session = null
            handedOff = false
        }
        val runId = ++connectRun
        job = remoteScope.scope.launch { runLogged(runId, "start") }
    }

    /**
     * 包一層等待頁的即時日誌（docs/16 §9）：每一輪一個新的 recorder，跑的時候即時刷進 `uiState.log`，
     * 結束之後（成功、失敗、取消都一樣）留著最後一份，下一輪開始才換掉。
     *
     * recorder 的 stop 放在 NonCancellable 的 finally：取消路徑是 [teardownAsync] 的
     * `cancelAndJoin()`，不停掉的話原生 log 的監聽者會一直掛著。
     */
    private suspend fun runLogged(runId: Int, source: String) {
        val recorder = ConnectLogRecorder().also { it.start() }
        publishLog(runId, recorder.snapshot.value)
        coroutineScope {
            val logJob = launch {
                recorder.snapshot.collect { snapshot -> publishLog(runId, snapshot) }
            }
            try {
                this@RemoteConnectViewModel.run(source, recorder)
            } finally {
                withContext(NonCancellable) {
                    recorder.stop()
                    logJob.cancel()
                    publishLog(runId, recorder.snapshot.value)
                }
            }
        }
    }

    private fun publishLog(runId: Int, snapshot: ConnectLogSnapshot) {
        if (runId != connectRun) return
        _uiState.update { it.copy(log = snapshot) }
    }

    /**
     * 使用者按取消：中斷正在進行的阻塞呼叫並收掉會話。
     *
     * 只在「連線中」時動作：失敗畫面或已經 Ready 的畫面按返回時直接 no-op，否則會多送一筆
     * `cancel` 埋點、並且把真正的失敗原因蓋成 `CANCELLED`（10 §1.2 最後一條、§2 P1-12）。
     * 也因為這條 no-op，畫面上「取消」按鈕與 BackHandler 同時觸發是無害的。
     */
    fun cancel() {
        if (_uiState.value.phase !is RemotePhase.Working) return
        teardownAsync(logCancel = true, publishFailure = true)
    }

    /**
     * 收尾：在 app 級 scope 上跑，VM 被清掉也會跑完（10 §1.2）。
     *
     * 順序不能換：
     * 1. `session.cancel(stopThread = true)` 只是設旗標打斷阻塞呼叫，不代表呼叫已經返回；
     * 2. `job.cancelAndJoin()` 才是「等原生呼叫真的返回」；
     * 3. 最後才 `close()` 做 fini（HTTP DELETE + 最多 3 秒等待 + join 執行緒）。
     *
     * 把 3 提到 2 前面就是 fini 與進行中的 `punch_hole` 併發 → use-after-free。
     * 這裡拿得到 `session` 是因為 [HolepunchOpener.open] 用 `onSession` 把活著的會話交出來——
     * 協程取消本身打不斷原生阻塞呼叫，所以這個引用是唯一能中止它的入口。
     */
    private fun teardownAsync(logCancel: Boolean, publishFailure: Boolean) {
        if (cancelling) return
        cancelling = true
        remoteScope.scope.launch {
            try {
                if (logCancel) analytics.log(AnalyticsEvents.REMOTE_CONNECT, "cancel")
                val running = job
                // 先打斷此刻正在跑的那一個（旗標 + signal，呼叫不會馬上返回）
                session?.cancel(stopThread = true)
                running?.cancelAndJoin()
                // join 之後才再讀一次：取消訊號可能剛好落在「open 已經回來、connect 還沒進去」
                // 的縫隙，那個新開的會話沒人關就會變成 PSN 殘留會話。此時 job 已結束，
                // 不會有原生呼叫在飛，close() 的 fini 才是安全的。
                val remaining = session
                session = null
                if (!handedOff) remaining?.close()
                if (publishFailure) {
                    _uiState.update { it.copy(phase = RemotePhase.Failed(RemoteFailure.CANCELLED)) }
                }
            } finally {
                cancelling = false
            }
        }
    }

    private suspend fun run(source: String, log: ConnectLogRecorder) {
        // 埋點先記：它是漏斗的入口，關掉遠端功能的那幾天也要能算出「有多少人想連」。
        // 記一筆事件不是網路動作，下面那道開關擋的是真的會打出去的請求。
        analytics.log(AnalyticsEvents.REMOTE_CONNECT, source)

        // 遠端總開關（07 §13、10 §2 P1-11）：Sony 改了 PSN 那一端時，後台關掉它就能
        // 讓所有版本立刻停止嘗試。放在最前面，一個 PSN 請求都不要發出去。
        // （[HolepunchOpener] 內部也擋一次，那是給其他呼叫端的保險；這裡擋在讀 Room 之前，
        //  失敗畫面才不會先閃一下「還沒配對」之類的錯誤說法。）
        if (!remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true)) {
            fail(RemoteFailure.DISABLED, log = log)
            return
        }

        _uiState.update { it.copy(phase = RemotePhase.Working(RemotePhaseStep.PREPARING)) }

        val host = hosts.loadOrNull(hostId)
        if (host == null || host.registKey.isEmpty()) {
            fail(RemoteFailure.NEEDS_PAIRING, log = log)
            return
        }

        // 帳號挑選（10 §1.4 契約）。規則本身在 core-data 的 [RemoteAccountPicker]：這一頁與
        // 主機對應頁要挑出同一個帳號，否則使用者會在一頁被說「請重新登入」、在另一頁卻能用。
        val summaries = accounts.observeAccounts().first()
        val chosenAccountId = when (val choice = RemoteAccountPicker.pick(host.accountId, summaries)) {
            is RemoteAccountChoice.Picked -> choice.accountId
            // 有帳號帶 token 卻不能遠端 → token 缺 duid 或過期，請重新登入
            RemoteAccountChoice.NeedsRelogin -> {
                fail(RemoteFailure.NEEDS_RELOGIN, log = log)
                return
            }
            // 只有路徑 C（Online ID）帳號或根本沒帳號 → 請先加帳號
            RemoteAccountChoice.NoAccount -> {
                fail(RemoteFailure.NEEDS_ACCOUNT, log = log)
                return
            }
        }

        val consoleUid = host.psnDeviceUid
        if (consoleUid == null) {
            fail(RemoteFailure.NEEDS_MATCH, log = log)
            return
        }
        if (host.remotePlayEnabled == false) {
            fail(RemoteFailure.HOST_REMOTE_OFF, log = log)
            return
        }

        val consoleType = if (host.isPs5) HolepunchConsoleType.PS5 else HolepunchConsoleType.PS4
        val opened = opener.open(
            accountId = chosenAccountId,
            consoleUid = consoleUid,
            consoleType = consoleType,
            onStep = { step, attempt ->
                _uiState.update { it.copy(phase = RemotePhase.Working(step, attempt)) }
            },
            onSession = { session = it },
            log = log,
            checkRemotePlaySwitch = true,
        )

        when (opened) {
            // 取消的狀態由 teardownAsync() 寫，這裡不能再蓋一次（10 §1.2）
            HolepunchOpenResult.Cancelled -> return

            is HolepunchOpenResult.Failed -> {
                recordConsole(opened.console)
                fail(opened.failure, opened.stage, log)
            }

            is HolepunchOpenResult.Ready -> {
                recordConsole(opened.console)
                handedOff = true
                // 會話、Account ID 與路由 lease 一起交接：遠端路徑的 ConnectInfo 前兩者都要（10 §1.1），
                // lease 要撐到串流結束（takion 串流期間還會開新的 UDP socket），由串流頁放
                holder.put(PendingHolepunch(opened.session, opened.psnAccountId, opened.bypassLease))
                _uiState.update { it.copy(phase = RemotePhase.Ready) }
                analytics.log(AnalyticsEvents.REMOTE_CONNECT, "success")
            }
        }
    }

    /**
     * 打洞期間看到的主機端網路寫進這台主機的網路檔案，連線醫生的「主機那邊的網路」一項讀它。
     * 只是診斷快取：寫在 app 級 scope 的 IO 上，失敗吞掉，不影響連線結果。
     */
    private fun recordConsole(observation: ConsoleNetworkObservation?) {
        if (observation == null || hostId.isBlank()) return
        remoteScope.scope.launch(Dispatchers.IO) {
            runCatching { hostProfiles.recordConsole(hostId, observation) }
        }
    }

    /**
     * 發布失敗並記一筆埋點。
     *
     * [stage] 有值時會接在事件後面（`fail:punch_failed:punching_control`）：歸因已經細分到六檔，
     * 但後台還是要看得到「同一種歸因是在哪一步發生的」，才知道細分規則本身有沒有偏（10 §2 P1-6）。
     */
    private fun fail(failure: RemoteFailure, stage: HolepunchStage? = null, log: ConnectLogRecorder? = null) {
        // 前置檢查（還沒配對、沒帳號⋯）也記一行，等待頁的日誌才不會停在半空中；
        // 打洞那一段的失敗 [HolepunchOpener] 已經記過，連續同種會被合併
        log?.add(ConnectLogKind.FAILED)
        _uiState.update { it.copy(phase = RemotePhase.Failed(failure)) }
        val suffix = stage?.let { ":${it.name.lowercase()}" }.orEmpty()
        analytics.log(AnalyticsEvents.REMOTE_CONNECT, "fail:${failure.name.lowercase()}$suffix")
    }

    /** 失敗原因對應的白話文與建議（07 §10 的對照表）。 */
    @StringRes
    fun messageOf(failure: RemoteFailure): Int = when (failure) {
        RemoteFailure.NEEDS_ACCOUNT -> R.string.stream_remote_fail_no_account
        RemoteFailure.NEEDS_RELOGIN -> R.string.stream_remote_fail_needs_relogin
        RemoteFailure.NEEDS_MATCH -> R.string.stream_remote_fail_needs_match
        RemoteFailure.NEEDS_PAIRING -> R.string.stream_remote_fail_needs_pairing
        RemoteFailure.HOST_REMOTE_OFF -> R.string.stream_remote_fail_host_remote_off
        RemoteFailure.PSN_UNREACHABLE -> R.string.stream_remote_fail_psn
        RemoteFailure.HOST_OFFLINE -> R.string.stream_remote_fail_host_offline
        RemoteFailure.NAT_SYMMETRIC -> R.string.stream_remote_fail_nat_symmetric
        RemoteFailure.CGNAT -> R.string.stream_remote_fail_cgnat
        RemoteFailure.PUNCH_FAILED -> R.string.stream_remote_fail_punch
        RemoteFailure.SIGNALING_TIMEOUT -> R.string.stream_remote_fail_signaling_timeout
        RemoteFailure.HOST_NETWORK_STRICT -> R.string.stream_remote_fail_host_network_strict
        RemoteFailure.VPN_BLOCKING -> R.string.stream_remote_fail_vpn_blocking
        RemoteFailure.DISABLED -> R.string.stream_remote_fail_disabled
        RemoteFailure.CANCELLED -> R.string.stream_remote_fail_cancelled
        RemoteFailure.UNKNOWN -> R.string.stream_remote_fail_unknown
    }

    /**
     * 哪幾種失敗要在說明下面補一句「也看一下主機上的遠端遊玩開關」。
     *
     * 與 [HolepunchOpener] 回頭查 PSN 的是同一組（[RemotePlaySwitchCheck.worthChecking]）：
     * 查到關著會直接改判 [RemoteFailure.HOST_REMOTE_OFF]，走到這裡代表查不到結論或清單說開著，
     * 但清單可能慢一步，提醒一句的成本很低。
     */
    fun remindsRemotePlaySwitch(failure: RemoteFailure): Boolean = RemotePlaySwitchCheck.worthChecking(failure)

    /**
     * 哪幾種失敗建議直接跳連線醫生。
     *
     * 判準是「醫生能不能講出比這一頁更多的東西」：網路那一側的幾種可以（它會逐項量
     * UPnP、NAT 類型、公網 IPv4、主機那邊有沒有多層 NAT、VPN 與代理）；要使用者去登入、去對應主機、
     * 去主機上開遠端遊玩、或功能被遠端關掉的那幾種不行——跑一次醫生只會浪費二十秒再說一次同樣的話。
     */
    fun suggestsDoctor(failure: RemoteFailure): Boolean = when (failure) {
        RemoteFailure.HOST_OFFLINE,
        RemoteFailure.NAT_SYMMETRIC,
        RemoteFailure.CGNAT,
        RemoteFailure.PUNCH_FAILED,
        RemoteFailure.PSN_UNREACHABLE,
        RemoteFailure.SIGNALING_TIMEOUT,
        RemoteFailure.HOST_NETWORK_STRICT,
        RemoteFailure.VPN_BLOCKING,
        RemoteFailure.UNKNOWN,
        -> true

        else -> false
    }

    /**
     * 哪幾種失敗要給「PSN 連線代理設定」那顆鈕：PSN 連不上、PSN 傳話太慢、VPN 吃掉 UDP。
     * 這三種的文案都叫使用者去設定代理，按鈕就得在這一頁上（10 §2 P1-8 同一條規矩）。
     */
    fun suggestsPsnProxy(failure: RemoteFailure): Boolean = when (failure) {
        RemoteFailure.PSN_UNREACHABLE,
        RemoteFailure.SIGNALING_TIMEOUT,
        RemoteFailure.VPN_BLOCKING,
        -> true

        else -> false
    }

    /**
     * 失敗頁要不要給「分享診斷記錄」。沒跑過任何一輪遠端連線（[RemoteDiagnostics.latest] 為 null）時
     * 沒東西可分享；使用者自己取消的也不給，那不是要回報的問題。
     */
    fun canShareDiagnostics(failure: RemoteFailure): Boolean =
        failure != RemoteFailure.CANCELLED && RemoteDiagnostics.latest != null
}
