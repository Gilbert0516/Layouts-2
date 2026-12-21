package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.live.chat.net.ChatSocket
import com.dylan.remotepad.core.live.chat.net.ChatSocketFactory

/** 假時鐘的 [ChatScheduler]：post 的工作排在「現在」，[advance] 推時間並依序執行到期的工作。 */
internal class FakeChatScheduler : ChatScheduler {
    private data class Task(val at: Long, val seq: Long, val block: () -> Unit, var cancelled: Boolean = false)

    var now = 0L
        private set
    private var seq = 0L
    private val tasks = ArrayList<Task>()

    override fun nowMs(): Long = now

    override fun post(task: () -> Unit) {
        tasks += Task(now, seq++, task)
    }

    override fun postDelayed(delayMs: Long, task: () -> Unit): ChatCancellable {
        val t = Task(now + delayMs.coerceAtLeast(0), seq++, task)
        tasks += t
        return ChatCancellable { t.cancelled = true }
    }

    /** 執行所有「現在」到期的工作（含執行中新 post 的）。 */
    fun runPending() = advance(0)

    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val next = tasks.filter { !it.cancelled && it.at <= target }.minWithOrNull(compareBy({ it.at }, { it.seq })) ?: break
            tasks.remove(next)
            now = maxOf(now, next.at)
            next.block()
        }
        tasks.removeAll { it.cancelled }
        now = target
    }

    val pendingTimers: Int get() = tasks.count { !it.cancelled }
}

/** 記下開過的每一條 socket，測試直接對它「收到」訊息或「斷線」。 */
internal class FakeSocketFactory : ChatSocketFactory {
    inner class Sock(val url: String, val listener: ChatSocketFactory.Listener) : ChatSocket {
        var closed = false
        override fun close() {
            closed = true
        }

        fun text(s: String) = listener.onText(s)
        fun drop(code: Int? = null) = if (code == null) listener.onFailure() else listener.onClosed(code)
    }

    val opened = ArrayList<Sock>()
    val last: Sock get() = opened.last()

    override fun open(url: String, listener: ChatSocketFactory.Listener): ChatSocket = Sock(url, listener).also { opened += it }
}

internal object EventSubSamples {

    fun welcome(sessionId: String = "AQoQILE98gtqShGmLD7AM6yJThAB", keepalive: Int = 10, messageId: String = "96a3f3b5-5dec-4eed-908e-e11ee657416c") = """
        {
          "metadata": {
            "message_id": "$messageId",
            "message_type": "session_welcome",
            "message_timestamp": "2023-07-19T14:56:51.634234626Z"
          },
          "payload": {
            "session": {
              "id": "$sessionId",
              "status": "connected",
              "connected_at": "2023-07-19T14:56:51.616329898Z",
              "keepalive_timeout_seconds": $keepalive,
              "reconnect_url": null
            }
          }
        }
    """.trimIndent()

    fun keepalive(messageId: String = "84c1e79a-2a4b-4c13-ba0b-4312293e9308") = """
        {
            "metadata": {
                "message_id": "$messageId",
                "message_type": "session_keepalive",
                "message_timestamp": "2023-07-19T10:11:12.634234626Z"
            },
            "payload": {}
        }
    """.trimIndent()

    /** 官方文件的 notification 範例（channel.follow）。 */
    fun followNotification(messageId: String = "befa7b53-d79d-478f-86b9-120f112b044e") = """
        {
            "metadata": {
                "message_id": "$messageId",
                "message_type": "notification",
                "message_timestamp": "2022-11-16T10:11:12.464757833Z",
                "subscription_type": "channel.follow",
                "subscription_version": "1"
            },
            "payload": {
                "subscription": {
                    "id": "f1c2a387-161a-49f9-a165-0f21d7a4e1c4",
                    "status": "enabled",
                    "type": "channel.follow",
                    "version": "2",
                    "cost": 0,
                    "condition": {
                        "broadcaster_user_id": "12826",
                        "moderator_user_id": "12826"
                    },
                    "transport": {
                        "method": "websocket",
                        "session_id": "AQoQexAWVYKSTIu4ec_2VAxyuhAB"
                    },
                    "created_at": "2022-11-16T10:11:12.464757833Z"
                },
                "event": {
                    "user_id": "1337",
                    "user_login": "awesome_user",
                    "user_name": "Awesome_User",
                    "broadcaster_user_id": "12826",
                    "broadcaster_user_login": "twitch",
                    "broadcaster_user_name": "Twitch",
                    "followed_at": "2023-07-15T18:16:11.17106713Z"
                }
            }
        }
    """.trimIndent()

    fun reconnect(url: String = "wss://eventsub.wss.twitch.tv?...") = """
        {
            "metadata": {
                "message_id": "84c1e79a-2a4b-4c13-ba0b-4312293e9308",
                "message_type": "session_reconnect",
                "message_timestamp": "2022-11-18T09:10:11.634234626Z"
            },
            "payload": {
                "session": {
                   "id": "AQoQexAWVYKSTIu4ec_2VAxyuhAB",
                   "status": "reconnecting",
                   "keepalive_timeout_seconds": null,
                   "reconnect_url": "$url",
                   "connected_at": "2022-11-16T10:11:12.634234626Z"
                }
            }
        }
    """.trimIndent()

    val revocation = """
        {
            "metadata": {
                "message_id": "84c1e79a-2a4b-4c13-ba0b-4312293e9308",
                "message_type": "revocation",
                "message_timestamp": "2022-11-16T10:11:12.464757833Z",
                "subscription_type": "channel.follow",
                "subscription_version": "1"
            },
            "payload": {
                "subscription": {
                    "id": "f1c2a387-161a-49f9-a165-0f21d7a4e1c4",
                    "status": "authorization_revoked",
                    "type": "channel.follow",
                    "version": "2",
                    "cost": 0,
                    "condition": {
                        "broadcaster_user_id": "12826",
                        "moderator_user_id": "12826"
                    },
                    "transport": {
                        "method": "websocket",
                        "session_id": "AQoQexAWVYKSTIu4ec_2VAxyuhAB"
                    },
                    "created_at": "2022-11-16T10:11:12.464757833Z"
                }
            }
        }
    """.trimIndent()

    /** 把一個官方的 event 範例包進 WebSocket 的 notification 訊框。 */
    fun wrap(type: String, event: String, messageId: String = "m-$type") = """
        {
          "metadata": {
            "message_id": "$messageId",
            "message_type": "notification",
            "message_timestamp": "2023-11-06T18:11:47.492253549Z",
            "subscription_type": "$type",
            "subscription_version": "1"
          },
          "payload": {
            "subscription": { "id": "s", "status": "enabled", "type": "$type", "version": "1", "cost": 0,
              "condition": {}, "transport": { "method": "websocket", "session_id": "x" }, "created_at": "2023-11-06T18:11:47.492253549Z" },
            "event": $event
          }
        }
    """.trimIndent()

    /** 官方 channel.chat.message 範例的 event。 */
    val chatMessageEvent = """
        {
          "broadcaster_user_id": "1971641",
          "broadcaster_user_login": "streamer",
          "broadcaster_user_name": "streamer",
          "chatter_user_id": "4145994",
          "chatter_user_login": "viewer32",
          "chatter_user_name": "viewer32",
          "message_id": "cc106a89-1814-919d-454c-f4f2f970aae7",
          "message": {
            "text": "Hi chat",
            "fragments": [
              { "type": "text", "text": "Hi chat", "cheermote": null, "emote": null, "mention": null }
            ]
          },
          "color": "#00FF7F",
          "badges": [
            { "set_id": "moderator", "id": "1", "info": "" },
            { "set_id": "subscriber", "id": "12", "info": "16" },
            { "set_id": "sub-gifter", "id": "1", "info": "" }
          ],
          "message_type": "text",
          "cheer": null,
          "reply": null,
          "channel_points_custom_reward_id": null,
          "source_broadcaster_user_id": null,
          "source_broadcaster_user_login": null,
          "source_broadcaster_user_name": null,
          "source_message_id": null,
          "source_badges": null
        }
    """.trimIndent()

    /** 文件沒有給 message_delete 的範例 JSON，照欄位表組的。 */
    val messageDeleteEvent = """
        {
          "broadcaster_user_id": "1337",
          "broadcaster_user_name": "Cool_User",
          "broadcaster_user_login": "cool_user",
          "target_user_id": "7734",
          "target_user_name": "Uncool_viewer",
          "target_user_login": "uncool_viewer",
          "message_id": "ab24e0b0-2260-4bac-94e4-05eedd4ecd0e"
        }
    """.trimIndent()

    val clearUserMessagesEvent = """
        {
            "broadcaster_user_id": "1337",
            "broadcaster_user_name": "Cool_User",
            "broadcaster_user_login": "cool_user",
            "target_user_id": "7734",
            "target_user_name": "Uncool_viewer",
            "target_user_login": "uncool_viewer"
        }
    """.trimIndent()

    val clearEvent = """
        { "broadcaster_user_id": "1337", "broadcaster_user_name": "Cool_User", "broadcaster_user_login": "cool_user" }
    """.trimIndent()

    val followEvent = """
        {
            "user_id": "1234",
            "user_login": "cool_user",
            "user_name": "Cool_User",
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "followed_at": "2020-07-15T18:16:11.17106713Z"
        }
    """.trimIndent()

    fun subscribeEvent(isGift: Boolean) = """
        {
            "user_id": "1234",
            "user_login": "cool_user",
            "user_name": "Cool_User",
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "tier": "1000",
            "is_gift": $isGift
        }
    """.trimIndent()

    /** 官方範例帶了 `//` 註解（不是合法 JSON），這裡拿掉註解。 */
    val giftEvent = """
        {
            "user_id": "1234",
            "user_login": "cool_user",
            "user_name": "Cool_User",
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "total": 2,
            "tier": "1000",
            "cumulative_total": 284,
            "is_anonymous": false
        }
    """.trimIndent()

    val anonymousGiftEvent = """
        {
            "user_id": null,
            "user_login": null,
            "user_name": null,
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "total": 5,
            "tier": "1000",
            "cumulative_total": null,
            "is_anonymous": true
        }
    """.trimIndent()

    val resubEvent = """
        {
            "user_id": "1234",
            "user_login": "cool_user",
            "user_name": "Cool_User",
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "tier": "1000",
            "message": {
                "text": "Love the stream! FevziGG",
                "emotes": [ { "begin": 23, "end": 30, "id": "302976485" } ]
            },
            "cumulative_months": 15,
            "streak_months": 1,
            "duration_months": 6
        }
    """.trimIndent()

    val cheerEvent = """
        {
            "is_anonymous": false,
            "user_id": "1234",
            "user_login": "cool_user",
            "user_name": "Cool_User",
            "broadcaster_user_id": "1337",
            "broadcaster_user_login": "cooler_user",
            "broadcaster_user_name": "Cooler_User",
            "message": "pogchamp",
            "bits": 1000
        }
    """.trimIndent()

    val raidEvent = """
        {
            "from_broadcaster_user_id": "1234",
            "from_broadcaster_user_login": "cool_user",
            "from_broadcaster_user_name": "Cool_User",
            "to_broadcaster_user_id": "1337",
            "to_broadcaster_user_login": "cooler_user",
            "to_broadcaster_user_name": "Cooler_User",
            "viewers": 9001
        }
    """.trimIndent()
}
