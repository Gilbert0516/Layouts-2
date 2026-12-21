package com.dylan.remotepad.core.data.repo

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 「登入已過期」的判定（19 A2）。
 *
 * 用單測釘死的理由：以前只看 access token 的到期時間，而它只有約一小時，帳號登入一小時後
 * 帳號清單與精靈就一起喊過期，使用者照做重登、下一小時又喊一次。真正決定要不要重登的是
 * refresh token 還在不在。
 */
class AccountSignInStateTest {

    @Test
    fun `access token running out is not expired while refresh token is kept`() {
        val account = account(hasToken = true, hasRefreshToken = true, expiresAt = NOW - 60_000L)

        // 打洞前 PsnAccountTokens 會自動續，對使用者來說登入還在
        assertFalse(account.signInExpired)
    }

    @Test
    fun `token without refresh token is expired`() {
        // v1.0 時期沒存到 refresh token，或 PSN 拒絕後被清掉：access token 一到期就沒辦法續
        assertTrue(account(hasToken = true, hasRefreshToken = false, expiresAt = NOW + 60_000L).signInExpired)
        assertTrue(account(hasToken = true, hasRefreshToken = false, expiresAt = null).signInExpired)
    }

    @Test
    fun `account without any token is never expired`() {
        // Account ID／Online ID 加的帳號本來就沒有登入，只是不能遠端連線，不該叫人「重新」登入
        assertFalse(account(hasToken = false, hasRefreshToken = false, expiresAt = null).signInExpired)
    }

    @Test
    fun `refresh token presence defaults to token presence`() {
        // 既有呼叫端沒傳 hasRefreshToken：正常登入一定會拿到 refresh token，預設不能把它們判成過期
        val signedIn = StoredAccountSummary(
            accountId = "acc",
            onlineId = "acc",
            hasToken = true,
            tokenExpiresAt = NOW - 1L,
            tokenHasDuid = true,
            createdAt = 0L,
        )
        assertTrue(signedIn.hasRefreshToken)
        assertFalse(signedIn.signInExpired)
    }

    private fun account(
        hasToken: Boolean,
        hasRefreshToken: Boolean,
        expiresAt: Long?,
    ) = StoredAccountSummary(
        accountId = "acc",
        onlineId = "acc",
        hasToken = hasToken,
        tokenExpiresAt = expiresAt,
        tokenHasDuid = true,
        hasRefreshToken = hasRefreshToken,
        createdAt = 0L,
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
