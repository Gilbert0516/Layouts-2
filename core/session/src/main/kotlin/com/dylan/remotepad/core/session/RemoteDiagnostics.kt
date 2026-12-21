package com.dylan.remotepad.core.session

import java.time.Instant

/**
 * 最近一次遠端連線的診斷快照（只在記憶體），給「回報問題」時一鍵複製（[exportText]）。
 *
 * 大陸使用者的遠端連線問題幾乎都卡在「哪一段的路沒通」：PSN 信令、推播 WebSocket、VPN 吃掉 UDP、
 * 本機 NAT、主機那邊的 NAT。光看失敗頁的一句話分不出來，請使用者抓 logcat 又不現實。
 * 所以 [HolepunchOpener] 每跑完一輪就把現場整理成一份快照：路由、UDP 綁定統計、NAT 判定、
 * 推播預檢、每次嘗試的階段與錯誤碼、主機端網路的判讀，以及最後一段已遮罩的原生 log。
 *
 * ## 不能出現的東西
 *
 * token、帳號（Account ID、Online ID）、金鑰、未遮罩的公網 IP。快照裡本來就只放結構化欄位與
 * [NativeLogInterpreter.rawLines] 篩過的 INFO 以上原生 log（與等待頁「詳細資料」同一份規則，
 * 那份已經給使用者看過；帶 accountId、skey 等欄位與 JSON 原文的行在那裡就整行丟了）；
 * [exportText] 輸出前再對 log 濾一次敏感行，並對整段做一次 IPv4 與 IPv6 遮罩。
 */
object RemoteDiagnostics {

    /** 一次打洞嘗試的結果。成功的那一次 [failure] 為 null。 */
    data class AttemptRecord(
        val index: Int,
        val portGuessing: Boolean,
        val stage: HolepunchStage?,
        val errorCode: Int?,
        val failure: RemoteFailure?,
    )

    /** 一輪遠端連線（[HolepunchOpener.open] 一次）的現場。 */
    data class Snapshot(
        val startedAtMillis: Long,
        val finishedAtMillis: Long,
        val networkKind: NetworkKind?,
        val route: RemoteRoute,
        val bypassStats: UdpBypassStats,
        val nat: NatHint?,
        val preflight: PushPreflightResult?,
        /** [preflight] 是不是沿用十分鐘內同一個網路與代理設定的 OK 結果。 */
        val preflightCached: Boolean,
        val attempts: List<AttemptRecord>,
        /** `ready`、`cancelled`、`failed:<RemoteFailure>`；整輪被協程取消時是 `aborted`。 */
        val outcome: String,
        val console: ConsoleNetworkObservation?,
        /** 已遮罩的原生 log（INFO 以上），最多 [RAW_LINES_CAP] 行。 */
        val rawLines: List<String>,
    )

    /** 串流頁回報的遠端會話結束原因（[recordStreamEnd]）。 */
    data class StreamEnd(
        val atMillis: Long,
        val reason: String,
        val durationMs: Long,
    )

    /** 原生 log 留多少行。失敗時最有用的是最後那一段。 */
    const val RAW_LINES_CAP: Int = 150

    @Volatile
    private var lastSnapshot: Snapshot? = null

    @Volatile
    private var lastStreamEnd: StreamEnd? = null

    /** 最近一輪的快照；這個行程還沒跑過遠端連線為 null。 */
    val latest: Snapshot? get() = lastSnapshot

    /** 最近一次遠端串流的結束原因。 */
    val latestStreamEnd: StreamEnd? get() = lastStreamEnd

    /** 由 [HolepunchOpener] 每輪結束時寫入。新的一輪會清掉上一輪的串流結束記錄（那是上一輪的事）。 */
    internal fun record(snapshot: Snapshot) {
        lastSnapshot = snapshot
        lastStreamEnd = null
    }

    /**
     * 遠端串流結束時由串流頁呼叫。[reason] 用穩定的英文代號（例如 QuitReason 的名稱），
     * **不要**放主機附帶的原因字串或任何識別資訊。
     */
    fun recordStreamEnd(reason: String, durationMs: Long) {
        lastStreamEnd = StreamEnd(
            atMillis = System.currentTimeMillis(),
            reason = reason.take(MAX_REASON_LENGTH),
            durationMs = durationMs.coerceAtLeast(0L),
        )
    }

    /** 可分享的純文字（英文欄位名）。沒有任何記錄時也回一段說明，呼叫端不必另外判斷。 */
    fun exportText(): String {
        val snapshot = lastSnapshot
        val streamEnd = lastStreamEnd
        val text = buildString {
            appendLine("Relaypad remote diagnostics")
            if (snapshot == null) {
                appendLine("no remote connection attempt in this app session")
            } else {
                appendSnapshot(snapshot)
            }
            if (streamEnd != null) {
                appendLine("stream_end.at: ${Instant.ofEpochMilli(streamEnd.atMillis)}")
                appendLine("stream_end.reason: ${streamEnd.reason}")
                appendLine("stream_end.duration_ms: ${streamEnd.durationMs}")
            }
            // 收的時候已經用 rawLines 濾過；這裡再濾一次，擋住任何沒走 DiagnosticRawLines 寫進快照的行
            // （測試替身、日後新增的寫入點），帳號資料寧可多擋一道也不能漏
            val raw = snapshot?.rawLines.orEmpty().filterNot(NativeLogInterpreter::isSensitiveLine)
            if (raw.isNotEmpty()) {
                appendLine("--- native log (last ${raw.size} lines) ---")
                raw.forEach { appendLine(it) }
            }
        }
        // 最後一道保險：整段再遮一次公網 IPv4 與 IPv6。候選位址、log 之外，
        // 手動代理位址（route.proxy）也可能是公網 IPv6，以前只遮了 IPv4
        return maskIpv6(IpMasking.mask(text))
    }

    private fun StringBuilder.appendSnapshot(s: Snapshot) {
        appendLine("started_at: ${Instant.ofEpochMilli(s.startedAtMillis)}")
        appendLine("elapsed_ms: ${(s.finishedAtMillis - s.startedAtMillis).coerceAtLeast(0L)}")
        appendLine("network: ${s.networkKind?.name ?: "unknown"}")
        appendLine("outcome: ${s.outcome}")

        val route = s.route
        appendLine("route.vpn_active: ${route.vpnActive}")
        appendLine(
            "route.udp_bypass: " +
                if (route.bypassNetworkHandle != null) "on (${route.bypassInterface ?: "?"})" else "off",
        )
        appendLine("route.proxy_source: ${route.proxySource.name}")
        appendLine("route.proxy: ${route.signalProxy?.display() ?: "none"}")
        appendLine(
            "udp_bypass.stats: ok=${s.bypassStats.ok} failed=${s.bypassStats.failed} " +
                "last_errno=${s.bypassStats.lastErrno}",
        )

        val nat = s.nat
        if (nat == null) {
            appendLine("nat: unknown")
        } else {
            appendLine(
                "nat: symmetric=${nat.symmetric ?: "unknown"} cgnat=${nat.cgnat} " +
                    "needs_port_guessing=${nat.needsPortGuessing} " +
                    "public_ipv4=${nat.publicIpv4?.let(IpMasking::maskAddress) ?: "unknown"}",
            )
        }

        appendLine(
            "push_preflight: ${s.preflight?.name ?: "skipped"}" + if (s.preflightCached) " (cached)" else "",
        )

        if (s.attempts.isEmpty()) appendLine("attempts: none")
        s.attempts.forEach { a ->
            appendLine(
                "attempt[${a.index}]: port_guessing=${a.portGuessing} stage=${a.stage?.name ?: "none"} " +
                    "error=${a.errorCode?.let { errorName(it) } ?: "none"} failure=${a.failure?.name ?: "none"}",
            )
        }

        val console = s.console
        if (console == null) {
            appendLine("console: not observed")
        } else {
            appendLine("console.nat_type: ${console.natType ?: "unknown"}")
            console.candidates.forEach { c ->
                val mapped = c.mappedAddress?.let { maskAddress(it) } ?: "-"
                appendLine(
                    "console.candidate: ${c.type.name} ${maskAddress(c.address)}:${c.port} " +
                        "mapped=$mapped:${c.mappedPort}",
                )
            }
            val assessment = console.assess()
            appendLine(
                "console.assess: public_ipv4=${assessment.publicIpv4?.let(IpMasking::maskAddress) ?: "unknown"} " +
                    "router_upnp=${assessment.routerUpnp ?: "unknown"} " +
                    "multi_layer_nat=${assessment.multiLayerNat ?: "unknown"} " +
                    "port_preserved=${assessment.portPreserved ?: "unknown"}",
            )
        }
    }

    /** ChiakiErrorCode → `代號(名稱)`，只認得 [ChiakiErrors] 列出的那幾個；不呼叫原生層。 */
    private fun errorName(code: Int): String {
        val name = when (code) {
            ERROR_SUCCESS -> "SUCCESS"
            ChiakiErrors.NETWORK -> "NETWORK"
            ChiakiErrors.HOST_DOWN -> "HOST_DOWN"
            ChiakiErrors.HOST_UNREACH -> "HOST_UNREACH"
            ChiakiErrors.INVALID_DATA -> "INVALID_DATA"
            ChiakiErrors.CANCELED -> "CANCELED"
            ChiakiErrors.TIMEOUT -> "TIMEOUT"
            ChiakiErrors.UNINITIALIZED -> "UNINITIALIZED"
            ChiakiErrors.HTTP_NONOK -> "HTTP_NONOK"
            ChiakiErrors.PSN_PUSH_STUCK -> "PSN_PUSH_STUCK"
            else -> null
        }
        return if (name == null) "$code" else "$code($name)"
    }

    /** 單一位址：IPv4 走 [IpMasking]；IPv6 只留第一段。 */
    private fun maskAddress(address: String): String =
        if (address.contains(':')) maskIpv6(address) else IpMasking.maskAddress(address)

    /**
     * 把文字裡的 IPv6 位址遮成 `2408:*`（只留第一段）。
     *
     * 要求至少三個冒號或含 `::`，避免把 `12:34:56` 這類時間誤當位址。鏈路本地（fe80）與
     * ULA（fc／fd）不能定位到人，原樣保留，與 [IpMasking] 對私有 IPv4 的處理一致。
     */
    internal fun maskIpv6(text: String): String = IPV6.replace(text) { match ->
        val value = match.value
        val colons = value.count { it == ':' }
        if (colons < 2 || (colons < 3 && !value.contains("::"))) return@replace value
        val first = value.substringBefore(':').lowercase()
        val local = first.startsWith("fe8") || first.startsWith("fe9") || first.startsWith("fea") ||
            first.startsWith("feb") || first.startsWith("fc") || first.startsWith("fd")
        if (local || first.isEmpty()) value else "$first:*"
    }

    private val IPV6 = Regex("""(?<![0-9A-Fa-f:.])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![0-9A-Fa-f:])""")

    private const val MAX_REASON_LENGTH = 64
}

/**
 * 最近幾行原生 log（INFO 以上，已用 [NativeLogInterpreter.rawLines] 篩過並遮罩），給 [RemoteDiagnostics]。
 * 在原生執行緒上被呼叫，自己同步。
 */
internal class DiagnosticRawLines(private val cap: Int = RemoteDiagnostics.RAW_LINES_CAP) {
    private val lock = Any()
    private val lines = ArrayDeque<String>()

    val listener = NativeLogListener { level, message ->
        val filtered = NativeLogInterpreter.rawLines(level, message)
        if (filtered.isEmpty()) return@NativeLogListener
        synchronized(lock) {
            filtered.forEach { lines.addLast(it) }
            while (lines.size > cap) lines.removeFirst()
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { lines.toList() }
}
