package com.dylan.remotepad.core.session

/**
 * 「失敗當下的現場 → 白話文分類」的唯一一份規則（07 §10 的對照表）。
 *
 * 抽成純物件而不是留在 `RemoteConnectViewModel` 裡的一段 `when`，理由只有一個：
 * 07 §10 那張表的每一列都要能被驗。要在真機上湊出對稱 NAT、CGNAT、主機待命不回應
 * 這三種環境，成本是換電信商、換路由器、關主機電源；而歸類錯了的代價又特別高——
 * 03 §3.2 的競品差評分析說「連線失敗說不清楚」是差評主因，把 CGNAT 講成「再試一次」
 * 等於叫使用者原地重試到放棄。所以規則本身必須是 JVM 單測能一列一列打的純函式。
 *
 * R2 之前這裡只有兩檔（PSN 那一段／打洞那一段），10 §2 P1-6 把它細分到六檔。
 */
object RemoteFailureClassifier {

    /**
     * 依失敗現場歸類（10 §2 P1-6）。
     *
     * @param stage 失敗當下的 [HolepunchStage]；null 代表連 [HolepunchSession.open] 都沒過，
     *   也就是還沒碰到 PSN 的 session manager。
     * @param errorCode 原生層的 ChiakiErrorCode（或 Kotlin 端的 [ChiakiErrors.PSN_PUSH_STUCK]）；
     *   判定 token 被拒、主機沒回應、傳話逾時與打不通時要用。
     * @param allocation 打洞過程中量到的埠分配（[HolepunchSession.readStunAllocation]）。只有
     *   [HolepunchStage.PUNCHING_CONTROL] 才有值，因為要打過洞才量得到。
     * @param nat 連線**之前**量的那一份 NAT 判定（[HolepunchOpener] 在刷 token 時併行量的）。
     *   放在連線前量而不是失敗後才量：失敗後網路狀況可能已經不同，而且那時再花 1 到 2 秒
     *   等 STUN，使用者已經在看失敗畫面了。
     * @param route 這次連線的路由（[RemoteUdpBypass.Lease.route]）；null 視同沒開 VPN。
     * @param bypass 這次的 UDP 綁定統計（[RemoteUdpBypass.stats]）；要在 lease 放掉之前或之後讀都可以。
     * @param console 這次打洞觀察到的主機端網路（[ConsoleNetworkObservation.assess]）。
     */
    fun classify(
        stage: HolepunchStage?,
        errorCode: Int?,
        allocation: StunAllocation?,
        nat: NatHint?,
        route: RemoteRoute? = null,
        bypass: UdpBypassStats? = null,
        console: ConsoleAssessment? = null,
    ): RemoteFailure = classify(
        stage = stage,
        errorCode = errorCode,
        randomAllocation = allocation?.random,
        symmetric = nat?.symmetric,
        cgnat = nat?.cgnat == true,
        vpnBlocking = vpnBlocking(route, bypass),
        consoleMultiLayerNat = console?.multiLayerNat,
    )

    /**
     * 這次的 UDP 是不是被 VPN 吃掉了：開著 VPN，而且找不到可綁的實體網路，或綁定一個都沒成功。
     *
     * 有綁成功過（`ok > 0`）就不算：至少打洞那幾個 socket 走的是實體網路，打不通是別的原因。
     * 統計全是 0（還沒建過任何 UDP socket）也不算——那代表失敗發生在打洞之前，輪不到這一條。
     */
    fun vpnBlocking(route: RemoteRoute?, bypass: UdpBypassStats?): Boolean {
        if (route == null || !route.vpnActive) return false
        if (route.bypassNetworkHandle == null) return true
        return bypass?.allFailed == true
    }

    /**
     * 同一份規則，但只吃它真正用到的幾個事實。
     *
     * 分成兩層不是為了彈性，是為了單測：上面那一版要先組出一個 [NatHint] 與一個
     * [StunAllocation]，而那兩個型別的欄位還在長。歸因規則本身不該因為別人多加一個欄位
     * 就要改測試。
     *
     * @param randomAllocation 打洞時量到的外部埠是不是隨機分配；null 代表沒量到
     * @param symmetric 連線前量到的是不是對稱 NAT；null 代表樣本不足，不能當成「不是」
     * @param cgnat 連線前判定為電信商共享位址
     * @param vpnBlocking [vpnBlocking] 的結論
     * @param consoleMultiLayerNat 這次觀察到主機端有多層 NAT；null 代表資料不足
     */
    fun classify(
        stage: HolepunchStage?,
        errorCode: Int?,
        randomAllocation: Boolean?,
        symmetric: Boolean?,
        cgnat: Boolean,
        vpnBlocking: Boolean = false,
        consoleMultiLayerNat: Boolean? = null,
    ): RemoteFailure = when (stage) {
        // open() 失敗：連 WebSocket 都沒建起來，問題一定在 PSN 那一端或本地網路
        null -> RemoteFailure.PSN_UNREACHABLE

        // IDLE 併在這裡：stage 還沒被原生端推進就掛掉，等同「建立會話沒過」。
        // HTTP 非 200 在 PSN 路徑上只有一個意思——這組 token 不被接受（10 §1.4），
        // 重試一百次都一樣，只有重新登入有用；其他錯誤（NETWORK 等）是連不上，等一下再試就好。
        // PSN_PUSH_STUCK（推播 WebSocket 一直沒開起來、被看門狗放棄）也是連不上的一種。
        HolepunchStage.IDLE, HolepunchStage.CREATING_SESSION ->
            if (errorCode == ChiakiErrors.HTTP_NONOK) RemoteFailure.NEEDS_RELOGIN
            else RemoteFailure.PSN_UNREACHABLE

        // 產生 OFFER 是純本地 + 上傳給 session manager 的一步，失敗還是算 PSN 那一段
        HolepunchStage.CREATING_OFFER -> RemoteFailure.PSN_UNREACHABLE

        // 指定主機並開始會話：這一步是 PSN 去叫醒主機並等它回話，逾時就是主機沒回應
        // （關機、拔網路線、或電源設定沒開「保持連線至網際網路」「允許透過網路開啟主機」）。
        // 上游等主機加入逾時時回的是 HOST_DOWN 而不是 TIMEOUT（holepunch.c:1103-1106），
        // 兩個都要認，只認 TIMEOUT 的話這一檔永遠出不來。
        // 非逾時的錯誤還是 PSN 那一段的問題，不要誣賴主機。
        HolepunchStage.STARTING_SESSION ->
            if (errorCode == ChiakiErrors.TIMEOUT || errorCode == ChiakiErrors.HOST_DOWN) RemoteFailure.HOST_OFFLINE
            else RemoteFailure.PSN_UNREACHABLE

        HolepunchStage.PUNCHING_CONTROL -> classifyPunch(
            errorCode = errorCode,
            randomAllocation = randomAllocation,
            symmetric = symmetric,
            cgnat = cgnat,
            vpnBlocking = vpnBlocking,
            consoleMultiLayerNat = consoleMultiLayerNat,
        )

        // 已經 CONTROL_READY 還丟例外：那是交接那一段出的事，不是網路打不通
        HolepunchStage.CONTROL_READY -> RemoteFailure.UNKNOWN
    }

    /**
     * 打 CTRL 洞那一步的歸因。
     *
     * 這一步其實包著兩種性質完全不同的等待（holepunch.c `chiaki_holepunch_session_punch_hole`）：
     * - **經 PSN 傳話**：等主機的 OFFER（:1482）、等主機 ACK 我們的 OFFER（:1541）、等主機的 ACCEPT（:1604），
     *   逾時一律回 TIMEOUT；
     * - **互打 UDP**：`check_candidates` 等不到任何候選的回應，回 HOST_UNREACH（其他錯誤如 socket 建不起來
     *   回 NETWORK／UNKNOWN，也歸在這一邊）。
     * 以前不看錯誤碼，傳話逾時被講成「網路不允許直連」，使用者跑去換網路、開埠猜測，怎麼試都一樣。
     *
     * 打不通那一邊的順序不能換：
     * ⓪VPN 吃掉了 UDP → 先講，否則連線前量的 NAT 也是隧道那一端的，後面的規則全部失準；
     * ①隨機埠分配或對稱 NAT → 直連本來就打不通，要換網路／開埠猜測／用 VPN；
     * ②CGNAT → 同樣打不通，但要**額外**講「手動埠轉發沒用」，否則使用者會去路由器上白忙；
     * ③本機這側都沒問題、但主機端多層 NAT → 是主機那邊的網路要改；
     * ④都不是 → 就是一般的打洞逾時，重試或跑醫生。
     * ①排在 ②前面：它的建議裡有「開埠猜測」這條 App 內就能做的事，比 CGNAT 那條
     * 「只能換網路」更有行動性，而兩者同時成立時先給能動手的那一條。
     */
    private fun classifyPunch(
        errorCode: Int?,
        randomAllocation: Boolean?,
        symmetric: Boolean?,
        cgnat: Boolean,
        vpnBlocking: Boolean,
        consoleMultiLayerNat: Boolean?,
    ): RemoteFailure = when {
        errorCode == ChiakiErrors.TIMEOUT -> RemoteFailure.SIGNALING_TIMEOUT
        vpnBlocking -> RemoteFailure.VPN_BLOCKING
        randomAllocation == true || symmetric == true -> RemoteFailure.NAT_SYMMETRIC
        cgnat -> RemoteFailure.CGNAT
        consoleMultiLayerNat == true -> RemoteFailure.HOST_NETWORK_STRICT
        else -> RemoteFailure.PUNCH_FAILED
    }
}
