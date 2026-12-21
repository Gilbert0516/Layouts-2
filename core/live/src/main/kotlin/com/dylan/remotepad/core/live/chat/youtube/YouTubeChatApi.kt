package com.dylan.remotepad.core.live.chat.youtube

import com.dylan.remotepad.core.live.chat.ChatEvent
import com.dylan.remotepad.core.live.chat.ChatJson
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.live.chat.ChatRemoval
import com.dylan.remotepad.core.live.chat.arr
import com.dylan.remotepad.core.live.chat.asObj
import com.dylan.remotepad.core.live.chat.bool
import com.dylan.remotepad.core.live.chat.int
import com.dylan.remotepad.core.live.chat.long
import com.dylan.remotepad.core.live.chat.net.HttpRequest
import com.dylan.remotepad.core.live.chat.net.HttpResponse
import com.dylan.remotepad.core.live.chat.obj
import com.dylan.remotepad.core.live.chat.str
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import kotlin.math.roundToInt

/**
 * YouTube Live Streaming API 的聊天室端點（https://developers.google.com/youtube/v3/live/docs ，
 * 2026-11-16 核對）。只組請求與解析回應。
 *
 * 配額（每天預設 10,000 單位，太平洋時間午夜重置）：
 * | 動作 | 端點 | 單位 |
 * |---|---|---|
 * | 找聊天室 id | liveBroadcasts.list | 1 |
 * | 拉訊息 | liveChatMessages.list | 5 |
 * | 發言 | liveChatMessages.insert | 20 |
 * | 刪訊息 | liveChatMessages.delete | 20 |
 * | 禁言／封鎖 | liveChatBans.insert | 200 |
 *
 * 拉訊息照回應的 `pollingIntervalMillis`（常見 2 到 10 秒），一小時 360 到 1800 次，也就是 1800 到 9000 單位：
 * 一場直播就可能用光一天的配額，所以整個功能預設關著（Remote Config `live_youtube_chat_enabled`，docs/28 §10）。
 *
 * scope：`https://www.googleapis.com/auth/youtube.force-ssl`（讀寫都涵蓋）。
 */
internal object YouTubeChatApi {

    const val PLATFORM_ID = "youtube"
    private const val BASE = "https://www.googleapis.com/youtube/v3"

    /** 聊天訊息的實際上限是 200 字元（API 文件沒寫，超過回 messageTextInvalid）。 */
    const val MAX_MESSAGE_CHARS = 200

    /** 目前正在直播的那一場；`broadcastStatus` 隱含了 mine=true，兩者不能同時帶。 */
    fun activeBroadcast(creds: PlatformCredentials): HttpRequest =
        HttpRequest(
            "GET",
            "$BASE/liveBroadcasts?part=snippet&broadcastStatus=active&broadcastType=all&maxResults=5",
            headers(creds),
        )

    fun listMessages(creds: PlatformCredentials, liveChatId: String, pageToken: String?): HttpRequest {
        val params = buildList {
            add("liveChatId" to liveChatId)
            add("part" to "id,snippet,authorDetails")
            // 200 是下限；我們只要最近的，不需要預設的 500
            add("maxResults" to "200")
            if (pageToken != null) add("pageToken" to pageToken)
        }
        return HttpRequest("GET", "$BASE/liveChat/messages?${query(params)}", headers(creds))
    }

    fun insertMessage(creds: PlatformCredentials, liveChatId: String, text: String): HttpRequest {
        val body = buildJsonObject {
            put(
                "snippet",
                buildJsonObject {
                    put("liveChatId", liveChatId)
                    put("type", "textMessageEvent")
                    put("textMessageDetails", buildJsonObject { put("messageText", truncate(text, MAX_MESSAGE_CHARS)) })
                },
            )
        }
        return HttpRequest("POST", "$BASE/liveChat/messages?part=snippet", headers(creds), body.toString())
    }

    fun deleteMessage(creds: PlatformCredentials, messageId: String): HttpRequest =
        HttpRequest("DELETE", "$BASE/liveChat/messages?${query(listOf("id" to messageId))}", headers(creds))

    /** [seconds] 為 null 是永久封鎖。 */
    fun ban(creds: PlatformCredentials, liveChatId: String, channelId: String, seconds: Int?): HttpRequest {
        val body = buildJsonObject {
            put(
                "snippet",
                buildJsonObject {
                    put("liveChatId", liveChatId)
                    put("type", if (seconds == null) "permanent" else "temporary")
                    if (seconds != null) put("banDurationSeconds", seconds.coerceAtLeast(1))
                    put("bannedUserDetails", buildJsonObject { put("channelId", channelId) })
                },
            )
        }
        return HttpRequest("POST", "$BASE/liveChat/bans?part=snippet", headers(creds), body.toString())
    }

    // ---- 解析 ----

    fun parseLiveChatId(body: String?): String? =
        ChatJson.parseObject(body)?.arr("items")?.firstNotNullOfOrNull { it.asObj()?.obj("snippet")?.str("liveChatId") }

    /**
     * 錯誤回應的 reason（`liveChatEnded`、`liveChatDisabled`、`liveChatNotFound`、`quotaExceeded`、
     * `rateLimitExceeded`、`forbidden` 等）。格式是 Google API 共用的 `{error:{errors:[{reason}]}}`。
     */
    fun errorReason(response: HttpResponse): String? {
        val error = ChatJson.parseObject(response.body)?.obj("error") ?: return null
        return error.arr("errors")?.firstOrNull()?.asObj()?.str("reason") ?: error.str("status")
    }

    data class Page(
        val messages: List<ChatMessage>,
        val events: List<ChatEvent>,
        val removals: List<ChatRemoval>,
        val nextPageToken: String?,
        val pollingIntervalMillis: Long?,
        /** 直播已經結束（`offlineAt` 有值，或收到 chatEndedEvent）。 */
        val ended: Boolean,
    )

    fun parsePage(body: String?, nowMs: Long): Page? {
        val root = ChatJson.parseObject(body) ?: return null
        val messages = ArrayList<ChatMessage>()
        val events = ArrayList<ChatEvent>()
        val removals = ArrayList<ChatRemoval>()
        var ended = root.str("offlineAt") != null
        root.arr("items")?.forEach { el ->
            val item = el.asObj() ?: return@forEach
            when (val parsed = parseItem(item, nowMs)) {
                is Item.Message -> messages += parsed.message
                is Item.Event -> {
                    events += parsed.event
                    parsed.message?.let { messages += it }
                }
                is Item.Removal -> removals += parsed.removal
                Item.Ended -> ended = true
                null -> Unit
            }
        }
        return Page(
            messages = messages,
            events = events,
            removals = removals,
            nextPageToken = root.str("nextPageToken"),
            pollingIntervalMillis = root.long("pollingIntervalMillis"),
            ended = ended,
        )
    }

    private sealed interface Item {
        data class Message(val message: ChatMessage) : Item

        /** 超級留言這類同時有一句話的事件：[message] 是附帶的留言。 */
        data class Event(val event: ChatEvent, val message: ChatMessage? = null) : Item
        data class Removal(val removal: ChatRemoval) : Item
        data object Ended : Item
    }

    private fun parseItem(item: JsonObject, nowMs: Long): Item? {
        val id = item.str("id") ?: return null
        val snippet = item.obj("snippet") ?: return null
        val author = item.obj("authorDetails")
        val name = author?.str("displayName").orEmpty()
        return when (snippet.str("type")) {
            "textMessageEvent" -> {
                val text = snippet.obj("textMessageDetails")?.str("messageText") ?: snippet.str("displayMessage")
                message(id, snippet, author, text, nowMs)?.let { Item.Message(it) }
            }

            // 舊版的刪除事件帶被刪的 id；現行文件改成原訊息變成 tombstone（同一個 id）
            "messageDeletedEvent" -> snippet.obj("messageDeletedDetails")?.str("deletedMessageId")
                ?.let { Item.Removal(ChatRemoval(messageId = it)) }

            "tombstone" -> Item.Removal(ChatRemoval(messageId = id))

            "userBannedEvent" -> snippet.obj("userBannedDetails")?.obj("bannedUserDetails")?.str("channelId")
                ?.let { Item.Removal(ChatRemoval(authorId = it)) }

            "chatEndedEvent" -> Item.Ended

            "superChatEvent" -> {
                val details = snippet.obj("superChatDetails")
                val event = ChatEvent.Cheer(
                    platformId = PLATFORM_ID,
                    userName = name,
                    amount = microsToUnits(details?.long("amountMicros")),
                    unit = details?.str("currency").orEmpty(),
                )
                val comment = details?.str("userComment")?.takeIf { it.isNotBlank() }
                Item.Event(event, comment?.let { message(id, snippet, author, it, nowMs) })
            }

            "superStickerEvent" -> {
                val details = snippet.obj("superStickerDetails")
                Item.Event(
                    ChatEvent.Cheer(PLATFORM_ID, name, microsToUnits(details?.long("amountMicros")), details?.str("currency").orEmpty()),
                )
            }

            "newSponsorEvent" -> Item.Event(ChatEvent.Subscribe(PLATFORM_ID, name, months = null, gifted = false))

            "memberMilestoneChatEvent" -> Item.Event(
                ChatEvent.Subscribe(PLATFORM_ID, name, months = snippet.obj("memberMilestoneChatDetails")?.int("memberMonth"), gifted = false),
            )

            "membershipGiftingEvent" -> Item.Event(ChatEvent.Subscribe(PLATFORM_ID, name, months = null, gifted = true))

            else -> null
        }
    }

    private fun message(id: String, snippet: JsonObject, author: JsonObject?, text: String?, nowMs: Long): ChatMessage? {
        val body = text?.takeIf { it.isNotBlank() } ?: return null
        val authorId = author?.str("channelId") ?: snippet.str("authorChannelId") ?: return null
        return ChatMessage(
            id = id,
            platformId = PLATFORM_ID,
            authorId = authorId,
            authorName = author?.str("displayName").orEmpty(),
            // YouTube 不給名字顏色，畫的時候依作者 id 挑一個
            authorColor = null,
            text = body,
            isModerator = author?.bool("isChatModerator") == true,
            isSubscriber = author?.bool("isChatSponsor") == true,
            isBroadcaster = author?.bool("isChatOwner") == true,
            timestampMs = ChatJson.parseInstantMs(snippet.str("publishedAt")) ?: nowMs,
        )
    }

    /** 金額以百萬分之一為單位；alert 顯示到整數（小額幣別四捨五入）。 */
    private fun microsToUnits(micros: Long?): Int = ((micros ?: 0L) / 1_000_000.0).roundToInt()

    private fun headers(creds: PlatformCredentials): Map<String, String> = mapOf("Authorization" to "Bearer ${creds.accessToken}")

    private fun query(pairs: List<Pair<String, String>>): String =
        pairs.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    private fun truncate(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }
}

/** 拉訊息的節奏（純函式，有測試）。 */
internal object YouTubePollPolicy {

    /** 平台給的間隔再短也不低於這個：省配額，也防止回應壞掉時變成無限快的迴圈。 */
    const val MIN_INTERVAL_MS = 3_000L
    const val DEFAULT_INTERVAL_MS = 6_000L
    const val MAX_INTERVAL_MS = 30_000L

    fun nextDelayMs(pollingIntervalMillis: Long?): Long =
        (pollingIntervalMillis ?: DEFAULT_INTERVAL_MS).coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** 錯誤時怎麼辦。 */
    enum class OnError { STOP_ENDED, STOP_UNAUTHORIZED, BACKOFF }

    fun onError(code: Int, reason: String?): OnError = when {
        code == 401 -> OnError.STOP_UNAUTHORIZED
        // 直播結束、聊天關掉、找不到、配額用完：再打只會白燒配額
        reason == "liveChatEnded" || reason == "liveChatDisabled" || reason == "liveChatNotFound" -> OnError.STOP_ENDED
        reason == "quotaExceeded" || reason == "dailyLimitExceeded" -> OnError.STOP_ENDED
        code == 403 && reason == "forbidden" -> OnError.STOP_UNAUTHORIZED
        code == 403 && reason == "insufficientPermissions" -> OnError.STOP_UNAUTHORIZED
        else -> OnError.BACKOFF
    }
}
