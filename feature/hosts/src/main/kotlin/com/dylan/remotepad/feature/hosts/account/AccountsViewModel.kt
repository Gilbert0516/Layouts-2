package com.dylan.remotepad.feature.hosts.account

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.psn.PsnAccount
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.analytics.HostsAnalytics
import com.dylan.remotepad.feature.hosts.analytics.LoginResults
import com.dylan.remotepad.feature.hosts.wizard.LoginStageTracker
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AccountsUiState(
    val accounts: List<StoredAccountSummary> = emptyList(),
    /** 第一次讀完資料庫前不顯示空狀態。 */
    val loaded: Boolean = false,
    /** 正在走「新增帳號」的三條路徑。 */
    val adding: Boolean = false,
    val account: AccountUiState = AccountUiState(),
    /** 等待確認移除的帳號 id。 */
    val pendingRemoveId: String? = null,
    /** 本機 duid；第一次讀取時產生，三條登入路徑的授權 URL 都要它（07 §3.3）。 */
    val duid: String = "",
)

/**
 * 帳號頁（01 §4.6、§4.8）：列出已存帳號、新增（三條路徑）、移除。
 * 登入邏輯與精靈同一份 [AccountLinker]，狀態機在這裡各自維護。
 */
@HiltViewModel
class AccountsViewModel @Inject constructor(
    private val accounts: AccountRepository,
    private val hosts: HostRepository,
    private val linker: AccountLinker,
    private val analytics: HostsAnalytics,
    private val deviceUid: DeviceUidProvider,
    private val remoteConfig: AppRemoteConfig,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AccountsUiState(account = AccountUiState(onlineIdLookupEnabled = remoteConfig.onlineIdLookupEnabled())),
    )
    val uiState: StateFlow<AccountsUiState> = _uiState.asStateFlow()

    private var storedHosts: List<StoredHostSummary> = emptyList()

    init {
        viewModelScope.launch {
            accounts.observeAccounts().collect { list ->
                update { it.copy(accounts = list, loaded = true) }
            }
        }
        viewModelScope.launch {
            hosts.observeHosts().collect { storedHosts = it }
        }
        viewModelScope.launch {
            val duid = deviceUid.obtain()
            update { it.copy(duid = duid, account = it.account.copy(duid = duid)) }
        }
    }

    // ---- 新增帳號 -------------------------------------------------------

    /**
     * 新的登入狀態；duid 要沿用，否則授權 URL 會在按下去的那一刻才變空。
     *
     * Online ID 的遠端開關每次都重讀（27 A2）：Remote Config 的抓取可能在這一頁打開之後才生效。
     */
    private fun freshAccountState(): AccountUiState = AccountUiState(
        duid = _uiState.value.duid,
        onlineIdLookupEnabled = remoteConfig.onlineIdLookupEnabled(),
    )

    fun startAdding() {
        update { it.copy(adding = true, account = freshAccountState()) }
    }

    fun cancelAdding() {
        val leaving = _uiState.value.account.path
        if (leaving != null) analytics.loginResult(leaving.key, cancelledResult(leaving))
        embeddedStage.reset()
        update { it.copy(adding = false, account = freshAccountState()) }
    }

    /** 內嵌登入頁最近一次的網址（docs/38 B4，與精靈同一套）；只在取消時分類成階段，不上報網址本身。 */
    private val embeddedStage = LoginStageTracker()

    fun onWebStage(url: String?) {
        if (_uiState.value.account.path != AccountPath.EMBEDDED) return
        embeddedStage.record(url)
    }

    /** 內嵌登入帶上停在哪一頁（`cancelled:signin` 之類），其他路徑照舊是 `cancelled`。 */
    private fun cancelledResult(leaving: AccountPath): String =
        if (leaving == AccountPath.EMBEDDED) {
            LoginResults.cancelled(embeddedStage.stage())
        } else {
            LoginResults.CANCELLED
        }

    /**
     * 帳號清單裡點「重新登入」：照原本那條路徑再走一次（09 二-4、docs/16 §1.2）。
     *
     * v4 以前存的帳號沒有記錄路徑，一律回到瀏覽器——那是 M1 上架時的建議路徑，
     * 對所有主機都走得通。順手預填該帳號，使用者不必再找一次自己是誰。
     */
    fun reloginAccount(accountId: String) {
        val summary = _uiState.value.accounts.firstOrNull { it.accountId == accountId } ?: return
        val fresh = freshAccountState()
        // Online ID 收掉時（27 A2）不能把人送回一條畫面上沒有、而且一定失敗的路
        val path = AccountPath.of(summary.loginMethod)
            ?.takeIf { AccountPathAvailability.isOffered(it, fresh.onlineIdLookupEnabled) }
            ?: AccountPath.BROWSER
        embeddedStage.reset()
        update {
            it.copy(
                adding = true,
                account = fresh.copy(
                    path = path,
                    relogin = true,
                    selectedAccountId = accountId,
                    onlineId = summary.onlineId,
                    accountIdInput = summary.accountId,
                ),
            )
        }
    }

    fun selectPath(path: AccountPath?) {
        // 使用者自己退出一條路徑也是一種結果：沒有它，埋點上「開了登入頁就再也沒有下文」
        // 會和「登入頁白屏」長得一模一樣（docs/16 §1.2）
        val leaving = _uiState.value.account.path
        if (path == null && leaving != null) analytics.loginResult(leaving.key, cancelledResult(leaving))
        if (path == AccountPath.EMBEDDED && leaving != AccountPath.EMBEDDED) embeddedStage.reset()
        update {
            it.copy(
                account = it.account.copy(
                    path = path,
                    errorRes = null,
                    suggestFallback = false,
                    webFailure = null,
                ),
            )
        }
    }

    /** 展開／收起選擇器上的一張大卡；同一張再點一次收起（docs/16 §1.2）。 */
    fun selectGroup(group: PickerGroup?) {
        update { it.copy(account = it.account.copy(pickerGroup = group)) }
    }

    /** 展開／收起「僅本地設定」裡的進階摺疊。 */
    fun toggleAdvanced() {
        update { it.copy(account = it.account.copy(advancedExpanded = !it.account.advancedExpanded)) }
    }

    /** 內嵌登入頁重開一次；和精靈共用同一套狀態（實機回饋 二-4）。 */
    fun retryEmbeddedLogin() {
        embeddedStage.reset()
        update {
            it.copy(
                account = it.account.copy(
                    path = AccountPath.EMBEDDED,
                    busy = false,
                    errorRes = null,
                    suggestFallback = false,
                    webFailure = null,
                    loginAttempt = it.account.loginAttempt + 1,
                ),
            )
        }
    }

    fun onPastedChange(text: String) {
        update { it.copy(account = it.account.copy(pasted = text, errorRes = null)) }
    }

    fun onOnlineIdChange(text: String) {
        update { it.copy(account = it.account.copy(onlineId = text, errorRes = null)) }
    }

    fun onAccountIdChange(text: String) {
        update { it.copy(account = it.account.copy(accountIdInput = text, errorRes = null)) }
    }

    fun submitPasted() {
        val code = PsnAccount.extractCode(_uiState.value.account.pasted)
        if (code == null) {
            // 帶上原因代碼：沒有它會落到預設的「建議換路徑」，但貼錯網址換一條路也沒用（19 A3）
            fail(
                R.string.hosts_account_error_no_code,
                AccountPath.BROWSER,
                keepPath = true,
                reason = WizardRules.NO_CODE_REASON,
            )
            return
        }
        submitCode(code)
    }

    fun submitCode(code: String) {
        val path = _uiState.value.account.path ?: AccountPath.EMBEDDED
        startLink(path) { linker.linkWithCode(code, path) }
    }

    fun submitOnlineId() {
        val onlineId = _uiState.value.account.onlineId.trim()
        if (onlineId.isBlank()) return
        startLink(AccountPath.ONLINE_ID) { linker.linkWithOnlineId(onlineId) }
    }

    /** 手打的 Account ID（docs/16 §1.2 B1）：格式檢查在 [AccountLinker] 裡，和 TV 同一份。 */
    fun submitAccountId(accountId: String) {
        if (accountId.isBlank()) return
        startLink(AccountPath.ACCOUNT_ID) { linker.linkWithAccountId(accountId) }
    }

    /**
     * 內嵌登入頁載不起來（docs/16 §2.3 第 7 條）。
     *
     * 留在原路徑：失敗區已經有「重試」與「改用瀏覽器登入」兩顆鈕，把人彈回選擇器反而
     * 讓他得重新讀一次那兩張大卡。
     */
    fun onWebFailure(failure: WebFailure) {
        val path = _uiState.value.account.path ?: AccountPath.EMBEDDED
        analytics.loginResult(path.key, LoginResults.of(failure))
        update { it.copy(account = it.account.copy(busy = false, webFailure = failure)) }
    }

    private fun startLink(path: AccountPath, block: suspend () -> AccountLinkResult) {
        if (_uiState.value.account.busy) return
        update {
            it.copy(account = it.account.copy(busy = true, errorRes = null, suggestFallback = false))
        }
        viewModelScope.launch {
            when (val result = block()) {
                is AccountLinkResult.Success -> {
                    analytics.loginResult(path.key, LoginResults.OK)
                    update { it.copy(adding = false, account = freshAccountState()) }
                }

                is AccountLinkResult.Failure -> {
                    analytics.loginResult(path.key, LoginResults.ofReason(result.reason, path))
                    fail(
                        result.messageRes,
                        path,
                        keepPath = WizardRules.keepAccountPath(path),
                        reason = result.reason,
                    )
                }
            }
        }
    }

    private fun fail(
        @StringRes messageRes: Int,
        path: AccountPath,
        keepPath: Boolean,
        reason: String = FAIL_REASON_UNKNOWN,
    ) {
        update {
            it.copy(
                account = it.account.copy(
                    busy = false,
                    path = if (keepPath) it.account.path else null,
                    errorRes = messageRes,
                    suggestFallback = WizardRules.suggestFallback(reason, path),
                    // 與精靈同一套（27 A2）：Online ID 查詢的服務沒回應，回到選擇器時把「登入 PSN」攤開。
                    // 這一頁的選擇器就是同一個元件，展開大卡本來就是它的互動方式
                    pickerGroup = if (WizardRules.opensSignInAfterFailure(reason, path)) {
                        PickerGroup.SIGN_IN
                    } else {
                        it.account.pickerGroup
                    },
                ),
            )
        }
    }

    // ---- 移除帳號 -------------------------------------------------------

    fun askRemove(accountId: String) {
        update { it.copy(pendingRemoveId = accountId) }
    }

    fun dismissRemove() {
        update { it.copy(pendingRemoveId = null) }
    }

    /** 移除帳號並解除所有主機對它的綁定，避免留下指不到的 accountId。 */
    fun confirmRemove() {
        val accountId = _uiState.value.pendingRemoveId ?: return
        update { it.copy(pendingRemoveId = null) }
        viewModelScope.launch {
            storedHosts.filter { it.accountId == accountId }
                .forEach { hosts.linkAccount(it.hostId, null) }
            accounts.delete(accountId)
        }
    }

    private inline fun update(block: (AccountsUiState) -> AccountsUiState) {
        _uiState.value = block(_uiState.value)
    }

    private companion object {
        /** 沒有原因代碼時的預設值；只要不等於「過期」就走一般的「建議換路徑」規則。 */
        const val FAIL_REASON_UNKNOWN = "unknown"
    }
}
