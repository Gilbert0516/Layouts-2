package com.dylan.remotepad.core.session

import android.os.SystemClock
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** [HolepunchOpener.open] 的結果。 */
sealed interface HolepunchOpenResult {

    /**
     * CTRL 通道已打通，**所有權跟著回傳值一起交給呼叫端**。
     *
     * 呼叫端只有兩條路可以走，沒有第三條：
     * - 交給 `RemoteSession`：`ConnectInfo(holepunchPtr = session.detach(), ...)`，此後由
     *   chiaki-lib 負責釋放（07 §3.2 的所有權警告）；
     * - 不用了：`session.close()`。
     *
     * [psnAccountId] 是 8 bytes，遠端路徑的 `ConnectInfo` **必填**——lib 不用本地的 regist key
     * 而是拿它對主機做一次 PSN regist（10 §1.1）。[accessToken] 是這次打洞用的那一組，
     * 呼叫端若還要接著打 PSN 可以沿用，不必再刷一次。
     */
    data class Ready(
        val session: HolepunchSession,
        val psnAccountId: ByteArray,
        val accessToken: String,
        /** 這次套用的路由（VPN、UDP 綁定、信令代理）。 */
        val route: RemoteRoute = RemoteRoute.DIRECT,
        /** 打洞期間觀察到的主機端網路；沒看到為 null。 */
        val console: ConsoleNetworkObservation? = null,
        /**
         * 這次的路由 lease（[RemoteUdpBypass.acquire]）。**呼叫端負責在遠端會話結束時 [RemoteUdpBypass.Lease.release]**：
         * 串流期間 takion 還會開新的 UDP socket，要一直綁著實體網路；忘了放的話，下一輪遠端連線的
         * acquire 或本地串流的 [RemoteUdpBypass.clearForLocalSession] 也會把它蓋掉，但在那之前
         * 這個行程所有 UDP 都還綁著那個網路。null 只出現在測試替身。
         */
        val bypassLease: RemoteUdpBypass.Lease? = null,
    ) : HolepunchOpenResult

    /**
     * 失敗。會話（如果開起來過）已經在這裡關掉了、路由 lease 也放掉了，呼叫端不必收拾。
     *
     * [stage] 是失敗當下的原生階段，可能為 null（連 `open()` 都沒過）。它只給埋點用——
     * 歸因已經細分到十三檔，但後台還是要看得到「同一種歸因是在哪一步發生的」，
     * 才知道細分規則本身有沒有偏（10 §2 P1-6）。
     */
    data class Failed(
        val failure: RemoteFailure,
        val stage: HolepunchStage? = null,
        /** 最後一次嘗試的錯誤碼（ChiakiErrorCode 或 [ChiakiErrors.PSN_PUSH_STUCK]）；給診斷記錄。 */
        val errorCode: Int? = null,
        /** 這次套用的路由；路由解析之前就失敗（總開關、帳號）時是 [RemoteRoute.DIRECT]。 */
        val route: RemoteRoute = RemoteRoute.DIRECT,
        /** 打洞期間觀察到的主機端網路；沒走到打洞或沒看到為 null。 */
        val console: ConsoleNetworkObservation? = null,
    ) : HolepunchOpenResult

    /**
     * 使用者取消（或協程被取消）。
     *
     * 與 [Failed] 分開是因為呼叫端對它的處理完全不同：取消的畫面狀態由取消那一方負責寫，
     * 這裡再發一次失敗會把真正的原因蓋掉（10 §1.2、§2 P1-12）。
     */
    data object Cancelled : HolepunchOpenResult
}

/**
 * 「第一次打不通要不要開埠猜測再試一次」的規則（07 §16 決策 4）。
 *
 * 抽成純物件只為了能在 JVM 上驗：真機要湊出對稱 NAT 很貴，而規則錯了的代價是使用者
 * 白等 30 秒（不該重試卻重試）或少了唯一一次能救回來的機會（該重試卻不重試）。
 */
object HolepunchRetry {

    /**
     * 只有「第一次沒開埠猜測」才值得再試一次——開著還打不通，第二次會得到一模一樣的
     * 結果，只是讓使用者多等 30 秒。
     *
     * [RemoteFailure.NAT_SYMMETRIC] 也算可重試：R2 把「隨機埠分配」從 [RemoteFailure.PUNCH_FAILED]
     * 細分出去之後，它才是埠猜測最該救的那一種（07 §3.6）。其餘的失敗（PSN 拒絕 token、
     * 主機沒回應、CGNAT、PSN 傳話逾時、主機端網路太嚴格、VPN 吃掉 UDP⋯）換成開埠猜測也不會變，
     * 重試只是浪費時間。
     *
     * @param portGuessingUsed 第一次嘗試有沒有開埠猜測
     */
    fun shouldRetryWithPortGuessing(portGuessingUsed: Boolean, failure: RemoteFailure): Boolean =
        !portGuessingUsed &&
            (failure == RemoteFailure.PUNCH_FAILED || failure == RemoteFailure.NAT_SYMMETRIC)
}

/**
 * 「打不通時要不要回頭問 PSN 主機的遠端遊玩開關」的規則（二-12 回歸，2026-09-17 實機）。
 *
 * 主機上關掉「啟用遠端遊玩」之後，PSN 照樣收下會話、主機也會回幾個封包，最後卡在打洞逾時。
 * 失敗歸因只看得到網路現場，於是講成「目前網路不允許直連」，使用者跑去換網路、開埠猜測，
 * 怎麼試都一樣。本地快取的開關（`remotePlayEnabled`）只在主機對應時寫過一次，關掉之後不會變。
 *
 * 所以只在「看起來像網路問題」的幾種失敗後查一次主機清單：成功路徑不多花任何時間，
 * 而這一次查詢（一趟 HTTPS）比接下來那一輪 30 秒的埠猜測重試便宜得多。
 */
object RemotePlaySwitchCheck {

    /** 值得查的失敗：全是「主機沒接上」的說法，而開關沒開正好也長這樣。 */
    fun worthChecking(failure: RemoteFailure): Boolean = when (failure) {
        RemoteFailure.HOST_OFFLINE,
        RemoteFailure.NAT_SYMMETRIC,
        RemoteFailure.CGNAT,
        RemoteFailure.PUNCH_FAILED,
        // 主機的遠端遊玩關著時，也可能是「主機收到通知卻遲遲不送 OFFER」→ 傳話逾時
        RemoteFailure.SIGNALING_TIMEOUT,
        RemoteFailure.HOST_NETWORK_STRICT,
        -> true

        else -> false
    }

    /**
     * 清單明確說這台主機的遠端遊玩關著才算數。查不到、清單裡沒有這台、或查詢失敗一律當「不知道」，
     * 照原本的網路歸因走——拿不確定的結果去叫使用者翻主機設定，跟以前誤導成網路問題一樣糟。
     */
    fun isSwitchedOff(result: PsnDeviceListResult?, consoleUid: ByteArray): Boolean =
        switchState(result, consoleUid) == false

    /**
     * 清單上這台主機的開關：true／false 是清單明確說的，null 是「不知道」（查詢失敗、清單裡沒有這台）。
     * 連線醫生要分出「開著」與「不知道」，所以單獨露出三態。
     */
    fun switchState(result: PsnDeviceListResult?, consoleUid: ByteArray): Boolean? {
        val devices = (result as? PsnDeviceListResult.Devices)?.devices ?: return null
        return devices.firstOrNull { it.uid.contentEquals(consoleUid) }?.remotePlayEnabled
    }
}

/**
 * 「開一條到某台 PSN 主機的 CTRL 通道」這件事的唯一一份實作（07 §3.2、§16 決策 4）。
 *
 * 序列是：遠端總開關 → 解 Account ID → 解析路由並套用（VPN 時 UDP 綁回實體網路、信令代理）→
 * 拿 token（與 NAT 探測併行，兩者都可能沿用）→ PSN 推播預檢 → 開 holepunch 會話 →
 * 埠猜測設定 → UPnP（非行動數據才試）→ 建立會話、OFFER、指定主機、打 CTRL 洞。
 * 打不通而且值得重試時，自動再跑一次並強制打開埠猜測。
 *
 * 這段原本長在 feature-stream 的 `RemoteConnectViewModel`；16 §4 的免 PIN 註冊要跑一模一樣的
 * 序列（只是打通之後不進串流而是註冊），所以抽到這裡讓兩邊共用。抽出來之後
 * `RemoteConnectViewModel` 只剩「哪一台主機、哪一個帳號、畫面怎麼講」，而註冊那條路
 * （[PsnRegistClient]）不必再抄一份重試與歸因規則——抄一份的結果一定是兩邊慢慢長歪。
 *
 * ## 這個類別**不**負責什麼
 *
 * - 不碰 `HolepunchSessionHolder`：交接給誰是呼叫端的事；
 * - 不寫任何畫面狀態：進度只經 `onStep` 回報；
 * - 不管取消的收尾順序：那條「cancel 打斷 → join 等原生呼叫返回 → close 做 fini」
 *   的契約（10 §1.2）在呼叫端，所以 [open] 用 `onSession` 把活著的會話交出去讓呼叫端拿得到。
 *
 * ## 路由 lease 的所有權
 *
 * 每一輪開頭 [RemoteUdpBypass.acquire] 一次。失敗、取消（含協程被取消）由這裡放掉；
 * 成功時跟著 [HolepunchOpenResult.Ready.bypassLease] 交給呼叫端，遠端會話結束時才放。
 * 每一輪結束都會寫一份 [RemoteDiagnostics] 快照。
 */
@Singleton
class HolepunchOpener @Inject constructor(
    private val natProbe: NatHintProvider,
    private val tokens: PsnTokenSource,
    private val network: NetworkKindProvider,
    private val preferences: NetworkPreferences,
    private val remoteConfig: AppRemoteConfig,
    private val analytics: AppAnalytics,
    memo: NetworkMemoStore,
    private val routeProvider: RemoteRouteProvider,
    private val pushPreflight: PsnPushPreflight,
) {

    /** 每個網路「確認過沒有 UPnP」的負面快取；要跨重開機，用牆上時鐘。 */
    private val upnpCache = UpnpAbsenceCache(memo, clock = System::currentTimeMillis)

    /** 每個網路的 NAT 探測結果，10 分鐘；只在記憶體，用開機時間。 */
    private val natCache = NatHintCache(clock = { SystemClock.elapsedRealtime() })

    /**
     * 推播預檢 OK 過的「網路＋路由」組合，[PREFLIGHT_OK_TTL_MS] 內不再探（只在記憶體，用開機時間）。
     * 只記 OK：連不上的結論要每次重探，使用者可能剛開好代理。
     */
    private val preflightOk = HashMap<String, Long>()

    /**
     * 一輪連線的現場紀錄，結束時整理成 [RemoteDiagnostics.Snapshot]。
     * 欄位會在不同協程（但不會同時）寫，用 @Volatile 保證收尾時讀得到最後的值。
     */
    private class OpenTrace(val route: RemoteRoute, val startedAtMillis: Long) {
        @Volatile var nat: NatHint? = null
        @Volatile var preflight: PushPreflightResult? = null
        @Volatile var preflightCached: Boolean = false
        @Volatile var console: ConsoleNetworkObservation? = null
        val attempts = CopyOnWriteArrayList<RemoteDiagnostics.AttemptRecord>()
    }

    /**
     * 跑完整條序列。
     *
     * @param accountId PSN 帳號的 Account ID Base64 字串（[AccountId]）。呼叫端負責挑帳號
     *   （規則在 core-data 的 `RemoteAccountPicker`），這裡只負責解碼與拿 token。
     * @param consoleUid PSN 上的**主機**識別碼，32 bytes，來自 `PsnDeviceList`。
     * @param onStep 進度回報：畫面上的四步與這是第幾次嘗試（1 或 2）。
     * @param onSession 會話一開起來就交出去、關掉時再送一次 null。
     *   呼叫端要靠它才有辦法在「原生阻塞呼叫還沒返回」時 `cancel()` 打斷——協程取消本身
     *   打不斷 `punch_hole`（10 §1.2）。不需要取消能力的呼叫端可以不傳。
     * @param log 等待頁的即時日誌；這裡只 [ConnectLogRecorder.add]，start／stop 是呼叫端的事。
     * @param checkRemotePlaySwitch 打不通時回頭問 PSN 主機的遠端遊玩開關（[RemotePlaySwitchCheck]），
     *   關著就回 [RemoteFailure.HOST_REMOTE_OFF]。只有遠端串流開；免 PIN 註冊那條的失敗分類
     *   沒有這一檔，開了只會被翻成「原因不明」。
     */
    suspend fun open(
        accountId: String,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
        onStep: (step: RemotePhaseStep, attempt: Int) -> Unit,
        onSession: (HolepunchSession?) -> Unit = {},
        log: ConnectLogRecorder? = null,
        checkRemotePlaySwitch: Boolean = false,
    ): HolepunchOpenResult {
        val result = openInternal(
            accountId, consoleUid, consoleType, onStep, onSession, log, checkRemotePlaySwitch,
        )
        if (result is HolepunchOpenResult.Failed) log?.add(ConnectLogKind.FAILED)
        return result
    }

    private suspend fun openInternal(
        accountId: String,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
        onStep: (step: RemotePhaseStep, attempt: Int) -> Unit,
        onSession: (HolepunchSession?) -> Unit,
        log: ConnectLogRecorder?,
        checkRemotePlaySwitch: Boolean,
    ): HolepunchOpenResult {
        // 遠端總開關（07 §13、10 §2 P1-11）。呼叫端多半自己也擋了一次（畫面要在發任何請求
        // 之前就顯示「暫停服務」），但擋在這裡才保證每一條走打洞的路都受同一個開關管——
        // 免 PIN 註冊也是打 PSN，Sony 那端壞掉時同樣不該讓使用者盲試。
        if (!remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true)) {
            return HolepunchOpenResult.Failed(RemoteFailure.DISABLED)
        }

        // 遠端路徑的 regist 由 lib 自己做，吃的是這 8 bytes（10 §1.1）；解不出來等於沒有可用帳號
        val psnAccountId = AccountId.decodeOrNull(accountId)
            ?: return HolepunchOpenResult.Failed(RemoteFailure.NEEDS_ACCOUNT)

        onStep(RemotePhaseStep.REFRESHING_TOKEN, 1)

        // 路由要在任何 PSN 請求之前套好：原生 libcurl 的信令代理、UDP 綁定都是在建立 handle／socket
        // 的當下讀全域設定（rp_curl_ca.c、rp_net_bypass.c），晚一步套就有一部分請求走錯路。
        val route = resolveRoute()
        val trace = OpenTrace(route, startedAtMillis = System.currentTimeMillis())
        val lease = RemoteUdpBypass.acquire(route)

        // 診斷用的原生 log 自己收一份（INFO 以上、已遮罩），不依賴呼叫端有沒有傳 ConnectLogRecorder
        val raw = DiagnosticRawLines()
        val rawAttached = try {
            NativeLog.addListener(raw.listener)
            true
        } catch (t: Throwable) {
            false
        }

        var result: HolepunchOpenResult? = null
        try {
            // 與 stream_end 共用 RemoteRouteTags：以前兩邊各寫一份，代理一邊叫 proxy_auto_detected、
            // 一邊叫 proxy_auto，後台對不起來
            analytics.log(AnalyticsEvents.REMOTE_ROUTE, RemoteRouteTags.combined(route))
            val opened = openWithRoute(
                accountId = accountId,
                psnAccountId = psnAccountId,
                consoleUid = consoleUid,
                consoleType = consoleType,
                onStep = onStep,
                onSession = onSession,
                log = log,
                checkRemotePlaySwitch = checkRemotePlaySwitch,
                trace = trace,
            )
            val finalResult = when (opened) {
                is HolepunchOpenResult.Ready ->
                    opened.copy(route = route, console = trace.console, bypassLease = lease)
                is HolepunchOpenResult.Failed ->
                    opened.copy(route = route, console = opened.console ?: trace.console)
                HolepunchOpenResult.Cancelled -> opened
            }
            result = finalResult
            return finalResult
        } finally {
            // 先讀統計再放 lease（原生端放掉時不歸零，順序其實無妨，但這樣讀起來不必多想）
            val stats = RemoteUdpBypass.stats()
            if (result !is HolepunchOpenResult.Ready) lease.release()
            if (rawAttached) runCatching { NativeLog.removeListener(raw.listener) }
            RemoteDiagnostics.record(
                RemoteDiagnostics.Snapshot(
                    startedAtMillis = trace.startedAtMillis,
                    finishedAtMillis = System.currentTimeMillis(),
                    networkKind = runCatching { network.current() }.getOrNull(),
                    route = route,
                    bypassStats = stats,
                    nat = trace.nat,
                    preflight = trace.preflight,
                    preflightCached = trace.preflightCached,
                    attempts = trace.attempts.toList(),
                    outcome = outcomeLabel(result),
                    console = trace.console,
                    rawLines = raw.snapshot(),
                ),
            )
        }
    }

    /** 總開關與帳號都過了之後的整條序列；路由與 lease 已經套好（見 [openInternal]）。 */
    private suspend fun openWithRoute(
        accountId: String,
        psnAccountId: ByteArray,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
        onStep: (step: RemotePhaseStep, attempt: Int) -> Unit,
        onSession: (HolepunchSession?) -> Unit,
        log: ConnectLogRecorder?,
        checkRemotePlaySwitch: Boolean,
        trace: OpenTrace,
    ): HolepunchOpenResult {
        val route = trace.route

        // 網路識別讀一次就好：兩次嘗試之間換網路的話，快取記錯一筆的代價也只是多探索一次
        val networkKey = runCatching { network.key() }.getOrNull()

        // NAT 判定與拿 token 併行跑（10 §2 P1-7）。
        //
        // 為什麼要量：07 §6.2 說「判定結果直接餵給埠猜測開關」，07 §16 決策 4 則是
        // 「預設關，探測到隨機分配時自動打開」。不量的話第一次一定用錯的設定去打，
        // 失敗後再重試一次，白花 30 到 60 秒。量到的結果同時也是失敗歸因的輸入。
        //
        // 為什麼併行：STUN 往返與 PSN 的 token 端點沒有任何依賴關係，串起來跑等於把
        // 兩段等待相加。兩者都是這個呼叫的子協程（`coroutineScope` 而不是新 scope），
        // 取消時一起被 join 到（10 §1.2 的收尾契約）。
        //
        // 為什麼 2.5 秒就放棄：這是「有更好就用」的輸入，不是必要條件。量不到就退回
        // 07 §16 決策 4 的另一半——先用使用者的設定打一次，失敗了再開埠猜測重試。
        //
        // 同一個網路十分鐘內量過就直接用（[NatHintCache]）：註冊完接著遠端連線、失敗後按重試，
        // 這些連續動作的 NAT 行為不會變。token 也沿用時，這一段就完全不花時間。
        val cachedNat = natCache.get(networkKey)
        var nat: NatHint? = cachedNat
        val obtained = coroutineScope {
            val probe = if (cachedNat == null) {
                async {
                    withTimeoutOrNull(NAT_PROBE_BUDGET_MS) {
                        runCatching { natProbe.quickInspect() }.getOrNull()
                    }
                }
            } else {
                null
            }
            val token = tokens.current(accountId)
            if (token is PsnToken.Ready) {
                if (probe != null) nat = probe.await()
            } else {
                // 連 token 都拿不到就不會走到打洞，NAT 結果沒有消費者，不要讓失敗畫面多等
                probe?.cancel()
            }
            token
        }

        // 拿 token 失敗要分兩種：PSN 拒絕（重新登入才有用）與根本連不上（等一下再試就好）。
        // 混成同一種的話，飛航模式會被講成「登入過期」（10 §1.4）。
        var accessToken = when (obtained) {
            is PsnToken.Ready -> obtained.accessToken
            PsnToken.NeedsRelogin -> return HolepunchOpenResult.Failed(RemoteFailure.NEEDS_RELOGIN)
            PsnToken.Unreachable -> return HolepunchOpenResult.Failed(RemoteFailure.PSN_UNREACHABLE)
        }
        var reused = (obtained as? PsnToken.Ready)?.reused == true
        log?.add(if (reused) ConnectLogKind.TOKEN_REUSED else ConnectLogKind.TOKEN_REFRESHED)

        if (cachedNat == null) nat?.let { natCache.put(networkKey, it) }
        trace.nat = nat
        logNat(log, nat)

        // PSN 推播預檢：交給原生之前先確認推播 WebSocket 連得上。原生端連不上時會永久卡在
        // chiaki_holepunch_session_create（holepunch.c:918，HolepunchSession 的看門狗要 65 秒才放棄），
        // 先探一次能在十幾秒內給出「PSN 連不上」，而且不會漏掉原生 Session。
        //
        // 與 UPnP 探索串行而不併行：UPnP 在 attempt() 裡、而且要先開好原生會話才探得了；
        // 預檢的結論正是「要不要開原生會話」。併行就得先開、預檢失敗再關，多一次 fini（含 HTTP DELETE）
        // 換來的只是一次 TLS 握手的時間，而 OK 的結果十分鐘內同一個網路與代理設定還會沿用。
        if (remoteConfig.boolean(
                RemoteConfigKeys.REMOTE_PSN_PREFLIGHT_ENABLED,
                RemoteConfigKeys.REMOTE_PSN_PREFLIGHT_ENABLED_DEFAULT,
            )
        ) {
            val cacheKey = preflightCacheKey(networkKey, route)
            if (preflightFresh(cacheKey)) {
                trace.preflight = PushPreflightResult.OK
                trace.preflightCached = true
            } else {
                var verdict = runPreflight(accessToken, route)
                // 沿用的 token 被拒：可能在別處被撤銷或裝置時鐘不準，刷新一次再探（與下面打洞時的規則一致）
                if (verdict == PushPreflightResult.UNAUTHORIZED && reused) {
                    accessToken = when (val fresh = tokens.refresh(accountId)) {
                        is PsnToken.Ready -> fresh.accessToken
                        PsnToken.NeedsRelogin -> return HolepunchOpenResult.Failed(RemoteFailure.NEEDS_RELOGIN)
                        PsnToken.Unreachable -> return HolepunchOpenResult.Failed(RemoteFailure.PSN_UNREACHABLE)
                    }
                    reused = false
                    log?.add(ConnectLogKind.TOKEN_REFRESHED)
                    verdict = runPreflight(accessToken, route)
                }
                trace.preflight = verdict
                analytics.log(AnalyticsEvents.REMOTE_PREFLIGHT, verdict.name.lowercase())
                when (verdict) {
                    PushPreflightResult.OK -> rememberPreflight(cacheKey)
                    // 不呼叫原生 create：照樣交下去只會卡在等 WS_OPEN
                    PushPreflightResult.UNREACHABLE ->
                        return HolepunchOpenResult.Failed(RemoteFailure.PSN_UNREACHABLE)
                    // 剛刷新的 token 也被拒：多半是這組 token 沒有 duid 授權（07 §3.3），只有重新登入有用
                    PushPreflightResult.UNAUTHORIZED ->
                        return HolepunchOpenResult.Failed(RemoteFailure.NEEDS_RELOGIN)
                    // 判斷不出來就照常往下，交給原生端給權威的答案
                    PushPreflightResult.UNKNOWN -> Unit
                }
            }
        }

        // 第一次就開埠猜測的兩個理由：使用者自己在設定裡開了，或剛剛量到這個網路是隨機
        // 埠分配（07 §6.2、§16 決策 4）。後者正是「用另一支手機開熱點」那種埠重寫 NAT，
        // 不先開的話第一次必定白打。量不到（UNKNOWN）不算——開 250 個 socket 對低階裝置
        // 有成本，那一種留給下面的自動重試。
        val guessFirst = preferences.portGuessing.first() || (nat?.needsPortGuessing == true)

        var first = attempt(
            accessToken = accessToken,
            psnAccountId = psnAccountId,
            consoleUid = consoleUid,
            consoleType = consoleType,
            nat = nat,
            portGuessing = guessFirst,
            attempt = 1,
            networkKey = networkKey,
            onStep = onStep,
            onSession = onSession,
            log = log,
            trace = trace,
        )

        // 沿用的 token 被 PSN 拒絕（建立會話回 HTTP 非 200 → NEEDS_RELOGIN）：可能是在別處被撤銷，
        // 或裝置時鐘不準讓「還沒過期」的判斷失真。這時不能直接叫使用者重新登入——
        // 刷新一次、用新 token 把第一次嘗試重跑，刷新本身也被拒絕才是真的要重新登入。
        if (reused && first is HolepunchOpenResult.Failed && first.failure == RemoteFailure.NEEDS_RELOGIN) {
            accessToken = when (val fresh = tokens.refresh(accountId)) {
                is PsnToken.Ready -> fresh.accessToken
                PsnToken.NeedsRelogin -> return HolepunchOpenResult.Failed(RemoteFailure.NEEDS_RELOGIN)
                PsnToken.Unreachable -> return HolepunchOpenResult.Failed(RemoteFailure.PSN_UNREACHABLE)
            }
            log?.add(ConnectLogKind.TOKEN_REFRESHED)
            first = attempt(
                accessToken = accessToken,
                psnAccountId = psnAccountId,
                consoleUid = consoleUid,
                consoleType = consoleType,
                nat = nat,
                portGuessing = guessFirst,
                attempt = 1,
                networkKey = networkKey,
                onStep = onStep,
                onSession = onSession,
                log = log,
                trace = trace,
            )
        }

        if (first !is HolepunchOpenResult.Failed) return first
        if (first.failure == RemoteFailure.CANCELLED) return HolepunchOpenResult.Cancelled
        forgetUpnpAbsenceIfPunchFailed(networkKey, first.failure)
        // 放在重試之前：開關關著的話，埠猜測那一輪 30 秒必定白等
        if (checkRemotePlaySwitch && RemotePlaySwitchCheck.worthChecking(first.failure) &&
            remotePlaySwitchedOff(accessToken, consoleUid, consoleType)
        ) {
            analytics.log(AnalyticsEvents.REMOTE_CONNECT, "verified_remote_play_off")
            return first.copy(failure = RemoteFailure.HOST_REMOTE_OFF)
        }
        if (!HolepunchRetry.shouldRetryWithPortGuessing(guessFirst, first.failure)) return first

        analytics.log(AnalyticsEvents.REMOTE_CONNECT, "retry_port_guessing")
        log?.add(ConnectLogKind.RETRYING)
        val second = attempt(
            accessToken = accessToken,
            psnAccountId = psnAccountId,
            consoleUid = consoleUid,
            consoleType = consoleType,
            nat = nat,
            portGuessing = true,
            attempt = 2,
            networkKey = networkKey,
            onStep = onStep,
            onSession = onSession,
            log = log,
            trace = trace,
        )
        if (second is HolepunchOpenResult.Failed) {
            if (second.failure == RemoteFailure.CANCELLED) return HolepunchOpenResult.Cancelled
            forgetUpnpAbsenceIfPunchFailed(networkKey, second.failure)
        }
        return second
    }

    /**
     * 解析這一次的路由。provider 照約定不丟例外，這裡仍然包一層：逾時（[ROUTE_BUDGET_MS]）或任何錯誤
     * 都退回 [RemoteRoute.DIRECT]，也就是這套機制存在之前的行為。
     *
     * Remote Config `remote_vpn_bypass_enabled` 關掉時把 UDP 綁定拿掉（provider 自己也會看，這裡是雙保險：
     * 綁定出事時後台一關就要立刻生效，不能賭 provider 的實作有沒有讀到）。信令代理不受這個開關影響。
     */
    private suspend fun resolveRoute(): RemoteRoute {
        val resolved = withTimeoutOrNull(ROUTE_BUDGET_MS) {
            try {
                routeProvider.resolve()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
        } ?: RemoteRoute.DIRECT
        val bypassEnabled = remoteConfig.boolean(
            RemoteConfigKeys.REMOTE_VPN_BYPASS_ENABLED,
            RemoteConfigKeys.REMOTE_VPN_BYPASS_ENABLED_DEFAULT,
        )
        return if (bypassEnabled) resolved else resolved.copy(bypassNetworkHandle = null, bypassInterface = null)
    }

    /**
     * 跑一次推播預檢，最多 [PREFLIGHT_BUDGET_MS]。
     *
     * 預算用完算 UNREACHABLE：實作自己的連線逾時比這短，拖到這裡代表連 TLS 握手都過不了，
     * 交給原生端只會卡在等 WebSocket。實作丟的例外算 UNKNOWN（照常往下走），不能讓預檢的
     * bug 擋住本來連得上的人。
     */
    private suspend fun runPreflight(accessToken: String, route: RemoteRoute): PushPreflightResult =
        withTimeoutOrNull(PREFLIGHT_BUDGET_MS) {
            try {
                pushPreflight.check(accessToken, route)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                PushPreflightResult.UNKNOWN
            }
        } ?: PushPreflightResult.UNREACHABLE

    /** 預檢快取的 key：同一個網路、同樣的 VPN 狀態與代理設定才算同一條路。認不出網路就不快取。 */
    private fun preflightCacheKey(networkKey: String?, route: RemoteRoute): String? {
        val key = networkKey?.takeIf { it.isNotBlank() } ?: return null
        return "$key|vpn=${route.vpnActive}|proxy=${route.signalProxy?.curlUrl().orEmpty()}"
    }

    private fun preflightFresh(cacheKey: String?): Boolean {
        if (cacheKey == null) return false
        val now = SystemClock.elapsedRealtime()
        synchronized(preflightOk) {
            val at = preflightOk[cacheKey] ?: return false
            val age = now - at
            if (age < 0 || age >= PREFLIGHT_OK_TTL_MS) {
                preflightOk.remove(cacheKey)
                return false
            }
            return true
        }
    }

    private fun rememberPreflight(cacheKey: String?) {
        if (cacheKey == null) return
        synchronized(preflightOk) { preflightOk[cacheKey] = SystemClock.elapsedRealtime() }
    }

    private fun outcomeLabel(result: HolepunchOpenResult?): String = when (result) {
        null -> "aborted"
        is HolepunchOpenResult.Ready -> "ready"
        is HolepunchOpenResult.Failed -> "failed:${result.failure.name.lowercase()}"
        HolepunchOpenResult.Cancelled -> "cancelled"
    }

    /**
     * 打洞那一步沒打通時，把這個網路「沒有 UPnP」的記錄清掉（[UpnpAbsenceCache.invalidate]）。
     *
     * 跳過 UPnP 等於少了一條路；沒打通時不確定是不是少了它的關係，所以緊接著的重試
     * 與下一次連線都重新探索。其他失敗（token、PSN、主機沒回應）跟 UPnP 無關，不動記錄。
     */
    private fun forgetUpnpAbsenceIfPunchFailed(networkKey: String?, failure: RemoteFailure) {
        if (failure == RemoteFailure.PUNCH_FAILED || failure == RemoteFailure.NAT_SYMMETRIC) {
            upnpCache.invalidate(networkKey)
        }
    }

    /** 查一次 PSN 主機清單；逾時或任何錯誤都當「不知道」（見 [RemotePlaySwitchCheck.isSwitchedOff]）。 */
    private suspend fun remotePlaySwitchedOff(
        accessToken: String,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
    ): Boolean {
        val result = withTimeoutOrNull(REMOTE_PLAY_CHECK_BUDGET_MS) {
            try {
                PsnDeviceList.list(accessToken, consoleType)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
        }
        return RemotePlaySwitchCheck.isSwitchedOff(result, consoleUid)
    }

    /** NAT 判定寫進日誌；量不到或判不出來就不寫，不要把「不知道」講成「容易打通」。 */
    private fun logNat(log: ConnectLogRecorder?, nat: NatHint?) {
        if (log == null || nat == null) return
        when {
            nat.symmetric == true || nat.cgnat || nat.needsPortGuessing -> log.add(ConnectLogKind.NAT_STRICT)
            nat.symmetric == false -> log.add(ConnectLogKind.NAT_OK)
        }
        nat.publicIpv4?.let { log.add(ConnectLogKind.PUBLIC_ADDRESS, IpMasking.maskAddress(it)) }
    }

    /**
     * 跑一次完整的建立序列。成功時**不**關會話（所有權交給呼叫端），失敗時一定關掉。
     *
     * 整段期間旁聽原生 VERBOSE（[NativeLog.captureVerbose]），只交給 [ConsoleObservationParser]
     * 解析主機的候選位址與 natType，原文不經手任何其他地方；結束時關掉旁聽、觀察結果寫進 [trace]。
     */
    private suspend fun attempt(
        accessToken: String,
        psnAccountId: ByteArray,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
        nat: NatHint?,
        portGuessing: Boolean,
        attempt: Int,
        networkKey: String?,
        onStep: (RemotePhaseStep, Int) -> Unit,
        onSession: (HolepunchSession?) -> Unit,
        log: ConnectLogRecorder?,
        trace: OpenTrace,
    ): HolepunchOpenResult {
        val parser = ConsoleObservationParser()
        val capture: AutoCloseable? = try {
            NativeLog.captureVerbose { _, message -> parser.accept(message) }
        } catch (t: Throwable) {
            // 旁聽只是歸因的輸入，開不起來（原生庫是舊版）也照樣連線
            null
        }
        try {
            val outcome = attemptCaptured(
                accessToken = accessToken,
                psnAccountId = psnAccountId,
                consoleUid = consoleUid,
                consoleType = consoleType,
                nat = nat,
                portGuessing = portGuessing,
                attempt = attempt,
                networkKey = networkKey,
                onStep = onStep,
                onSession = onSession,
                log = log,
                trace = trace,
                parser = parser,
            )
            val record = when (outcome) {
                is HolepunchOpenResult.Ready ->
                    RemoteDiagnostics.AttemptRecord(attempt, portGuessing, HolepunchStage.CONTROL_READY, null, null)
                is HolepunchOpenResult.Failed ->
                    RemoteDiagnostics.AttemptRecord(attempt, portGuessing, outcome.stage, outcome.errorCode, outcome.failure)
                HolepunchOpenResult.Cancelled ->
                    RemoteDiagnostics.AttemptRecord(attempt, portGuessing, null, null, RemoteFailure.CANCELLED)
            }
            trace.attempts += record
            return outcome
        } finally {
            runCatching { capture?.close() }
            parser.snapshot(System.currentTimeMillis())?.let { trace.console = it }
        }
    }

    private suspend fun attemptCaptured(
        accessToken: String,
        psnAccountId: ByteArray,
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
        nat: NatHint?,
        portGuessing: Boolean,
        attempt: Int,
        networkKey: String?,
        onStep: (RemotePhaseStep, Int) -> Unit,
        onSession: (HolepunchSession?) -> Unit,
        log: ConnectLogRecorder?,
        trace: OpenTrace,
        parser: ConsoleObservationParser,
    ): HolepunchOpenResult {
        onStep(RemotePhaseStep.OPENING_SESSION, attempt)
        val created = try {
            HolepunchSession.open(accessToken)
        } catch (e: CancellationException) {
            // 協程取消不是連線失敗，要原樣往上丟，否則收尾的 join 會等不到
            throw e
        } catch (e: ChiakiException) {
            // stage 傳 null：連會話都沒開起來，現場資訊只有錯誤碼（見 [RemoteFailureClassifier]）
            val failure = if (e.isCanceled) {
                RemoteFailure.CANCELLED
            } else {
                RemoteFailureClassifier.classify(null, e.errorCode, allocation = null, nat = nat)
            }
            return HolepunchOpenResult.Failed(failure, null, errorCode = e.errorCode)
        } catch (e: Throwable) {
            // JNI 與參數檢查也可能丟非 ChiakiException（例如 IllegalArgumentException）；
            // 不接的話就是直接崩潰在使用者臉上（10 §1.2）
            return HolepunchOpenResult.Failed(RemoteFailure.UNKNOWN, null)
        }
        onSession(created)

        // 原生階段 → 日誌事件。StateFlow 會漏看中間值，所以記「上一個看到的階段」，
        // 每次把跨過的階段一起補發；收集協程與成功後的補發可能同時推進，用鎖保證順序。
        val stageLock = Any()
        var loggedStage = HolepunchStage.IDLE
        fun advanceLog(to: HolepunchStage) {
            if (log == null) return
            synchronized(stageLock) {
                HolepunchLogSteps.between(loggedStage, to).forEach { log.add(it) }
                if (to.ordinal > loggedStage.ordinal) loggedStage = to
            }
        }

        val outcome: HolepunchOpenResult = try {
            created.applyPortGuessing(portGuessing)
            // UPnP 只是順手試，失敗不影響打洞（07 §3.2）。但行動數據上根本不存在 IGD：
            // SSDP 廣播打不到任何東西，只是白等才回來（10 §3 P2-4）。而遠端連線
            // 最常見的場景就是行動數據，所以這段等待是每一次都會付的。
            //
            // 非行動數據時，沒有 IGD 的網路會卡滿上游的 7 秒逾時（holepunch.c:816）。同一個網路
            // 24 小時內確認過沒有，就直接跳過（[UpnpAbsenceCache]）。跳過是安全的：沒探索時原生端的
            // gw_status 維持 UNKNOWN，建立 OFFER 時與 NOT_FOUND 走同一支，後面不會再補一次阻塞探索。
            if (network.current() != NetworkKind.CELLULAR) {
                if (upnpCache.shouldSkip(networkKey)) {
                    log?.add(ConnectLogKind.UPNP_SKIPPED)
                } else {
                    log?.add(ConnectLogKind.UPNP_SEARCHING)
                    val discovery = created.discoverUpnp()
                    upnpCache.record(networkKey, discovery)
                    when (discovery) {
                        UpnpDiscovery.FOUND -> log?.add(ConnectLogKind.UPNP_FOUND)
                        UpnpDiscovery.NOT_FOUND -> log?.add(ConnectLogKind.UPNP_NOT_FOUND)
                        // 判斷不出來就不講，下一行事件自然會接上
                        UpnpDiscovery.UNKNOWN -> Unit
                    }
                }
            }

            coroutineScope {
                // 原生端每一步都會更新 stage；把它翻成畫面上的四階段。
                // 沒有這一條的話第 3、4 步會從頭到尾停在同一個狀態，而它們合起來要花幾十秒。
                val stageJob = launch {
                    created.stage.collect { stage ->
                        onStep(stage.toPhaseStep(), attempt)
                        advanceLog(stage)
                    }
                }
                try {
                    created.connect(consoleUid, consoleType)
                } finally {
                    stageJob.cancel()
                }
            }
            // 收集協程可能在最後一兩步之前就被取消了，成功時把剩下的補齊（含「已打通」）
            advanceLog(HolepunchStage.CONTROL_READY)

            HolepunchOpenResult.Ready(created, psnAccountId, accessToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChiakiException) {
            val stage = created.stage.value
            if (e.isCanceled) {
                // 被 cancel() 打斷的呼叫回 CANCELED（不再是 IllegalStateException）
                HolepunchOpenResult.Failed(RemoteFailure.CANCELLED, stage, errorCode = e.errorCode)
            } else {
                // 埠分配只有打洞那一步量得到，而且**一定要在 close() 之前**讀：
                // fini 會把原生的 session 整個釋放掉，之後拿到的只會是 null（10 §2 P1-6）。
                // 其他階段不讀，省一次原生呼叫。
                val allocation = readAllocationOrNull(created, stage)
                // 主機候選在打洞那一步之前就印完了（holepunch.c:1564），這時取得到
                val console = parser.snapshot(System.currentTimeMillis())
                HolepunchOpenResult.Failed(
                    failure = RemoteFailureClassifier.classify(
                        stage = stage,
                        errorCode = e.errorCode,
                        allocation = allocation,
                        nat = nat,
                        route = trace.route,
                        bypass = RemoteUdpBypass.stats(),
                        console = console?.assess(),
                    ),
                    stage = stage,
                    errorCode = e.errorCode,
                    console = console,
                )
            }
        } catch (e: Throwable) {
            HolepunchOpenResult.Failed(RemoteFailure.UNKNOWN, created.stage.value)
        }

        if (outcome is HolepunchOpenResult.Failed && outcome.failure != RemoteFailure.CANCELLED) {
            // 失敗的會話不能留：再試一次要開一個新的，舊的留著只會多一條 PSN 殘留會話。
            // close() 是 suspend（它要先等進行中的原生呼叫返回再 fini），我們在呼叫端的
            // dispatcher 上，它自己會切 IO。CANCELLED 不在這裡關：那條的所有權在取消那一方，
            // 兩邊都關會 fini 兩次。建立會話卡死被放棄的那一種，close() 什麼都不做（不能 fini，
            // 見 HolepunchSession 檔頭「看門狗」）。
            try {
                created.close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 收尾失敗不能蓋掉真正的失敗原因
            }
            onSession(null)
        }
        return outcome
    }

    /**
     * 只在打洞那一步讀埠分配，讀不到就當沒有。
     *
     * 讀失敗不能往上冒：這是「錦上添花」的歸因輸入，為了它把一個已經確定的失敗變成
     * 未捕獲例外並不划算。
     */
    private suspend fun readAllocationOrNull(
        holepunch: HolepunchSession,
        stage: HolepunchStage,
    ): StunAllocation? {
        if (stage != HolepunchStage.PUNCHING_CONTROL) return null
        return try {
            holepunch.readStunAllocation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    private companion object {
        /**
         * 整個連線前 NAT 判定的時間預算（10 §2 P1-7 要求 1 到 2 秒內回來）。
         *
         * `NatProbe.quickInspect()` 自己有 2 秒的內部預算，這一層是外面那道保險：
         * DNS 解析、socket 建立這些不在它預算內的東西卡住時，連線本身不該跟著卡。
         * 超過就放棄這份輸入——它本來就是「有更好」而不是必要條件。
         */
        const val NAT_PROBE_BUDGET_MS = 2_500L

        /**
         * 打不通後查遠端遊玩開關的上限。這時使用者已經等過一輪打洞，一趟 HTTPS 正常一秒內回來；
         * 查不到就照原本的網路歸因走，不能為了它再多卡一段。
         */
        const val REMOTE_PLAY_CHECK_BUDGET_MS = 5_000L

        /**
         * 解析路由的上限。provider 只讀 ConnectivityManager 與偏好設定，正常幾毫秒；
         * 超過就當沒有 VPN、沒有代理，不能讓「找路」本身拖慢連線。
         */
        const val ROUTE_BUDGET_MS = 1_500L

        /**
         * 推播預檢的上限：位址查詢一趟 HTTPS 加上 WebSocket 主機的 TLS 握手。大陸走代理時一趟可能要
         * 兩三秒，12 秒留得夠寬；比原生端卡死後看門狗的 65 秒短得多。
         */
        const val PREFLIGHT_BUDGET_MS = 12_000L

        /** 預檢 OK 的結果沿用多久（同一個網路與代理設定）。與 NAT 快取同樣是十分鐘。 */
        const val PREFLIGHT_OK_TTL_MS = 10L * 60 * 1000
    }
}

/** 原生階段 → 畫面上的四步（07 §9.1）。 */
internal fun HolepunchStage.toPhaseStep(): RemotePhaseStep = when (this) {
    HolepunchStage.IDLE, HolepunchStage.CREATING_SESSION -> RemotePhaseStep.OPENING_SESSION
    HolepunchStage.CREATING_OFFER, HolepunchStage.STARTING_SESSION -> RemotePhaseStep.SWAPPING_ADDRESSES
    HolepunchStage.PUNCHING_CONTROL -> RemotePhaseStep.PUNCHING
    HolepunchStage.CONTROL_READY -> RemotePhaseStep.READY
}
