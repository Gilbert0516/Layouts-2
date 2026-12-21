package com.dylan.remotepad.core.session

/** 從一行原生 log 解讀出的事件。 */
data class NativeLogEvent(
    val kind: ConnectLogKind,
    val detail: String? = null,
)

/**
 * 原生 log → 等待頁事件的純規則（docs/16 §9 等待頁改版）。
 *
 * 只收 ERROR／WARN／INFO：chiaki-ng 把「會話建立」「主機加入」「CTRL 打通」這幾個里程碑寫在
 * VERBOSE，而 VERBOSE 同時帶著整段 PSN JSON 與註冊封包的 hexdump（含金鑰），不值得為了幾行字收進來。
 * 那幾個里程碑改由 Kotlin 端看 [HolepunchStage] 發（[HolepunchLogSteps]）；這裡只解讀 Kotlin
 * 看不到的東西——主機從哪個位址回應、註冊走到哪。
 *
 * UPnP 的幾句刻意不解讀：探索逾時後上游的探索執行緒還會晚兩秒再寫一句「找不到」，
 * 那時畫面上已經往下走了好幾行，照寫就會在中間冒出一行重複的「沒有 UPnP」。
 * UPnP 的結論由 [HolepunchOpener] 在探索返回當下發，只有一個權威來源。
 *
 * 字句取自 chiaki-ng 原始碼（行號供對照）；上游改字的後果只是少一行事件，不會出錯。
 */
object NativeLogInterpreter {

    /** holepunch.c:4709／4762 `Sent response to %s:%d` */
    private val SENT_RESPONSE = Regex("""Sent response to (\S+):(\d+)""")

    /** holepunch.c:4436 `check_candidates: Received new candidate at %s:%d` */
    private val NEW_CANDIDATE = Regex("""Received new candidate at (\S+):(\d+)""")

    /** session.c:1111 `%s successfully registered for Remote Play` */
    private val REGISTERED_NAME = Regex("""^(.+) successfully registered for Remote Play$""")

    /** chiaki_log_hexdump 的表頭（log.c）。 */
    private val HEXDUMP_HEADER = Regex("""^offset 0 +1 +2 """)

    /** chiaki_log_hexdump 的資料列：`%6zx ` 位移加十六組兩位十六進位。 */
    private val HEXDUMP_ROW = Regex("""^\s*[0-9a-f]{1,8} +([0-9a-f]{2} +){2,}""")

    /** 解讀一行；不是等待頁關心的事件回 null。 */
    fun interpret(message: String): NativeLogEvent? {
        val line = message.trim()
        if (line.isEmpty()) return null

        // holepunch.c:4905：收到 customData1 = 主機已經加入這個 PSN 會話，接下來是等主機的 OFFER
        if (line.startsWith("decode_customdata1:")) return NativeLogEvent(ConnectLogKind.WAITING_CONSOLE)

        SENT_RESPONSE.find(line)?.let { match ->
            return NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED, IpMasking.maskAddress(match.groupValues[1]))
        }
        NEW_CANDIDATE.find(line)?.let { match ->
            return NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED, IpMasking.maskAddress(match.groupValues[1]))
        }
        // holepunch.c:4452：主機的探測封包到了，下一行才是位址；先記一筆沒有位址的，
        // 緊接著的 Sent response 會由 [ConnectLogBook] 的去重規則補上位址
        if (line == "Responding to request") return NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED)

        // regist.c:282、349：打通之後的 PSN 註冊
        if (line.startsWith("REGIST - Starting RUDP session") || line.startsWith("Regist connected to")) {
            return NativeLogEvent(ConnectLogKind.REGISTERING)
        }
        REGISTERED_NAME.find(line)?.let { match ->
            return NativeLogEvent(ConnectLogKind.REGISTERED, match.groupValues[1].trim().ifEmpty { null })
        }
        // session.c:483
        if (line == "Console auto registered successfully") return NativeLogEvent(ConnectLogKind.REGISTERED)
        // session.c:1142
        if (line.startsWith("PSN regist failed")) return NativeLogEvent(ConnectLogKind.FAILED)

        return null
    }

    /**
     * 一行原生 log 要不要進「詳細資料」、進的話長什麼樣。
     *
     * 多行訊息拆開逐行判斷（stun.h 有幾句帶 `\n`）；丟掉空行與 hexdump（log.c 的
     * `chiaki_log_hexdump` 在錯誤路徑上會以 ERROR 等級印封包）；丟掉帶帳號識別的行
     * （[isSensitiveLine]）；公網 IPv4 遮成前兩段。
     *
     * 這份輸出同時進等待頁「詳細資料」與 [RemoteDiagnostics] 的「分享診斷記錄」，
     * 後者會被貼到信裡、論壇上，所以寧可多丟幾行，也不能讓一行帳號資料漏出去。
     */
    fun rawLines(level: LogLevel, message: String): List<String> {
        if (level == LogLevel.VERBOSE || level == LogLevel.DEBUG) return emptyList()
        return message.split('\n')
            .map { it.trimEnd() }
            .filter {
                it.isNotBlank() &&
                    !HEXDUMP_HEADER.containsMatchIn(it) &&
                    !HEXDUMP_ROW.containsMatchIn(it) &&
                    !isSensitiveLine(it)
            }
            .map { IpMasking.mask(it) }
    }

    /**
     * 會帶出帳號識別的行，整行丟掉、不嘗試遮罩。
     *
     * 只濾 VERBOSE 不夠：chiaki-ng 有幾處在 **ERROR** 等級印會話資料——holepunch.c:4979、4987
     * 把整段會話 JSON 以 `JSON_C_TO_STRING_PRETTY` 印出來（含 `accountId`、`skey`、
     * `defaultRouteMacAddr`、`localHashedId`），:5334 印 `Failed to decode skey: '%s'`，
     * :5379 印 `Failed to decode localHashedId: '%s'`。子模組不改，只能在出口擋。
     *
     * 四條規則：
     * - 含 [SENSITIVE_KEYS] 欄位名的行：單行 JSON 與錯誤訊息都會帶欄位名；
     * - 「解碼失敗並把原值用單引號印出來」的行（[ECHOED_DECODE_FAILURE]）：例如 :1184
     *   `Failed to decode "customData1": '%s'`，值是主機端帶過來的會話資料。只擋有回顯原值的那種，
     *   實機常見的 `decode_customdata1: customData1 contains 1 extra byte(s)` 沒帶值，照樣留著；
     * - trim 後以 `{`、`}`、`"`、`[`、`]` 開頭的行：pretty JSON 拆成多行之後，巢狀物件的值
     *   （例如 `"data": {` 底下那幾行）不見得跟欄位名在同一行，只靠欄位名擋不完。
     *   正常的人話 log 不會用這幾個字元開頭，誤殺的代價只是「詳細資料」少一行；
     * - 行中嵌著 JSON 物件（`{"` 或跳脫過的 `{\"`）：:4978、:4985 的
     *   `Couldn't parse the following json: %s` 把整段收到的訊息原文接在句子後面，
     *   開頭是人話、前兩條都擋不到，而那段原文就是含 skey 的會話訊息。
     *
     * 不做遮罩而是整行丟：這些值的格式（Base64、十六進位、MAC）各不相同，遮漏一種就是外洩。
     */
    internal fun isSensitiveLine(line: String): Boolean {
        if (SENSITIVE_KEYS.any { line.contains(it, ignoreCase = true) }) return true
        if (ECHOED_DECODE_FAILURE.containsMatchIn(line)) return true
        if (EMBEDDED_JSON.any { line.contains(it) }) return true
        val head = line.trimStart().firstOrNull() ?: return false
        return head in JSON_LINE_STARTS
    }

    /** 會話 JSON 裡能識別帳號或裝置的欄位名（holepunch.c 的 session 物件）。 */
    private val SENSITIVE_KEYS = listOf("accountId", "skey", "localHashedId", "defaultRouteMacAddr")

    /** `Failed to decode <欄位>: '<原值>'` 這種把原值回顯出來的解碼失敗。 */
    private val ECHOED_DECODE_FAILURE = Regex("""failed to decode.*: '""", RegexOption.IGNORE_CASE)

    /** 嵌在句子中間的 JSON 物件開頭（原樣與跳脫過的兩種）。 */
    private val EMBEDDED_JSON = listOf("{\"", "{\\\"")

    /** pretty JSON 每一行 trim 後的開頭字元。 */
    private val JSON_LINE_STARTS = setOf('{', '}', '"', '[', ']')
}

/**
 * 公網 IPv4 遮罩：等待頁與「詳細資料」可能被截圖分享，公網位址只留前兩段（`113.87.*.*`）。
 *
 * 私有位址（區網、迴環、鏈路本地、CGNAT 共享段）原樣保留：它們不能定位到人，
 * 而「主機從 192.168.31.133 回應」正是判斷有沒有走區網的關鍵線索。
 */
object IpMasking {

    private val IPV4 = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")

    /** 把文字裡所有公網 IPv4 遮掉。 */
    fun mask(text: String): String = IPV4.replace(text) { match ->
        val octets = match.groupValues.drop(1).map { it.toInt() }
        if (octets.any { it > 255 } || !isPublic(octets)) match.value else "${octets[0]}.${octets[1]}.*.*"
    }

    /** 單一位址版；不是 IPv4 的字串（主機名、IPv6）原樣回傳。 */
    fun maskAddress(address: String): String = mask(address)

    private fun isPublic(octets: List<Int>): Boolean {
        val (a, b) = octets
        return when {
            a == 0 || a == 10 || a == 127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            // 100.64.0.0/10：電信商 CGNAT 共享段，不是這個使用者專屬的位址
            a == 100 && b in 64..127 -> false
            a >= 224 -> false
            else -> true
        }
    }
}

/**
 * 原生打洞階段 → 等待頁事件（[HolepunchLogSteps.between]）。
 *
 * 階段只會往前走，但 [HolepunchSession.stage] 是 StateFlow，收集端可能漏看中間值（兩步之間
 * 太快），所以不是「每個值對一個事件」，而是「從上一個看到的階段到這一個，中間跨過的都補發」。
 */
object HolepunchLogSteps {

    /** 進入某個階段時代表的事件；IDLE 與建立會話本身沒有（那一行由呼叫端在開始前發）。 */
    private fun onEnter(stage: HolepunchStage): ConnectLogKind? = when (stage) {
        HolepunchStage.IDLE, HolepunchStage.CREATING_SESSION -> null
        // 能開始做 OFFER，代表 PSN 上的會話已經建好
        HolepunchStage.CREATING_OFFER -> ConnectLogKind.SESSION_CREATED
        // 接下來這一步就是請 PSN 通知主機加入
        HolepunchStage.STARTING_SESSION -> ConnectLogKind.CONSOLE_NOTIFIED
        // 主機已加入，開始等它的 OFFER 並互打探測封包——通常是最久的一段
        HolepunchStage.PUNCHING_CONTROL -> ConnectLogKind.WAITING_CONSOLE
        HolepunchStage.CONTROL_READY -> ConnectLogKind.CONNECTED
    }

    fun between(previous: HolepunchStage, next: HolepunchStage): List<ConnectLogKind> {
        if (next.ordinal <= previous.ordinal) return emptyList()
        return HolepunchStage.entries
            .filter { it.ordinal > previous.ordinal && it.ordinal <= next.ordinal }
            .mapNotNull(::onEnter)
    }
}
