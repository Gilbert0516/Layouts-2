package com.dylan.remotepad.core.live.chat.twitch

import com.dylan.remotepad.core.live.chat.ChatEvent
import com.dylan.remotepad.core.live.chat.ChatJson
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.live.chat.ChatRemoval
import com.dylan.remotepad.core.live.chat.arr
import com.dylan.remotepad.core.live.chat.asObj
import com.dylan.remotepad.core.live.chat.bool
import com.dylan.remotepad.core.live.chat.int
import com.dylan.remotepad.core.live.chat.obj
import com.dylan.remotepad.core.live.chat.str
import kotlinx.serialization.json.JsonObject

/**
 * EventSub WebSocket 收到的一個文字訊框（docs/28 §6.2）。格式照
 * https://dev.twitch.tv/docs/eventsub/websocket-reference/ （2026-11-16 核對）：
 * 每個訊框都是 `{metadata:{message_id,message_type,message_timestamp,…}, payload:{…}}`。
 */
internal sealed interface EventSubFrame {
    val messageId: String?

    /** 連上後的第一個訊息；[keepaliveSec] 同時是「幾秒內要建好訂閱」的期限。 */
    data class Welcome(override val messageId: String?, val sessionId: String, val keepaliveSec: Int) : EventSubFrame

    data class Keepalive(override val messageId: String?) : EventSubFrame

    data class Notification(
        override val messageId: String?,
        val subscriptionType: String,
        val subscriptionVersion: String?,
        val event: JsonObject,
        val timestampMs: Long?,
    ) : EventSubFrame

    /** 伺服器要換機器：約 30 秒後關舊連線。[reconnectUrl] 要原樣使用。 */
    data class Reconnect(override val messageId: String?, val reconnectUrl: String) : EventSubFrame

    /** 訂閱被撤銷：`authorization_revoked`、`user_removed`、`version_removed`。 */
    data class Revocation(override val messageId: String?, val subscriptionType: String, val status: String) : EventSubFrame

    /** 看不懂的訊息（新類型、壞 JSON）：忽略，但仍算「連線活著」。 */
    data class Unknown(override val messageId: String?) : EventSubFrame
}

internal object EventSubParser {

    fun parse(text: String): EventSubFrame {
        val root = ChatJson.parseObject(text) ?: return EventSubFrame.Unknown(null)
        val meta = root.obj("metadata") ?: return EventSubFrame.Unknown(null)
        val id = meta.str("message_id")
        val payload = root.obj("payload")
        return when (meta.str("message_type")) {
            "session_welcome" -> {
                val session = payload?.obj("session")
                val sessionId = session?.str("id") ?: return EventSubFrame.Unknown(id)
                // 文件說預設 10 秒；欄位缺了就用 10 秒，最保守
                val keepalive = session.int("keepalive_timeout_seconds")?.takeIf { it > 0 } ?: 10
                EventSubFrame.Welcome(id, sessionId, keepalive)
            }

            "session_keepalive" -> EventSubFrame.Keepalive(id)

            "notification" -> {
                val type = meta.str("subscription_type") ?: payload?.obj("subscription")?.str("type")
                val event = payload?.obj("event")
                if (type == null || event == null) {
                    EventSubFrame.Unknown(id)
                } else {
                    EventSubFrame.Notification(
                        messageId = id,
                        subscriptionType = type,
                        subscriptionVersion = meta.str("subscription_version"),
                        event = event,
                        timestampMs = ChatJson.parseInstantMs(meta.str("message_timestamp")),
                    )
                }
            }

            "session_reconnect" -> {
                val url = payload?.obj("session")?.str("reconnect_url")
                if (url.isNullOrBlank()) EventSubFrame.Unknown(id) else EventSubFrame.Reconnect(id, url)
            }

            "revocation" -> {
                val sub = payload?.obj("subscription")
                val type = meta.str("subscription_type") ?: sub?.str("type")
                if (type == null) {
                    EventSubFrame.Unknown(id)
                } else {
                    EventSubFrame.Revocation(id, type, sub?.str("status") ?: "")
                }
            }

            else -> EventSubFrame.Unknown(id)
        }
    }
}

/** 一則通知翻成聊天室的東西。 */
internal sealed interface TwitchItem {
    /** @param login 作者的 login（小寫英數），檢舉頁網址用；不顯示、不進 log。 */
    data class Message(val message: ChatMessage, val login: String?) : TwitchItem
    data class Event(val event: ChatEvent) : TwitchItem
    data class Removal(val removal: ChatRemoval) : TwitchItem
}

/**
 * 把各訂閱類型的 `event` 物件翻成契約型別。欄位照 https://dev.twitch.tv/docs/eventsub/reference/
 * 的 chat、channel 兩頁（2026-11-16 核對）。
 */
internal object TwitchEventMapper {

    const val PLATFORM_ID = "twitch"

    fun map(type: String, event: JsonObject, timestampMs: Long?, nowMs: Long): TwitchItem? = when (type) {
        TwitchSubscriptions.CHAT_MESSAGE -> chatMessage(event, timestampMs ?: nowMs)

        TwitchSubscriptions.CHAT_MESSAGE_DELETE ->
            event.str("message_id")?.let { TwitchItem.Removal(ChatRemoval(messageId = it)) }

        // 被禁言或封鎖時 Twitch 把這個人的訊息全清掉
        TwitchSubscriptions.CHAT_CLEAR_USER ->
            event.str("target_user_id")?.let { TwitchItem.Removal(ChatRemoval(authorId = it)) }

        // 整個聊天室被清空：兩個欄位都是 null（見 LiveChatHubImpl 的約定）
        TwitchSubscriptions.CHAT_CLEAR -> TwitchItem.Removal(ChatRemoval())

        TwitchSubscriptions.FOLLOW ->
            event.str("user_name")?.let { TwitchItem.Event(ChatEvent.Follow(PLATFORM_ID, it)) }

        TwitchSubscriptions.SUBSCRIBE -> {
            // 贈送的訂閱每個收禮人都會各來一則 is_gift=true；送禮那一則 channel.subscription.gift 已經跳過 alert，
            // 這裡再跳就變成一次送 50 份跳 51 次
            if (event.bool("is_gift") == true) {
                null
            } else {
                event.str("user_name")?.let {
                    TwitchItem.Event(ChatEvent.Subscribe(PLATFORM_ID, it, months = null, gifted = false))
                }
            }
        }

        TwitchSubscriptions.SUBSCRIPTION_GIFT -> {
            // 匿名送禮時名字是 null，畫的時候換成「匿名」
            val name = if (event.bool("is_anonymous") == true) "" else event.str("user_name").orEmpty()
            TwitchItem.Event(ChatEvent.Subscribe(PLATFORM_ID, name, months = null, gifted = true))
        }

        TwitchSubscriptions.SUBSCRIPTION_MESSAGE ->
            event.str("user_name")?.let {
                TwitchItem.Event(ChatEvent.Subscribe(PLATFORM_ID, it, months = event.int("cumulative_months"), gifted = false))
            }

        TwitchSubscriptions.CHEER -> {
            val bits = event.int("bits") ?: 0
            if (bits <= 0) {
                null
            } else {
                val name = if (event.bool("is_anonymous") == true) "" else event.str("user_name").orEmpty()
                TwitchItem.Event(ChatEvent.Cheer(PLATFORM_ID, name, amount = bits, unit = UNIT_BITS))
            }
        }

        TwitchSubscriptions.RAID ->
            event.str("from_broadcaster_user_name")?.let {
                TwitchItem.Event(ChatEvent.Raid(PLATFORM_ID, it, viewers = event.int("viewers") ?: 0))
            }

        else -> null
    }

    const val UNIT_BITS = "bits"

    private fun chatMessage(event: JsonObject, timestampMs: Long): TwitchItem? {
        val id = event.str("message_id") ?: return null
        val authorId = event.str("chatter_user_id") ?: return null
        val text = event.obj("message")?.str("text")?.takeIf { it.isNotBlank() } ?: return null
        val badgeSets = event.arr("badges")?.mapNotNull { it.asObj()?.str("set_id") }?.toSet().orEmpty()
        val broadcasterId = event.str("broadcaster_user_id")
        val message = ChatMessage(
            id = id,
            platformId = PLATFORM_ID,
            authorId = authorId,
            authorName = event.str("chatter_user_name") ?: event.str("chatter_user_login") ?: "",
            authorColor = parseColor(event.str("color")),
            text = text,
            isModerator = "moderator" in badgeSets,
            // founder 是前幾位訂閱者的徽章，顯示時取代 subscriber
            isSubscriber = "subscriber" in badgeSets || "founder" in badgeSets,
            isBroadcaster = "broadcaster" in badgeSets || (broadcasterId != null && broadcasterId == authorId),
            timestampMs = timestampMs,
        )
        return TwitchItem.Message(message, event.str("chatter_user_login"))
    }

    /** `#RRGGBB` 轉 ARGB；空字串（沒設定過）或格式不對回 null。 */
    fun parseColor(raw: String?): Int? {
        val hex = raw?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6) return null
        val rgb = hex.toIntOrNull(16) ?: return null
        return (0xFF000000.toInt()) or rgb
    }
}
