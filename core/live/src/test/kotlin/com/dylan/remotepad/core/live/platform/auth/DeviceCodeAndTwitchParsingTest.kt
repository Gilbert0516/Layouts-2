package com.dylan.remotepad.core.live.platform.auth

import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceCodeAndTwitchParsingTest {

    private fun tokens() = OAuthTokens("at", "rt", 14400, emptyList())

    // ---- 輪詢 ----

    @Test
    fun pollerWaitsIntervalAndReturnsTokens() = runBlocking {
        val clock = TestClock()
        val answers = ArrayDeque(listOf<DevicePoll>(DevicePoll.Pending, DevicePoll.Transient, DevicePoll.Done(tokens())))
        val outcome = DeviceCodePoller(clock.clock, clock.sleep).run(5, clock.now + 1_800_000) { answers.removeFirst() }
        assertIs<DeviceOutcome.Authorized>(outcome)
        // 先等再問，每次 5 秒；網路錯誤不算失敗
        assertEquals(listOf(5_000L, 5_000L, 5_000L), clock.sleeps)
    }

    @Test
    fun slowDownAddsFiveSeconds() = runBlocking {
        val clock = TestClock()
        val answers = ArrayDeque(listOf(DevicePoll.SlowDown, DevicePoll.SlowDown, DevicePoll.Pending, DevicePoll.Done(tokens())))
        DeviceCodePoller(clock.clock, clock.sleep).run(5, clock.now + 1_800_000) { answers.removeFirst() }
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 15_000L), clock.sleeps)
    }

    @Test
    fun stopsAtExpiryWithoutOverWaiting() = runBlocking {
        val clock = TestClock()
        var polls = 0
        val outcome = DeviceCodePoller(clock.clock, clock.sleep).run(5, clock.now + 12_000) {
            polls++
            DevicePoll.Pending
        }
        assertEquals(DeviceOutcome.Expired, outcome)
        assertEquals(2, polls)
        // 最後一段只等到過期為止
        assertEquals(listOf(5_000L, 5_000L, 2_000L), clock.sleeps)
    }

    @Test
    fun deniedExpiredAndFatalStopImmediately() = runBlocking {
        val clock = TestClock()
        val poller = DeviceCodePoller(clock.clock, clock.sleep)
        assertEquals(DeviceOutcome.Denied, poller.run(5, clock.now + 60_000) { DevicePoll.Denied })
        assertEquals(DeviceOutcome.Expired, poller.run(5, clock.now + 60_000) { DevicePoll.Expired })
        assertEquals(DeviceOutcome.Failed("bad client"), poller.run(5, clock.now + 60_000) { DevicePoll.Fatal("bad client") })
    }

    @Test
    fun intervalIsClamped() = runBlocking {
        val clock = TestClock()
        DeviceCodePoller(clock.clock, clock.sleep).run(0, clock.now + 60_000) { DevicePoll.Done(tokens()) }
        assertEquals(listOf(1_000L), clock.sleeps)
    }

    // ---- token 端點的錯誤分類 ----

    @Test
    fun classifiesTwitchAndRfcErrorBodies() {
        assertEquals(DevicePoll.Pending, TwitchApi.classifyDevicePoll(400, """{"status":400,"message":"authorization_pending"}"""))
        assertEquals(DevicePoll.Pending, TwitchApi.classifyDevicePoll(400, """{"error":"authorization_pending"}"""))
        assertEquals(DevicePoll.SlowDown, TwitchApi.classifyDevicePoll(400, """{"status":400,"message":"slow_down"}"""))
        assertEquals(DevicePoll.SlowDown, TwitchApi.classifyDevicePoll(429, ""))
        assertEquals(DevicePoll.Expired, TwitchApi.classifyDevicePoll(400, """{"status":400,"message":"invalid device code"}"""))
        assertEquals(DevicePoll.Expired, TwitchApi.classifyDevicePoll(400, """{"error":"expired_token"}"""))
        assertEquals(DevicePoll.Denied, TwitchApi.classifyDevicePoll(400, """{"error":"access_denied"}"""))
        assertEquals(DevicePoll.Transient, TwitchApi.classifyDevicePoll(503, "<html>"))
        val fatal = assertIs<DevicePoll.Fatal>(TwitchApi.classifyDevicePoll(400, """{"status":400,"message":"invalid client"}"""))
        assertEquals("invalid client", fatal.reason)
        assertIs<DevicePoll.Fatal>(TwitchApi.classifyDevicePoll(404, "not json"))
    }

    @Test
    fun successBodyParsesScopesArray() {
        val poll = TwitchApi.classifyDevicePoll(
            200,
            """{"access_token":"a1","expires_in":14820,"refresh_token":"r1","scope":["channel:read:stream_key","bits:read"],"token_type":"bearer"}""",
        )
        val t = assertIs<DevicePoll.Done>(poll).tokens
        assertEquals("a1", t.accessToken)
        assertEquals("r1", t.refreshToken)
        assertEquals(14820L, t.expiresInSec)
        assertEquals(listOf("channel:read:stream_key", "bits:read"), t.scopes)
        // 不會把 token 印出去
        assertTrue("a1" !in t.toString())
        // 200 但沒有 token：當暫時性錯誤繼續等，不要當成登入成功
        assertEquals(DevicePoll.Transient, TwitchApi.classifyDevicePoll(200, "{}"))
    }

    @Test
    fun parsesDeviceStart() {
        val start = assertNotNull(
            TwitchApi.parseDeviceStart(
                """{"device_code":"dc","expires_in":1800,"interval":5,"user_code":"ABCDEFGH",
                   "verification_uri":"https://www.twitch.tv/activate?public=true&device-code=ABCDEFGH"}""",
            ),
        )
        assertEquals("ABCDEFGH", start.userCode)
        assertEquals(1800, start.expiresInSec)
        assertNull(TwitchApi.parseDeviceStart("""{"device_code":"dc","user_code":"X","verification_uri":"http://evil"}"""))
        assertNull(TwitchApi.parseDeviceStart("garbage"))

        val (plain, complete) = TwitchConnector.splitVerificationUri(start.verificationUri)
        assertEquals("https://www.twitch.tv/activate", plain)
        assertEquals(start.verificationUri, complete)
        assertEquals("https://www.twitch.tv/activate" to null, TwitchConnector.splitVerificationUri("https://www.twitch.tv/activate"))
    }

    @Test
    fun parsesHelixResponses() {
        val user = assertNotNull(
            TwitchApi.parseUser(
                """{"data":[{"id":"141981764","login":"twitchdev","display_name":"TwitchDev",
                   "profile_image_url":"https://static-cdn.jtvnw.net/x.png"}]}""",
            ),
        )
        assertEquals("141981764", user.id)
        assertEquals("TwitchDev", user.displayName)
        assertNull(TwitchApi.parseUser("""{"data":[]}"""))

        assertEquals("live_44322889_abc", TwitchApi.parseStreamKey("""{"data":[{"stream_key":"live_44322889_abc"}]}"""))
        assertNull(TwitchApi.parseStreamKey("""{"data":[]}"""))

        val channel = assertNotNull(
            TwitchApi.parseChannel("""{"data":[{"broadcaster_id":"1","game_id":"509658","game_name":"Just Chatting","title":"hi"}]}"""),
        )
        assertEquals("509658", channel.gameId)
        assertEquals("hi", channel.title)
        // game_id 是空字串或 "0" 時當作沒有分類
        assertNull(TwitchApi.parseChannel("""{"data":[{"game_id":"","title":"x"}]}""")?.gameId)

        val cats = TwitchApi.parseCategories(
            """{"data":[{"box_art_url":"https://static-cdn.jtvnw.net/ttv-boxart/33214-52x72.jpg","name":"Fortnite","id":"33214"},
               {"box_art_url":"https://static-cdn.jtvnw.net/ttv-boxart/1-{width}x{height}.jpg","name":"X","id":"1"},
               {"name":"no id"}]}""",
        )
        assertEquals(listOf("33214", "1"), cats.map { it.id })
        assertEquals("https://static-cdn.jtvnw.net/ttv-boxart/33214-144x192.jpg", cats[0].imageUrl)
        assertEquals("https://static-cdn.jtvnw.net/ttv-boxart/1-144x192.jpg", cats[1].imageUrl)

        assertEquals(78365, TwitchApi.parseViewerCount("""{"data":[{"viewer_count":78365,"type":"live"}],"pagination":{}}"""))
        assertNull(TwitchApi.parseViewerCount("""{"data":[],"pagination":{}}"""))
    }

    @Test
    fun patchBodyOnlyCarriesGivenFields() {
        assertEquals("""{"title":"New"}""", TwitchApi.patchBody("New", null).toString())
        assertEquals("""{"game_id":"33214"}""", TwitchApi.patchBody(null, "33214").toString())
    }

    @Test
    fun scopesCoverStreamingAndChat() {
        val required = setOf(
            "channel:read:stream_key", "channel:manage:broadcast", "user:read:chat", "user:write:chat",
            "moderator:manage:chat_messages", "moderator:manage:banned_users", "moderator:read:followers",
            "channel:read:subscriptions", "bits:read",
        )
        assertTrue(TwitchApi.SCOPES.containsAll(required))
    }
}
