package com.dylan.remotepad.core.session

/**
 * 等待頁的即時日誌（免 PIN 註冊與遠端連線共用，docs/16 §9 等待頁改版）。
 *
 * 打洞一跑就是二三十秒，其中一大段是等 Sony 伺服器把請求推給主機，App 端什麼都沒在動。
 * 畫面上只有四列轉圈時，使用者分不出「在做事」和「卡死了」。所以把背景在做的事整理成
 * 一行一行的事件刷出來：事件由 core-session 產生（Kotlin 端的步驟 + 解析原生 log），
 * UI 只負責把 [ConnectLogKind] 換成在地化文案、把 [ConnectLogEntry.detail] 填進佔位符。
 *
 * 原始 log 另外留一份 [ConnectRawLine]，給「詳細資料」展開與回報問題用，只是篩過的英文原文。
 */
enum class ConnectLogKind {
    /** 帳號 token 刷新完成。 */
    TOKEN_REFRESHED,

    /** token 還沒過期，沿用。 */
    TOKEN_REUSED,

    /** 網路類型容易打通。 */
    NAT_OK,

    /** 網路類型比較嚴格（對稱型 NAT 等），可能要多試一次。 */
    NAT_STRICT,

    /** 正在問路由器有沒有 UPnP。 */
    UPNP_SEARCHING,

    /** 路由器有 UPnP，已開好埠。 */
    UPNP_FOUND,

    /** 路由器沒有回應 UPnP，跳過。 */
    UPNP_NOT_FOUND,

    /** 這個網路之前確認過沒有 UPnP，直接跳過。 */
    UPNP_SKIPPED,

    /** 找到自己的對外位址；detail 是遮罩過的 IP（例如 `113.87.*.*`）。 */
    PUBLIC_ADDRESS,

    /** 已在 PlayStation Network 建立連線工作階段。 */
    SESSION_CREATED,

    /** 已請 PlayStation Network 通知主機。 */
    CONSOLE_NOTIFIED,

    /** 正在等主機回應（通常最久的一段）。 */
    WAITING_CONSOLE,

    /** 主機回應了；detail 是主機回應的位址，可為 null。 */
    CONSOLE_ANSWERED,

    /** 直連通道打通。 */
    CONNECTED,

    /** 第一次沒打通，換個方式再試一次。 */
    RETRYING,

    /** 正在向主機註冊這台手機。 */
    REGISTERING,

    /** 註冊完成；detail 是主機名稱，可為 null。 */
    REGISTERED,

    /** 這一輪失敗結束。 */
    FAILED,
}

/**
 * 一行整理過的事件。
 *
 * @param elapsedMs 距離這一輪開始的毫秒數，UI 顯示成 `00:12`。
 * @param detail 要填進文案佔位符的值；文案沒有佔位符的事件一律 null。
 */
data class ConnectLogEntry(
    val elapsedMs: Long,
    val kind: ConnectLogKind,
    val detail: String? = null,
)

/** 一行篩過的原生 log 原文（英文，不翻譯）。 */
data class ConnectRawLine(
    val elapsedMs: Long,
    val text: String,
)

/**
 * 某一刻的日誌快照，直接放進 UiState。
 *
 * @param startedAtMs 這一輪開始時的 `SystemClock.elapsedRealtime()`；UI 用它每秒算經過時間。
 */
data class ConnectLogSnapshot(
    val startedAtMs: Long,
    val entries: List<ConnectLogEntry> = emptyList(),
    val raw: List<ConnectRawLine> = emptyList(),
)
