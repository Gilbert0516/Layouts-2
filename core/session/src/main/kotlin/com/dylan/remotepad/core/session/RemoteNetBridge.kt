package com.dylan.remotepad.core.session

/**
 * core-session 要用、但實作只能放在 core-net 的幾件事（16 §4 落地時的模組限制）。
 *
 * ## 為什麼需要這一層
 *
 * [HolepunchOpener] 與 [PsnRegistClient] 依賴三樣東西：PSN token 的刷新、連線前的 NAT 探測、
 * 目前是不是行動數據。三者的實作都在 **core-net**，而 core-net 的 `build.gradle.kts` 已經
 * `implementation(project(":core:session"))`——core-session 再反向依賴 core-net 就是 Gradle
 * 的模組循環，直接建不起來。
 *
 * 所以用依賴反轉：介面（能力的形狀）定在 core-session，實作與 Hilt 綁定放在 core-net
 * （`core/net/.../di/SessionBridgeModule.kt`）。方向與既有的模組圖一致——core-net 本來就
 * 認得 core-session，只是多實作幾個它的介面。
 *
 * 這幾個型別刻意做得很窄：只放共用層真正會讀的欄位，不是 `NatProfile`／`TokenRefresh` 的
 * 複製品。窄的好處是 JVM 單測不必碰網路層就能餵假資料。
 */

/**
 * 連線前那一次輕量 NAT 探測的結論摘要（07 §6.2、10 §2 P1-7）。
 *
 * 只有兩個消費者：決定第一次嘗試要不要開埠猜測（[needsPortGuessing]），以及失敗歸因
 * （[RemoteFailureClassifier] 要靠 [symmetric] 與 [cgnat] 分出 NAT_SYMMETRIC 與 CGNAT）。
 *
 * @param symmetric 是否對稱 NAT；**null 是「樣本不足」而不是「不是」**，不能當 false 用
 * @param cgnat 是否判定為電信商共享位址
 * @param needsPortGuessing 是否量到隨機埠分配。量不到時要是 false——盲目開埠猜測要開 250 個
 *   socket，低階機吃不消（07 §16 決策 4）
 * @param publicIpv4 STUN 看到的對外 IPv4，只給等待頁的日誌用（遮罩後才顯示）；量不到為 null
 */
data class NatHint(
    val symmetric: Boolean?,
    val cgnat: Boolean,
    val needsPortGuessing: Boolean,
    val publicIpv4: String? = null,
)

/** 連線前的輕量 NAT 探測；實作包 core-net 的 `NatProbe.quickInspect()`。 */
fun interface NatHintProvider {
    /** 量一次。逾時預算由 [HolepunchOpener] 那一層再包一道，這裡只管量。 */
    suspend fun quickInspect(): NatHint
}

/** 刷新 PSN access token 的結果；形狀對齊 core-net 的 `TokenRefresh`（10 §1.4）。 */
sealed interface PsnToken {
    /**
     * 可以馬上拿去打 PSN 的 access token。
     *
     * [reused] 為 true 代表沒有打刷新端點、直接沿用資料庫裡還沒過期的那一組
     * （[PsnTokenSource.current]）。被 PSN 拒絕時呼叫端要知道這一點，才會刷新一次再試。
     */
    data class Ready(val accessToken: String, val reused: Boolean = false) : PsnToken

    /** 沒帳號、沒 refresh token、或 PSN 明確拒絕：只能重新登入。 */
    data object NeedsRelogin : PsnToken

    /** 網路、解析、或 5xx：稍後再試，不要叫使用者重新登入。 */
    data object Unreachable : PsnToken
}

/** PSN token 的來源；實作包 core-net 的 `PsnAccountTokens`。 */
fun interface PsnTokenSource {
    /** 無條件刷新一次（access token 只有約一小時，07 §3.4）。 */
    suspend fun refresh(accountId: String): PsnToken

    /**
     * 拿一組**夠用**的 token：剩餘時間還夠就沿用（[PsnToken.Ready.reused] = true），否則刷新。
     *
     * 判準對齊 chiaki-ng 桌面版（`gui/src/qmlbackend.cpp` 在建立 PSN 會話前只檢查
     * 「還有沒有超過一分鐘」，沒過期就不刷新）。預設實作退回無條件刷新，讓只實作
     * [refresh] 的測試替身行為不變。
     */
    suspend fun current(accountId: String): PsnToken = refresh(accountId)
}

/** 目前連線的傳輸型態，只分「行動數據」與「其他」——共用層只需要這個粒度。 */
enum class NetworkKind { CELLULAR, OTHER }

/**
 * 目前網路型態；實作包 core-net 的 `NetworkStatus.current(context)`。
 *
 * 唯一的用途是「行動數據上不要試 UPnP」：行動網路上根本不存在 IGD，SSDP 廣播打不到任何
 * 東西，只是白等 2 秒才回來（10 §3 P2-4），而遠端連線最常見的場景正是行動數據。
 * 讀不到時實作要回 [NetworkKind.OTHER]（照舊試一次，最多多等兩秒），不要讓它變成例外。
 */
fun interface NetworkKindProvider {
    fun current(): NetworkKind

    /**
     * 目前這個網路的識別字串（已雜湊，不含原始位址），給「每個網路一份」的快取當 key。
     *
     * 同一個 Wi-Fi 要得到同一個值、換了網路要不同；實作只用 `LinkProperties`
     * （傳輸型態 + 預設閘道 + 網段），不需要定位權限。認不出來回 null，呼叫端就不快取。
     */
    fun key(): String? = null
}

/**
 * 很小的持久化鍵值（毫秒時間戳），給跨行程存活的網路快取用（[UpnpAbsenceCache]）。
 *
 * 實作在 core-net（SharedPreferences）；介面放這裡的理由同檔頭：core-session 不能依賴 core-net。
 */
interface NetworkMemoStore {
    fun read(name: String): Long?
    fun write(name: String, value: Long)
    fun remove(name: String)
}
