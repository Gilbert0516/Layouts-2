package com.dylan.remotepad.tv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.home.discoveredMatch
import com.dylan.remotepad.home.hostsWithUnicast
import com.dylan.remotepad.home.unicastProbeAddresses
import com.dylan.remotepad.pro.ProAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** TV 主機卡片上的探索狀態。 */
enum class TvHostStatus {
    READY,
    STANDBY,
    OFFLINE,

    /** 探索剛開始、還沒等到回應；不直接寫「離線」，免得每次回首頁都先閃一下離線。 */
    SEARCHING,
}

data class TvHostItem(
    val hostId: String,
    val name: String,
    val isPs5: Boolean,
    val status: TvHostStatus,
    /** 只有就緒時才有值：待機或離線時的遊戲名是上一次的舊資料，放在卡片上會被讀成「正在玩」。 */
    val runningAppName: String?,
)

data class TvHomeUiState(
    /** 主機清單第一次讀回來之前為 false，畫面先不畫，避免空狀態閃一下。 */
    val loaded: Boolean = false,
    val hosts: List<TvHostItem> = emptyList(),
    /**
     * 購買狀態（Billing 買過，或付費下載期裝進來）。只在 [proOffered] 的標題列 Pro 區分
     * 「已解鎖／升級」兩種寫法用，不拿來判定功能（17 D10）。
     */
    val isPro: Boolean = false,
    /** TV 串流是否被鎖：收費而且沒買（17 D10）；主機卡的 PRO 標籤看它。現在 TV 串流免費，恆 false。 */
    val tvLocked: Boolean = false,
    /**
     * 標題列的升級鍵與「已解鎖 Pro」標示要不要渲染：免費身分而且現在真的有東西在賣（17 D10）。
     * 付費下載版（17 D2）本來就不渲染；既有功能全部免費後免費版也不渲染。
     */
    val proOffered: Boolean = false,
)

/**
 * TV 首頁（docs/11 批次 7）。手機的 HomeViewModel 帶著快速連線、好評引導、相容性公告與遠端入口，
 * TV 首版都不做（docs/11 D3），所以另寫這個精簡版，只留主機清單、區網探索與 Pro 狀態。
 */
@HiltViewModel
class TvHomeViewModel @Inject constructor(
    private val hostRepository: HostRepository,
    private val discovery: HostDiscovery,
    private val proAccess: ProAccess,
) : ViewModel() {

    /**
     * 見 [TvHomeUiState.proOffered]。付費下載版本來就不渲染；免費版的 `sellsAnything` 預設就是 true
     * （`live_watermark_paid` 預設開），但現在賣的只有直播那一組（docs/28 §9.7），TV 上沒有直播，買了什麼都用不到，
     * 所以 TV 一律不顯示購買列。
     * 以後 TV 上有東西在賣，再把條件接回「免費版 && `proAccess.sellsAnything`」（當初的寫法，要帶回 EditionProvider）。
     */
    private val proOffered = false

    private val discoveryActive = MutableStateFlow(false)
    private val discovered = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    private val scanning = MutableStateFlow(false)
    private var scanGraceJob: Job? = null

    /** 已寫回資料庫的探索位址；同一個值不重寫，免得和 observeHosts 互相觸發。 */
    private val appliedAddress = mutableMapOf<String, String>()

    val uiState: StateFlow<TvHomeUiState> = combine(
        hostRepository.observeHosts(),
        discovered,
        scanning,
        proAccess.isPro,
    ) { hosts, found, scan, pro ->
        TvHomeUiState(
            loaded = true,
            hosts = tvHostItems(hosts, found, scan),
            isPro = pro,
            tvLocked = proAccess.gates.requiresPro(ProFeature.TV_STREAM) && !pro,
            proOffered = proOffered,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        TvHomeUiState(proOffered = proOffered),
    )

    init {
        collectDiscovery()
    }

    /**
     * 探索只在首頁 RESUMED 時跑：進串流頁就停，不和會話搶同一組埠與頻寬。
     * 停下時清空結果，理由同手機首頁——原生探索只在清單變動時回呼，舊的「就緒」不會自己消失。
     *
     * 與手機首頁同一套（19 A4）：廣播之外並行對每台已配對主機的最後位址單播，
     * 電視走 VPN 或主機在另一個子網時卡片才不會一直是離線。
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
                            .flatMapLatest { addresses -> discovery.hostsWithUnicast(addresses) }
                    } else {
                        flowOf(emptyList())
                    }
                }
                .collect { found ->
                    discovered.value = found
                    writeBackAddresses(found)
                }
        }
    }

    /** 首頁 ON_RESUME／ON_PAUSE 呼叫。 */
    fun setDiscoveryActive(active: Boolean) {
        if (discoveryActive.value == active) return
        discoveryActive.value = active
        scanGraceJob?.cancel()
        if (active) {
            // 從付費牆或串流頁回來時 Pro 狀態可能剛變，順手重讀一次
            proAccess.refresh()
            scanning.value = true
            scanGraceJob = viewModelScope.launch {
                delay(SCAN_GRACE_MS)
                scanning.value = false
            }
        } else {
            scanning.value = false
        }
    }

    /**
     * 標題列「升級 Pro」：走 gate 才會記到 paywall_trigger，來源是 TV 付費點（04 §5.5）。
     * 這是入口型攔截，只看購買、不問功能目錄（17 D10）：日後只對 TV 以外的功能收費時這顆鍵也要開得了付費牆。
     * 鍵本身只在 [TvHomeUiState.proOffered] 時渲染。
     */
    fun openUpgrade(onPaywall: (source: String) -> Unit) {
        proAccess.gate(ProAccess.SOURCE_TV, onPaywall)
    }

    /**
     * 探索到的位址寫回資料庫：串流頁以最後已知位址連線，
     * 路由器換發 IP 之後要靠這裡把新位址記下來（與手機首頁同一套規則）。
     */
    private suspend fun writeBackAddresses(found: List<DiscoveredHost>) {
        if (found.isEmpty()) return
        runCatching { hostRepository.listHosts() }.getOrDefault(emptyList()).forEach { host ->
            val match = discoveredMatch(host, found) ?: return@forEach
            val address = match.address.takeIf { it.isNotBlank() } ?: return@forEach
            if (address == host.lastAddress || appliedAddress[host.hostId] == address) return@forEach
            appliedAddress[host.hostId] = address
            runCatching {
                hostRepository.updateDiscovered(
                    hostId = host.hostId,
                    address = address,
                    systemVersion = match.systemVersion.ifBlank { host.systemVersion },
                    runningAppName = match.runningAppName,
                )
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** 探索廣播約每秒一次，給三輪的時間；超過還沒回應才當離線。 */
        const val SCAN_GRACE_MS = 4_000L
    }
}

/** 已配對主機 × 探索結果 → 卡片資料。純函式，單測直接驗。 */
internal fun tvHostItems(
    hosts: List<StoredHostSummary>,
    found: List<DiscoveredHost>,
    scanning: Boolean,
): List<TvHostItem> = hosts.map { host ->
    val match = discoveredMatch(host, found)
    val status = when (match?.state) {
        HostState.READY -> TvHostStatus.READY
        HostState.STANDBY -> TvHostStatus.STANDBY
        else -> if (scanning) TvHostStatus.SEARCHING else TvHostStatus.OFFLINE
    }
    TvHostItem(
        hostId = host.hostId,
        name = host.nickname,
        isPs5 = host.isPs5,
        status = status,
        runningAppName = match?.runningAppName
            ?.takeIf { status == TvHostStatus.READY && it.isNotBlank() },
    )
}
