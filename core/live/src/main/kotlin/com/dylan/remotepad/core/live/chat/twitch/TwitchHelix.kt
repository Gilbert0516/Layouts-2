package com.dylan.remotepad.core.live.chat.twitch

import com.dylan.remotepad.core.live.chat.ChatJson
import com.dylan.remotepad.core.live.chat.arr
import com.dylan.remotepad.core.live.chat.asObj
import com.dylan.remotepad.core.live.chat.bool
import com.dylan.remotepad.core.live.chat.net.HttpRequest
import com.dylan.remotepad.core.live.chat.net.HttpResponse
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * 聊天室用到的 Helix 端點（https://dev.twitch.tv/docs/api/reference/ ，2026-11-16 核對）。
 * 只組請求與判讀回應，不發請求，方便測。
 *
 * | 動作 | 端點 | scope | 成功碼 |
 * |---|---|---|---|
 * | 建訂閱 | POST /eventsub/subscriptions | 依類型 | 202（409 = 已經有了） |
 * | 發言 | POST /chat/messages | user:write:chat | 200 且 `is_sent` |
 * | 刪訊息 | DELETE /moderation/chat | moderator:manage:chat_messages | 204 |
 * | 禁言／封鎖 | POST /moderation/bans | moderator:manage:banned_users | 200 |
 *
 * 主播用自己的 token 管自己的頻道，所以 sender_id、moderator_id 都填主播的 user id。
 */
internal object TwitchHelix {

    private const val BASE = "https://api.twitch.tv/helix"

    /** Send Chat Message 的上限 500 字元。 */
    const val MAX_MESSAGE_CHARS = 500

    /** Ban User 的 duration 範圍：1 秒到 2 週。 */
    const val MAX_TIMEOUT_SEC = 1_209_600

    fun createSubscription(creds: PlatformCredentials, sessionId: String, spec: SubscriptionSpec): HttpRequest {
        val body = buildJsonObject {
            put("type", spec.type)
            put("version", spec.version)
            put("condition", spec.condition)
            put(
                "transport",
                buildJsonObject {
                    put("method", "websocket")
                    put("session_id", sessionId)
                },
            )
        }
        return HttpRequest("POST", "$BASE/eventsub/subscriptions", headers(creds), body.toString())
    }

    fun sendMessage(creds: PlatformCredentials, text: String): HttpRequest {
        val body = buildJsonObject {
            put("broadcaster_id", creds.channelId)
            put("sender_id", creds.channelId)
            put("message", truncate(text, MAX_MESSAGE_CHARS))
            // 用使用者 token 時不能帶 for_source_only（會 400）
        }
        return HttpRequest("POST", "$BASE/chat/messages", headers(creds), body.toString())
    }

    fun deleteMessage(creds: PlatformCredentials, messageId: String): HttpRequest {
        val q = query("broadcaster_id" to creds.channelId, "moderator_id" to creds.channelId, "message_id" to messageId)
        return HttpRequest("DELETE", "$BASE/moderation/chat?$q", headers(creds))
    }

    /** [seconds] 為 null 是永久封鎖（不帶 duration）。 */
    fun ban(creds: PlatformCredentials, userId: String, seconds: Int?): HttpRequest {
        val q = query("broadcaster_id" to creds.channelId, "moderator_id" to creds.channelId)
        val body = buildJsonObject {
            put(
                "data",
                buildJsonObject {
                    put("user_id", userId)
                    if (seconds != null) put("duration", seconds.coerceIn(1, MAX_TIMEOUT_SEC))
                },
            )
        }
        return HttpRequest("POST", "$BASE/moderation/bans?$q", headers(creds), body.toString())
    }

    /** Send Chat Message 回 200 也可能沒送出（慢速模式、AutoMod 攔下）：要看 `data[0].is_sent`。 */
    fun wasSent(response: HttpResponse): Boolean {
        if (response.code != 200) return false
        val first = ChatJson.parseObject(response.body)?.arr("data")?.firstOrNull()?.asObj() ?: return false
        return first.bool("is_sent") == true
    }

    /** 訂閱的結果：409 是「同一個 session 已經有這個訂閱」，對我們來說等於成功。 */
    fun subscriptionOk(response: HttpResponse): Boolean = response.code == 202 || response.code == 200 || response.code == 409

    private fun headers(creds: PlatformCredentials): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${creds.accessToken}",
        "Client-Id" to creds.clientId,
    )

    private fun query(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    /** 照 code point 截，不切壞 emoji 的代理對。 */
    fun truncate(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }
}
