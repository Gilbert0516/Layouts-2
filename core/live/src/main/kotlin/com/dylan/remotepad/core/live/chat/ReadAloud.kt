package com.dylan.remotepad.core.live.chat

/**
 * 聊天朗讀要唸什麼、怎麼排（docs/28 §5.4）。純邏輯。
 *
 * - 只唸「作者：內容」，格式走字串資源（各語言的冒號與語序不同）。
 * - 網址整段拿掉：TTS 唸網址又長又沒意義，而且等於讓任何觀眾控制主播耳機裡的聲音內容。
 * - 太長的截到 [MAX_CHARS]：一則洗版長文不能霸佔耳機一分鐘。
 * - 拿掉網址後沒字了（純貼連結）就不唸。
 */
internal object ReadAloudText {

    const val MAX_CHARS = 160

    private val URL = Regex(
        "(?i)\\b(?:https?://|www\\.)\\S+" +
            // 沒有 scheme 的網域：常見頂級網域才算，避免把「3.14」或「v1.2」當網址
            "|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|tv|gg|io|ly|me|co|be|app|xyz|link|live|info|jp|cn|tw|kr|ru|de|fr|uk)\\b(?:/\\S*)?",
    )
    private val SPACES = Regex("\\s+")

    fun clean(text: String): String = text.replace(URL, " ").replace(SPACES, " ").trim()

    /** @param format 「作者：內容」的字串資源，兩個序號佔位符 */
    fun line(author: String, text: String, format: (author: String, text: String) -> String): String? {
        val body = clean(text)
        if (body.isEmpty()) return null
        val cut = if (body.length > MAX_CHARS) body.substring(0, safeEnd(body, MAX_CHARS)) + "…" else body
        val name = clean(author)
        return if (name.isEmpty()) cut else format(name, cut)
    }

    private fun safeEnd(s: String, end: Int): Int = if (Character.isHighSurrogate(s[end - 1])) end - 1 else end
}

/**
 * 朗讀的佇列：一次唸一則，唸完才拿下一則；排隊超過 [maxPending] 則就丟最舊的（brief：超過 3 則丟舊的）。
 * 聊天很快時主播聽到的永遠是最近的幾則，而不是落後一分鐘的舊訊息。
 */
internal class ReadAloudQueue(private val maxPending: Int = MAX_PENDING) {

    private val pending = ArrayDeque<String>()

    /** @return 被丟掉的那一則（測試用） */
    fun offer(line: String): String? {
        pending.addLast(line)
        return if (pending.size > maxPending) pending.removeFirst() else null
    }

    fun poll(): String? = pending.removeFirstOrNull()

    fun clear() = pending.clear()

    val size: Int get() = pending.size

    companion object {
        const val MAX_PENDING = 3
    }
}
