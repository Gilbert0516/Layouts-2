package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.live.chat.net.HttpResponse
import com.dylan.remotepad.core.live.chat.youtube.YouTubeChatApi
import com.dylan.remotepad.core.live.chat.youtube.YouTubePollPolicy
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * YouTube 聊天的解析與輪詢節奏。回應格式照 liveChatMessages 資源文件（2026-11-16）組的樣本：
 * 文件只給欄位結構、沒有完整的回應範例。
 */
class YouTubeChatApiTest {

    private val page = """
        {
          "kind": "youtube#liveChatMessageListResponse",
          "etag": "e",
          "nextPageToken": "GO2",
          "pollingIntervalMillis": 4153,
          "pageInfo": { "totalResults": 5, "resultsPerPage": 5 },
          "items": [
            {
              "kind": "youtube#liveChatMessage",
              "id": "LCC.text1",
              "snippet": {
                "type": "textMessageEvent",
                "liveChatId": "chat1",
                "authorChannelId": "UCaaaaaaaaaaaaaaaaaaaaaa",
                "publishedAt": "2026-11-16T10:00:00.123456+00:00",
                "hasDisplayContent": true,
                "displayMessage": "hello yt",
                "textMessageDetails": { "messageText": "hello yt" }
              },
              "authorDetails": {
                "channelId": "UCaaaaaaaaaaaaaaaaaaaaaa",
                "channelUrl": "http://www.youtube.com/channel/UCaaaaaaaaaaaaaaaaaaaaaa",
                "displayName": "Alice",
                "profileImageUrl": "https://x",
                "isVerified": false,
                "isChatOwner": false,
                "isChatSponsor": true,
                "isChatModerator": true
              }
            },
            {
              "id": "LCC.sc1",
              "snippet": {
                "type": "superChatEvent",
                "authorChannelId": "UCbbbbbbbbbbbbbbbbbbbbbb",
                "publishedAt": "2026-11-16T10:00:01Z",
                "displayMessage": "${'$'}5.00 from Bob: gg",
                "superChatDetails": { "amountMicros": "5000000", "currency": "USD", "amountDisplayString": "${'$'}5.00", "userComment": "gg", "tier": 2 }
              },
              "authorDetails": { "channelId": "UCbbbbbbbbbbbbbbbbbbbbbb", "displayName": "Bob" }
            },
            { "id": "LCC.text0", "snippet": { "type": "tombstone", "liveChatId": "chat1", "publishedAt": "2026-11-16T09:59:00Z" } },
            {
              "id": "LCC.ban1",
              "snippet": {
                "type": "userBannedEvent",
                "userBannedDetails": { "bannedUserDetails": { "channelId": "UCcccccccccccccccccccccc", "displayName": "Troll" }, "banType": "temporary", "banDurationSeconds": "300" }
              },
              "authorDetails": { "channelId": "UCowner", "displayName": "Owner", "isChatOwner": true }
            },
            {
              "id": "LCC.m1",
              "snippet": { "type": "memberMilestoneChatEvent", "memberMilestoneChatDetails": { "memberMonth": 6, "userComment": "" } },
              "authorDetails": { "channelId": "UCdddddddddddddddddddddd", "displayName": "Dan" }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsePage() {
        val p = assertNotNull(YouTubeChatApi.parsePage(page, nowMs = 0))
        assertEquals("GO2", p.nextPageToken)
        assertEquals(4153L, p.pollingIntervalMillis)
        assertFalse(p.ended)

        val text = p.messages.first { it.id == "LCC.text1" }
        assertEquals("youtube", text.platformId)
        assertEquals("Alice", text.authorName)
        assertEquals("hello yt", text.text)
        assertTrue(text.isModerator)
        assertTrue(text.isSubscriber)
        assertEquals(1794823200123L, text.timestampMs)

        // 超級留言：一個 alert 加上一則附帶的留言
        assertEquals(ChatEvent.Cheer("youtube", "Bob", amount = 5, unit = "USD"), p.events.first())
        assertEquals("gg", p.messages.first { it.id == "LCC.sc1" }.text)
        assertEquals(ChatEvent.Subscribe("youtube", "Dan", months = 6, gifted = false), p.events.last())

        assertEquals(listOf(ChatRemoval(messageId = "LCC.text0"), ChatRemoval(authorId = "UCcccccccccccccccccccccc")), p.removals)
    }

    @Test
    fun offlineEnds() {
        val ended = """{"items":[],"pollingIntervalMillis":5000,"offlineAt":"2026-11-16T11:00:00Z"}"""
        assertTrue(YouTubeChatApi.parsePage(ended, 0)!!.ended)
        val chatEnded = """{"items":[{"id":"x","snippet":{"type":"chatEndedEvent"}}]}"""
        assertTrue(YouTubeChatApi.parsePage(chatEnded, 0)!!.ended)
    }

    @Test
    fun liveChatIdFromBroadcast() {
        val body = """{"items":[{"id":"vid","snippet":{"title":"t","liveChatId":"Cg0KC2NoYXQ"}}]}"""
        assertEquals("Cg0KC2NoYXQ", YouTubeChatApi.parseLiveChatId(body))
        assertEquals(null, YouTubeChatApi.parseLiveChatId("""{"items":[]}"""))
    }

    @Test
    fun errorReasons() {
        val quota = HttpResponse(403, """{"error":{"code":403,"errors":[{"domain":"youtube.quota","reason":"quotaExceeded"}]}}""")
        assertEquals("quotaExceeded", YouTubeChatApi.errorReason(quota))
        assertEquals(YouTubePollPolicy.OnError.STOP_ENDED, YouTubePollPolicy.onError(403, "quotaExceeded"))
        assertEquals(YouTubePollPolicy.OnError.STOP_ENDED, YouTubePollPolicy.onError(403, "liveChatEnded"))
        assertEquals(YouTubePollPolicy.OnError.STOP_UNAUTHORIZED, YouTubePollPolicy.onError(401, null))
        assertEquals(YouTubePollPolicy.OnError.BACKOFF, YouTubePollPolicy.onError(403, "rateLimitExceeded"))
        assertEquals(YouTubePollPolicy.OnError.BACKOFF, YouTubePollPolicy.onError(503, null))
    }

    @Test
    fun pollIntervalFollowsServerWithinBounds() {
        assertEquals(4153L, YouTubePollPolicy.nextDelayMs(4153))
        assertEquals(YouTubePollPolicy.MIN_INTERVAL_MS, YouTubePollPolicy.nextDelayMs(0))
        assertEquals(YouTubePollPolicy.MAX_INTERVAL_MS, YouTubePollPolicy.nextDelayMs(10 * 60_000))
        assertEquals(YouTubePollPolicy.DEFAULT_INTERVAL_MS, YouTubePollPolicy.nextDelayMs(null))
    }

    @Test
    fun requests() {
        val creds = PlatformCredentials("", "tok", "UCme", null)
        val list = YouTubeChatApi.listMessages(creds, "chat/1", "pt")
        assertTrue(list.url.startsWith("https://www.googleapis.com/youtube/v3/liveChat/messages?"))
        assertTrue("liveChatId=chat%2F1" in list.url)
        assertTrue("pageToken=pt" in list.url)
        assertEquals("Bearer tok", list.headers["Authorization"])

        val ban = Json.parseToJsonElement(YouTubeChatApi.ban(creds, "c", "UCx", 300).body!!).jsonObject["snippet"]!!.jsonObject
        assertEquals("temporary", ban["type"]!!.jsonPrimitive.content)
        assertEquals("300", ban["banDurationSeconds"]!!.jsonPrimitive.content)
        val perm = Json.parseToJsonElement(YouTubeChatApi.ban(creds, "c", "UCx", null).body!!).jsonObject["snippet"]!!.jsonObject
        assertEquals("permanent", perm["type"]!!.jsonPrimitive.content)

        val insert = Json.parseToJsonElement(YouTubeChatApi.insertMessage(creds, "c", "y".repeat(300)).body!!).jsonObject["snippet"]!!.jsonObject
        assertEquals("textMessageEvent", insert["type"]!!.jsonPrimitive.content)
        assertEquals(200, insert["textMessageDetails"]!!.jsonObject["messageText"]!!.jsonPrimitive.content.length)
    }
}
