package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 07 §10 失敗歸因對照表，一列一條。
 *
 * 這張表是「連線失敗時我們對使用者說什麼」的全部依據，而 03 §3.2 的競品差評分析說
 * 說不清楚失敗原因正是差評主因。表上每一種情境在真機上都要換一個網路環境才重現得出來
 * （對稱 NAT 要換路由器、CGNAT 要換電信商、主機沒回應要去關主機電源），所以規則本身
 * 一定要在 JVM 上被鎖死——真機矩陣（07 §15.1）驗的是「量得準不準」，這裡驗的是
 * 「量到之後說對不對」。
 */
class RemoteFailureClassifierTest {

    private fun classify(
        stage: HolepunchStage?,
        errorCode: Int? = null,
        randomAllocation: Boolean? = null,
        symmetric: Boolean? = null,
        cgnat: Boolean = false,
        vpnBlocking: Boolean = false,
        consoleMultiLayerNat: Boolean? = null,
    ): RemoteFailure = RemoteFailureClassifier.classify(
        stage = stage,
        errorCode = errorCode,
        randomAllocation = randomAllocation,
        symmetric = symmetric,
        cgnat = cgnat,
        vpnBlocking = vpnBlocking,
        consoleMultiLayerNat = consoleMultiLayerNat,
    )

    /** check_candidates 等不到任何候選回應時的錯誤碼：真正「打不通」的那一種。 */
    private val unreachable = ChiakiErrors.HOST_UNREACH

    // ---- open() 連會話都沒開起來 ----

    @Test
    fun `opening the session at all failed is the psn side`() {
        // stage 還沒存在，現場只有錯誤碼；這時講「打不通主機」是誣賴網路
        assertEquals(RemoteFailure.PSN_UNREACHABLE, classify(stage = null, errorCode = ChiakiErrors.NETWORK))
    }

    // ---- 07 §10 第一列：PSN 登入過期 ----

    @Test
    fun `http non-ok while creating the session means the token was rejected`() {
        // PSN 路徑上的 HTTP 非 200 只有一個意思：這組 token 不被接受，只有重新登入有用
        assertEquals(
            RemoteFailure.NEEDS_RELOGIN,
            classify(HolepunchStage.CREATING_SESSION, ChiakiErrors.HTTP_NONOK),
        )
    }

    @Test
    fun `a network error while creating the session is not a login problem`() {
        // 飛航模式被講成「登入過期」是 10 §1.4 點名的那個坑，這裡把它擋在單測
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.CREATING_SESSION, ChiakiErrors.NETWORK),
        )
    }

    @Test
    fun `the idle stage is treated exactly like creating the session`() {
        // 原生端還沒推進 stage 就掛掉，等同「建立會話沒過」——兩條路不能給不一樣的說法
        assertEquals(RemoteFailure.NEEDS_RELOGIN, classify(HolepunchStage.IDLE, ChiakiErrors.HTTP_NONOK))
        assertEquals(RemoteFailure.PSN_UNREACHABLE, classify(HolepunchStage.IDLE, ChiakiErrors.TIMEOUT))
    }

    @Test
    fun `creating the offer is still the psn side`() {
        // OFFER 產生與上傳都還沒碰到主機，逾時也不該說成「主機沒回應」
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.CREATING_OFFER, ChiakiErrors.TIMEOUT),
        )
    }

    // ---- 07 §10 第三列：主機離線 ----

    @Test
    fun `a timeout while starting the session means the console did not answer`() {
        // 這一步是 PSN 去叫醒主機並等它回話；逾時 = 主機關機或電源設定沒開網路喚醒
        assertEquals(
            RemoteFailure.HOST_OFFLINE,
            classify(HolepunchStage.STARTING_SESSION, ChiakiErrors.TIMEOUT),
        )
    }

    @Test
    fun `a non-timeout while starting the session stays on the psn side`() {
        // 不是逾時就沒有「主機沒回應」的證據，不要誣賴主機讓使用者跑去檢查電源
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.STARTING_SESSION, ChiakiErrors.NETWORK),
        )
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.STARTING_SESSION, ChiakiErrors.HTTP_NONOK),
        )
    }

    // ---- 07 §10 第四列：對稱 NAT ----

    @Test
    fun `random port allocation measured during the punch means symmetric nat`() {
        // 打洞當下量到的埠分配是最直接的證據，連線前的 NAT 判定沒測到也不影響
        assertEquals(
            RemoteFailure.NAT_SYMMETRIC,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, randomAllocation = true),
        )
    }

    @Test
    fun `a symmetric verdict from the pre-flight probe is enough on its own`() {
        // readStunAllocation 可能回不出東西（會話已經壞掉），這時靠連線前量的那一份
        assertEquals(
            RemoteFailure.NAT_SYMMETRIC,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, symmetric = true),
        )
    }

    @Test
    fun `symmetric wins over cgnat when both are true`() {
        // 兩者同時成立時先給能在 App 內動手的那一條（開埠猜測），CGNAT 那條只能換網路
        assertEquals(
            RemoteFailure.NAT_SYMMETRIC,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, symmetric = true, cgnat = true),
        )
    }

    // ---- 07 §10 第五列：CGNAT ----

    @Test
    fun `cgnat alone gets its own message`() {
        // 跟對稱 NAT 分開只為了一句話：手動埠轉發在這裡沒有用，不然使用者會去路由器白忙
        assertEquals(
            RemoteFailure.CGNAT,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, cgnat = true),
        )
    }

    // ---- 07 §10 第七列：一般打洞逾時 ----

    @Test
    fun `a punch failure with nothing measured is just a punch failure`() {
        // 什麼都沒量到就不要瞎猜成對稱 NAT；這一種的建議是「重試並自動開埠猜測」
        assertEquals(
            RemoteFailure.PUNCH_FAILED,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable),
        )
    }

    @Test
    fun `an unknown symmetric verdict must not be read as not symmetric`() {
        // isSymmetric 的 null 是「樣本不足」而不是「不是」；把 null 當 false 會讓
        // 對稱 NAT 的使用者一直看到「再試一次」
        assertEquals(
            RemoteFailure.PUNCH_FAILED,
            classify(
                HolepunchStage.PUNCHING_CONTROL,
                unreachable,
                randomAllocation = null,
                symmetric = null,
            ),
        )
    }

    @Test
    fun `a sequential allocation does not get blamed on nat`() {
        // 量到規律分配就代表這個 NAT 本來可以打洞，失敗是別的原因
        assertEquals(
            RemoteFailure.PUNCH_FAILED,
            classify(HolepunchStage.PUNCHING_CONTROL, ChiakiErrors.NETWORK, randomAllocation = false),
        )
    }

    // ---- 不該發生但要有說法的那一格 ----

    @Test
    fun `failing after the control channel is ready is not a network verdict`() {
        // 走到這裡代表洞已經打通，掛在交接那一段；給任何一種網路說法都是錯的
        assertEquals(
            RemoteFailure.UNKNOWN,
            classify(HolepunchStage.CONTROL_READY, ChiakiErrors.INVALID_DATA),
        )
    }

    // ---- 主機沒回應：上游回的是 HOST_DOWN ----

    @Test
    fun `host down while starting the session means the console did not answer`() {
        // holepunch.c:1103-1106 把等主機加入的逾時換成 HOST_DOWN；只認 TIMEOUT 的話這一檔永遠出不來
        assertEquals(
            RemoteFailure.HOST_OFFLINE,
            classify(HolepunchStage.STARTING_SESSION, ChiakiErrors.HOST_DOWN),
        )
    }

    // ---- 推播 WebSocket 卡死 ----

    @Test
    fun `a stuck push channel is the psn side`() {
        // 看門狗放棄的建立會話：WebSocket 一直沒開起來，跟 token 無關
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.CREATING_SESSION, ChiakiErrors.PSN_PUSH_STUCK),
        )
    }

    // ---- 打洞那一步的傳話逾時 ----

    @Test
    fun `a timeout during the punch step is psn relaying, not nat`() {
        // 等 OFFER／ACK／ACCEPT 的逾時回 TIMEOUT；這時連 UDP 都還沒互打，NAT 的證據再多也不相干
        assertEquals(
            RemoteFailure.SIGNALING_TIMEOUT,
            classify(
                HolepunchStage.PUNCHING_CONTROL,
                ChiakiErrors.TIMEOUT,
                randomAllocation = true,
                symmetric = true,
                cgnat = true,
                vpnBlocking = true,
                consoleMultiLayerNat = true,
            ),
        )
    }

    // ---- VPN 吃掉了 UDP ----

    @Test
    fun `vpn blocking wins over every nat verdict`() {
        // 開著 VPN 又沒綁回實體網路時，連線前量的 NAT 也是隧道那一端的，不能拿來講
        assertEquals(
            RemoteFailure.VPN_BLOCKING,
            classify(
                HolepunchStage.PUNCHING_CONTROL,
                unreachable,
                randomAllocation = true,
                symmetric = true,
                cgnat = true,
                vpnBlocking = true,
            ),
        )
    }

    @Test
    fun `vpn blocking is only a punch-step verdict`() {
        // PSN 那一段的失敗跟 UDP 走哪裡無關
        assertEquals(
            RemoteFailure.PSN_UNREACHABLE,
            classify(HolepunchStage.CREATING_SESSION, ChiakiErrors.NETWORK, vpnBlocking = true),
        )
        assertEquals(
            RemoteFailure.HOST_OFFLINE,
            classify(HolepunchStage.STARTING_SESSION, ChiakiErrors.HOST_DOWN, vpnBlocking = true),
        )
    }

    @Test
    fun `vpn blocking needs a vpn and a failed bypass`() {
        val vpnNoBypass = RemoteRoute.DIRECT.copy(vpnActive = true)
        val vpnWithBypass = vpnNoBypass.copy(bypassNetworkHandle = 42L, bypassInterface = "wlan0")

        // 沒開 VPN：怎麼樣都不算
        assertEquals(false, RemoteFailureClassifier.vpnBlocking(RemoteRoute.DIRECT, UdpBypassStats(0, 5, 1)))
        assertEquals(false, RemoteFailureClassifier.vpnBlocking(null, null))
        // 開著 VPN 卻找不到實體網路可綁
        assertEquals(true, RemoteFailureClassifier.vpnBlocking(vpnNoBypass, null))
        // 有網路可綁，但一個都沒綁上
        assertEquals(true, RemoteFailureClassifier.vpnBlocking(vpnWithBypass, UdpBypassStats(0, 3, 64)))
        // 有綁成功過：打不通是別的原因
        assertEquals(false, RemoteFailureClassifier.vpnBlocking(vpnWithBypass, UdpBypassStats(2, 1, 64)))
        // 還沒建過任何 UDP socket：統計沒有證據
        assertEquals(false, RemoteFailureClassifier.vpnBlocking(vpnWithBypass, UdpBypassStats.NONE))
    }

    @Test
    fun `the full overload wires route and bypass stats into the verdict`() {
        val route = RemoteRoute.DIRECT.copy(vpnActive = true, bypassNetworkHandle = 42L, bypassInterface = "wlan0")
        assertEquals(
            RemoteFailure.VPN_BLOCKING,
            RemoteFailureClassifier.classify(
                stage = HolepunchStage.PUNCHING_CONTROL,
                errorCode = unreachable,
                allocation = null,
                nat = null,
                route = route,
                bypass = UdpBypassStats(ok = 0, failed = 4, lastErrno = 1),
            ),
        )
    }

    // ---- 主機那一側的網路太嚴格 ----

    @Test
    fun `a multi-layer nat on the console side is blamed only when our side is clean`() {
        assertEquals(
            RemoteFailure.HOST_NETWORK_STRICT,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, consoleMultiLayerNat = true),
        )
        // 本機這側有問題時先講本機的（App 內能動手的那一條）
        assertEquals(
            RemoteFailure.NAT_SYMMETRIC,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, symmetric = true, consoleMultiLayerNat = true),
        )
        assertEquals(
            RemoteFailure.CGNAT,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, cgnat = true, consoleMultiLayerNat = true),
        )
    }

    @Test
    fun `an unknown console nat does not count as strict`() {
        // 資料不足（沒看到 STATIC 候選）不能說成主機網路有問題
        assertEquals(
            RemoteFailure.PUNCH_FAILED,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, consoleMultiLayerNat = null),
        )
        assertEquals(
            RemoteFailure.PUNCH_FAILED,
            classify(HolepunchStage.PUNCHING_CONTROL, unreachable, consoleMultiLayerNat = false),
        )
    }

    @Test
    fun `the full overload reads the console assessment`() {
        val observation = ConsoleNetworkObservation(
            observedAtMillis = 0L,
            candidates = listOf(
                ConsoleCandidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", 9295, null, 0),
                // STATIC 的外部位址是私有位址：主機的路由器上面還有一層 NAT
                ConsoleCandidate(ConsoleCandidate.Type.STATIC, "10.0.0.5", 9295, null, 0),
                ConsoleCandidate(ConsoleCandidate.Type.STUN, "203.0.113.7", 41000, null, 0),
            ),
            natType = 2,
        )
        assertEquals(
            RemoteFailure.HOST_NETWORK_STRICT,
            RemoteFailureClassifier.classify(
                stage = HolepunchStage.PUNCHING_CONTROL,
                errorCode = unreachable,
                allocation = StunAllocation(increment = 1, random = false),
                nat = NatHint(symmetric = false, cgnat = false, needsPortGuessing = false),
                console = observation.assess(),
            ),
        )
    }
}
