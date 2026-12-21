package com.dylan.remotepad.core.data.repo

/** 挑一個「能拿來做遠端連線」的帳號的結果（10 §1.4 契約表）。 */
sealed interface RemoteAccountChoice {

    /** 這個帳號 `remoteReady`，可以直接拿去刷 token、列主機。 */
    data class Picked(val accountId: String) : RemoteAccountChoice

    /** 有帳號帶 token，但沒有一個能用（token 沒帶 duid）；重新登入一次就能修。 */
    data object NeedsRelogin : RemoteAccountChoice

    /** 一個帳號都沒有，或全部是路徑 C（只查 Online ID，沒有 token）加進來的。 */
    data object NoAccount : RemoteAccountChoice
}

/**
 * 遠端連線要用哪一個帳號（10 §1.4 的契約表；07 §3.3）。
 *
 * 獨立成純函式而不是塞在 repository 裡，理由有二：
 * - 主機對應頁與遠端連線頁**必須**用同一套規則，否則兩邊會對同一個帳號狀態講不同的話
 * - 這三條分支的錯誤成本很高（走錯一條就是叫使用者去做沒有用的事），要能用 JVM 單測釘死
 *
 * 之前的寫法是 `observeAccounts().first().firstOrNull()`，而 `AccountDao.observeAll()` 是
 * `created_at ASC`——先用 Online ID 加帳號、後來才完整登入的使用者會永遠被判「請重新登入」。
 *
 * 放在 core-data 而不是 feature-hosts（R3，10 §4）：R1 落地時這份規則寫在 feature-hosts，
 * 遠端連線頁（feature-stream）搆不到，只好把同一段邏輯再抄一次——兩份同語意的程式碼各自
 * 演化，就會出現「對應頁說要重新登入、連線頁說要先加帳號」這種自相矛盾的指示。
 * 這裡只依賴 [StoredAccountSummary]，本來就屬於 core-data，沒有反向依賴的問題。
 */
object RemoteAccountPicker {

    /**
     * @param requestedAccountId 主機上綁的帳號（或路由帶進來的）；null 代表沒有指定。
     * @param accounts 目前所有帳號的摘要，順序不重要（規則本身不依賴排序）。
     */
    fun pick(
        requestedAccountId: String?,
        accounts: List<StoredAccountSummary>,
    ): RemoteAccountChoice {
        // ① 指定的帳號本身可用就用它：使用者在這台主機上選過誰，就尊重誰
        val requested = requestedAccountId
            ?.let { id -> accounts.firstOrNull { it.accountId == id } }
        if (requested != null && requested.remoteReady) {
            return RemoteAccountChoice.Picked(requested.accountId)
        }

        // ② 指定的那個不能用（或沒指定）就換一個能用的，而不是直接報錯：
        //    多帳號時只要有一個完整登入過，遠端連線就該能走
        val ready = accounts.firstOrNull { it.remoteReady }
        if (ready != null) return RemoteAccountChoice.Picked(ready.accountId)

        // ③ 一個都不能用，要分兩種講法，因為使用者的下一步不同：
        //    有 token 的帳號 → 那組 token 沒帶 duid，重新登入一次即可（07 §3.3）
        //    只有路徑 C 帳號或沒有帳號 → 得先加一個能登入的帳號
        return if (accounts.any { it.hasToken }) {
            RemoteAccountChoice.NeedsRelogin
        } else {
            RemoteAccountChoice.NoAccount
        }
    }
}
