package com.dylan.remotepad.core.net.stun

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一次完整的 NAT 探測（07 §6.2）：公網 IPv4、CGNAT、對稱 NAT、埠分配行為。
 *
 * 這是連線醫生 v2 與「埠猜測自動開啟」共用的輸入。刻意做成不需要 Android Context、
 * 不需要 PSN 登入的純網路元件，所以免費使用者跑醫生時也拿得到完整結論。
 *
 * ## 關於伺服器清單
 *
 * 硬寫一份公開的 STUN 伺服器，而不是像 chiaki-ng 那樣去 GitHub 抓即時清單
 * （`holepunch.c:5718` 的 `get_stun_servers`）：連線醫生是免費功能，不該依賴第三方
 * 端點可用；而且那份清單是別人的 repo，抓取本身也讓一個本機診斷工具多一次外部請求。
 * 日後要換清單，走 Remote Config 下發即可——這個類別的 [servers] 是建構參數。
 */
class NatProbe(
    private val client: StunClient = StunClient(),
    private val servers: List<StunServer> = DEFAULT_SERVERS,
) {

    /**
     * 完整探測一次：對稱判定、埠分配、CGNAT 三個結論都給。給連線醫生用。
     *
     * @param routerWanIpv4 UPnP 回報的路由器 WAN IP；沒有就傳 null
     * @param routerBehindAnotherNat UPnP 探索回報 igd_status == 2（路由器 WAN 是保留位址）
     * @param vpnActive VPN 開著時 STUN 看到的是 VPN 出口，訊號②（STUN IP ≠ 路由器 WAN IP）不可信，要跳過
     */
    suspend fun inspect(
        routerWanIpv4: String? = null,
        routerBehindAnotherNat: Boolean = false,
        vpnActive: Boolean = false,
    ): NatProfile {
        // 同一個本地 socket 問多台：外部埠若不同就是對稱 NAT
        val answers = client.probeAll(servers)
        val ipv4Answers = answers.filterNotNull().filter { it.family == StunProtocol.FAMILY_IPV4 }
        val responsive = servers.filterIndexed { index, _ -> answers.getOrNull(index) != null }

        return NatProfile(
            publicIpv4 = ipv4Answers.firstOrNull()?.host,
            cgnat = NatRules.isCgnat(
                publicIpv4 = ipv4Answers.firstOrNull()?.host,
                routerWanIpv4 = routerWanIpv4,
                routerBehindAnotherNat = routerBehindAnotherNat,
                vpnActive = vpnActive,
            ),
            symmetric = NatRules.isSymmetric(ipv4Answers.map { it.port }),
            // 一台都沒回就不要再花三次逾時去取樣，結論一定是 UNKNOWN
            allocation = if (responsive.isEmpty()) {
                PortAllocation.UNKNOWN
            } else {
                sampleAllocation(responsive)
            },
            respondedServers = answers.count { it != null },
        )
    }

    /**
     * 給遠端連線頁用的輕量版（P1-7）：只做對稱判定與埠分配取樣，兩者併行，目標 1 到 2 秒內回來。
     *
     * 與 [inspect] 的兩個差別：
     * - 不等對稱判定的結果就開始取樣（正式版要先知道誰活著才輪詢，輕量版直接輪全部），
     *   兩段併行才塞得進連線前那一兩秒；
     * - CGNAT 只剩訊號①（100.64/10）：這裡沒有 UPnP 輸入，為了它多花兩秒探索路由器，
     *   就違背了「連線前不要讓使用者乾等」這件事。
     *
     * 逾時採總預算制：時間到就整個放棄，回一份 [PortAllocation.UNKNOWN] 的結論。
     * UNKNOWN 不會觸發埠猜測（見 [NatProfile.needsPortGuessing]），所以最壞的後果只是
     * 退回「第一次打洞失敗再自動開一次」那條原本就存在的退路，不會讓連線多等。
     */
    suspend fun quickInspect(): NatProfile {
        val measured = withTimeoutOrNull(QUICK_BUDGET_MS) {
            coroutineScope {
                val answers = async { client.probeAll(servers) }
                val allocation = async { sampleAllocation(servers) }
                answers.await() to allocation.await()
            }
        }
        val answers = measured?.first.orEmpty()
        val allocation = measured?.second ?: PortAllocation.UNKNOWN
        val ipv4Answers = answers.filterNotNull().filter { it.family == StunProtocol.FAMILY_IPV4 }

        return NatProfile(
            publicIpv4 = ipv4Answers.firstOrNull()?.host,
            cgnat = NatRules.isCgnat(ipv4Answers.firstOrNull()?.host, routerWanIpv4 = null),
            symmetric = NatRules.isSymmetric(ipv4Answers.map { it.port }),
            allocation = allocation,
            respondedServers = answers.count { it != null },
        )
    }

    /**
     * 量埠分配行為：**每次都是一個新的本地 socket**（[StunClient.probeOne] 會自己開一個），
     * 外部埠的增量才代表 NAT 的分配策略。
     *
     * 兩個刻意的決定：
     * - **輪詢 [pool] 裡的伺服器**而不是固定打第一台（10 §2 P1-5）。舊寫法在第一台掛掉時
     *   三次取樣全落空，埠分配就成了 UNKNOWN，連帶「要不要開埠猜測」也判不出來，
     *   而另外兩台其實好好的。
     * - **三次取樣依序做，不併行**。併行雖然快一點，但三個 socket 幾乎同時建立時，回應
     *   抵達的順序不保證等於 NAT 分配外部埠的順序，而 [NatRules.classifyAllocation] 判的
     *   正是「照順序看增量」——順序一亂，本來規律的 NAT 會被判成 RANDOM。取樣本身很快
     *   （每次一個 20 bytes 的往返），省下的時間不值得換掉判定的正確性。
     */
    private suspend fun sampleAllocation(pool: List<StunServer>): PortAllocation {
        if (pool.isEmpty()) return PortAllocation.UNKNOWN
        val ports = buildList {
            repeat(ALLOCATION_SAMPLES) { index ->
                client.probeOne(pool[index % pool.size])
                    ?.takeIf { answer -> answer.family == StunProtocol.FAMILY_IPV4 }
                    ?.let { answer -> add(answer.port) }
            }
        }
        return NatRules.classifyAllocation(ports)
    }

    companion object {
        /**
         * 取樣幾個 socket。三個夠判斷「固定增量」與「隨機」，再多只是拉長醫生跑一次的時間。
         */
        const val ALLOCATION_SAMPLES: Int = 3

        /** [quickInspect] 的總預算：連線前的前置檢查，超過兩秒使用者就會覺得按鈕沒反應。 */
        const val QUICK_BUDGET_MS: Long = 2_000

        /**
         * 預設伺服器。挑不同組織的服務，避免同一家的兩台落在同一個 anycast 節點上，
         * 那樣對稱 NAT 的判定會出現偽陰性。
         *
         * 第三台原本是 `stun1.l.google.com`，跟上面那句「不同組織」自相矛盾——三台裡兩台
         * Google，對稱 NAT 只剩兩個獨立樣本（10 §2 P1-5）。換成 Nextcloud 的公開服務，
         * 它跑在 443 而不是 3478，順便也測到「只開得出 443」的受限網路。
         */
        val DEFAULT_SERVERS: List<StunServer> = listOf(
            StunServer("stun.cloudflare.com"),
            StunServer("stun.l.google.com", 19302),
            StunServer("stun.nextcloud.com", 443),
        )
    }
}
