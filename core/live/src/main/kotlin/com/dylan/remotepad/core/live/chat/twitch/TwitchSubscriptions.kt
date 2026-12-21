package com.dylan.remotepad.core.live.chat.twitch

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 聊天室要建的 EventSub 訂閱（docs/28 §5.1、§5.4）。類型、版本、condition 與 scope 照
 * https://dev.twitch.tv/docs/eventsub/reference/ （2026-11-16 核對）。
 *
 * WebSocket 的訂閱要用使用者 token（不能用 app token），每個 token 最多 3 條有訂閱的連線、
 * 所有訂閱的 cost 加總不超過 10。需要使用者授權的類型 cost 是 0；`channel.raid` 不需要授權，cost 1。
 * 這裡一共 10 個訂閱、總 cost 1。
 *
 * @param essential 建不起來就整個聊天室算失敗（UNAUTHORIZED）；其餘的失敗只是少一種 alert
 */
internal data class SubscriptionSpec(
    val type: String,
    val version: String,
    val condition: JsonObject,
    val scope: String?,
    val essential: Boolean = false,
)

internal object TwitchSubscriptions {

    const val CHAT_MESSAGE = "channel.chat.message"
    const val CHAT_MESSAGE_DELETE = "channel.chat.message_delete"
    const val CHAT_CLEAR_USER = "channel.chat.clear_user_messages"
    const val CHAT_CLEAR = "channel.chat.clear"
    const val FOLLOW = "channel.follow"
    const val SUBSCRIBE = "channel.subscribe"
    const val SUBSCRIPTION_GIFT = "channel.subscription.gift"
    const val SUBSCRIPTION_MESSAGE = "channel.subscription.message"
    const val CHEER = "channel.cheer"
    const val RAID = "channel.raid"

    /**
     * 聊天室與 Helix 管理動作需要的全部 scope，給登入那一批（`platform/auth`）組授權網址用。
     * 推流金鑰與改標題的 scope 由登入那一批自己加。
     */
    val SCOPES: List<String> = listOf(
        "user:read:chat",
        "user:write:chat",
        "moderator:manage:chat_messages",
        "moderator:manage:banned_users",
        "moderator:read:followers",
        "channel:read:subscriptions",
        "bits:read",
    )

    /**
     * 主播自己的頻道：讀聊天的人（user_id）與主播（broadcaster_user_id）都是同一個帳號。
     * 第一個是必要的聊天訊息，要最先建（文件：welcome 之後在 keepalive 秒數內沒有任何訂閱就斷線）。
     */
    fun forChannel(userId: String): List<SubscriptionSpec> {
        val chatCondition = buildJsonObject {
            put("broadcaster_user_id", userId)
            put("user_id", userId)
        }
        val broadcaster = buildJsonObject { put("broadcaster_user_id", userId) }
        return listOf(
            SubscriptionSpec(CHAT_MESSAGE, "1", chatCondition, "user:read:chat", essential = true),
            SubscriptionSpec(CHAT_MESSAGE_DELETE, "1", chatCondition, "user:read:chat"),
            SubscriptionSpec(CHAT_CLEAR_USER, "1", chatCondition, "user:read:chat"),
            SubscriptionSpec(CHAT_CLEAR, "1", chatCondition, "user:read:chat"),
            // v1 已經 410 Gone；主播自己授權時 moderator_user_id 填主播
            SubscriptionSpec(
                FOLLOW,
                "2",
                buildJsonObject {
                    put("broadcaster_user_id", userId)
                    put("moderator_user_id", userId)
                },
                "moderator:read:followers",
            ),
            SubscriptionSpec(SUBSCRIBE, "1", broadcaster, "channel:read:subscriptions"),
            SubscriptionSpec(SUBSCRIPTION_GIFT, "1", broadcaster, "channel:read:subscriptions"),
            SubscriptionSpec(SUBSCRIPTION_MESSAGE, "1", broadcaster, "channel:read:subscriptions"),
            SubscriptionSpec(CHEER, "1", broadcaster, "bits:read"),
            // 只收「別人揪團來我這裡」：from 跟 to 只能擇一
            SubscriptionSpec(RAID, "1", buildJsonObject { put("to_broadcaster_user_id", userId) }, null),
        )
    }
}
