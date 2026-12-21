package com.dylan.remotepad.feature.hosts.manage

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.HostLoadResult
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.host.HostNetworkProfileStore
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.feature.hosts.HostsRoutes
import com.dylan.remotepad.feature.hosts.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 詳情頁上開著的對話框。 */
sealed interface HostDetailDialog {
    data object Rename : HostDetailDialog
    data object Account : HostDetailDialog
    data object Forget : HostDetailDialog
}

data class HostDetailUiState(
    val hostId: String = "",
    val summary: StoredHostSummary? = null,
    val accounts: List<StoredAccountSummary> = emptyList(),
    /** 金鑰解不開（還原備份後常見），要重新配對（04 §5.4）。 */
    val needsRepair: Boolean = false,
    /** 有金鑰才談得上喚醒。 */
    val canWake: Boolean = false,
    val waking: Boolean = false,
    val dialog: HostDetailDialog? = null,
    val nameDraft: String = "",
    @param:StringRes val messageRes: Int? = null,
    val deleted: Boolean = false,
) {
    /** 目前綁定的帳號摘要；只有 accountId 沒有帳號紀錄時為 null。 */
    val linkedAccount: StoredAccountSummary?
        get() = summary?.accountId?.let { id -> accounts.firstOrNull { it.accountId == id } }
}

/**
 * 主機詳情（01 §4.6）：改名、看資訊、換綁帳號、喚醒、重新配對、刪除。
 * 休眠需要控制通道，屬 M1 第 4 週的快捷動作，這裡不做。
 */
@HiltViewModel
class HostDetailViewModel @Inject constructor(
    private val hosts: HostRepository,
    private val accounts: AccountRepository,
    private val onboarding: OnboardingPreferences,
    private val hostProfiles: HostNetworkProfileStore,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val hostId: String =
        savedStateHandle.get<String>(HostsRoutes.ARG_HOST_ID).orEmpty()

    private val _uiState = MutableStateFlow(HostDetailUiState(hostId = hostId))
    val uiState: StateFlow<HostDetailUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            hosts.observeHost(hostId).collect { summary ->
                update { it.copy(summary = summary) }
            }
        }
        viewModelScope.launch {
            accounts.observeAccounts().collect { list ->
                update { it.copy(accounts = list) }
            }
        }
        viewModelScope.launch { refreshKeyState() }
    }

    // ---- 對話框 ---------------------------------------------------------

    fun openRename() {
        update {
            it.copy(
                dialog = HostDetailDialog.Rename,
                nameDraft = it.summary?.nickname.orEmpty(),
            )
        }
    }

    fun onNameDraftChange(text: String) {
        update { it.copy(nameDraft = text) }
    }

    fun confirmRename() {
        val name = _uiState.value.nameDraft.trim()
        closeDialog()
        if (name.isBlank()) return
        viewModelScope.launch { hosts.rename(hostId, name) }
    }

    fun openAccountPicker() {
        update { it.copy(dialog = HostDetailDialog.Account) }
    }

    /** 傳 null 表示解除綁定。 */
    fun linkAccount(accountId: String?) {
        viewModelScope.launch { hosts.linkAccount(hostId, accountId) }
        closeDialog()
    }

    fun openForget() {
        update { it.copy(dialog = HostDetailDialog.Forget) }
    }

    fun closeDialog() {
        update { it.copy(dialog = null) }
    }

    // ---- 動作 -----------------------------------------------------------

    fun wake() {
        if (_uiState.value.waking) return
        update { it.copy(waking = true) }
        viewModelScope.launch {
            val host = hosts.loadOrNull(hostId)
            val address = host?.lastAddress
            val result = when {
                host == null -> R.string.hosts_wake_failed
                address.isNullOrBlank() -> R.string.hosts_manage_wake_no_address
                HostWakeup.wake(address, host.registKey, host.isPs5).isSuccess ->
                    R.string.hosts_wake_sent

                else -> R.string.hosts_wake_failed
            }
            update { it.copy(waking = false, messageRes = result) }
        }
    }

    fun confirmDelete() {
        closeDialog()
        viewModelScope.launch {
            hosts.delete(hostId)
            // 主機網路檔案（家裡量的與打洞時主機回報的）跟著主機走；同一台日後重新配對時，
            // 不該拿刪除前那個網路的舊結論給醫生判讀。SharedPreferences 第一次開檔會讀磁碟，丟 IO
            withContext(Dispatchers.IO) { runCatching { hostProfiles.remove(hostId) } }
            if (onboarding.lastHostId.first() == hostId) onboarding.setLastHostId(null)
            update { it.copy(deleted = true) }
        }
    }

    fun dismissMessage() {
        update { it.copy(messageRes = null) }
    }

    private suspend fun refreshKeyState() {
        when (hosts.load(hostId)) {
            is HostLoadResult.Loaded -> update { it.copy(needsRepair = false, canWake = true) }
            is HostLoadResult.NeedsRepair -> update { it.copy(needsRepair = true, canWake = false) }
            HostLoadResult.NotFound -> update { it.copy(needsRepair = false, canWake = false) }
        }
    }

    private inline fun update(block: (HostDetailUiState) -> HostDetailUiState) {
        _uiState.value = block(_uiState.value)
    }
}
