package com.dylan.remotepad.feature.hosts.psn

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.feature.hosts.HostsRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PsnMatchUiState(
    val loading: Boolean = true,
    val devices: List<PsnConsoleDevice> = emptyList(),
    val hosts: List<StoredHostSummary> = emptyList(),
    /** 這次自動配對成功的數量；畫面上講一句就好，不逐條列。 */
    val autoMatched: Int = 0,
    /** 需要重新登入一次（token 過期，或這組 token 沒有 duid）。 */
    val needsRelogin: Boolean = false,
    /** 沒有可用帳號（沒加過，或只走了 Online ID 那條路）。 */
    val noAccount: Boolean = false,
    /**
     * 網路或 PSN 服務沒回應。
     *
     * 與 [needsRelogin] 分開是整個 10 §1.4 的重點：R1 之前斷網也講「請重新登入」，
     * 使用者照做會重登一次、再失敗一次，然後認定 app 壞了。
     */
    val unreachable: Boolean = false,
    /** 正在為哪一台 PSN 主機挑本地主機（uid 的 hex）。 */
    val pickingFor: String? = null,
    /**
     * 挑選清單（只有 [pickingFor] 非 null 時才有內容）。
     *
     * 由 ViewModel 算好再交給畫面：每一列要不要標「已被別台 PSN 主機佔用」得同時看
     * 本地主機持有的 uid 與這次列出的所有 PSN 主機，那是規則不是排版（10 §2 P1-10）。
     */
    val pickCandidates: List<PsnMatchCandidate> = emptyList(),
)

/**
 * 主機對應頁（07 §3.5）。
 *
 * 這一步存在的理由：PSN 只給主機暱稱，本地的主鍵是區網探索回來的 host id，
 * 兩邊沒有共同識別碼。所以先自動猜（暱稱 + 世代），猜不到或猜錯就讓使用者自己指。
 */
@HiltViewModel
class PsnDeviceMatchViewModel @Inject constructor(
    private val repository: PsnDeviceRepository,
    private val hosts: HostRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val requestedAccountId: String? =
        savedStateHandle.get<String>(HostsRoutes.ARG_ACCOUNT)?.takeIf { it.isNotBlank() }

    private val _uiState = MutableStateFlow(PsnMatchUiState())
    val uiState: StateFlow<PsnMatchUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        // 三個錯誤旗標一起清掉：重跑之後畫面不該同時掛著上一次的失敗說法
        update {
            it.copy(loading = true, needsRelogin = false, noAccount = false, unreachable = false)
        }
        viewModelScope.launch {
            // 帳號挑選規則交給 repository（10 §1.4 契約表）：這裡原本取的是 created_at
            // 最舊的那個帳號，先用 Online ID 加帳號、後來才完整登入的人會永遠被判「請重新登入」
            when (val result = repository.loadForRequest(requestedAccountId)) {
                is PsnDeviceRepository.Result.Loaded -> update {
                    it.copy(
                        loading = false,
                        devices = result.devices,
                        hosts = result.localHosts,
                        autoMatched = result.autoMatched.size,
                    )
                }

                PsnDeviceRepository.Result.NeedsRelogin ->
                    update { it.copy(loading = false, needsRelogin = true) }

                PsnDeviceRepository.Result.NoAccount ->
                    update { it.copy(loading = false, noAccount = true) }

                PsnDeviceRepository.Result.Unreachable ->
                    update { it.copy(loading = false, unreachable = true) }
            }
        }
    }

    /** 網路錯誤畫面上的「再試一次」；失敗是暫時的，重跑同一條路就好（10 §1.4）。 */
    fun retry() = refresh()

    fun startPicking(device: PsnConsoleDevice) {
        update { it.copy(pickingFor = device.uid.toHexKey()) }
    }

    fun cancelPicking() {
        update { it.copy(pickingFor = null) }
    }

    /** 把 [device] 綁到 [hostId]。兩個方向的舊綁定都會被清掉，所以綁完一定要重讀。 */
    fun bind(hostId: String, device: PsnConsoleDevice) {
        update { it.copy(pickingFor = null) }
        viewModelScope.launch {
            // 一台本地主機只指一台 PSN 主機（uid 是單欄位，換一顆就覆蓋），而一台 PSN
            // 主機也只會掛在一台本地主機上（10 §2 P1-10 的交易）。兩邊都可能有別的列被動到，
            // 畫面上其他 PSN 主機那幾列顯示的「目前綁在哪台」會跟著變，所以整份重讀
            repository.bind(hostId, device)
            reloadHosts()
        }
    }

    fun unbind(hostId: String) {
        viewModelScope.launch {
            repository.unbind(hostId)
            reloadHosts()
        }
    }

    private suspend fun reloadHosts() {
        // 先讀再更新：update 的 lambda 不是 suspend，不能在裡面呼叫 listHosts()
        val fresh = hosts.listHosts()
        update { it.copy(hosts = fresh) }
    }

    // 所有狀態變更都經過這裡，挑選清單就在這裡統一重算：
    // 綁定、解綁、重新整理都會動到 hosts，散在各處算遲早會漏掉一處而顯示過期的佔用狀態
    private fun update(block: (PsnMatchUiState) -> PsnMatchUiState) {
        _uiState.value = block(_uiState.value).withPickCandidates()
    }
}

/** 依目前正在挑的那台 PSN 主機重算挑選清單；沒在挑就清空。 */
private fun PsnMatchUiState.withPickCandidates(): PsnMatchUiState {
    val target = pickingFor?.let { key -> devices.firstOrNull { it.uid.toHexKey() == key } }
        ?: return if (pickCandidates.isEmpty()) this else copy(pickCandidates = emptyList())
    return copy(pickCandidates = PsnBindPlan.candidates(target, devices, hosts))
}

/** 這台 PSN 主機目前綁在哪一台本地主機。 */
internal fun PsnMatchUiState.boundHost(device: PsnConsoleDevice): StoredHostSummary? =
    hosts.firstOrNull { it.psnDeviceUid?.contentEquals(device.uid) == true }
