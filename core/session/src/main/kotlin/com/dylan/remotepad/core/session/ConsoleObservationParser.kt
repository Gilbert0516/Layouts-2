package com.dylan.remotepad.core.session

/**
 * 從打洞期間的原生 VERBOSE 日誌解析主機端網路（[ConsoleNetworkObservation]）。純 Kotlin，JVM 可測。
 *
 * ## 為什麼只能從 log 拿
 *
 * 主機的候選位址與 natType 都在 holepunch.c 私有的 Session／ConnectionRequest 結構裡，
 * 不改 chiaki-ng 就讀不到；唯一露出來的是 VERBOSE 日誌：
 * - `print_candidate`（holepunch.c:5945-5968）：打 CTRL 洞之前對主機每個候選各印一塊（:1564），
 *   標頭一行、接著 `Address: `、`Mapped Address: `、`Port: `、`Mapped Port: ` 各一行（每行一則訊息）；
 *   `check_candidates` 選中之後先印 `Selected Candidate` 再把選中的那個印一次（:4503-4504）。
 * - 推播通知：WebSocket 收到的每則通知以 VERBOSE 整段 pretty print（:2253）。主機的 OFFER 在
 *   `payload` 字串裡，所以欄位是跳脫過的 `\"natType\":2`；localPeerAddr 帶 `\"platform\":\"PROSPERO\"`
 *   （PS5）或 `ORBIS`（PS4）。我們自己送出的 OFFER（platform 是 `REMOTE_PLAY`）不經 WebSocket 回來。
 *
 * ## 安全
 *
 * 餵進來的是含 token、帳號與金鑰的原文。這個類別**只留結構化欄位**（候選位址、埠、natType），
 * 不保存任何一行原文，也不把原文交給別人。
 *
 * ## 用法
 *
 * 每次打洞嘗試用一個新的實例，掛在 [NativeLog.captureVerbose] 上逐則餵 [accept]，結束時取 [snapshot]。
 * [accept] 會同時被打洞主執行緒與 WebSocket 執行緒呼叫，內部自己同步。
 *
 * ## 只收第一輪
 *
 * 一次嘗試只打 CTRL 洞（DATA 洞在交給串流會話之後才打，那時已經不旁聽了）。保險起見，
 * 看到 `Selected Candidate` 之後就不再收任何候選：那之後的一塊是選中者的重印，再之後如果還有，
 * 也是下一輪的。另外同一個（類型、位址、埠）只收一次。
 */
class ConsoleObservationParser {

    private val lock = Any()
    private val candidates = ArrayList<ConsoleCandidate>()
    private var natType: Int? = null

    /** 正在收的那一塊；標頭是不認得的類型時為 null，後面的欄位行就沒有地方掛、直接丟掉。 */
    private var pending: Pending? = null

    /** 看過 `Selected Candidate` 之後不再收候選（見類別說明「只收第一輪」）。 */
    private var frozen = false

    private class Pending(val type: ConsoleCandidate.Type) {
        var address: String? = null
        var mappedAddress: String? = null
        var port: Int? = null
        var mappedPort: Int? = null

        /** 「Mapped Address: 」那一行到過沒有（值可能是空字串，所以不能看 [mappedAddress]）。 */
        var mappedAddressSeen = false

        /** print_candidate 的四行都到了；最後一行是 Mapped Port。 */
        val complete: Boolean get() = address != null && port != null && mappedPort != null && mappedAddressSeen
    }

    /** 餵一則 VERBOSE 訊息（可能多行）。 */
    fun accept(message: String) {
        synchronized(lock) {
            if (natType == null) parseOffer(message)
            // print_candidate 的每一行都不含 `{`；含 `{` 的是推播通知那類 JSON，整則跳過，
            // 免得 JSON 裡碰巧長得像「Address: 」的字串被當成欄位行
            if (message.contains('{')) return
            for (raw in message.split('\n')) acceptLine(raw.trim())
        }
    }

    /** 目前為止的觀察；什麼都沒看到時回 null。 */
    fun snapshot(nowMillis: Long): ConsoleNetworkObservation? = synchronized(lock) {
        if (candidates.isEmpty() && natType == null) {
            null
        } else {
            ConsoleNetworkObservation(
                observedAtMillis = nowMillis,
                candidates = candidates.toList(),
                natType = natType,
            )
        }
    }

    private fun acceptLine(line: String) {
        if (line.isEmpty()) return
        if (line == SELECTED) {
            frozen = true
            pending = null
            return
        }
        if (line.startsWith(HEADER_PREFIX)) {
            // 不認得的類型（「CANDIDATE TYPE UNKNOWN」或上游新加的）headerType 回 null：
            // pending 清空，它後面的欄位行沒有地方掛，不會誤記到上一塊
            val type = headerType(line)
            pending = if (frozen || type == null) null else Pending(type)
            return
        }
        // 別的執行緒的 VERBOSE 可能插在一塊的中間；不是欄位行就略過，不打斷這一塊
        val current = pending ?: return
        // 四個前綴用 startsWith 比對、互不為前綴（「Mapped Address:」不以「Address:」開頭），
        // 順序無關；照 print_candidate 的順序寫
        when {
            line.startsWith(FIELD_ADDRESS) -> current.address = line.removePrefix(FIELD_ADDRESS).trim()
            line.startsWith(FIELD_MAPPED_ADDRESS) -> {
                current.mappedAddress = line.removePrefix(FIELD_MAPPED_ADDRESS).trim().ifEmpty { null }
                current.mappedAddressSeen = true
            }
            line.startsWith(FIELD_PORT) -> current.port = line.removePrefix(FIELD_PORT).trim().toIntOrNull()
            line.startsWith(FIELD_MAPPED_PORT) -> {
                current.mappedPort = line.removePrefix(FIELD_MAPPED_PORT).trim().toIntOrNull()
            }
            else -> return
        }
        if (current.complete) {
            commit(current)
            pending = null
        }
    }

    private fun commit(p: Pending) {
        val address = p.address?.takeIf { it.isNotEmpty() } ?: return
        val port = p.port ?: return
        val candidate = ConsoleCandidate(
            type = p.type,
            address = address,
            port = port,
            mappedAddress = p.mappedAddress,
            mappedPort = p.mappedPort ?: 0,
        )
        val duplicate = candidates.any {
            it.type == candidate.type && it.address == candidate.address && it.port == candidate.port
        }
        if (!duplicate) candidates += candidate
    }

    /**
     * 主機 OFFER 的 natType。一則通知就是一整段 JSON，欄位在 payload 字串裡、跳脫層數不固定，
     * 所以正則對引號前的反斜線一律寬鬆（`\\*"`）。
     *
     * 只採「確定是主機發的」：同一則裡有 `action` 為 OFFER，而且 platform 是 PROSPERO／ORBIS、
     * 沒有任何 REMOTE_PLAY。認不出 platform 就不採——拿到錯的 natType 比沒有更糟。
     */
    private fun parseOffer(message: String) {
        if (!OFFER_ACTION.containsMatchIn(message)) return
        val platforms = PLATFORM.findAll(message).map { it.groupValues[1] }.toList()
        if (platforms.isEmpty()) return
        if (platforms.any { it == PLATFORM_CLIENT }) return
        if (platforms.none { it in CONSOLE_PLATFORMS }) return
        val value = NAT_TYPE.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return
        natType = value
    }

    private fun headerType(line: String): ConsoleCandidate.Type? {
        if (!line.startsWith(HEADER_PREFIX)) return null
        return when {
            line.contains("LOCAL CANDIDATE") -> ConsoleCandidate.Type.LOCAL
            // 上游把 STATIC（主機自己 UPnP 拿到的外部位址）印成 REMOTE CANDIDATE（holepunch.c:5952）
            line.contains("REMOTE CANDIDATE") -> ConsoleCandidate.Type.STATIC
            line.contains("STUN CANDIDATE") -> ConsoleCandidate.Type.STUN
            line.contains("DERIVED CANDIDATE") -> ConsoleCandidate.Type.DERIVED
            else -> null
        }
    }

    private companion object {
        const val HEADER_PREFIX = "--------------"
        const val SELECTED = "Selected Candidate"
        // 不含冒號後的空白：行已經 trim 過，值是空字串時（例如沒有 Mapped Address）就只剩「Mapped Address:」
        const val FIELD_ADDRESS = "Address:"
        const val FIELD_MAPPED_ADDRESS = "Mapped Address:"
        const val FIELD_PORT = "Port:"
        const val FIELD_MAPPED_PORT = "Mapped Port:"

        const val PLATFORM_CLIENT = "REMOTE_PLAY"
        val CONSOLE_PLATFORMS = setOf("PROSPERO", "ORBIS")

        val OFFER_ACTION = Regex("""\\*"action\\*"\s*:\s*\\*"OFFER\\*"""")
        val PLATFORM = Regex("""\\*"platform\\*"\s*:\s*\\*"([A-Z_]+)\\*"""")
        val NAT_TYPE = Regex("""\\*"natType\\*"\s*:\s*(-?\d+)""")
    }
}
