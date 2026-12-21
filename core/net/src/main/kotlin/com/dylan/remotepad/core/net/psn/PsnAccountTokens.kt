package com.dylan.remotepad.core.net.psn

import com.dylan.remotepad.core.data.repo.AccountRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PSN 帳號 token 的生命週期（07 §3.4）。
 *
 * 放在 core-net 而不是 feature-hosts：登入流程（feature-hosts）與遠端連線（feature-stream）
 * 都要用它，而 04 §2.2 規則 1 不允許 feature 之間互相依賴。它跟 [PsnAccountClient] 是同一件事的
 * 兩半——一個負責打 PSN，一個負責「什麼時候該打、打完存哪裡」。
 *
 * 三個必須放在同一個地方的理由：
 * - access token 只有約一小時，而遠端連線是「出門才用」的功能，打洞之前要確認它還夠用（不夠就刷新，
 *   見 [currentOrExplain]）
 * - refresh token 本身也會過期（數十天量級），失敗要能被認出來是「請重新登入」而不是「網路有問題」
 * - PSN 刷新時不一定回新的 refresh token，舊的不能覆蓋成 null
 */
@Singleton
class PsnAccountTokens @Inject constructor(
    private val accounts: AccountRepository,
    private val client: PsnAccountClient,
) {

    /**
     * 這組帳號憑證能不能用來遠端連線（07 §3.3）。
     *
     * 兩個條件都要成立：有 access token（路徑 C 加進來的帳號沒有），而且那組 token 是
     * **帶 duid 授權**換來的——打洞要求 token 從最初授權就帶 duid，事後補不了。
     */
    suspend fun isRemoteReady(accountId: String): Boolean {
        val account = accounts.loadOrNull(accountId) ?: return false
        return account.token != null && account.tokenHasDuid
    }

    /**
     * 拿一組剩餘時間夠用的 access token：資料庫裡那組還夠用就直接回（[TokenRefresh.Ready.reused]），
     * 否則走 [refreshOrExplain]。
     *
     * 為什麼不再每次都刷新：chiaki-ng 桌面版在建立 PSN 會話前只看「是不是一分鐘內就要過期」
     * （`gui/src/qmlbackend.cpp` 的 `now.addSecs(60)` 判斷），沒過期就直接用。每次都刷新是多打
     * 一次 PSN 帳號伺服器，在中國大陸網路下常常就是好幾秒。判準在 [TokenFreshness]；
     * 沿用的那組萬一被 PSN 拒絕，呼叫端（`HolepunchOpener`）會再呼叫 [refreshOrExplain] 重試一次。
     */
    suspend fun currentOrExplain(
        accountId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): TokenRefresh {
        val account = accounts.loadOrNull(accountId) ?: return TokenRefresh.NeedsRelogin
        val token = account.token
        if (token != null && TokenFreshness.canReuse(account.tokenExpiresAt, nowMillis)) {
            return TokenRefresh.Ready(token, reused = true)
        }
        return refreshOrExplain(accountId)
    }

    /**
     * 用 refresh token 換一組新的 access token 並落地，並且**講清楚失敗的理由**（10 §1.4）。
     *
     * v1.0 把所有 [PsnException] 吞成 null，於是飛航模式與「refresh token 也過期了」在 UI 上
     * 長得一樣，使用者斷網時被要求重新登入。兩者的下一步完全相反：一個是等網路恢復再試，
     * 一個是非重登不可，所以這裡按 [PsnException.Kind] 分流。
     *
     * @return [TokenRefresh.Ready] 帶著可以馬上拿去打 PSN 的 access token。
     */
    suspend fun refreshOrExplain(accountId: String): TokenRefresh {
        // 帳號不存在、或沒有 refresh token（路徑 C 只有 Online ID 的帳號、v1.0 時期沒存到）：
        // 這兩種都不是網路問題，再等多久也不會好
        val account = accounts.loadOrNull(accountId) ?: return TokenRefresh.NeedsRelogin
        val refresh = account.refreshToken ?: return TokenRefresh.NeedsRelogin
        return try {
            val tokens = client.refreshToken(refresh)
            accounts.updateTokens(
                accountId = accountId,
                token = tokens.accessToken,
                expiresAt = tokens.expiresAtMillis,
                // PSN 刷新時不一定回新的 refresh token；為 null 時 repository 會沿用舊值，
                // 所以這裡照實傳，不要自己補一個舊的上去
                refreshToken = tokens.refreshToken,
            )
            TokenRefresh.Ready(tokens.accessToken)
        } catch (e: PsnException) {
            val result = explain(e)
            if (result == TokenRefresh.NeedsRelogin) forgetRejectedRefresh(accountId, refresh)
            result
        }
    }

    /** [PsnException] → 使用者的下一步（見 [refreshOrExplain]）。 */
    private fun explain(e: PsnException): TokenRefresh = when (e.kind) {
        // 連不上或回來的東西看不懂：稍後再試
        PsnException.Kind.NETWORK, PsnException.Kind.PARSE -> TokenRefresh.Unreachable

        // 400／401／403 是 PSN 明確拒絕這組 refresh token（過期、被撤銷、duid 對不上）；
        // 其餘狀態碼（429、5xx）是 PSN 自己的問題，不該叫使用者重新登入
        PsnException.Kind.HTTP -> {
            val status = e.status
            if (status != null && status in REJECTED_STATUSES) {
                TokenRefresh.NeedsRelogin
            } else {
                TokenRefresh.Unreachable
            }
        }

        PsnException.Kind.EXPIRED -> TokenRefresh.NeedsRelogin

        // NOT_FOUND 是查帳號資訊那條路徑的錯，刷新不會回它；真的出現就當暫時性問題
        PsnException.Kind.NOT_FOUND -> TokenRefresh.Unreachable
    }

    /**
     * PSN 明確拒絕之後把那組 refresh token 清掉（19 A2）。
     *
     * 帳號清單判「登入已過期」只看 refresh token 在不在（`StoredAccountSummary.signInExpired`），
     * 不清的話清單會一直說登入正常，使用者要等到下次遠端連線失敗才知道。網路錯誤與 5xx
     * 走不到這裡：那組憑證可能還是好的。
     *
     * 清之前再讀一次：同一時間另一條路（例如另一個畫面的打洞）可能已經換到新的 refresh token，
     * 資料庫裡的已經不是被拒的那組，就不能清。
     */
    private suspend fun forgetRejectedRefresh(accountId: String, rejected: String) {
        val current = accounts.loadOrNull(accountId)?.refreshToken ?: return
        if (current == rejected) accounts.clearRefreshToken(accountId)
    }

    private companion object {
        /** PSN 用這三個狀態碼表示「這組憑證不算數」，其餘 HTTP 失敗都當暫時性問題。 */
        val REJECTED_STATUSES = listOf(400, 401, 403)
    }
}

/**
 * 刷新 access token 的結果（10 §1.4）。
 *
 * 只有兩種失敗，因為使用者只有兩種下一步：重新登入，或等一下再試。
 */
sealed interface TokenRefresh {
    /** [reused] 為 true 代表沒打刷新端點，沿用資料庫裡還沒過期的那一組（[PsnAccountTokens.currentOrExplain]）。 */
    data class Ready(val accessToken: String, val reused: Boolean = false) : TokenRefresh

    /**
     * 沒帳號、沒 refresh token、或 PSN 以 400／401／403 拒絕：只能重新登入。
     * 被拒的那組 refresh token 會同時從資料庫清掉，帳號清單才會顯示過期（19 A2）。
     */
    data object NeedsRelogin : TokenRefresh

    /** 網路、解析、或 5xx：稍後再試，不要叫使用者重新登入。 */
    data object Unreachable : TokenRefresh
}

/**
 * 「資料庫裡那組 access token 能不能直接拿去打洞」的純規則。
 *
 * 要同時滿足兩件事：
 * - 剩餘時間超過 [MIN_REMAINING_MS]（5 分鐘）。chiaki-ng 桌面版只留 1 分鐘緩衝，
 *   這裡留寬一點：打洞最壞兩次嘗試加註冊要一分多鐘，而 token 過期在那之後才冒出來的話
 *   會被歸成「登入過期」，比多刷新一次糟得多。
 * - 剩餘時間不超過 [MAX_PLAUSIBLE_REMAINING_MS]（2 小時）。PSN 的 access token 壽命約 1 小時，
 *   剩餘時間比這還長代表裝置時鐘被往回調過，「還沒過期」的判斷已經不可信，老實刷新。
 *
 * 沒有記錄到期時間（舊版帳號、PSN 沒回 expires_in）一律不沿用。
 */
object TokenFreshness {
    const val MIN_REMAINING_MS: Long = 5L * 60 * 1000
    const val MAX_PLAUSIBLE_REMAINING_MS: Long = 2L * 60 * 60 * 1000

    fun canReuse(expiresAtMillis: Long?, nowMillis: Long): Boolean {
        if (expiresAtMillis == null) return false
        val remaining = expiresAtMillis - nowMillis
        return remaining > MIN_REMAINING_MS && remaining <= MAX_PLAUSIBLE_REMAINING_MS
    }
}
