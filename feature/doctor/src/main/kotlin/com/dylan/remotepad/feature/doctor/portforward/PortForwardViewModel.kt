package com.dylan.remotepad.feature.doctor.portforward

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.PortForwardRecord
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.onSameLan
import com.dylan.remotepad.core.net.stun.NatRules
import com.dylan.remotepad.core.net.upnp.UpnpEntry
import com.dylan.remotepad.core.net.upnp.UpnpMapReport
import com.dylan.remotepad.core.net.upnp.UpnpMapper
import com.dylan.remotepad.core.net.upnp.UpnpPorts
import com.dylan.remotepad.core.net.upnp.UpnpProbe
import com.dylan.remotepad.feature.doctor.DoctorRoutes
import com.dylan.remotepad.feature.doctor.R
import com.dylan.remotepad.feature.doctor.checkOnHostLan
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 映射那一列的狀態。 */
enum class MappingState { IDLE, BUSY, MAPPED, UNMAPPED, FAILED }

data class PortForwardUiState(
    val loading: Boolean = true,
    /** 目前選中的主機；沒有主機時整頁只剩手動說明。 */
    val host: StoredHostSummary? = null,
    val hostAddress: String = "",
    val ipv4: String = "",
    val ipv4Valid: Boolean = true,
    /** 路由器閘道的探測結果。 */
    val probe: UpnpProbe? = null,
    val mapping: MappingState = MappingState.IDLE,
    val entries: List<UpnpEntry> = emptyList(),
    val leaseSeconds: Int = UpnpMapper.DEFAULT_LEASE_SECONDS,
    /**
     * 上一次動作回報的「有沒有找到閘道」。
     *
     * 與 [probe] 分開存，是因為映射報告與探測報告是兩個型別；映射之後不去硬湊一個
     * [UpnpProbe] 出來（那個型別的欄位會隨 core 演進），只留下 UI 真正需要的那一個布林。
     */
    val reportGatewayFound: Boolean? = null,
    /** 本機記得「這台主機映射過」（10 §2 P1-4）：決定「移除映射」要不要顯示。 */
    val hasRecord: Boolean = false,
    /** Remote Config 的 UPnP 總開關（04 §4.6、10 §2 P1-11）；關掉時只剩手動清單。 */
    val upnpEnabled: Boolean = true,
    /** 路由器只吃永久租期，映射不會自己過期（10 §2 P1-3）。 */
    val permanentLease: Boolean = false,
    /**
     * 手機是否確定站在主機的區網上；null 代表還在判斷（探索要幾秒），或沒有已配對主機可探索、
     * 而手動填的位址又判斷不出網段。
     *
     * UPnP 映射是對「手機現在這個網路的路由器」下指令：不在主機那個區網時，
     * 映射會加到別人的路由器上，指向一個那邊根本不存在的位址；撤銷也一樣是去刪別人路由器上的東西。
     * false 時畫面把映射與撤銷按鈕都停用。
     */
    val sameLan: Boolean? = null,
    /** 上一個動作的結果訊息。 */
    @param:StringRes val messageRes: Int? = null,
) {
    val ports get() = UpnpPorts.forConsole(host?.isPs5 ?: true)

    /** 有沒有找到可用的閘道；null 代表還沒探測。 */
    val gatewayAvailable: Boolean? get() = probe?.available ?: reportGatewayFound

    /** 手動摘要用的文字。 */
    val summary: String get() = UpnpPorts.summary(host?.isPs5 ?: true, hostAddress)

    /** 「移除映射」要不要顯示（見 [PortForwardRules.showRemove]）。 */
    val showRemove: Boolean get() = PortForwardRules.showRemove(hasRecord, entries.isNotEmpty())
}

/**
 * 埠轉發頁的純判定，抽出來是為了能在 JVM 單測直接驗：這兩個判斷錯了會讓使用者
 * 要嘛每次進頁都白打一次路由器，要嘛永遠找不到「移除映射」那顆按鈕。
 */
object PortForwardRules {

    /**
     * 進頁要不要自動續期一次（07 §4.1 的 2026-09-13 修正、10 §2 P1-4）。
     *
     * 五個條件缺一不可：
     * ① 本機記得映射過，而且 ② 記的就是現在這一台——對別台的紀錄自動續期等於把埠
     *    指到錯的機器上；
     * ③ Remote Config 的 UPnP 開關是開的（10 §2 P1-11）；
     * ④ 這次探測真的找到閘道——換了 Wi-Fi 之後在別人家的路由器上自動加映射是不能做的事；
     * ⑤ 手機確定跟主機在同一個區網。④ 擋不住「別人家的路由器也有 UPnP」：咖啡店、朋友家的
     *    路由器一樣會回應探索，只看 ④ 就會在那裡加一組指向主機區網位址的映射。網段相同也不夠
     *    （咖啡店多半也是 192.168.1.0/24），要主機本身回了區網探索才算，見 `confirmedOnHostLan`。
     *    判斷不出來（null）也不續。
     */
    fun shouldAutoRenew(
        recordHostId: String?,
        currentHostId: String?,
        upnpEnabled: Boolean,
        gatewayAvailable: Boolean,
        sameLan: Boolean?,
    ): Boolean = upnpEnabled &&
        gatewayAvailable &&
        sameLan == true &&
        currentHostId != null &&
        recordHostId == currentHostId

    /**
     * 「移除映射」要不要顯示（10 §2 P1-4）。
     *
     * 原本只看本次 `entries`，於是重開頁面之後按鈕就消失了，使用者留下一組自己再也
     * 刪不掉的洞。只要本機記得映射過就顯示——撤銷一組已經過期的映射是無害的
     * （路由器對不存在的映射回 714，`UpnpMapper` 會當成成功）。
     */
    fun showRemove(hasRecord: Boolean, hasEntries: Boolean): Boolean = hasRecord || hasEntries
}

/**
 * UPnP 一鍵映射與手動埠轉發（07 §4.1、§4.2）。
 *
 * 兩件事放在同一頁，因為它們是同一個問題的兩種解法：路由器支援 UPnP 就一鍵做完，
 * 不支援就照著下面的清單自己設。分兩頁只會讓使用者在「UPnP 不行」之後還要再找一次。
 *
 * 這裡不是連線醫生：醫生的報告是「診斷」，這一頁是「修」。入口從醫生的 UPnP 那一列進來，
 * 也從設定頁的「路由器埠轉發」那一列進來。
 */
@HiltViewModel
class PortForwardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hosts: HostRepository,
    private val mapper: UpnpMapper,
    private val network: NetworkPreferences,
    private val onboarding: OnboardingPreferences,
    private val remoteConfig: AppRemoteConfig,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val requestedHostId: String? =
        savedStateHandle.get<String>(DoctorRoutes.ARG_HOST)?.takeIf { it.isNotBlank() }

    private val _uiState = MutableStateFlow(PortForwardUiState())
    val uiState: StateFlow<PortForwardUiState> = _uiState.asStateFlow()

    /** 本機記得的上一次映射；`null` 表示沒有紀錄或已經撤銷。 */
    private var record: PortForwardRecord? = null

    init {
        viewModelScope.launch {
            val host = resolveHost()
            val address = host?.lastAddress.orEmpty()
            record = runCatching { network.portForwardRecord.first() }.getOrNull()
            val upnpEnabled = remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_UPNP_ENABLED, true)
            _uiState.value = _uiState.value.copy(
                loading = false,
                host = host,
                hostAddress = address,
                ipv4 = address,
                ipv4Valid = address.isEmpty() || NatRules.parseIpv4(address) != null,
                hasRecord = record?.hostId == host?.hostId && host != null,
                upnpEnabled = upnpEnabled,
            )
            // 開關關掉時連探索都不做：SSDP 廣播在某些韌體上會拖很久（10 §2 P1-11）
            if (!upnpEnabled) return@launch
            // 主機探索（最多 3 秒）與閘道探測併行；畫面先出來，按鈕在判斷完之前照常可按，
            // 按下去那一刻 mapNow 會自己再判斷一次
            val sameLan = coroutineScope {
                val lan = async { checkLan(host, address) }
                runProbe()
                lan.await()
            }
            publishSameLan(sameLan)
            if (
                PortForwardRules.shouldAutoRenew(
                    recordHostId = record?.hostId,
                    currentHostId = host?.hostId,
                    upnpEnabled = upnpEnabled,
                    gatewayAvailable = _uiState.value.gatewayAvailable == true,
                    sameLan = sameLan,
                )
            ) {
                // 07 §4.1：租期 24 小時，隔天再打開 app 時映射早就沒了。進頁續一次，
                // 使用者不必先發現「連不上」才想到要回這一頁按按鈕。
                mapNow()
            }
        }
    }

    /**
     * 帶進來的主機優先，其次上次連線的主機，再其次資料庫裡第一台。
     *
     * 與 `DoctorViewModel.resolveHost()` 同一套規則：從醫生那一列進來時兩頁講的必須是
     * 同一台主機，否則診斷說 A、映射做到 B。
     */
    private suspend fun resolveHost(): StoredHostSummary? = runCatching {
        val stored = hosts.listHosts()
        if (stored.isEmpty()) return@runCatching null
        val wanted = requestedHostId ?: onboarding.lastHostId.firstOrNull()
        stored.firstOrNull { it.hostId == wanted } ?: stored.first()
    }.getOrNull()

    fun onAddressChange(value: String) {
        // 用 NatRules.parseIpv4 而不是數點數（10 §3 P2-5）：`1.2.3.999` 有三個點但不是位址，
        // 放它過去只會讓路由器在使用者按下按鈕之後才拒絕
        val trimmed = value.trim()
        _uiState.value = _uiState.value.copy(
            ipv4 = value,
            hostAddress = trimmed,
            ipv4Valid = trimmed.isEmpty() || NatRules.parseIpv4(trimmed) != null,
        )
    }

    fun selectHost(hostId: String) {
        viewModelScope.launch {
            val host = hosts.listHosts().firstOrNull { it.hostId == hostId }
            val address = host?.lastAddress.orEmpty()
            _uiState.value = _uiState.value.copy(
                host = host,
                sameLan = null,
                hostAddress = address,
                ipv4 = address,
                ipv4Valid = address.isEmpty() || NatRules.parseIpv4(address) != null,
                entries = emptyList(),
                mapping = MappingState.IDLE,
                // 紀錄是綁主機的：換一台就不能再宣稱「這台映射過」
                hasRecord = record?.hostId == host?.hostId && host != null,
                messageRes = null,
            )
            if (_uiState.value.upnpEnabled) publishSameLan(checkLan(host, address))
        }
    }

    /** 只探測，不動映射。進頁面時自動跑一次。 */
    fun probe() {
        viewModelScope.launch { runProbe() }
    }

    private suspend fun runProbe() {
        val probe = runCatching { mapper.probe() }.getOrNull()
        _uiState.value = _uiState.value.copy(probe = probe)
    }

    /**
     * 一鍵映射：把這個世代需要的埠全部指到主機的區網位址。
     *
     * 也是「重新續期」走的同一條路：租期是 24 小時，而 UPnP 的 AddPortMapping 對同一個埠
     * 是覆蓋語意，重複呼叫不會在路由器上累積出多條映射，所以「續期」就是再映射一次。
     */
    fun mapNow() {
        val state = _uiState.value
        if (state.mapping == MappingState.BUSY) return
        if (!state.upnpEnabled) return
        if (!state.ipv4Valid || state.hostAddress.isBlank()) {
            _uiState.value = state.copy(messageRes = R.string.doctor_port_address_invalid)
            return
        }
        _uiState.value = state.copy(mapping = MappingState.BUSY, messageRes = null)
        viewModelScope.launch {
            // 按下去那一刻再判斷一次：進頁之後使用者可能換了 Wi-Fi。有已配對主機時要它回了區網探索
            // 才算在家（主機關機、探索不到時也擋：寧可回家開機再按，不要在別人的路由器上開洞）；
            // 沒有主機、只有手填位址時退回比網段，只擋「確定不同網段」。
            // 自動續期那邊則是判斷不出來也不做（見 PortForwardRules.shouldAutoRenew）
            if (!passLanGuard(state)) return@launch
            val report = runCatching {
                mapper.mapAll(isPs5 = state.host?.isPs5 ?: true, internalAddress = state.hostAddress)
            }.getOrNull()
            applyReport(report, successRes = R.string.doctor_port_mapped, mapped = true)
            if (report?.allMapped == true) rememberMapping(state.host?.hostId)
        }
    }

    /**
     * 撤銷所有映射。
     *
     * 跟 [mapNow] 同一道守衛：DeletePortMapping 一樣是對「手機現在這個網路的路由器」下指令，
     * 在咖啡店按下去刪的是別人路由器上的同號埠映射，成功之後還會把本機紀錄清掉，
     * 家裡那組真正的洞反而再也找不到入口關。
     */
    fun unmapAll() {
        val state = _uiState.value
        if (state.mapping == MappingState.BUSY) return
        _uiState.value = state.copy(mapping = MappingState.BUSY, messageRes = null)
        viewModelScope.launch {
            if (!passLanGuard(state)) return@launch
            val report = runCatching { mapper.unmapAll(isPs5 = state.host?.isPs5 ?: true) }.getOrNull()
            applyReport(report, successRes = R.string.doctor_port_removed, mapped = false)
            if (report?.allMapped == true) forgetMapping()
        }
    }

    /**
     * 映射與撤銷共用的守衛；不在主機區網時把頁面還原成按下去之前的樣子、顯示原因，回 false。
     *
     * @param before 按下去那一刻的畫面狀態
     */
    private suspend fun passLanGuard(before: PortForwardUiState): Boolean {
        val sameLan = checkLan(before.host, before.hostAddress)
        if (sameLan == false) {
            _uiState.value = _uiState.value.copy(
                // 回到按下去之前的狀態：已映射過的頁面不該因為這一下被打回「未映射」
                mapping = before.mapping,
                sameLan = false,
                messageRes = R.string.doctor_port_not_same_lan,
            )
            return false
        }
        _uiState.value = _uiState.value.copy(sameLan = sameLan)
        return true
    }

    /**
     * 手機是不是在主機的區網上。
     *
     * 有已配對主機時探索一次（[checkOnHostLan]），沒收到主機的回應就是 false，不會是 null。
     * 沒有主機（整頁只剩手填位址）時沒有東西可探索，退回只比網段：null＝判斷不出來。
     */
    private suspend fun checkLan(host: StoredHostSummary?, hostAddress: String): Boolean? {
        if (host != null) return checkOnHostLan(context, host)
        if (hostAddress.isBlank()) return null
        return withContext(Dispatchers.IO) { onSameLan(context, hostAddress.trim()) }
    }

    /**
     * 把判斷結果放上畫面。確定不在時順便講原因：按鈕停用了，不講的話使用者不知道為什麼按不下去。
     * 沿用按下去被擋時的那句，不另外加字串。
     */
    private fun publishSameLan(sameLan: Boolean?) {
        _uiState.value = _uiState.value.copy(
            sameLan = sameLan,
            messageRes = if (sameLan == false) R.string.doctor_port_not_same_lan else _uiState.value.messageRes,
        )
    }

    private suspend fun rememberMapping(hostId: String?) {
        if (hostId == null) return
        val next = PortForwardRecord(hostId = hostId, mappedAtMillis = System.currentTimeMillis())
        record = next
        runCatching { network.setPortForwardRecord(next) }
        _uiState.value = _uiState.value.copy(hasRecord = true)
    }

    private suspend fun forgetMapping() {
        record = null
        runCatching { network.setPortForwardRecord(null) }
        _uiState.value = _uiState.value.copy(hasRecord = false, entries = emptyList())
    }

    /**
     * 把一次映射或撤銷的結果攤到畫面上。
     *
     * @param mapped 這次動作是「加」還是「刪」。撤銷成功時狀態要回 [MappingState.UNMAPPED]
     *   而不是 `MAPPED`：`UpnpMapReport.allMapped` 的語意是「每一條都照做了」，撤銷全部成功
     *   一樣為 true，照抄就會讓剛剛刪完的頁面把主按鈕變成「重新續期」（10 §2 P1-4）。
     */
    private fun applyReport(report: UpnpMapReport?, @StringRes successRes: Int, mapped: Boolean) {
        if (report == null) {
            _uiState.value = _uiState.value.copy(
                mapping = MappingState.FAILED,
                messageRes = R.string.doctor_port_failed,
            )
            return
        }
        val ok = report.gatewayFound && report.allMapped
        _uiState.value = _uiState.value.copy(
            mapping = when {
                !ok -> MappingState.FAILED
                mapped -> MappingState.MAPPED
                else -> MappingState.UNMAPPED
            },
            entries = if (mapped) report.entries else emptyList(),
            leaseSeconds = report.leaseSeconds,
            reportGatewayFound = report.gatewayFound,
            // 只在「加」的時候更新：撤銷完不需要再提醒永久租期的事
            permanentLease = if (mapped) report.usedPermanentLease else false,
            messageRes = when {
                !report.gatewayFound -> R.string.doctor_port_no_gateway
                // 回滾（部分失敗後把已加的撤掉，10 §2 P1-3）與單純部分失敗對使用者是同一件事：
                // 「有幾條被拒絕」，所以沿用既有文案，不另外加字串
                report.rolledBack -> R.string.doctor_port_partial
                report.allMapped -> successRes
                else -> R.string.doctor_port_partial
            },
        )
    }
}
