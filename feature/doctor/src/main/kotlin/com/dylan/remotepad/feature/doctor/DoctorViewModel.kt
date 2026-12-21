package com.dylan.remotepad.feature.doctor

import android.content.Context
import android.hardware.display.DisplayManager
import android.text.format.DateUtils
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.prefs.ConsoleRefusalPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.SupportPreferences
import com.dylan.remotepad.core.media.DeviceProfile
import com.dylan.remotepad.core.media.DeviceTierRules
import com.dylan.remotepad.core.media.DeviceTierVerdict
import com.dylan.remotepad.core.net.stun.NatProbe
import com.dylan.remotepad.core.net.stun.NatProfile
import com.dylan.remotepad.core.net.stun.StunClient
import com.dylan.remotepad.core.net.stun.UdpStunSocketFactory
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.net.host.HostNetworkProfileStore
import com.dylan.remotepad.core.net.host.HostNetworkProfiler
import com.dylan.remotepad.core.net.host.HostReachability
import com.dylan.remotepad.core.net.host.HostReachabilityEvaluator
import com.dylan.remotepad.core.net.host.NatBehaviorStatus
import com.dylan.remotepad.core.net.host.PublicAddressStatus
import com.dylan.remotepad.core.net.host.RouterUpnpStatus
import com.dylan.remotepad.core.net.route.PsnReachProbe
import com.dylan.remotepad.core.net.route.PsnReachResult
import com.dylan.remotepad.core.net.route.PsnReachVerdict
import com.dylan.remotepad.core.net.route.RemoteRouteResolver
import com.dylan.remotepad.core.net.route.VpnBypassProbe
import com.dylan.remotepad.core.net.upnp.UpnpMapper
import com.dylan.remotepad.core.net.upnp.UpnpProbe
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.RemoteAccountChoice
import com.dylan.remotepad.core.data.repo.RemoteAccountPicker
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.local.RttProbe
import com.dylan.remotepad.core.net.local.RttSample
import com.dylan.remotepad.core.net.local.WifiBand
import com.dylan.remotepad.core.net.local.currentBluetoothStatus
import com.dylan.remotepad.core.net.local.currentIpv4
import com.dylan.remotepad.core.net.local.currentLinkBandwidth
import com.dylan.remotepad.core.net.local.currentWifiBand
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.net.local.onSameLan
import com.dylan.remotepad.core.net.local.probeRtt
import com.dylan.remotepad.core.net.local.sameSubnet
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.PsnDeviceList
import com.dylan.remotepad.core.session.PsnToken
import com.dylan.remotepad.core.session.PsnTokenSource
import com.dylan.remotepad.core.session.RemoteDiagnostics
import com.dylan.remotepad.core.session.RemotePlaySwitchCheck
import com.dylan.remotepad.feature.doctor.model.CheckAction
import com.dylan.remotepad.feature.doctor.model.CheckItem
import com.dylan.remotepad.feature.doctor.model.CheckStatus
import com.dylan.remotepad.feature.doctor.model.DoctorReport
import com.dylan.remotepad.feature.doctor.model.DoctorRules
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

/** 連線醫生頁的畫面狀態；[items] 從十八列 SKIPPED 佔位開始，每跑完一項就換掉一列。 */
data class DoctorUiState(
    val running: Boolean = true,
    val items: List<CheckItem> = DoctorChecks.pending(),
    val hostNickname: String? = null,
    /** 這一輪實際檢查的主機 id；埠轉發頁要用它，才不會兩頁對著不同主機講話（10 §2 P1-4）。 */
    val hostId: String? = null,
    /** 這一輪開始的時間戳，也是報告的 `generatedAt`。 */
    val generatedAt: Long = 0L,
    /** 目前展開修法的列（從 1 起算）；沒有展開時 null。 */
    val expandedIndex: Int? = null,
    /** 沒有任何已配對主機，需要主機的項目全部 SKIPPED。 */
    val noConsole: Boolean = false,
    /**
     * 這個行程跑過遠端連線、有一份診斷快照可以分享（`RemoteDiagnostics.latest`）。
     * 沒有時「分享診斷記錄」整顆不顯示：分享出去只有一句「沒有記錄」，對誰都沒用。
     */
    val hasRemoteDiagnostics: Boolean = false,
) {
    fun report(): DoctorReport = DoctorReport(items, generatedAt, hostNickname)

    /** 需要處理的項目數；還在跑的時候不算數。 */
    val issueCount: Int get() = items.count { it.status == CheckStatus.WARN || it.status == CheckStatus.FAIL }
}

/**
 * 連線醫生（01 §4.5、07 §6）。
 *
 * 十八項跑在 [Dispatchers.IO]，每項各有逾時，任何例外都變成 FAIL 或 SKIPPED，
 * 不讓頁面卡住或崩潰。第 1 項是裝置能力（17 D4，本地即判，排最前面因為它不等任何 I/O），
 * 接著八項是本地項目，再三項（UPnP、NAT 類型、公網 IPv4）是 v2：它們服務的是遠端連線——
 * **在連線之前**就講清楚這條路通不通，而不是讓使用者等三十秒後看到「連不上」（07 §3.7）；
 * 接著是 PSN 連線（大陸等地區遠端連不上多半卡在這裡）、帳號狀態與外接顯示；最後是「主機網路」三項，
 * 講的是主機家裡那一側的網路，而不是手機當下所在的網路。
 *
 * 「主機遠端遊玩」一項（二-12 回歸）排在主機狀態後面，但一開始就在背景查 PSN：那是一趟
 * token 加一趟 HTTPS，放在順序裡等會把前面幾項本地檢測一起拖慢。
 *
 * 以前還有一項「主機有線或無線」，但探索回應根本沒有這個欄位，永遠顯示「這台主機沒有回報」，
 * 使用者只會以為是自己哪裡沒設好，19 C8 移除。
 *
 * v2 那幾項改成 `async` 併行並各自 `withTimeoutOrNull`（10 §3 P2-1）：循序跑最壞約 21 秒，
 * 而跑一次醫生本來就是使用者已經連不上、心情最差的時候。逾時當成「那一項不可用」，
 * 一項慢不能讓整份報告卡住。
 */
@HiltViewModel
class DoctorViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val hosts: HostRepository,
    private val accounts: AccountRepository,
    private val onboarding: OnboardingPreferences,
    private val support: SupportPreferences,
    private val upnpMapper: UpnpMapper,
    private val remoteConfig: AppRemoteConfig,
    private val tokens: PsnTokenSource,
    private val refusals: ConsoleRefusalPreferences,
    private val psnReachProbe: PsnReachProbe,
    private val vpnBypassProbe: VpnBypassProbe,
    private val routes: RemoteRouteResolver,
    private val hostProfiler: HostNetworkProfiler,
    private val hostProfiles: HostNetworkProfileStore,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /**
     * NAT 探測用比較短的單次逾時（1 秒而不是預設 1.5 秒）。
     *
     * 醫生會依序問三台伺服器再取三次埠分配樣本，最壞情況是六輪逾時；用預設值會讓這一項
     * 單獨吃掉十幾秒。STUN 是輕量請求，1 秒沒回應就當這台不能用。整項另外再包一層
     * [NAT_TIMEOUT_MS] 的硬上限（10 §3 P2-1），單次逾時再怎麼疊也不會拖垮整份報告。
     */
    private val natProbe: NatProbe = NatProbe(
        StunClient(UdpStunSocketFactory(NAT_PROBE_TIMEOUT_MS)),
    )

    private val requestedHostId: String? =
        savedStateHandle.get<String>(DoctorRoutes.ARG_HOST)?.takeIf { it.isNotBlank() }

    private val state = MutableStateFlow(DoctorUiState())
    val uiState: StateFlow<DoctorUiState> = state.asStateFlow()

    private var job: Job? = null

    init {
        run()
    }

    /** 重新檢測：捨棄上一輪結果重跑。 */
    fun runAgain() = run()

    fun toggleRow(index: Int) {
        state.value = state.value.copy(
            expandedIndex = if (state.value.expandedIndex == index) null else index,
        )
    }

    private fun run() {
        job?.cancel()
        job = viewModelScope.launch {
            state.value = DoctorUiState(
                running = true,
                items = DoctorChecks.pending(),
                generatedAt = System.currentTimeMillis(),
                hasRemoteDiagnostics = RemoteDiagnostics.latest != null,
            )
            val target = resolveHost()
            state.value = state.value.copy(
                hostNickname = target?.nickname?.takeIf { it.isNotBlank() },
                hostId = target?.hostId,
                noConsole = target == null,
            )
            coroutineScope {
                val liveRemotePlay = async(Dispatchers.IO) { liveRemotePlaySwitch(target) }
                // PSN 探測兩個端點各有 8 秒逾時，也一開始就在背景跑，理由同上
                val psnReach = async(Dispatchers.IO) {
                    withTimeoutOrNull(PSN_REACH_TIMEOUT_MS) { runCatching { psnReachProbe.probe() }.getOrNull() }
                }
                runChecks(target, liveRemotePlay, psnReach)
            }
            state.value = state.value.copy(
                running = false,
                hasRemoteDiagnostics = RemoteDiagnostics.latest != null,
            )
            persistSummary(state.value)
        }
    }

    /**
     * 一輪跑完就落一行英文摘要，供反饋信引用（01 §4.9）。
     *
     * 格式 `2026-09-06T12:00Z warn; issues: phone_network,rtt`：時間戳走 UTC，出問題的項目用
     * [CheckItem.id]（與報告 JSON 同一套值），不用翻譯過的標題——信箱裡不需要十九種寫法。
     * 寫失敗不影響頁面，反饋信那邊會退成 `doctor: none`。
     */
    private suspend fun persistSummary(snapshot: DoctorUiState) {
        val report = snapshot.report()
        val verdict = when (report.summary()) {
            CheckStatus.FAIL -> "fail"
            CheckStatus.WARN -> "warn"
            else -> "ok"
        }
        val issues = report.items.filter { it.status.isIssue }.joinToString(separator = ",") { it.id }
        val stamp = SimpleDateFormat(SUMMARY_TIME_FORMAT, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(snapshot.generatedAt))
        val line = buildString {
            append(stamp).append(' ').append(verdict)
            if (issues.isNotEmpty()) append("; issues: ").append(issues)
        }
        runCatching { support.setLastDoctorSummary(line) }
    }

    /**
     * 「分享診斷記錄」的內文：醫生這一輪每項的 id 與燈號，接著是最近一次遠端連線的診斷。
     *
     * 醫生這一段只放 id 與燈號（[DoctorReport.statusSummary]），不放說明與數值——那裡有內網與公網位址；
     * 遠端那一段 [RemoteDiagnostics.exportText] 自己會遮罩。
     */
    fun diagnosticsShareText(): String {
        val snapshot = state.value
        val stamp = SimpleDateFormat(SUMMARY_TIME_FORMAT, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(snapshot.generatedAt))
        return buildString {
            appendLine("Relaypad connection doctor")
            appendLine("generated_at: $stamp")
            appendLine(snapshot.report().statusSummary())
            appendLine()
            append(RemoteDiagnostics.exportText())
        }
    }

    /** 帶進來的主機優先，其次上次連線的主機，再其次資料庫裡第一台。 */
    private suspend fun resolveHost(): StoredHostSummary? = runCatching {
        val stored = hosts.observeHosts().first()
        if (stored.isEmpty()) return@runCatching null
        val wanted = requestedHostId ?: onboarding.lastHostId.firstOrNull()
        stored.firstOrNull { it.hostId == wanted } ?: stored.first()
    }.getOrNull()

    private suspend fun runChecks(
        target: StoredHostSummary?,
        liveRemotePlay: Deferred<Boolean?>,
        psnReach: Deferred<PsnReachResult?>,
    ) {
        // 1 裝置能力（17 D4，本地即判，不打網路）
        emit(DoctorChecks.DEVICE_CAPABILITY, deviceCapabilityItem())

        // 2 手機網路類型與頻段
        val network = withContext(Dispatchers.IO) {
            runCatching { NetworkStatus.current(context) }
                .getOrDefault(NetworkStatus(NetworkTransport.NONE, isVpn = false))
        }
        val band = withContext(Dispatchers.IO) {
            runCatching { currentWifiBand(context) }.getOrDefault(WifiBand.UNKNOWN)
        }
        emit(DoctorChecks.NETWORK, networkItem(network.transport, band))

        // 探索一次，第 3、4、8 項與最後的主機網路區共用。
        //
        // VPN 開著時要等廣播：單播能穿過 Tailscale 子網路由找到主機，人卻在咖啡店；
        // 只有廣播找到的才能證明手機站在主機的區網上（主機網路區要不要在家量就看這個）。
        val sighting = if (target == null) null else discover(target, needBroadcast = network.isVpn)
        val discovered = sighting?.host
        val hostAddress = discovered?.address?.takeIf { it.isNotBlank() } ?: target?.lastAddress
        // 第 3 項比的是預設網路，VPN 開著時那是隧道位址；這時另外問只看實體網路的 onSameLan
        val physicalSameLan = if (network.isVpn && hostAddress != null) {
            withContext(Dispatchers.IO) { runCatching { onSameLan(context, hostAddress) }.getOrNull() }
        } else {
            null
        }

        // 3 與主機同網段（結論也決定最後要不要在家量一次主機網路）
        val subnet = subnetItem(hostAddress)
        emit(DoctorChecks.SUBNET, subnet)

        // 4 主機狀態
        emit(DoctorChecks.CONSOLE, consoleItem(discovered?.state, target != null))

        // 5 主機遠端遊玩開關（二-12 回歸）：PSN 即時結果優先，其次是上次被拒絕的紀錄
        emit(DoctorChecks.REMOTE_PLAY, remotePlayItem(target, liveRemotePlay.await()))

        // 6 到主機 RTT 與抖動（連掉三次就提前結束，見 [rttItem]）
        val rtt = rttItem(hostAddress)
        emit(DoctorChecks.RTT, rtt)

        // 7 上下行頻寬粗估
        emit(DoctorChecks.BANDWIDTH, bandwidthItem())

        // 8 VPN 與攔截 app
        //
        // 這一步要用第 6 項的結果：VPN 開著但主機連得到時不該報紅燈（07 §5.3）。
        // SKIPPED 代表沒有主機位址可測，那不算「連得到」。
        val hostReachable = rtt.status == CheckStatus.PASS || rtt.status == CheckStatus.WARN
        val mayBeHome = DoctorRules.mayBeOnHostLan(
            hostDiscovered = discovered != null,
            sameLan = if (network.isVpn) physicalSameLan else subnet.sameLan(),
        )
        emit(DoctorChecks.VPN, vpnItem(network.isVpn, hostReachable, mayBeHome))

        // 9 藍牙干擾
        emit(DoctorChecks.BLUETOOTH, bluetoothItem())

        // 10 UPnP 可用性、11 NAT 類型、12 公網 IPv4（v2，07 §4.1、§6.2），三項一起跑。
        //
        // 遠端開關（04 §4.6 `feature_remote_upnp_enabled`，03 §9）關掉時第 10 項整項不探：
        // 某些韌體上 SSDP 探測會拖很久甚至讓路由器當掉，那時能遠端關掉才不用等發版。
        // 關掉等於「這一項無法判定」（probe = null），不是「沒有 UPnP」——後者會誤導
        // 使用者去修一台其實沒問題的路由器。
        //
        // 三項改用 `async` 並各自 `withTimeoutOrNull`（10 §3 P2-1）。NAT 探測要吃 UPnP 的
        // 結果才能判 CGNAT（見下），而 `NatProbe.inspect` 是一次呼叫、不能拆成「先跑 STUN、
        // 後補判」兩段，所以這裡的併行是「UPnP 一出結果就先上畫面，NAT 等它（上限只有
        // 3 秒）再開跑」。真正的收穫是逾時：兩項各有硬上限，最壞從 21 秒收到 11 秒，
        // 而且任何一項掛住都不會讓整份報告卡在轉圈。
        val upnpEnabled = remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_UPNP_ENABLED, true)
        val (router, profile) = coroutineScope {
            val upnpDeferred = async(Dispatchers.IO) {
                if (!upnpEnabled) {
                    null
                } else {
                    withTimeoutOrNull(UPNP_TIMEOUT_MS) {
                        runCatching { upnpMapper.probe() }.getOrNull()
                    }
                }
            }
            val natDeferred = async(Dispatchers.IO) {
                val router = upnpDeferred.await()
                withTimeoutOrNull(NAT_TIMEOUT_MS) {
                    runCatching {
                        // CGNAT 的三個訊號都在 inspect 裡判（10 §2 P1-2）：
                        // ① 公網 IP 落在 100.64.0.0/10；② 路由器回報 igd_status == 2
                        //（已連線但 WAN 是保留位址，就是雙層 NAT）；③ STUN IP ≠ 路由器 WAN IP。
                        // 訊號 ③ 在 VPN 開著時一定成立卻毫無意義，所以把 vpnActive 一併餵進去，
                        // 由 core 那邊決定跳過——判定規則只能有一份。
                        natProbe.inspect(
                            routerWanIpv4 = router?.wanAddress,
                            routerBehindAnotherNat = router?.behindAnotherNat == true,
                            vpnActive = network.isVpn,
                        )
                    }.getOrNull()
                }
            }
            val router = upnpDeferred.await()
            emit(DoctorChecks.UPNP, upnpItem(router))
            router to natDeferred.await()
        }
        // 11 與 12 共用同一次 NAT 探測（v2，07 §6.2）：公網 IPv4 與 NAT 類型都是它的輸出，
        // 分兩次跑等於把最慢的一項做兩遍。
        emit(DoctorChecks.NAT_TYPE, natTypeItem(profile))
        emit(DoctorChecks.PUBLIC_IPV4, publicIpv4Item(profile))

        // 13 PlayStation Network 連線（一開始就在背景跑，這裡多半已經有結果）
        emit(DoctorChecks.PSN_REACH, psnReachItem(psnReach.await()))

        // 14 帳號狀態（本地可判，不打網路）
        emit(DoctorChecks.ACCOUNT, accountItem())

        // 15 外接顯示（13 §5.4，本地可判，不打網路）
        emit(DoctorChecks.EXTERNAL_DISPLAY, externalDisplayItem())

        // 16–18 主機網路：排最後，因為開著 VPN 在家時要綁實體網路再量一次路由器（最多 10 秒），
        // 前面的本地項目不該陪著等
        val atHome = DoctorRules.shouldMeasureHome(
            hostDiscovered = discovered != null,
            discoveredByBroadcast = sighting?.viaBroadcast == true,
            sameSubnet = subnet.sameLan(),
            vpnActive = network.isVpn,
            onSameLan = physicalSameLan,
        )
        hostNetworkChecks(
            target = target,
            atHome = atHome,
            vpnActive = network.isVpn,
            router = router,
            nat = profile,
        )
    }

    /**
     * 這台裝置的硬體跑不跑得動串流（17 D4、17 §4.2）。
     *
     * 這一項要回答的是「別人說很順，我這台就是會卡」——記憶體不足與缺硬體 H.264 解碼器是
     * 兩個使用者自己完全看不到、卻決定體驗上限的事實。商店端的裝置目錄排除規則擋得住從
     * Play 安裝的人，側載與改過 ROM 的機器繞過它，所以 app 內仍要判一次。
     *
     * **WARN 不是 FAIL**：門檻軟提示不硬鎖，退到 720p／30fps 多半還是玩得動，
     * 燈號的意思是「先把畫質降下來」而不是「你不能用」。
     *
     * 採集要問 `ActivityManager` 與 `MediaCodecList`，後者在某些機器上要幾十毫秒，丟 IO。
     */
    private suspend fun deviceCapabilityItem(): CheckItem {
        val profile = withContext(Dispatchers.IO) {
            runCatching { DeviceProfile.detect(context) }.getOrNull()
        }
        // 採集整個失敗（拿不到 ActivityManager）就當這一項量不到，不要拿猜的結果亮燈
        if (profile == null) {
            return CheckItem(
                id = DoctorChecks.DEVICE_CAPABILITY,
                status = CheckStatus.SKIPPED,
                titleRes = R.string.doctor_check_device_title,
                detailRes = R.string.doctor_detail_pending,
            )
        }
        val verdict = DeviceTierRules.evaluate(profile)
        val status = DoctorRules.deviceCapabilityStatus(verdict)
        // 問不到記憶體時 DeviceProfile 給的保守值是 Long.MAX_VALUE（見該處註解），
        // 直接 toInt() 會變成 -1 而印出「-1 MB」；印 `?` 才是實話
        val memory = profile.totalMemMb.takeIf { it != Long.MAX_VALUE }
            ?.let { context.getString(R.string.doctor_value_mb, it.toInt()) }
            ?: UNKNOWN_VALUE
        val reasons = (verdict as? DeviceTierVerdict.Warn)?.reasons
            // 依 enum 宣告順序排，重跑醫生時原因的排列才不會變（Set 沒有順序保證）
            ?.sortedBy { it.ordinal }
            ?.joinToString(context.getString(R.string.doctor_check_device_reason_separator)) {
                context.getString(deviceReasonRes(it))
            }
        return CheckItem(
            id = DoctorChecks.DEVICE_CAPABILITY,
            status = status,
            titleRes = R.string.doctor_check_device_title,
            detailRes = if (reasons == null) {
                R.string.doctor_check_device_ok
            } else {
                R.string.doctor_check_device_warn
            },
            // OK 的 detail 吃記憶體摘要，WARN 吃原因短語串，兩邊都是 %1$s
            detailArgs = listOf(reasons ?: memory),
            fixRes = if (status == CheckStatus.WARN) R.string.doctor_check_device_fix else null,
            value = memory,
        )
    }

    private fun deviceReasonRes(reason: DeviceTierVerdict.Reason): Int = when (reason) {
        DeviceTierVerdict.Reason.RAM -> R.string.doctor_check_device_reason_ram
        DeviceTierVerdict.Reason.LOW_RAM_DEVICE -> R.string.doctor_check_device_reason_low_ram
        DeviceTierVerdict.Reason.NO_HW_H264 -> R.string.doctor_check_device_reason_decoder
    }

    /**
     * 系統有沒有回報可以放內容的外接螢幕（13 §5.4）。
     *
     * 這一項要回答的是「我插了線，app 卻沒反應」：**不是每支手機的 USB-C 都能輸出影像**
     * （DP Alt Mode 旗艦多半有、中階常常沒有），而且沒有 API 可以事先查詢支不支援——插了
     * 才知道。醫生跑到這裡時線就在手上，這是唯一能給出答案的時機。
     *
     * 沒偵測到不算失敗（多數人根本沒接螢幕），所以是 SKIPPED 而不是 FAIL。
     */
    private fun externalDisplayItem(): CheckItem {
        val manager = runCatching { context.getSystemService(DisplayManager::class.java) }.getOrNull()
        val present = runCatching {
            manager?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                ?.any { it.isValid } == true
        }.getOrDefault(false)
        return CheckItem(
            id = DoctorChecks.EXTERNAL_DISPLAY,
            status = if (present) CheckStatus.PASS else CheckStatus.SKIPPED,
            titleRes = R.string.doctor_check_external_display_title,
            detailRes = if (present) {
                R.string.doctor_check_external_display_ready
            } else {
                R.string.doctor_check_external_display_none
            },
            fixRes = if (present) null else R.string.doctor_check_external_display_fix,
        )
    }

    /**
     * 向 PSN 查這台主機的遠端遊玩開關；任何一步走不下去都回 null（「不知道」）。
     *
     * 只查 PS5：上游的 `chiaki_holepunch_list_devices` 對 PS4 不發請求。沒對應過 PSN 主機、
     * 沒有可用帳號、遠端總開關關著也一樣回 null——這一項是「確認」，不是逼使用者去登入，
     * 帳號那一項已經在講登入的事。
     */
    private suspend fun liveRemotePlaySwitch(target: StoredHostSummary?): Boolean? {
        if (target == null || !target.isPs5) return null
        val uid = target.psnDeviceUid ?: return null
        if (!remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true)) return null
        return withTimeoutOrNull(REMOTE_PLAY_TIMEOUT_MS) {
            runCatching {
                val summaries = accounts.observeAccounts().first()
                val accountId = (RemoteAccountPicker.pick(target.accountId, summaries) as? RemoteAccountChoice.Picked)
                    ?.accountId ?: return@runCatching null
                val token = (tokens.current(accountId) as? PsnToken.Ready)?.accessToken ?: return@runCatching null
                RemotePlaySwitchCheck.switchState(PsnDeviceList.list(token, HolepunchConsoleType.PS5), uid)
            }.getOrNull()
        }
    }

    private suspend fun remotePlayItem(target: StoredHostSummary?, live: Boolean?): CheckItem {
        if (target == null) {
            return CheckItem(
                id = DoctorChecks.REMOTE_PLAY,
                status = CheckStatus.SKIPPED,
                titleRes = R.string.doctor_check_remote_play_title,
                detailRes = R.string.doctor_check_console_skipped,
            )
        }
        val refusedAt = runCatching { refusals.remotePlayRefusedAt(target.hostId) }.getOrNull()
        val evidence = DoctorRules.remotePlayEvidence(live, refusedAt, target.lastConnectedAt)
        return CheckItem(
            id = DoctorChecks.REMOTE_PLAY,
            status = DoctorRules.remotePlayStatus(evidence),
            titleRes = R.string.doctor_check_remote_play_title,
            detailRes = when (evidence) {
                DoctorRules.RemotePlayEvidence.ON -> R.string.doctor_check_remote_play_on
                DoctorRules.RemotePlayEvidence.OFF -> R.string.doctor_check_remote_play_off
                DoctorRules.RemotePlayEvidence.REFUSED_LAST_TIME -> R.string.doctor_check_remote_play_refused
                DoctorRules.RemotePlayEvidence.UNKNOWN -> R.string.doctor_check_remote_play_unknown
            },
            // 不知道的時候也給修法：那句設定路徑就是使用者唯一能自己去確認的方式
            fixRes = if (evidence == DoctorRules.RemotePlayEvidence.ON) null else R.string.doctor_check_remote_play_fix,
        )
    }

    /**
     * 帳號是不是「可以直接用」。
     *
     * 二-12 的「配對成功卻連不上」有一半是這一項：本機根本沒有帳號、或那組 token 是
     * 用 Online ID 建的（沒有 duid，遠端連線一定失敗）。這兩件事本地就查得出來，
     * 不必等到連線失敗再看「不明原因」。
     */
    private suspend fun accountItem(): CheckItem {
        val stored = runCatching { accounts.observeAccounts().first() }.getOrDefault(emptyList())
        val ready = stored.any { it.remoteReady }
        return CheckItem(
            id = DoctorChecks.ACCOUNT,
            status = DoctorRules.accountStatus(stored.isNotEmpty(), ready),
            titleRes = R.string.doctor_check_account_title,
            detailRes = when {
                stored.isEmpty() -> R.string.doctor_check_account_none
                ready -> R.string.doctor_check_account_ready
                else -> R.string.doctor_check_account_needs_relogin
            },
            fixRes = when {
                stored.isEmpty() -> R.string.doctor_check_account_none_fix
                ready -> null
                else -> R.string.doctor_check_account_needs_relogin_fix
            },
        )
    }

    // ---- v2 的三項（07 §6）--------------------------------------------

    private fun upnpItem(probe: UpnpProbe?): CheckItem {
        val available = probe?.available == true
        return CheckItem(
            id = DoctorChecks.UPNP,
            status = DoctorRules.upnpStatus(available),
            titleRes = R.string.doctor_check_upnp_title,
            detailRes = when {
                probe == null -> R.string.doctor_check_upnp_unknown
                available -> R.string.doctor_check_upnp_pass
                else -> R.string.doctor_check_upnp_warn
            },
            // 沒有 UPnP 只是「自動映射不通」，建議走手動清單而不是叫他修網路。
            // 「查不到」（探索逾時、或遠端開關關掉沒探）也一樣給這條：使用者的下一步都是
            // 到設定頁的埠轉發列手動設定，少了這句他不知道往哪走（10 §2 P1-4、P1-11）
            fixRes = if (!available) R.string.doctor_check_upnp_fix else null,
        )
    }

    private fun natTypeItem(profile: NatProfile?): CheckItem {
        val status = DoctorRules.natStatus(profile)
        val detailRes = when {
            profile == null || !profile.measured -> R.string.doctor_check_nat_skipped
            profile.cgnat -> R.string.doctor_check_nat_cgnat
            profile.symmetric == true -> R.string.doctor_check_nat_symmetric
            profile.needsPortGuessing -> R.string.doctor_check_nat_random_ports
            else -> R.string.doctor_check_nat_pass
        }
        return CheckItem(
            id = DoctorChecks.NAT_TYPE,
            status = status,
            titleRes = R.string.doctor_check_nat_title,
            detailRes = detailRes,
            fixRes = if (status == CheckStatus.FAIL) R.string.doctor_check_nat_fix else null,
        )
    }

    private fun publicIpv4Item(profile: NatProfile?): CheckItem {
        val status = DoctorRules.publicIpv4Status(profile)
        return CheckItem(
            id = DoctorChecks.PUBLIC_IPV4,
            status = status,
            titleRes = R.string.doctor_check_public_ip_title,
            detailRes = when {
                profile == null -> R.string.doctor_check_public_ip_skipped
                profile.publicIpv4 != null -> R.string.doctor_check_public_ip_pass
                else -> R.string.doctor_check_public_ip_fail
            },
            fixRes = if (status == CheckStatus.FAIL) R.string.doctor_check_public_ip_fix else null,
            value = profile?.publicIpv4,
        )
    }

    private fun emit(id: String, item: CheckItem) {
        val current = state.value
        state.value = current.copy(
            items = current.items.map { if (it.id == id) item else it },
        )
    }

    private fun networkItem(transport: NetworkTransport, band: WifiBand): CheckItem {
        val status = DoctorRules.networkStatus(transport, band)
        val bandName = when (band) {
            WifiBand.GHZ_2_4 -> R.string.doctor_band_2_4
            WifiBand.GHZ_5 -> R.string.doctor_band_5
            WifiBand.GHZ_6 -> R.string.doctor_band_6
            WifiBand.UNKNOWN -> R.string.doctor_band_unknown
        }
        val detailRes = when (transport) {
            NetworkTransport.WIFI -> R.string.doctor_check_network_wifi
            NetworkTransport.ETHERNET -> R.string.doctor_check_network_ethernet
            NetworkTransport.CELLULAR -> R.string.doctor_check_network_cellular
            NetworkTransport.OTHER -> R.string.doctor_check_network_other
            NetworkTransport.NONE -> R.string.doctor_check_network_none
        }
        val fixRes = when {
            transport == NetworkTransport.NONE -> R.string.doctor_check_network_fix_none
            transport == NetworkTransport.CELLULAR -> R.string.doctor_check_network_fix_cellular
            transport == NetworkTransport.OTHER -> R.string.doctor_check_network_fix_other
            status == CheckStatus.WARN -> R.string.doctor_check_network_fix_band
            else -> null
        }
        return CheckItem(
            id = DoctorChecks.NETWORK,
            status = status,
            titleRes = R.string.doctor_check_network_title,
            detailRes = detailRes,
            detailArgs = if (transport == NetworkTransport.WIFI) {
                listOf(context.getString(bandName))
            } else {
                emptyList()
            },
            fixRes = fixRes,
        )
    }

    private suspend fun subnetItem(hostAddress: String?): CheckItem {
        val local = withContext(Dispatchers.IO) {
            runCatching { currentIpv4(context) }.getOrNull()
        }
        val same = if (local != null && hostAddress != null) {
            sameSubnet(local.address, local.prefixLength, hostAddress)
        } else {
            null
        }
        val status = DoctorRules.subnetStatus(same, hostAddressKnown = hostAddress != null)
        return when {
            hostAddress == null -> CheckItem(
                id = DoctorChecks.SUBNET,
                status = status,
                titleRes = R.string.doctor_check_subnet_title,
                detailRes = R.string.doctor_check_subnet_skipped,
            )

            local == null -> CheckItem(
                id = DoctorChecks.SUBNET,
                status = status,
                titleRes = R.string.doctor_check_subnet_title,
                detailRes = R.string.doctor_check_subnet_no_local,
                fixRes = R.string.doctor_check_subnet_fix,
            )

            else -> CheckItem(
                id = DoctorChecks.SUBNET,
                status = status,
                titleRes = R.string.doctor_check_subnet_title,
                detailRes = if (same == true) {
                    R.string.doctor_check_subnet_pass
                } else {
                    R.string.doctor_check_subnet_fail
                },
                detailArgs = listOf(local.address, hostAddress),
                fixRes = if (same == true) null else R.string.doctor_check_subnet_fix,
            )
        }
    }

    private fun consoleItem(hostState: HostState?, hostKnown: Boolean): CheckItem {
        val status = DoctorRules.consoleStatus(hostState, hostKnown)
        val detailRes = when {
            !hostKnown -> R.string.doctor_check_console_skipped
            hostState == HostState.READY -> R.string.doctor_check_console_ready
            hostState == HostState.STANDBY -> R.string.doctor_check_console_standby
            else -> R.string.doctor_check_console_missing
        }
        val fixRes = when (status) {
            CheckStatus.WARN -> R.string.doctor_check_console_fix_standby
            CheckStatus.FAIL -> R.string.doctor_check_console_fix_missing
            else -> null
        }
        return CheckItem(
            id = DoctorChecks.CONSOLE,
            status = status,
            titleRes = R.string.doctor_check_console_title,
            detailRes = detailRes,
            fixRes = fixRes,
        )
    }

    private suspend fun rttItem(hostAddress: String?): CheckItem {
        // 連續掉 [RttProbe.UNREACHABLE_STREAK] 次就提前結束（10 §3 P2-8）：主機關機或位址已經換掉
        // 時，預設的十次會實打實吃滿十秒，而第 7 項（VPN）要等這一項的結論才算得出來，
        // 等於整份報告都被一台不在的主機擋住。連掉三次已經足夠說「這台不可達」。
        //
        // R2 時這段提前結束是在醫生這邊自己拆成十次單發再重新統計的；R3 把它搬進
        // core-net 的 `probeRtt` 本體（10 §4 R3），醫生只給參數——統計口徑（尤其抖動是
        // 相鄰兩次的差）只能有一份，兩邊各算一次遲早會對不上。
        val sample: RttSample? = if (hostAddress == null) {
            null
        } else {
            runCatching {
                probeRtt(hostAddress, earlyExitAfterMisses = RttProbe.UNREACHABLE_STREAK)
            }.getOrNull()
        }
        // 「掉 n／N」的 N 要用**實際**探測次數，否則提前結束時會顯示成「掉 3／10」
        val attempts = sample?.attempts ?: RttProbe.DEFAULT_ATTEMPTS
        val status = DoctorRules.rttStatus(sample, attempts)
        if (sample == null) {
            return CheckItem(
                id = DoctorChecks.RTT,
                status = status,
                titleRes = R.string.doctor_check_rtt_title,
                detailRes = R.string.doctor_check_rtt_skipped,
            )
        }
        if (status == CheckStatus.FAIL) {
            return CheckItem(
                id = DoctorChecks.RTT,
                status = status,
                titleRes = R.string.doctor_check_rtt_title,
                detailRes = R.string.doctor_check_rtt_lost,
                fixRes = R.string.doctor_check_rtt_fix_lost,
            )
        }
        return CheckItem(
            id = DoctorChecks.RTT,
            status = status,
            titleRes = R.string.doctor_check_rtt_title,
            detailRes = R.string.doctor_check_rtt_detail,
            // 模板的後兩個佔位是 %d，這裡必須給 Int：給字串會在 String.format 當場丟
            // IllegalFormatConversionException（配對完成、RTT 測得到時必中）。
            detailArgs = listOf(
                format(sample.avg),
                format(sample.jitter),
                sample.lossCount,
                attempts,
            ),
            fixRes = if (status == CheckStatus.WARN) R.string.doctor_check_rtt_fix_slow else null,
            value = context.getString(R.string.doctor_value_ms, format(sample.avg)),
        )
    }

    private suspend fun bandwidthItem(): CheckItem {
        val link = withContext(Dispatchers.IO) {
            runCatching { currentLinkBandwidth(context) }.getOrNull()
        }
        val down = link?.downstreamMbps
        val status = DoctorRules.bandwidthStatus(down)
        if (down == null) {
            return CheckItem(
                id = DoctorChecks.BANDWIDTH,
                status = status,
                titleRes = R.string.doctor_check_bandwidth_title,
                detailRes = R.string.doctor_check_bandwidth_skipped,
            )
        }
        val up = link.upstreamMbps
        return CheckItem(
            id = DoctorChecks.BANDWIDTH,
            status = status,
            titleRes = R.string.doctor_check_bandwidth_title,
            detailRes = R.string.doctor_check_bandwidth_detail,
            detailArgs = listOf(format(down), up?.let(::format) ?: UNKNOWN_VALUE),
            fixRes = if (status == CheckStatus.WARN) R.string.doctor_check_bandwidth_fix else null,
        )
    }

    /**
     * VPN 那一列。主機連不到、而且人不在主機區網時才去試綁一次實體網路（[VpnBypassProbe]）：
     * 連得到就是家用 VPN 的正規用法；在家時走本地串流、根本不繞過（見 [DoctorRules.vpnVerdict]）。
     * 兩種情況給不給繞都不影響結論，沒必要多開一個 socket。
     */
    private suspend fun vpnItem(isVpn: Boolean, hostReachable: Boolean, mayBeHome: Boolean): CheckItem {
        val bypassAllowed = if (isVpn && !hostReachable && !mayBeHome) vpnBypassAllowed() else null
        val verdict = DoctorRules.vpnVerdict(isVpn, hostReachable, bypassAllowed, onHostLan = mayBeHome)
        val status = DoctorRules.vpnStatus(verdict)
        val detailRes = when (verdict) {
            DoctorRules.VpnVerdict.NONE -> R.string.doctor_check_vpn_pass
            // VPN 開著而主機連得到：這正是路徑 C 的用法，不報警（07 §5.3）
            DoctorRules.VpnVerdict.TUNNEL_REACHES_HOST -> R.string.doctor_check_vpn_tunnel
            DoctorRules.VpnVerdict.BYPASS_OK -> R.string.doctor_check_vpn_bypass_ok
            DoctorRules.VpnVerdict.BYPASS_BLOCKED -> R.string.doctor_check_vpn_bypass_blocked
            DoctorRules.VpnVerdict.BLOCKING -> R.string.doctor_check_vpn_fail
        }
        val fixRes = when (verdict) {
            DoctorRules.VpnVerdict.BYPASS_BLOCKED -> R.string.doctor_check_vpn_bypass_fix
            DoctorRules.VpnVerdict.BLOCKING -> R.string.doctor_check_vpn_fix
            else -> null
        }
        return CheckItem(
            id = DoctorChecks.VPN,
            status = status,
            titleRes = R.string.doctor_check_vpn_title,
            detailRes = detailRes,
            fixRes = fixRes,
            // 修法的後半句是「到設定填 PSN 連線代理」，按鈕直接帶過去
            action = if (verdict == DoctorRules.VpnVerdict.BYPASS_BLOCKED) CheckAction.OPEN_SETTINGS else null,
        )
    }

    /**
     * VPN 給不給遠端串流繞過；判斷不出來回 null。
     *
     * 試綁說「給」還不夠：正式連線另外受 Remote Config `remote_vpn_bypass_enabled` 管，
     * 後台關掉時串流其實不會繞，這時不能對使用者說「會自動繞過」，退回 null 走舊的說法。
     */
    private suspend fun vpnBypassAllowed(): Boolean? {
        val check = withTimeoutOrNull(VPN_BYPASS_TIMEOUT_MS) {
            runCatching { vpnBypassProbe.check() }.getOrNull()
        } ?: return null
        return when (check.bypassAllowed) {
            true -> if (runCatching { routes.bypassNetwork() }.getOrNull() != null) true else null
            false -> false
            null -> null
        }
    }

    /** PlayStation Network 連線：照目前的路由與代理設定碰一下 PSN 的兩類主機。 */
    private fun psnReachItem(result: PsnReachResult?): CheckItem {
        if (result == null) {
            return CheckItem(
                id = DoctorChecks.PSN_REACH,
                status = CheckStatus.SKIPPED,
                titleRes = R.string.doctor_check_psn_title,
                detailRes = R.string.doctor_check_psn_skipped,
            )
        }
        val status = DoctorRules.psnReachStatus(result.verdict)
        val viaProxy = result.proxy != null
        val detailRes = when (result.verdict) {
            PsnReachVerdict.OK ->
                if (viaProxy) R.string.doctor_check_psn_pass_proxy else R.string.doctor_check_psn_pass
            PsnReachVerdict.SLOW -> R.string.doctor_check_psn_slow
            PsnReachVerdict.FAIL ->
                if (viaProxy) R.string.doctor_check_psn_fail_proxy else R.string.doctor_check_psn_fail
        }
        val issue = status == CheckStatus.WARN || status == CheckStatus.FAIL
        return CheckItem(
            id = DoctorChecks.PSN_REACH,
            status = status,
            titleRes = R.string.doctor_check_psn_title,
            detailRes = detailRes,
            // 已經設了代理還不通，多半是代理 App 沒開或埠填錯；沒設代理就是叫人去設
            fixRes = when {
                !issue -> null
                viaProxy -> R.string.doctor_check_psn_fix_proxy
                else -> R.string.doctor_check_psn_fix
            },
            // 連不上時耗時是逾時值，印出來只會誤導，只在通的時候給
            value = if (result.verdict == PsnReachVerdict.FAIL) {
                null
            } else {
                context.getString(R.string.doctor_value_ms, result.slowestMs.toString())
            },
            action = if (issue) CheckAction.OPEN_SETTINGS else null,
        )
    }

    // ---- 主機網路（主機那一側）--------------------------------------------

    /**
     * 主機網路三項。
     *
     * 前面 UPnP、NAT、公網 IPv4 三項量的都是**手機當下所在**的網路；人在外面時那是咖啡店的路由器，
     * 跟主機無關。這三項講的是主機家裡那一側：確定手機在主機區網上時（[atHome]，見
     * [DoctorRules.shouldMeasureHome]）把這一輪的量測記成主機的網路，其餘時候讀之前存下的檔案——
     * 上次在家量的，或遠端連線時主機自己回報的。判讀全在 [HostReachabilityEvaluator]。
     *
     * 在家又沒開 VPN 時，第 10 到 12 項探的就是家裡這台路由器，直接拿 [router] 與 [nat] 組快照，
     * 不再把 SSDP 與 STUN 各跑一遍。開著 VPN 時那兩份結果不能用（STUN 問到的是 VPN 出口），
     * 才交給 [HostNetworkProfiler] 綁實體網路重量。
     */
    private suspend fun hostNetworkChecks(
        target: StoredHostSummary?,
        atHome: Boolean,
        vpnActive: Boolean,
        router: UpnpProbe?,
        nat: NatProfile?,
    ) {
        if (target == null) {
            DoctorChecks.HostNetwork.forEach { id ->
                emit(
                    id,
                    CheckItem(
                        id = id,
                        status = CheckStatus.SKIPPED,
                        titleRes = DoctorChecks.titleOf(id),
                        detailRes = R.string.doctor_check_console_skipped,
                    ),
                )
            }
            return
        }
        if (atHome && vpnActive) {
            withTimeoutOrNull(HOST_MEASURE_TIMEOUT_MS) {
                runCatching { hostProfiler.measureHome(target.hostId, force = true) }.getOrNull()
            }
        } else if (atHome) {
            HostNetworkProfiler.snapshotOf(System.currentTimeMillis(), router, nat)?.let { snapshot ->
                withContext(Dispatchers.IO) { runCatching { hostProfiles.recordHome(target.hostId, snapshot) } }
            }
        }
        val now = System.currentTimeMillis()
        val profile = withContext(Dispatchers.IO) { runCatching { hostProfiles.get(target.hostId) }.getOrNull() }
        val reach = HostReachabilityEvaluator.evaluate(profile, now)
        val measured = reach.measuredAtMillis?.let { relativeTime(it, now) }

        emit(DoctorChecks.HOST_PUBLIC_ADDRESS, hostPublicAddressItem(reach, measured))
        emit(DoctorChecks.HOST_ROUTER_UPNP, hostRouterUpnpItem(reach, measured))
        emit(DoctorChecks.HOST_NAT_BEHAVIOR, hostNatBehaviorItem(reach, measured))
    }

    private fun hostPublicAddressItem(reach: HostReachability, measured: String?): CheckItem {
        val status = DoctorRules.hostPublicAddressStatus(reach.publicAddress, reach.overall)
        return when (reach.publicAddress) {
            PublicAddressStatus.OK -> hostItem(
                DoctorChecks.HOST_PUBLIC_ADDRESS, status, R.string.doctor_check_host_public_ok, measured,
            )
            PublicAddressStatus.CGNAT -> hostItem(
                DoctorChecks.HOST_PUBLIC_ADDRESS, status, R.string.doctor_check_host_public_cgnat, measured,
                fixRes = R.string.doctor_check_host_public_cgnat_fix,
            )
            PublicAddressStatus.DOUBLE_NAT -> hostItem(
                DoctorChecks.HOST_PUBLIC_ADDRESS, status, R.string.doctor_check_host_public_double_nat, measured,
                fixRes = R.string.doctor_check_host_public_double_nat_fix,
            )
            PublicAddressStatus.UNKNOWN -> hostUnknownItem(DoctorChecks.HOST_PUBLIC_ADDRESS)
        }
    }

    private fun hostRouterUpnpItem(reach: HostReachability, measured: String?): CheckItem {
        val status = DoctorRules.hostRouterUpnpStatus(reach.routerUpnp)
        return when (reach.routerUpnp) {
            RouterUpnpStatus.OK -> hostItem(
                DoctorChecks.HOST_ROUTER_UPNP, status, R.string.doctor_check_host_upnp_ok, measured,
            )
            RouterUpnpStatus.OFF -> hostItem(
                DoctorChecks.HOST_ROUTER_UPNP, status, R.string.doctor_check_host_upnp_off, measured,
                fixRes = R.string.doctor_check_host_upnp_fix,
                action = CheckAction.OPEN_PORT_FORWARD,
            )
            RouterUpnpStatus.UNKNOWN -> hostUnknownItem(DoctorChecks.HOST_ROUTER_UPNP)
        }
    }

    private fun hostNatBehaviorItem(reach: HostReachability, measured: String?): CheckItem {
        val status = DoctorRules.hostNatBehaviorStatus(reach.natBehavior, reach.overall)
        return when (reach.natBehavior) {
            NatBehaviorStatus.OK -> hostItem(
                DoctorChecks.HOST_NAT_BEHAVIOR, status, R.string.doctor_check_host_nat_ok, measured,
            )
            NatBehaviorStatus.STRICT -> hostItem(
                DoctorChecks.HOST_NAT_BEHAVIOR, status, R.string.doctor_check_host_nat_strict, measured,
                fixRes = R.string.doctor_check_host_nat_fix,
                action = CheckAction.OPEN_PORT_FORWARD,
            )
            NatBehaviorStatus.UNKNOWN -> hostUnknownItem(DoctorChecks.HOST_NAT_BEHAVIOR)
        }
    }

    /**
     * 有結論的主機網路列：說明後面接「上次量測：幾小時前」。
     *
     * 這三項讀的可能是幾天前的資料（評估器收到一個月），不講時間的話，使用者改完路由器回來
     * 看到同一個紅燈，會以為改了沒用；講了他就知道要回家重量一次。
     */
    private fun hostItem(
        id: String,
        status: CheckStatus,
        detailRes: Int,
        measured: String?,
        fixRes: Int? = null,
        action: CheckAction? = null,
    ): CheckItem = CheckItem(
        id = id,
        status = status,
        titleRes = DoctorChecks.titleOf(id),
        detailRes = if (measured == null) detailRes else R.string.doctor_check_host_detail_measured,
        detailArgs = if (measured == null) emptyList() else listOf(context.getString(detailRes), measured),
        fixRes = fixRes,
        action = action,
    )

    /** 沒量過（或資料太舊被評估器丟掉）：不亮燈，告訴人怎樣才量得到。 */
    private fun hostUnknownItem(id: String): CheckItem = CheckItem(
        id = id,
        status = CheckStatus.SKIPPED,
        titleRes = DoctorChecks.titleOf(id),
        detailRes = R.string.doctor_check_host_unknown,
    )

    /** 「3 小時前」這種相對時間，跟主機管理頁的「上次連線」同一套系統格式。時間戳在未來的當作剛剛。 */
    private fun relativeTime(atMillis: Long, nowMillis: Long): String =
        DateUtils.getRelativeTimeSpanString(
            atMillis.coerceAtMost(nowMillis),
            nowMillis,
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()

    private suspend fun bluetoothItem(): CheckItem {
        val bluetooth = withContext(Dispatchers.IO) {
            runCatching { currentBluetoothStatus(context) }.getOrNull()
        }
        val enabled = bluetooth?.enabled == true
        val pad = bluetooth?.gamepadConnected == true
        // 干擾的前提是 Wi-Fi 也在 2.4GHz；量不到頻段時（UNKNOWN）不報干擾，
        // 寧可少一個黃燈，也不要再給出與情境無關的建議（一-6）
        val wifi24 = withContext(Dispatchers.IO) {
            runCatching { currentWifiBand(context) }.getOrDefault(WifiBand.UNKNOWN).isCrowded
        }
        val status = DoctorRules.bluetoothStatus(enabled, pad, wifi24)
        val detailRes = when {
            !enabled -> R.string.doctor_check_bluetooth_off
            pad -> R.string.doctor_check_bluetooth_pad
            wifi24 -> R.string.doctor_check_bluetooth_idle
            else -> R.string.doctor_check_bluetooth_5ghz
        }
        return CheckItem(
            id = DoctorChecks.BLUETOOTH,
            status = status,
            titleRes = R.string.doctor_check_bluetooth_title,
            detailRes = detailRes,
            fixRes = if (status == CheckStatus.WARN) R.string.doctor_check_bluetooth_fix else null,
        )
    }

    /**
     * 探索一次：廣播與單播（上次位址）一起跑，見 [findOnLan]。逾時或原生層失敗都回 null。
     *
     * @param needBroadcast VPN 開著時為 true：單播先到也要等廣播，才知道人是不是真的在家
     */
    private suspend fun discover(target: StoredHostSummary, needBroadcast: Boolean): LanSighting? =
        runCatching { findOnLan(target, needBroadcast) }.getOrNull()

    /** 第 3 項的結論翻回三態：綠燈＝同網段，紅燈＝不同，其餘（沒位址、讀不到手機位址）＝不知道。 */
    private fun CheckItem.sameLan(): Boolean? = when (status) {
        CheckStatus.PASS -> true
        CheckStatus.FAIL -> false
        else -> null
    }

    private fun format(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private companion object {
        /** NAT 探測的單次 STUN 逾時；見 [natProbe]。 */
        const val NAT_PROBE_TIMEOUT_MS = 1_000

        /**
         * UPnP 探索的硬上限（10 §3 P2-1）。SSDP 廣播正常一兩秒就有回應；超過就是這個
         * 網路上沒有會回話的 IGD，繼續等只是讓使用者盯著轉圈。
         */
        const val UPNP_TIMEOUT_MS = 3_000L

        /**
         * 整段 NAT 探測的硬上限（10 §3 P2-1）。三台伺服器加三次埠分配取樣，各有 1 秒
         * 單次逾時與一次重傳，正常遠低於這個數；到頂就當「這一項量不到」。
         */
        const val NAT_TIMEOUT_MS = 8_000L

        /** 查 PSN 開關的上限：token 可能要刷新一次，再加一趟主機清單。 */
        const val REMOTE_PLAY_TIMEOUT_MS = 8_000L

        /**
         * PSN 可達性探測的上限。兩個端點併行，每個端點的連線與讀取各有 8 秒逾時（`PsnReachProbe`），
         * 最壞約 16 秒才會自己回 FAIL；外層比它短的話，真的連不上反而先被這裡截成 SKIPPED（「沒測」），
         * 大陸使用者最需要看到的紅燈就不見了。再留兩秒給代理設定的讀取。
         *
         * 這項一開始就在背景跑，等到第 13 項時多半已經跑了十幾秒，放寬不太會拖慢整份報告。
         */
        const val PSN_REACH_TIMEOUT_MS = 18_000L

        /** VPN 繞過試綁只是開一個 UDP socket 綁一下，正常幾毫秒；卡住就當不知道。 */
        const val VPN_BYPASS_TIMEOUT_MS = 2_000L

        /**
         * 開著 VPN 在家時重量主機網路的上限。量測本身控制在 10 秒內（`HostNetworkProfiler.BUDGET_MS`），
         * 再留兩秒給首頁那邊剛好也在量時的排隊；到頂就讀現有的檔案。
         */
        const val HOST_MEASURE_TIMEOUT_MS = 12_000L

        const val UNKNOWN_VALUE = "?"
        const val SUMMARY_TIME_FORMAT = "yyyy-MM-dd'T'HH:mm'Z'"
    }
}

/**
 * 十八項檢測的識別字與順序（01 §4.5 表的本地項目加上 v2、PSN 連線、帳號、外接顯示、裝置能力，
 * 以及最後的主機網路三項）。
 *
 * `console_link`（主機有線或無線）19 C8 移除；報告摘要行與埋點用的是 id，不要把這個 id 挪作他用。
 */
object DoctorChecks {

    /**
     * 裝置能力（17 D4，本地即判、不打網路）：記憶體與硬體 H.264 解碼器。
     *
     * 排在最前面：它是唯一一項「使用者換個網路也不會變」的結論，而且不用等任何 I/O，
     * 一按下去就有答案；讓人先看到一列綠燈（或黃燈），再等後面的網路項慢慢跑。
     */
    const val DEVICE_CAPABILITY = "device_capability"
    const val NETWORK = "phone_network"
    const val SUBNET = "same_subnet"
    const val CONSOLE = "console_state"

    /** 主機上的「啟用遠端遊玩」（二-12 回歸）。 */
    const val REMOTE_PLAY = "console_remote_play"
    const val RTT = "rtt"
    const val BANDWIDTH = "bandwidth"
    const val VPN = "vpn"
    const val BLUETOOTH = "bluetooth"

    // v2（07 §6）
    const val UPNP = "upnp"
    const val NAT_TYPE = "nat_type"
    const val PUBLIC_IPV4 = "public_ipv4"

    /** PlayStation Network 連得到嗎（依目前的路由與代理設定）；大陸等地區遠端連不上多半卡在這裡。 */
    const val PSN_REACH = "psn_reach"

    // 帳號狀態（本地可判，不需要網路）：二-12 的「配對成功卻連不上」常常是這一項
    const val ACCOUNT = "account"

    /** 外接顯示（13 §5.4，本地可判）：回答「線插了但 app 沒反應」。 */
    const val EXTERNAL_DISPLAY = "external_display"

    // 主機網路（主機那一側，不是手機當下所在的網路）：判讀在 HostReachabilityEvaluator
    const val HOST_PUBLIC_ADDRESS = "host_public_address"
    const val HOST_ROUTER_UPNP = "host_router_upnp"
    const val HOST_NAT_BEHAVIOR = "host_nat_behavior"

    /** 「主機網路」區的項目；畫面在第一項前面加分區標題，所以它們必須排在 [Order] 最後、連在一起。 */
    val HostNetwork: List<String> = listOf(HOST_PUBLIC_ADDRESS, HOST_ROUTER_UPNP, HOST_NAT_BEHAVIOR)

    /** 顯示順序，同時是報告裡的編號順序。 */
    val Order: List<String> = listOf(
        DEVICE_CAPABILITY,
        NETWORK, SUBNET, CONSOLE, REMOTE_PLAY, RTT, BANDWIDTH, VPN, BLUETOOTH,
        UPNP, NAT_TYPE, PUBLIC_IPV4, PSN_REACH, ACCOUNT, EXTERNAL_DISPLAY,
    ) + HostNetwork

    private val Titles: Map<String, Int> = mapOf(
        DEVICE_CAPABILITY to R.string.doctor_check_device_title,
        NETWORK to R.string.doctor_check_network_title,
        SUBNET to R.string.doctor_check_subnet_title,
        CONSOLE to R.string.doctor_check_console_title,
        REMOTE_PLAY to R.string.doctor_check_remote_play_title,
        RTT to R.string.doctor_check_rtt_title,
        BANDWIDTH to R.string.doctor_check_bandwidth_title,
        VPN to R.string.doctor_check_vpn_title,
        BLUETOOTH to R.string.doctor_check_bluetooth_title,
        UPNP to R.string.doctor_check_upnp_title,
        NAT_TYPE to R.string.doctor_check_nat_title,
        PUBLIC_IPV4 to R.string.doctor_check_public_ip_title,
        PSN_REACH to R.string.doctor_check_psn_title,
        ACCOUNT to R.string.doctor_check_account_title,
        EXTERNAL_DISPLAY to R.string.doctor_check_external_display_title,
        HOST_PUBLIC_ADDRESS to R.string.doctor_check_host_public_title,
        HOST_ROUTER_UPNP to R.string.doctor_check_host_upnp_title,
        HOST_NAT_BEHAVIOR to R.string.doctor_check_host_nat_title,
    )

    /** 項目標題；佔位列與結果列共用，標題只在這裡寫一次。 */
    fun titleOf(id: String): Int = Titles.getValue(id)

    /** 還沒跑完的十八列佔位，狀態 SKIPPED 在畫面上顯示為 PENDING。 */
    fun pending(): List<CheckItem> = Order.map { id ->
        CheckItem(
            id = id,
            status = CheckStatus.SKIPPED,
            titleRes = Titles.getValue(id),
            detailRes = R.string.doctor_detail_pending,
        )
    }
}
