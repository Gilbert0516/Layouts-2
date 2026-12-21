package com.dylan.remotepad.core.data.repo

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 遠端連線的帳號挑選規則（10 §1.4 契約表）。
 *
 * 用單測釘死的理由：三條分支的錯誤成本不對稱，而且都很難在真機上重現。
 * 判錯成「請重新登入」時，使用者會照做、再失敗一次，然後認定 app 壞了；
 * 判錯成「請先加帳號」時，他手上明明有能用的帳號卻被擋在門外。
 * R1 之前的寫法是取 `created_at` 最舊的那個帳號，先用 Online ID 加帳號、
 * 後來才完整登入的人會永遠被判「請重新登入」。
 *
 * R3 隨規則本體從 feature-hosts 搬到 core-data：遠端連線頁（feature-stream）也要吃同一份
 * 規則，測試留在 feature-hosts 就變成只釘住其中一個消費端（10 §4 R3）。
 */
class RemoteAccountPickerTest {

    @Test
    fun `requested account is used when it is remote ready`() {
        val requested = account("acc-b", hasToken = true, tokenHasDuid = true)
        val other = account("acc-a", hasToken = true, tokenHasDuid = true)

        val choice = RemoteAccountPicker.pick("acc-b", listOf(other, requested))

        // 使用者在這台主機上選過誰就用誰，不會因為另一個帳號更舊就被換掉
        assertEquals(RemoteAccountChoice.Picked("acc-b"), choice)
    }

    @Test
    fun `falls back to another ready account when the requested one is not ready`() {
        val requested = account("acc-a", hasToken = true, tokenHasDuid = false)
        val ready = account("acc-b", hasToken = true, tokenHasDuid = true)

        val choice = RemoteAccountPicker.pick("acc-a", listOf(requested, ready))

        assertEquals(RemoteAccountChoice.Picked("acc-b"), choice)
    }

    @Test
    fun `falls back to the first ready account when nothing was requested`() {
        val stale = account("acc-a", hasToken = false, tokenHasDuid = false)
        val ready = account("acc-b", hasToken = true, tokenHasDuid = true)

        // 這一條就是 R1 之前的 bug：清單按 created_at ASC，取 firstOrNull 會拿到路徑 C 的舊帳號
        assertEquals(
            RemoteAccountChoice.Picked("acc-b"),
            RemoteAccountPicker.pick(null, listOf(stale, ready)),
        )
    }

    @Test
    fun `requested account that does not exist falls back instead of failing`() {
        val ready = account("acc-b", hasToken = true, tokenHasDuid = true)

        // 主機上綁的帳號被刪掉了也不該直接報錯，還有能用的就用
        assertEquals(
            RemoteAccountChoice.Picked("acc-b"),
            RemoteAccountPicker.pick("acc-gone", listOf(ready)),
        )
    }

    @Test
    fun `only path C accounts means no account`() {
        // 路徑 C 只查得到 Online ID，沒有 token，遠端連線這條路根本沒開始（07 §3.3）
        val pathC = account("acc-a", hasToken = false, tokenHasDuid = false)

        assertEquals(
            RemoteAccountChoice.NoAccount,
            RemoteAccountPicker.pick(null, listOf(pathC)),
        )
    }

    @Test
    fun `a token without duid means relogin`() {
        // 有 token 但不是帶 duid 授權換來的：事後補不了，重新登入一次就能修
        val noDuid = account("acc-a", hasToken = true, tokenHasDuid = false)

        assertEquals(
            RemoteAccountChoice.NeedsRelogin,
            RemoteAccountPicker.pick("acc-a", listOf(noDuid)),
        )
    }

    @Test
    fun `a token without duid wins over a path C account`() {
        // 兩種帳號都在時要講「重新登入」：那是使用者花力氣最小、又真的能修好的一條
        val pathC = account("acc-a", hasToken = false, tokenHasDuid = false)
        val noDuid = account("acc-b", hasToken = true, tokenHasDuid = false)

        assertEquals(
            RemoteAccountChoice.NeedsRelogin,
            RemoteAccountPicker.pick(null, listOf(pathC, noDuid)),
        )
    }

    @Test
    fun `no account at all means no account`() {
        assertEquals(RemoteAccountChoice.NoAccount, RemoteAccountPicker.pick(null, emptyList()))
        assertEquals(RemoteAccountChoice.NoAccount, RemoteAccountPicker.pick("acc-a", emptyList()))
    }

    private fun account(
        accountId: String,
        hasToken: Boolean,
        tokenHasDuid: Boolean,
    ) = StoredAccountSummary(
        accountId = accountId,
        onlineId = accountId,
        hasToken = hasToken,
        tokenExpiresAt = if (hasToken) 1_000L else null,
        tokenHasDuid = tokenHasDuid,
        createdAt = 0L,
    )
}
