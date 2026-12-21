package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.live.chat.net.AuthorizedCaller
import com.dylan.remotepad.core.live.chat.net.ChatHttp
import com.dylan.remotepad.core.live.chat.net.HttpRequest
import com.dylan.remotepad.core.live.chat.net.HttpResponse
import com.dylan.remotepad.core.live.chat.twitch.SubscriptionSpec
import com.dylan.remotepad.core.live.chat.twitch.TwitchHelix
import com.dylan.remotepad.core.live.chat.twitch.TwitchSubscriptions
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 朗讀文字與佇列、Helix 請求、401 換憑證重試、名字顏色、檢舉網址。 */
class ChatMiscTest {

    // ---- 朗讀 ----

    private val fmt: (String, String) -> String = { a, t -> "$a: $t" }

    @Test
    fun readAloudStripsUrls() {
        assertEquals("bob: check this out", ReadAloudText.line("bob", "check https://evil.example/x?y=1 this out", fmt))
        assertEquals("bob: go to now", ReadAloudText.line("bob", "go to www.example.com now", fmt))
        assertEquals("bob: see", ReadAloudText.line("bob", "see twitch.tv/somebody", fmt))
        // 只有連結就不唸
        assertNull(ReadAloudText.line("bob", "https://a.b/c", fmt))
        // 小數點與版本號不是網址
        assertEquals("bob: pi is 3.14 and v1.2", ReadAloudText.line("bob", "pi is 3.14 and v1.2", fmt))
    }

    @Test
    fun readAloudTruncatesLongText() {
        val line = ReadAloudText.line("", "a".repeat(500), fmt)!!
        assertEquals(ReadAloudText.MAX_CHARS + 1, line.length)
        assertTrue(line.endsWith("…"))
    }

    @Test
    fun readAloudQueueDropsOldestBeyondThree() {
        val q = ReadAloudQueue()
        q.offer("1")
        q.offer("2")
        q.offer("3")
        assertEquals("1", q.offer("4"))
        assertEquals(listOf("2", "3", "4"), generateSequence { q.poll() }.toList())
    }

    // ---- Helix ----

    private val creds = PlatformCredentials(clientId = "cid", accessToken = "tok", channelId = "1337", channelLogin = "me")

    @Test
    fun createSubscriptionRequest() {
        val spec = TwitchSubscriptions.forChannel("1337").first()
        val req = TwitchHelix.createSubscription(creds, "sess", spec)
        assertEquals("POST", req.method)
        assertEquals("https://api.twitch.tv/helix/eventsub/subscriptions", req.url)
        assertEquals("Bearer tok", req.headers["Authorization"])
        assertEquals("cid", req.headers["Client-Id"])
        val body = Json.parseToJsonElement(req.body!!).jsonObject
        assertEquals("channel.chat.message", body["type"]!!.jsonPrimitive.content)
        assertEquals("1", body["version"]!!.jsonPrimitive.content)
        assertEquals("websocket", body["transport"]!!.jsonObject["method"]!!.jsonPrimitive.content)
        assertEquals("sess", body["transport"]!!.jsonObject["session_id"]!!.jsonPrimitive.content)
        assertEquals("1337", body["condition"]!!.jsonObject["user_id"]!!.jsonPrimitive.content)
        // 不可以帶 webhook 的欄位
        assertNull(body["transport"]!!.jsonObject["callback"])
        // 也不能讓 token 從 toString 漏出去
        assertFalse("tok" in req.toString())
    }

    @Test
    fun sendDeleteBanRequests() {
        val send = TwitchHelix.sendMessage(creds, "x".repeat(600))
        val sendBody = Json.parseToJsonElement(send.body!!).jsonObject
        assertEquals(500, sendBody["message"]!!.jsonPrimitive.content.length)
        assertEquals("1337", sendBody["sender_id"]!!.jsonPrimitive.content)
        assertNull(sendBody["for_source_only"])

        val del = TwitchHelix.deleteMessage(creds, "abc-123")
        assertEquals("DELETE", del.method)
        assertEquals("https://api.twitch.tv/helix/moderation/chat?broadcaster_id=1337&moderator_id=1337&message_id=abc-123", del.url)

        val timeout = TwitchHelix.ban(creds, "9876", 600)
        assertEquals("https://api.twitch.tv/helix/moderation/bans?broadcaster_id=1337&moderator_id=1337", timeout.url)
        val data = Json.parseToJsonElement(timeout.body!!).jsonObject["data"]!!.jsonObject
        assertEquals("9876", data["user_id"]!!.jsonPrimitive.content)
        assertEquals(600, data["duration"]!!.jsonPrimitive.int)
        // 永久封鎖不帶 duration
        val ban = Json.parseToJsonElement(TwitchHelix.ban(creds, "9876", null).body!!).jsonObject["data"]!!.jsonObject
        assertNull(ban["duration"])
        // 上限兩週
        val tooLong = Json.parseToJsonElement(TwitchHelix.ban(creds, "1", Int.MAX_VALUE).body!!).jsonObject["data"]!!.jsonObject
        assertEquals(TwitchHelix.MAX_TIMEOUT_SEC, tooLong["duration"]!!.jsonPrimitive.int)
    }

    @Test
    fun sendResponseNeedsIsSent() {
        assertTrue(TwitchHelix.wasSent(HttpResponse(200, """{"data":[{"message_id":"abc-123-def","is_sent":true,"drop_reason":null}]}""")))
        assertFalse(
            TwitchHelix.wasSent(
                HttpResponse(200, """{"data":[{"message_id":"","is_sent":false,"drop_reason":{"code":"slow_mode","message":"x"}}]}"""),
            ),
        )
        assertFalse(TwitchHelix.wasSent(HttpResponse(401, null)))
    }

    @Test
    fun subscriptionConflictCountsAsOk() {
        assertTrue(TwitchHelix.subscriptionOk(HttpResponse(202, "{}")))
        assertTrue(TwitchHelix.subscriptionOk(HttpResponse(409, "{}")))
        assertFalse(TwitchHelix.subscriptionOk(HttpResponse(403, "{}")))
    }

    @Test
    fun truncateDoesNotSplitSurrogatePair() {
        val s = "a".repeat(499) + "😀"
        assertEquals(499, TwitchHelix.truncate(s, 500).length)
    }

    // ---- 401 換憑證 ----

    private class ScriptedHttp(vararg codes: Int) : ChatHttp {
        val queue = ArrayDeque(codes.toList())
        val tokens = ArrayList<String>()
        override suspend fun execute(request: HttpRequest): HttpResponse? {
            tokens += request.headers["Authorization"].orEmpty()
            val code = queue.removeFirstOrNull() ?: return null
            return HttpResponse(code, "{}")
        }
    }

    private fun spec(): SubscriptionSpec = TwitchSubscriptions.forChannel("1").first()

    @Test
    fun unauthorizedRefreshesOnceThenRetries() = runBlocking {
        val http = ScriptedHttp(401, 202)
        var fetches = 0
        val caller = AuthorizedCaller(http) {
            fetches++
            PlatformCredentials("cid", "tok$fetches", "1", null)
        }
        val r = assertIs<AuthorizedCaller.Result.Response>(caller.call { TwitchHelix.createSubscription(it, "s", spec()) })
        assertEquals(202, r.response.code)
        assertEquals(listOf("Bearer tok1", "Bearer tok2"), http.tokens)
        assertEquals(2, fetches)
    }

    @Test
    fun sameTokenAfterRefreshGivesUp() = runBlocking {
        val http = ScriptedHttp(401, 202)
        val caller = AuthorizedCaller(http) { PlatformCredentials("cid", "same", "1", null) }
        assertEquals(AuthorizedCaller.Result.Unauthorized, caller.call { TwitchHelix.createSubscription(it, "s", spec()) })
        assertEquals(1, http.tokens.size)
    }

    @Test
    fun noCredentialsIsUnauthorized() = runBlocking {
        val caller = AuthorizedCaller(ScriptedHttp(200)) { null }
        assertEquals(AuthorizedCaller.Result.Unauthorized, caller.call { TwitchHelix.createSubscription(it, "s", spec()) })
    }

    @Test
    fun networkErrorReported() = runBlocking {
        val caller = AuthorizedCaller(ScriptedHttp()) { creds }
        assertEquals(AuthorizedCaller.Result.NetworkError, caller.call { TwitchHelix.sendMessage(it, "hi") })
    }

    // ---- 顏色與檢舉 ----

    @Test
    fun nameColorReadableOnDarkPanel() {
        // 純藍太暗，要被拉亮
        val blue = ChatColors.nameColor(0xFF0000FF.toInt(), "x")
        assertTrue(ChatColors.luminance(blue) >= ChatColors.MIN_LUMINANCE)
        // 夠亮的顏色原樣
        assertEquals(0xFF00FF7F.toInt(), ChatColors.nameColor(0xFF00FF7F.toInt(), "x"))
        // 沒給顏色：同一個人永遠同一色
        assertEquals(ChatColors.nameColor(null, "user-42"), ChatColors.nameColor(null, "user-42"))
        assertTrue(ChatColors.luminance(ChatColors.nameColor(null, "user-42")) >= ChatColors.MIN_LUMINANCE)
    }

    @Test
    fun reportLinks() {
        assertEquals("https://www.twitch.tv/viewer32", ReportLinks.twitch("viewer32", "Viewer32"))
        assertEquals("https://www.twitch.tv/viewer32", ReportLinks.twitch(null, "Viewer32"))
        // 非 ASCII 的顯示名稱不是 login
        assertNull(ReportLinks.twitch(null, "小明"))
        assertNull(ReportLinks.twitch("../evil", null))
        assertEquals("https://www.youtube.com/channel/UCabcdefghijklmnopqrstuv", ReportLinks.youtube("UCabcdefghijklmnopqrstuv"))
        assertNull(ReportLinks.youtube("not-a-channel"))
        val kick = ChatMessage("1", "kick", "a", "A", null, "t", timestampMs = 0)
        assertNull(ReportLinks.fallback(kick))
    }
}
