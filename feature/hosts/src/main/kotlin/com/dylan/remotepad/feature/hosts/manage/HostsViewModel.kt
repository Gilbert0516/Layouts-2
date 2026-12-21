package com.dylan.remotepad.feature.hosts.manage

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.feature.hosts.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 清單上的一台主機：儲存的摘要加上本次探索算出來的狀態。 */
data class HostRowUiState(
    val summary: StoredHostSummary,
    val status: RpStatus,
    @param:StringRes val statusRes: Int,
    /** 探索到時的即時位址；沒探索到時為 null。 */
    val liveAddress: String?,
    /** 喚醒按鈕可不可按：待機中或不在網路上，而且金鑰解得開。 */
    val canWake: Boolean,
    val waking: Boolean,
)

data class HostsUiState(
    val hosts: List<HostRowUiState> = emptyList(),
    /** 第一次讀完資料庫前不顯示空狀態，避免閃一下。 */
    val loaded: Boolean = false,
    @param:StringRes val messageRes: Int? = null,
)

/**
 * 主機管理清單（01 §4.6）。已配對主機來自資料庫，狀態來自區域網路探索；
 * 探索失敗只當作「沒探索到」，不擋畫面。
 */
@HiltViewModel
class HostsViewModel @Inject constructor(
    private val hosts: HostRepository,
) : ViewModel() {

    private val discovery = HostDiscovery()

    private val discovered = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    private val unlockable = MutableStateFlow<Set<String>>(emptySet())
    private val waking = MutableStateFlow<Set<String>>(emptySet())
    private val message = MutableStateFlow<Int?>(null)
    private val loaded = MutableStateFlow(false)

    /** 已寫回資料庫的探索欄位，避免 updateDiscovered 與 observeHosts 互相觸發。 */
    private val applied = mutableMapOf<String, String>()
    private var stored: List<StoredHostSummary> = emptyList()

    val uiState: StateFlow<HostsUiState> = combine(
        hosts.observeHosts(),
        discovered,
        combine(unlockable, waking) { keys, busy -> keys to busy },
        combine(message, loaded) { msg, ready -> msg to ready },
    ) { list, found, gates, flags ->
        val (keys, busy) = gates
        val (msg, ready) = flags
        HostsUiState(
            hosts = list.map { summary -> summary.toRow(matchOf(summary, found), keys, busy) },
            loaded = ready,
            messageRes = msg,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_TIMEOUT_MS), HostsUiState())

    init {
        viewModelScope.launch {
            hosts.observeHosts().collect { list ->
                stored = list
                unlockable.value = list.filter { hosts.loadOrNull(it.hostId) != null }
                    .map { it.hostId }
                    .toSet()
                loaded.value = true
                writeBackDiscovered(list, discovered.value)
            }
        }
        viewModelScope.launch {
            discovery.hosts()
                .catch { emit(emptyList()) }
                .collect { list ->
                    discovered.value = list
                    writeBackDiscovered(stored, list)
                }
        }
    }

    /** 送出喚醒封包；成功只代表封包出去了（01 §4.6）。 */
    fun wake(hostId: String) {
        if (hostId in waking.value) return
        waking.value = waking.value + hostId
        viewModelScope.launch {
            val summary = stored.firstOrNull { it.hostId == hostId }
            val host = hosts.loadOrNull(hostId)
            val address = summary?.let { matchOf(it, discovered.value) }?.address
                ?: host?.lastAddress
            message.value = when {
                host == null -> R.string.hosts_wake_failed
                address.isNullOrBlank() -> R.string.hosts_manage_wake_no_address
                HostWakeup.wake(address, host.registKey, host.isPs5).isSuccess ->
                    R.string.hosts_wake_sent

                else -> R.string.hosts_wake_failed
            }
            waking.value = waking.value - hostId
        }
    }

    fun dismissMessage() {
        message.value = null
    }

    private suspend fun writeBackDiscovered(
        list: List<StoredHostSummary>,
        found: List<DiscoveredHost>,
    ) {
        if (list.isEmpty() || found.isEmpty()) return
        list.forEach { summary ->
            val match = matchOf(summary, found) ?: return@forEach
            val stamp = "${match.address}|${match.systemVersion}|${match.runningAppName}"
            if (applied[summary.hostId] == stamp) return@forEach
            applied[summary.hostId] = stamp
            hosts.updateDiscovered(
                hostId = summary.hostId,
                address = match.address.takeIf { it.isNotBlank() },
                systemVersion = match.systemVersion,
                runningAppName = match.runningAppName,
            )
        }
    }

    private fun StoredHostSummary.toRow(
        match: DiscoveredHost?,
        keys: Set<String>,
        busy: Set<String>,
    ): HostRowUiState {
        val status = when (match?.state) {
            HostState.READY -> RpStatus.READY
            HostState.STANDBY -> RpStatus.IDLE
            else -> RpStatus.FAILED
        }
        val statusRes = when (status) {
            RpStatus.READY -> R.string.hosts_manage_status_ready
            RpStatus.IDLE -> R.string.hosts_manage_status_rest
            RpStatus.FAILED -> R.string.hosts_manage_status_offline
        }
        return HostRowUiState(
            summary = this,
            status = status,
            statusRes = statusRes,
            liveAddress = match?.address?.takeIf { it.isNotBlank() },
            canWake = status != RpStatus.READY && hostId in keys,
            waking = hostId in busy,
        )
    }

    private companion object {
        const val SUBSCRIBE_TIMEOUT_MS = 5_000L
    }
}

/** hostId 優先；探索回應沒帶 hostId 時退回比對位址。 */
internal fun matchOf(summary: StoredHostSummary, found: List<DiscoveredHost>): DiscoveredHost? =
    found.firstOrNull { !it.hostId.isNullOrBlank() && it.hostId == summary.hostId }
        ?: found.firstOrNull { it.hostId.isNullOrBlank() && it.address == summary.lastAddress }
