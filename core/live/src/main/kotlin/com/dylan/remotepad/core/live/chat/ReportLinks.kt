package com.dylan.remotepad.core.live.chat

/**
 * 檢舉入口（docs/28 §10：每則訊息可檢舉，導到平台）。
 *
 * 兩個平台都沒有「檢舉某一則聊天訊息」的公開網址，檢舉要在平台自己的介面裡做。退而求其次開對方的
 * 個人頁，平台在那裡有檢舉入口：
 * - Twitch：`https://www.twitch.tv/<login>`，頻道頁的「⋮」選單 → 檢舉（Twitch 商標政策頁寫的檢舉路徑）。
 *   login 只能是小寫英數與底線、最多 25 字（早期帳號有短於 4 字的）；EventSub 給了 login 就用它，沒有時顯示名稱是 ASCII 的才拿來用
 *   （Twitch 的顯示名稱是 login 改大小寫，非 ASCII 的顯示名稱跟 login 無關）。
 * - YouTube：`https://www.youtube.com/channel/<channelId>`，頻道頁「關於」→ 檢舉使用者。
 *
 * 網址一律自己組、只放驗證過格式的 id，不轉存平台給的任何網址（避免訊息內容變成跳轉口）。
 */
internal object ReportLinks {

    private val TWITCH_LOGIN = Regex("^[a-z0-9_]{1,25}$")
    private val YOUTUBE_CHANNEL = Regex("^UC[A-Za-z0-9_-]{22}$")

    fun twitch(login: String?, displayName: String?): String? {
        val candidate = login?.lowercase()?.takeIf { TWITCH_LOGIN.matches(it) }
            ?: displayName?.lowercase()?.takeIf { TWITCH_LOGIN.matches(it) }
            ?: return null
        return "https://www.twitch.tv/$candidate"
    }

    fun youtube(channelId: String?): String? {
        val id = channelId?.takeIf { YOUTUBE_CHANNEL.matches(it) } ?: return null
        return "https://www.youtube.com/channel/$id"
    }

    /** 連線已經關了（直播結束後還在看面板）時，只靠訊息本身能組多少算多少。 */
    fun fallback(message: ChatMessage): String? = when (message.platformId) {
        "twitch" -> twitch(null, message.authorName)
        "youtube" -> youtube(message.authorId)
        else -> null
    }
}

/** 能組出檢舉網址的聊天室 client（知道比 [ChatMessage] 多的資訊，例如 Twitch 的 login）。 */
internal interface ReportLinkSource {
    fun reportUrl(message: ChatMessage): String?
}
