package com.dylan.remotepad.feature.hosts.account

import androidx.annotation.StringRes
import com.dylan.remotepad.core.data.repo.AccountLoadResult
import com.dylan.remotepad.core.data.repo.AccountLoginMethod
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.StoredAccount
import com.dylan.remotepad.core.net.psn.PsnAccountClient
import com.dylan.remotepad.core.net.psn.PsnException
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 取得帳號的路徑（01 §4.1、docs/16 §1.2）。
 *
 * 分兩群：前兩條會登入 PSN（產出帶 token 的帳號，遠端連線才有可能），後兩條只是把
 * Account ID 填進來（只夠本機配對）。[key] 同時是埋點維度與資料庫 `login_method` 的值，
 * 與 core-data 的 `AccountLoginMethod.key` 一字不差，**不可改動既有值**。
 *
 * @param needsNetwork 這條路徑要不要連外網；沒網路時 UI 據此灰掉並說明。
 */
enum class AccountPath(val key: String, val needsNetwork: Boolean) {
    /** A2：在 app 內的內嵌登入頁登入。 */
    EMBEDDED("embedded", needsNetwork = true),

    /** A3：系統瀏覽器（Custom Tabs）登入後把網址貼回。 */
    BROWSER("browser", needsNetwork = true),

    /**
     * B1：手打 12 字元的 Account ID。
     *
     * TV 一直在用（docs/11 D3），手機這次才在「僅本地設定」的進階摺疊裡露出。
     * 純本地轉碼，完全不連網。
     */
    ACCOUNT_ID("account_id", needsNetwork = false),

    /** B2：只用 Online ID 公開查詢（只對 PS4 7.x 以下有意義）。 */
    ONLINE_ID("online_id", needsNetwork = true),
    ;

    /** 存進資料庫、之後用來「照原路重登」的值（docs/16 §1.2）。 */
    val loginMethod: AccountLoginMethod
        get() = requireNotNull(AccountLoginMethod.fromKey(key)) {
            // 兩個 enum 以 key 對齊；加了新路徑卻忘了在 core-data 補一條，就炸在這裡而不是靜默存 null
            "AccountPath.$key 在 core-data 沒有對應的 AccountLoginMethod"
        }

    companion object {
        /** 由資料庫存的登入方式還原成路徑；認不得時回 null，由呼叫端決定預設走哪一條。 */
        fun of(method: AccountLoginMethod?): AccountPath? =
            method?.let { m -> entries.firstOrNull { it.key == m.key } }
    }
}

/** 取得帳號的結果；失敗時附一個可顯示的原因與埋點用的英文代碼。 */
sealed interface AccountLinkResult {
    data class Success(val accountId: String, val onlineId: String) : AccountLinkResult
    data class Failure(@param:StringRes val messageRes: Int, val reason: String) : AccountLinkResult
}

/**
 * 三條路徑共用的帳號取得與落地邏輯（02 §3.6）。
 * 除了 Account ID、Online ID 與加密後的 access token，也存 refresh token 與
 * 「這組 token 是否帶 duid」（07 §3.3、§3.4）。
 */
@Singleton
class AccountLinker @Inject constructor(
    private val client: PsnAccountClient,
    private val accounts: AccountRepository,
) {
    /**
     * 路徑 A2 與 A3：授權碼 → token → Account ID。
     *
     * [path] 只為了記下「這個帳號是從哪一條路來的」；token 過期時照它把人送回同一條
     * 路徑重登（docs/16 §1.2、09 二-4）。
     */
    suspend fun linkWithCode(
        code: String,
        path: AccountPath = AccountPath.BROWSER,
    ): AccountLinkResult = try {
        val tokens = client.exchangeCode(code)
        val info = client.fetchAccount(tokens.accessToken)
        val now = System.currentTimeMillis()
        val onlineId = info.onlineId.orEmpty()
        accounts.save(
            StoredAccount(
                accountId = info.accountId,
                onlineId = onlineId,
                token = tokens.accessToken,
                tokenExpiresAt = tokens.expiresAtMillis,
                refreshToken = tokens.refreshToken,
                // 授權 URL 一律由 PsnConstants.loginUrl 產生，必然帶 duid（07 §3.3）
                tokenHasDuid = true,
                loginMethod = path.loginMethod,
                createdAt = now,
            ),
        )
        AccountLinkResult.Success(info.accountId, onlineId)
    } catch (e: PsnException) {
        e.toFailure()
    }

    /** 路徑 C：Online ID 公開查詢，沒有 token。 */
    suspend fun linkWithOnlineId(onlineId: String): AccountLinkResult = try {
        val trimmed = onlineId.trim()
        val accountId = client.lookupOnlineId(trimmed)
        accounts.save(
            StoredAccount(
                accountId = accountId,
                onlineId = trimmed,
                token = null,
                tokenExpiresAt = null,
                refreshToken = null,
                // 沒有 token 就沒有遠端連線；使用者之後要自己再走一次完整登入
                tokenHasDuid = false,
                loginMethod = AccountPath.ONLINE_ID.loginMethod,
                createdAt = System.currentTimeMillis(),
            ),
        )
        AccountLinkResult.Success(accountId, trimmed)
    } catch (e: PsnException) {
        e.toOnlineIdFailure()
    }

    /**
     * 手動輸入 Account ID（TV 帳號步，docs/11 D3）：不查詢、不連網，存成沒有 token 的帳號。
     *
     * 第五代與 8.0 以上的第四代不能走 Online ID，TV 又沒有登入頁，只能照著手機帳號頁抄。
     * 同一個 Account ID 已經存過就不覆寫：那一筆可能帶著登入取得的 token，用一筆沒有 token
     * 的蓋掉等於悄悄登出，遠端連線要到下次用時才發現。
     */
    suspend fun linkWithAccountId(accountId: String, onlineId: String = ""): AccountLinkResult {
        val normalized = WizardRules.normalizeAccountId(accountId)
            ?: return AccountLinkResult.Failure(
                R.string.hosts_account_error_account_id_format,
                WizardRules.ACCOUNT_ID_FORMAT_REASON,
            )
        when (val existing = accounts.load(normalized)) {
            is AccountLoadResult.Loaded ->
                return AccountLinkResult.Success(normalized, existing.account.onlineId)

            is AccountLoadResult.NeedsRepair ->
                return AccountLinkResult.Success(normalized, existing.summary.onlineId)

            AccountLoadResult.NotFound -> Unit
        }
        val trimmedOnlineId = onlineId.trim()
        accounts.save(
            StoredAccount(
                accountId = normalized,
                onlineId = trimmedOnlineId,
                token = null,
                tokenExpiresAt = null,
                refreshToken = null,
                tokenHasDuid = false,
                loginMethod = AccountPath.ACCOUNT_ID.loginMethod,
                createdAt = System.currentTimeMillis(),
            ),
        )
        return AccountLinkResult.Success(normalized, trimmedOnlineId)
    }
}

private fun PsnException.toFailure(): AccountLinkResult.Failure = when (kind) {
    PsnException.Kind.NETWORK ->
        AccountLinkResult.Failure(R.string.hosts_account_error_network, WizardRules.NETWORK_REASON)

    // 授權碼過期要走自己的文案：使用者的下一步是「回登入頁拿一組新碼」，
    // 不是檢查網路，也不是換一條路徑（實機回饋 二-4）
    PsnException.Kind.EXPIRED ->
        AccountLinkResult.Failure(R.string.hosts_account_error_expired, WizardRules.EXPIRED_REASON)

    PsnException.Kind.HTTP ->
        AccountLinkResult.Failure(R.string.hosts_account_error_service, WizardRules.HTTP_REASON)

    PsnException.Kind.PARSE ->
        AccountLinkResult.Failure(R.string.hosts_account_error_service, WizardRules.PARSE_REASON)

    PsnException.Kind.NOT_FOUND ->
        AccountLinkResult.Failure(R.string.hosts_account_error_not_found, WizardRules.NOT_FOUND_REASON)
}

/**
 * Online ID 查詢的失敗（27 A2）：reason 與 [toFailure] 一字不差，只換服務類的文案。
 *
 * 「帳號服務沒有正常回應」對這條路沒有下一步；改成直接講查詢沒回應、請改用登入 PSN，
 * 畫面端同時把登入那張卡展開（WizardRules.opensSignInAfterFailure）。
 */
private fun PsnException.toOnlineIdFailure(): AccountLinkResult.Failure {
    val failure = toFailure()
    return if (WizardRules.isServiceFailure(failure.reason)) {
        failure.copy(messageRes = R.string.hosts_account_error_online_id_service)
    } else {
        failure
    }
}
