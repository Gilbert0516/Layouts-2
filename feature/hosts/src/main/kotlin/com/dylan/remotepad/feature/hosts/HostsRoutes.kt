package com.dylan.remotepad.feature.hosts

import android.net.Uri

/**
 * feature-hosts 對外的路由常數（04 §2.2：feature 之間不互相依賴，由 app 的 NavHost 接線）。
 *
 * - 精靈：`wizard?step={step}&host={host}`。`step` 為 [WizardStep.indicator]（0 歡迎頁）；
 *   `host` 帶主機 id 時表示「重新配對」，精靈會還原該主機的世代、帳號與位址。
 *   步驟自 docs/16 §5.1 起是 WELCOME(0)／ACCOUNT(1)／CONSOLES(2)／REGISTER(3)／CHECK(4)。
 * - 主機管理：`hosts` 清單、`hosts/{hostId}` 詳情。
 * - 帳號：`accounts`。
 * - 主機對應：`psn-match`（07 §3.5）。可由遠端入口帶入帳號，不帶就用第一個有 token 的帳號。
 */
object HostsRoutes {
    const val ARG_STEP: String = "step"
    const val ARG_HOST: String = "host"
    const val ARG_HOST_ID: String = "hostId"
    const val ARG_ACCOUNT: String = "account"

    const val WIZARD: String = "wizard?$ARG_STEP={$ARG_STEP}&$ARG_HOST={$ARG_HOST}"
    const val HOSTS: String = "hosts"
    const val HOST_DETAIL: String = "hosts/{$ARG_HOST_ID}"
    const val ACCOUNTS: String = "accounts"
    const val PSN_MATCH: String = "psn-match?$ARG_ACCOUNT={$ARG_ACCOUNT}"

    /** 首次設定：從歡迎頁開始。 */
    fun wizard(): String = wizard(step = 0, hostId = null)

    /**
     * 首頁、FAQ、遠端失敗頁的「設定主機」：已經有帳號就直接進選主機步，和 [addHost] 一樣；
     * 還沒有帳號才從歡迎頁開始。
     *
     * 起始步要等帳號清單讀回來才知道，所以交給精靈自己判斷（[AUTO_STEP]），不在入口端查：
     * 入口分散在首頁、FAQ、遠端失敗頁三處，各查一次早晚會有一處漏掉。
     */
    fun setupHost(): String = wizard(step = AUTO_STEP, hostId = null)

    /**
     * 主機管理 →「新增主機」：帳號已經有了，直接進選主機步（docs/16 §5.3）。
     *
     * 和 [wizard] 分開而不是改它的預設值：首頁空狀態那個入口是**第一次**設定，
     * 歡迎頁上的三張卡（免費手柄、先試串流、無廣告）是那條路的一部分，不能跳過。
     * 這個入口的使用者已經看過那一頁了。
     */
    fun addHost(): String = wizard(step = ADD_HOST_STEP, hostId = null)

    /**
     * 重新配對：帶主機 id 並直接進掃描步（精靈會依主機是否有上次位址決定停在掃描或配對）。
     */
    fun repair(hostId: String): String = wizard(step = REPAIR_STEP, hostId = hostId)

    fun wizard(step: Int, hostId: String?): String {
        val host = hostId?.let { Uri.encode(it) }.orEmpty()
        return "wizard?$ARG_STEP=$step&$ARG_HOST=$host"
    }

    fun hostDetail(hostId: String): String = "hosts/${Uri.encode(hostId)}"

    /** 主機對應頁；accountId 可省略，省略時用第一個有 token 的帳號。 */
    fun psnMatch(accountId: String? = null): String {
        val account = accountId?.let { Uri.encode(it) }.orEmpty()
        return "psn-match?$ARG_ACCOUNT=$account"
    }

    /**
     * 重新配對預設落在註冊步（[WizardStep.REGISTER] 的 indicator）；既沒有上次位址、
     * 也沒有 PSN 綁定時精靈自己退回選主機步。
     */
    const val REPAIR_STEP: Int = 3

    /** 新增主機的起始步（[WizardStep.CONSOLES] 的 indicator）。 */
    const val ADD_HOST_STEP: Int = 2

    /** 見 [setupHost]：有帳號時等於 [ADD_HOST_STEP]，沒有時從歡迎頁開始。 */
    const val AUTO_STEP: Int = -1
}
