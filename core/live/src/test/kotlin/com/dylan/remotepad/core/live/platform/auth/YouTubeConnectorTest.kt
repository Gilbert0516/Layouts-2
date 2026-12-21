package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeConnectorTest {

    private val fx = StoreFixture()
    private val clock = TestClock(now = 1_763_280_000_000L) // 2025-11-16 前後，只要是固定值就好

    /** 假的 GIS：第一次登入要使用者操作，之後靜默給 token；可以模擬撤銷授權。 */
    private class FakeAuthorizer : GoogleAuthorizer {
        var available = true
        var granted = false
        var revoked = false
        var token = "ya29.t0"
        val cleared = mutableListOf<String>()
        val accountsAsked = mutableListOf<String?>()
        var revokedAccount: String? = null

        override fun isAvailable() = available

        override suspend fun authorize(account: String?, selectAccount: Boolean): GoogleAuth {
            accountsAsked += account
            if (selectAccount || !granted || revoked) return GoogleAuth.NeedsUser("pending-intent")
            return GoogleAuth.Granted(token)
        }

        override suspend fun clearToken(token: String) {
            cleared += token
        }

        override suspend fun revoke(account: String?) {
            revokedAccount = account
        }
    }

    private inner class FakeYouTube {
        var channelJson = """{"items":[{"id":"UC123","snippet":{"title":"My Channel","thumbnails":{"default":{"url":"https://yt3/a.jpg"}}}}]}"""
        var probeError: String? = null
        val validTokens = mutableSetOf("ya29.t0")
        var broadcastState = "ready"
        val streams = mutableListOf<String>()
        var insertedBroadcasts = 0
        var lastBroadcastTitle: String? = null
        var viewers: String? = "17"

        fun handle(r: SeenRequest): FakeReply {
            val token = r.headers["Authorization"].orEmpty().removePrefix("Bearer ")
            if (token !in validTokens) {
                return FakeReply(401, """{"error":{"code":401,"message":"Invalid Credentials","errors":[{"reason":"authError"}]}}""")
            }
            return when {
                r.path == "/oauth2/v3/userinfo" -> FakeReply(200, """{"sub":"1","email":"me@gmail.com"}""")
                r.path.endsWith("/channels") -> FakeReply(200, channelJson)
                r.path.endsWith("/liveBroadcasts") && r.method == "GET" && r.url.queryParameter("mine") == "true" ->
                    probeError?.let { FakeReply(403, googleError(it)) } ?: FakeReply(200, """{"items":[]}""")
                r.path.endsWith("/liveBroadcasts") && r.method == "GET" -> {
                    val id = r.url.queryParameter("id")
                    if (id == "b$insertedBroadcasts") FakeReply(200, """{"items":[${broadcastJson(id)}]}""")
                    else FakeReply(200, """{"items":[]}""")
                }
                r.path.endsWith("/liveBroadcasts") && r.method == "POST" -> {
                    insertedBroadcasts++
                    broadcastState = "ready"
                    lastBroadcastTitle = AuthJson.parseObject(r.body)?.obj("snippet")?.str("title")
                    FakeReply(200, broadcastJson("b$insertedBroadcasts", bound = null))
                }
                r.path.endsWith("/liveBroadcasts/bind") -> FakeReply(200, broadcastJson(r.url.queryParameter("id")!!))
                r.path.endsWith("/liveBroadcasts") && r.method == "PUT" -> FakeReply(200, r.body)
                r.path.endsWith("/liveStreams") && r.method == "GET" -> {
                    val id = r.url.queryParameter("id")
                    val items = streams.filter { id == null || it == id }.joinToString(",") { streamJson(it) }
                    FakeReply(200, """{"items":[$items]}""")
                }
                r.path.endsWith("/liveStreams") && r.method == "POST" -> {
                    val id = "s${streams.size + 1}"
                    streams += id
                    FakeReply(200, streamJson(id))
                }
                r.path.endsWith("/videos") -> FakeReply(
                    200,
                    viewers?.let { """{"items":[{"id":"b1","liveStreamingDetails":{"concurrentViewers":"$it"}}]}""" }
                        ?: """{"items":[{"id":"b1","liveStreamingDetails":{}}]}""",
                )
                else -> FakeReply(404, "{}")
            }
        }

        fun broadcastJson(id: String, bound: String? = "s1") = """{"id":"$id",
            "snippet":{"title":"${lastBroadcastTitle ?: "t"}","description":"desc","scheduledStartTime":"2026-11-16T00:00:00Z","categoryId":"20"},
            "status":{"lifeCycleStatus":"$broadcastState","privacyStatus":"public"},
            "contentDetails":{${bound?.let { "\"boundStreamId\":\"$it\"" } ?: ""}}}"""

        fun streamJson(id: String) = """{"id":"$id","snippet":{"title":"Relaypad"},
            "cdn":{"ingestionType":"rtmp","resolution":"variable","frameRate":"variable",
              "ingestionInfo":{"streamName":"key-$id","ingestionAddress":"rtmp://a.rtmp.youtube.com/live2",
                "rtmpsIngestionAddress":"rtmps://a.rtmps.youtube.com/live2"}},
            "contentDetails":{"isReusable":true},"status":{"streamStatus":"ready"}}"""

        fun googleError(reason: String) =
            """{"error":{"code":403,"message":"nope","errors":[{"domain":"youtube.liveBroadcast","reason":"$reason","message":"nope"}]}}"""
    }

    private val google = FakeAuthorizer()
    private val yt = FakeYouTube()
    private val http = FakeHttp { yt.handle(it) }
    private val relay = GoogleConsentRelay()

    private fun connector(clientId: String = "123-abc.apps.googleusercontent.com") = YouTubeConnector(
        clientIdSource = { clientId },
        authorizer = google,
        relay = relay,
        api = YouTubeApi(AuthHttp(http), "https://yt.test/youtube/v3/".toHttpUrl(), "https://yt.test/oauth2/v3/userinfo".toHttpUrl()),
        store = fx.store,
        consentUri = "com.example.app.liveauth://youtube/consent",
        defaultTitle = { "$it is live" },
        clock = clock.clock,
        scope = fx.newScope(),
        io = Dispatchers.IO,
    )

    @After
    fun tearDown() = fx.close()

    /** 模擬使用者在跳板 Activity 裡按了同意。 */
    private suspend fun YouTubeConnector.login(): LoginResult = kotlinx.coroutines.coroutineScope {
        val challenge = assertIs<LoginChallenge.Browser>(beginLogin())
        assertEquals("com.example.app.liveauth://youtube/consent", challenge.authorizeUrl)
        assertTrue(onRedirect(challenge.authorizeUrl))
        val result = async { awaitLogin() }
        // Activity 拿走 PendingIntent、使用者同意
        assertEquals("pending-intent", relay.takeLaunch())
        assertNull(relay.takeLaunch())
        google.granted = true
        relay.deliver(GoogleAuth.Granted(google.token))
        withTimeout(5_000) { result.await() }
    }

    private suspend fun YouTubeConnector.loginOk(): String = assertIs<LoginResult.Success>(login()).account.id

    @Test
    fun availabilityNeedsClientIdAndPlayServices() {
        assertFalse(connector(clientId = "").available)
        google.available = false
        assertFalse(connector().available)
        google.available = true
        assertTrue(connector().available)
    }

    @Test
    fun loginThroughConsentStoresChannel() = runBlocking {
        val c = connector()
        val result = assertIs<LoginResult.Success>(c.login())
        assertEquals("My Channel", result.account.displayName)
        assertEquals("https://yt3/a.jpg", result.account.avatarUrl)
        assertEquals(AuthAccountStore.accountIdFor("youtube", "UC123"), result.account.id)
        val secrets = assertNotNull(fx.store.secrets(result.account.id))
        assertEquals("me@gmail.com", secrets.googleAccount)
        // email 是 PII，跟 token 一樣加密
        assertFalse(fx.rawFileText().contains("me@gmail.com"))
    }

    @Test
    fun cancelledConsent() = runBlocking {
        val c = connector()
        c.beginLogin()
        val result = async { c.awaitLogin() }
        relay.deliver(GoogleAuth.Cancelled)
        assertEquals(LoginResult.Cancelled, result.await())
        assertNull(relay.current())
    }

    @Test
    fun liveStreamingNotEnabledIsNotEligible() = runBlocking {
        yt.probeError = "liveStreamingNotEnabled"
        val r = assertIs<LoginResult.NotEligible>(connector().login())
        assertEquals(YouTubeConnector.DETAIL_NOT_ENABLED, r.detailKey)
        assertTrue(fx.store.list().isEmpty())
    }

    @Test
    fun blockedAndNoChannelAreNotEligible() = runBlocking {
        yt.probeError = "livePermissionBlocked"
        assertEquals(YouTubeConnector.DETAIL_BLOCKED, assertIs<LoginResult.NotEligible>(connector().login()).detailKey)
        yt.probeError = null
        yt.channelJson = """{"kind":"youtube#channelListResponse","items":[]}"""
        assertEquals(YouTubeConnector.DETAIL_NO_CHANNEL, assertIs<LoginResult.NotEligible>(connector().login()).detailKey)
    }

    @Test
    fun firstStreamCreatesStreamAndBroadcastThenReuses() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        val endpoint = assertNotNull(c.resolveEndpoint(id))
        assertEquals("rtmps://a.rtmps.youtube.com/live2", endpoint.url)
        assertEquals("key-s1", endpoint.streamKey)
        assertEquals(1, http.count("POST", "/liveStreams"))
        assertEquals(1, http.count("POST", "/liveBroadcasts"))
        assertEquals(1, http.count("POST", "/liveBroadcasts/bind"))
        assertEquals("My Channel is live", yt.lastBroadcastTitle)
        val insert = assertNotNull(AuthJson.parseObject(http.last("POST", "/liveBroadcasts")!!.body))
        assertEquals(true, insert.obj("contentDetails")?.bool("enableAutoStart"))
        assertEquals(true, insert.obj("contentDetails")?.bool("enableAutoStop"))
        assertEquals(false, insert.obj("contentDetails")?.obj("monitorStream")?.bool("enableMonitorStream"))
        assertEquals("public", insert.obj("status")?.str("privacyStatus"))
        val streamInsert = assertNotNull(AuthJson.parseObject(http.last("POST", "/liveStreams")!!.body))
        assertEquals(true, streamInsert.obj("contentDetails")?.bool("isReusable"))

        // 第二次：只用記下來的 id 查兩次（各 1 單位），不再建
        val before = http.requests.size
        assertEquals("key-s1", c.resolveEndpoint(id)?.streamKey)
        assertEquals(2, http.requests.size - before)
        assertEquals(1, yt.insertedBroadcasts)

        // 上一場播完了：建新的 broadcast，stream 照舊
        yt.broadcastState = "complete"
        assertEquals("key-s1", c.resolveEndpoint(id)?.streamKey)
        assertEquals(2, yt.insertedBroadcasts)
        assertEquals(1, yt.streams.size)
    }

    @Test
    fun streamDeletedInStudioIsFoundOrRecreated() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        c.resolveEndpoint(id)
        yt.streams.clear()
        yt.streams += "s9"
        // 記的 s1 不見了：從清單找到同名的 s9 重用，不新建
        assertEquals("key-s9", c.resolveEndpoint(id)?.streamKey)
        assertEquals(1, http.count("POST", "/liveStreams"))
    }

    @Test
    fun concurrentResolveCreatesOneBroadcast() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        val all = (1..4).map { async(Dispatchers.IO) { c.resolveEndpoint(id) } }.awaitAll()
        assertTrue(all.all { it?.streamKey == "key-s1" })
        assertEquals(1, yt.insertedBroadcasts)
        assertEquals(1, yt.streams.size)
    }

    @Test
    fun unauthorizedClearsTokenAndRetriesOnce() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        // GMS 快取裡的 token 被 Google 作廢；清掉後重新授權拿到新的
        yt.validTokens.clear()
        yt.validTokens += "ya29.t1"
        google.token = "ya29.t1"
        assertNotNull(c.resolveEndpoint(id))
        assertEquals(listOf("ya29.t0"), google.cleared)
        // 靜默授權時指定登入時選的帳號
        assertEquals("me@gmail.com", google.accountsAsked.last())
    }

    @Test
    fun revokedConsentGivesNullInsteadOfUi() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        clock.now += YouTubeConnector.TOKEN_TTL_MS
        google.revoked = true
        assertNull(c.resolveEndpoint(id))
        assertNull(c.credentials(id))
        // 帳號留著，畫面可以請他重新登入
        assertEquals(1, fx.store.list().size)
    }

    @Test
    fun updateTitleBeforeAndDuringBroadcast() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        // 還沒有 broadcast：只記下來，不打 API
        assertTrue(c.updateBroadcast(id, "Elden Ring night", null))
        assertEquals(0, http.count("PUT", "/liveBroadcasts"))
        assertEquals("Elden Ring night", c.broadcastInfo(id)?.title)
        c.resolveEndpoint(id)
        assertEquals("Elden Ring night", yt.lastBroadcastTitle)

        // 有 broadcast：PUT part=snippet，原本的必填與會被清掉的欄位都帶回去
        assertTrue(c.updateBroadcast(id, "Boss fight", "ignored-category"))
        val put = assertNotNull(http.last("PUT", "/liveBroadcasts"))
        assertEquals("snippet", put.url.queryParameter("part"))
        val snippet = assertNotNull(AuthJson.parseObject(put.body)?.obj("snippet"))
        assertEquals("Boss fight", snippet.str("title"))
        assertEquals("2026-11-16T00:00:00Z", snippet.str("scheduledStartTime"))
        assertEquals("desc", snippet.str("description"))
        assertEquals("20", snippet.str("categoryId"))

        // 只帶分類：YouTube 做不到，當作成功、不打 API
        val puts = http.count("PUT", "/liveBroadcasts")
        assertTrue(c.updateBroadcast(id, null, "509658"))
        assertEquals(puts, http.count("PUT", "/liveBroadcasts"))
        assertTrue(c.searchCategories(id, "elden").isEmpty())
    }

    @Test
    fun viewerCountIsCachedForAMinute() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        assertNull(c.viewerCount(id))
        c.resolveEndpoint(id)
        clock.now += YouTubeConnector.VIEWER_TTL_MS
        assertEquals(17, c.viewerCount(id))
        yt.viewers = "30"
        assertEquals(17, c.viewerCount(id))
        assertEquals(1, http.count("GET", "/videos"))
        clock.now += YouTubeConnector.VIEWER_TTL_MS
        assertEquals(30, c.viewerCount(id))
        yt.viewers = null
        clock.now += YouTubeConnector.VIEWER_TTL_MS
        assertNull(c.viewerCount(id))
    }

    @Test
    fun logoutRevokesGoogleAccess() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        c.logout(id)
        assertEquals("me@gmail.com", google.revokedAccount)
        assertTrue(fx.store.list().isEmpty())
        assertNull(c.resolveEndpoint(id))
    }

    @Test
    fun newLoginCancelsTheOldOne() = runBlocking {
        val c = connector()
        c.beginLogin()
        val first = async { c.awaitLogin() }
        // 讓第一個 awaitLogin 真的拿到它的 deferred 再開第二次登入
        launch { delay(50) }.join()
        c.beginLogin()
        assertEquals(LoginResult.Cancelled, withTimeout(5_000) { first.await() })
        // 第二次登入的交接點還在，沒被第一次的收尾清掉
        assertNotNull(relay.current())
        assertEquals("pending-intent", relay.takeLaunch())
    }

    @Test
    fun apiParsing() {
        assertEquals("liveStreamingNotEnabled", YouTubeApi.errorReason(yt.googleError("liveStreamingNotEnabled")))
        assertNull(YouTubeApi.errorReason("not json"))
        assertEquals("2025-11-16T08:00:00Z", YouTubeApi.rfc3339(1_763_280_000_123L))
        val stream = assertNotNull(YouTubeApi.parseStreams("""{"items":[${yt.streamJson("s1")}]}""").single())
        assertEquals("rtmps://a.rtmps.youtube.com/live2", stream.ingestUrl)
        assertFalse(stream.toString().contains("key-s1"))
        val rtmpOnly = YouTubeApi.parseStream(
            AuthJson.parseObject("""{"id":"x","cdn":{"ingestionType":"rtmp","ingestionInfo":{"streamName":"k","ingestionAddress":"rtmp://h/live2"}}}""")!!,
        )
        assertEquals("rtmp://h/live2", rtmpOnly?.ingestUrl)
        assertEquals(1234, YouTubeApi.parseConcurrentViewers("""{"items":[{"liveStreamingDetails":{"concurrentViewers":"1234"}}]}"""))
        assertNull(YouTubeApi.parseConcurrentViewers("""{"items":[]}"""))
        // 沒有 scheduledStartTime 的 broadcast 改不了標題
        val noStart = YouTubeApi.Broadcast("b", "t", "ready", null, JsonObject(emptyMap()))
        assertNull(YouTubeApi.titleUpdateBody(noStart, "x"))
        assertEquals("a".repeat(100), YouTubeApi.broadcastInsertBody("a".repeat(150), "public", 0).obj("snippet")?.str("title"))
        assertEquals(YouTubeConnector.DETAIL_NOT_ENABLED, YouTubeConnector.notEligibleDetail("insufficientLivePermissions"))
        assertNull(YouTubeConnector.notEligibleDetail("quotaExceeded"))
    }
}
