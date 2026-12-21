package com.dylan.remotepad.core.live.chat

/**
 * 最近的聊天訊息（docs/28 §5.4、§10）。純邏輯，只在聊天執行緒上用。
 *
 * - 最多留 [capacity] 則，舊的丟掉；同一個 id 重送（Twitch 至少送一次、換機器那幾秒兩條連線都在送）只留一份。
 * - removals 直接把訊息從緩衝區拿掉，並記下被刪的 id：刪除事件有時比訊息本身早到（兩條連線交接時），
 *   晚到的那一則也不能出現。
 * - 本機封鎖名單在讀的時候才套（[visible]），解除封鎖的功能日後要加時不用重收訊息。
 *
 * 封鎖與刪除都帶平台：兩個平台的作者 id 互不相干，Twitch 的 123 跟 YouTube 的 123 不是同一個人。
 */
internal class ChatBuffer(private val capacity: Int = DEFAULT_CAPACITY) {

    private val messages = ArrayDeque<ChatMessage>()
    private val ids = HashSet<String>()

    /** 「平台:訊息 id」，有上限。 */
    private val removedIds = LinkedHashSet<String>()

    /** 回傳 false 表示這則是重複的或已經被刪了，不用處理（不朗讀、不重畫）。 */
    fun add(message: ChatMessage): Boolean {
        val key = key(message.platformId, message.id)
        if (key in removedIds || !ids.add(key)) return false
        messages.addLast(message)
        while (messages.size > capacity) {
            val dropped = messages.removeFirst()
            ids.remove(key(dropped.platformId, dropped.id))
        }
        return true
    }

    /**
     * 套用平台送來的刪除。兩個欄位都是 null 表示整個聊天室被清空（Twitch `channel.chat.clear`）。
     * @return 有沒有東西被拿掉
     */
    fun remove(platformId: String, removal: ChatRemoval): Boolean {
        val messageId = removal.messageId
        val authorId = removal.authorId
        val before = messages.size
        when {
            messageId != null -> {
                rememberRemoved(key(platformId, messageId))
                messages.removeAll { it.platformId == platformId && it.id == messageId }
            }
            authorId != null -> messages.removeAll { it.platformId == platformId && it.authorId == authorId }
            else -> messages.removeAll { it.platformId == platformId }
        }
        if (messages.size == before) return false
        rebuildIds()
        return true
    }

    /** 已套用封鎖名單、由舊到新。[blocked] 的元素是 [blockKey]。 */
    fun visible(blocked: Set<String>): List<ChatMessage> =
        if (blocked.isEmpty()) messages.toList() else messages.filter { blockKey(it.platformId, it.authorId) !in blocked }

    fun clear() {
        messages.clear()
        ids.clear()
        removedIds.clear()
    }

    val size: Int get() = messages.size

    private fun rememberRemoved(key: String) {
        removedIds.add(key)
        if (removedIds.size > REMOVED_MEMORY) {
            val it = removedIds.iterator()
            it.next()
            it.remove()
        }
    }

    private fun rebuildIds() {
        ids.clear()
        messages.forEach { ids.add(key(it.platformId, it.id)) }
    }

    companion object {
        /** brief：最近 200 則。 */
        const val DEFAULT_CAPACITY = 200
        private const val REMOVED_MEMORY = 500

        private fun key(platformId: String, id: String) = "$platformId:$id"

        /** 本機封鎖名單存的格式。 */
        fun blockKey(platformId: String, authorId: String) = "$platformId:$authorId"
    }
}

/** 畫進直播的聊天要哪些（docs/28 §6.4）。 */
internal object OverlayRules {

    private const val TWITCH = "twitch"

    /**
     * 同播裡有 Twitch 時，畫進直播畫面的聊天只放 Twitch 的訊息（Twitch 同播規範不允許在 Twitch 畫面上
     * 顯示其他平台的聊天）。手機上的面板不進直播，照樣合併。
     */
    fun overlayMessages(visible: List<ChatMessage>, destinationPlatforms: Collection<String>): List<ChatMessage> =
        if (TWITCH in destinationPlatforms) visible.filter { it.platformId == TWITCH } else visible

    /** alert 照同一條規則：Twitch 畫面上不跳別的平台的贈禮。 */
    fun overlayEvent(event: ChatEvent, destinationPlatforms: Collection<String>): Boolean =
        TWITCH !in destinationPlatforms || event.platformId == TWITCH
}
