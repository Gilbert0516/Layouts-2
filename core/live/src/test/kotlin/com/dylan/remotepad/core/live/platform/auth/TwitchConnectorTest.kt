package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TwitchConnectorTest {

    private val fx = StoreFixture()
    private val clock = TestClock()

    /** 假 Twitch：狀態可由各測試改。 */
    private inner class FakeTwitch {
        var pendingPolls = 2
        var accessToken = "at_0"
        var refreshToken = "rt_0"
        val issued = AtomicInteger(0)
        var streamKeyCode = 200
        var validTokens = mutableSetOf<String>()
        var refreshValid = true
        var viewerCount: Int? = 42

        fun handle(r: SeenRequest): FakeReply = when {
            r.path == "/oauth2/device" -> FakeReply(
                200,
                """{"device_code":"dc_1","expires_in":1800,"interval":5,"user_code":"WDJB-MJHT",
                   "verification_uri":"https://www.twitch.tv/activate?public=true&device-code=WDJB-MJHT"}""",
            )
            r.path == "/oauth2/token" && r.form()["grant_type"] == TwitchApi.DEVICE_GRANT -> {
                if (pendingPolls-- > 0) {
                    FakeReply(400, """{"status":400,"message":"authorization_pending"}""")
                } else {
                    validTokens += accessToken
                    FakeReply(200, tokenBody(accessToken, refreshToken))
                }
            }
            r.path == "/oauth2/token" && r.form()["grant_type"] == "refresh_token" -> {
                if (!refreshValid || r.form()["refresh_token"] != refreshToken) {
                    FakeReply(400, """{"error":"Bad Request","status":400,"message":"Invalid refresh token"}""")
                } else {
                    val n = issued.incrementAndGet()
                    accessToken = "at_$n"
                    refreshToken = "rt_$n"
                    validTokens += accessToken
                    FakeReply(200, tokenBody(accessToken, refreshToken))
                }
            }
            r.path == "/oauth2/validate" -> {
                val t = r.headers["Authorization"].orEmpty().removePrefix("OAuth ")
                if (t in validTokens) FakeReply(200, """{"client_id":"cid","login":"dev","user_id":"141981764","expires_in":5000}""")
                else FakeReply(401, """{"status":401,"message":"invalid access token"}""")
            }
            r.path == "/oauth2/revoke" -> FakeReply(200)
            !authorized(r) -> FakeReply(401, """{"error":"Unauthorized","status":401,"message":"Invalid OAuth token"}""")
            r.path == "/helix/users" -> FakeReply(
                200,
                """{"data":[{"id":"141981764","login":"twitchdev","display_name":"TwitchDev","profile_image_url":"https://cdn/x.png"}]}""",
            )
            r.path == "/helix/streams/key" -> when (streamKeyCode) {
                200 -> FakeReply(200, """{"data":[{"stream_key":"live_141981764_secretkey"}]}""")
                else -> FakeReply(streamKeyCode, """{"error":"Forbidden","status":403,"message":"The user must enable 2FA"}""")
            }
            r.path == "/helix/channels" && r.method == "GET" -> FakeReply(
                200,
                """{"data":[{"broadcaster_id":"141981764","game_id":"33214","game_name":"Fortnite","title":"old title"}]}""",
            )
            r.path == "/helix/channels" && r.method == "PATCH" -> FakeReply(204)
            r.path == "/helix/search/categories" -> FakeReply(
                200,
                """{"data":[{"id":"33214","name":"Fortnite","box_art_url":"https://static-cdn.jtvnw.net/ttv-boxart/33214-52x72.jpg"}]}""",
            )
            r.path == "/helix/streams" -> FakeReply(
                200,
                viewerCount?.let { """{"data":[{"viewer_count":$it}]}""" } ?: """{"data":[]}""",
            )
            else -> FakeReply(404, "{}")
        }

        private fun authorized(r: SeenRequest): Boolean {
            val t = r.headers["Authorization"].orEmpty().removePrefix("Bearer ")
            return t in validTokens && r.headers["Client-Id"] == "cid"
        }

        private fun tokenBody(at: String, rt: String) =
            """{"access_token":"$at","expires_in":14400,"refresh_token":"$rt","scope":["channel:read:stream_key"],"token_type":"bearer"}"""
    }

    private val twitch = FakeTwitch()
    private val http = FakeHttp { twitch.handle(it) }
    private var clientId = "cid"

    private fun connector() = TwitchConnector(
        clientIdSource = { clientId },
        api = TwitchApi(AuthHttp(http), "https://id.test/".toHttpUrl(), "https://api.test/helix/".toHttpUrl()),
        store = fx.store,
        ingestUrl = { "rtmps://ingest.test/app" },
        clock = clock.clock,
        sleep = clock.sleep,
        scope = fx.newScope(),
        io = Dispatchers.IO,
    )

    @After
    fun tearDown() = fx.close()

    private suspend fun TwitchConnector.loginOk(): String {
        val challenge = assertIs<LoginChallenge.DeviceCode>(beginLogin())
        assertEquals("WDJB-MJHT", challenge.userCode)
        return assertIs<LoginResult.Success>(awaitLogin()).account.id
    }

    @Test
    fun unavailableWithoutClientId() = runBlocking {
        clientId = ""
        val c = connector()
        assertFalse(c.available)
        assertNull(c.beginLogin())
        assertEquals(0, http.requests.size)
    }

    @Test
    fun deviceFlowLoginStoresEncryptedAccount() = runBlocking<Unit> {
        val c = connector()
        assertTrue(c.available)
        val challenge = assertIs<LoginChallenge.DeviceCode>(c.beginLogin())
        assertEquals("https://www.twitch.tv/activate", challenge.verificationUri)
        assertEquals("https://www.twitch.tv/activate?public=true&device-code=WDJB-MJHT", challenge.verificationUriComplete)
        assertEquals(1800, challenge.expiresInSec)
        // 公開客戶端：不送 client_secret；scope 一次要齊
        val device = assertNotNull(http.last("POST", "/oauth2/device")).form()
        assertFalse(device.containsKey("client_secret"))
        assertEquals(TwitchApi.SCOPES.joinToString(" "), device["scopes"])

        val result = assertIs<LoginResult.Success>(c.awaitLogin())
        assertEquals("TwitchDev", result.account.displayName)
        assertEquals("twitch", result.account.platformId)
        assertEquals(AuthAccountStore.accountIdFor("twitch", "141981764"), result.account.id)
        // 兩次 pending 之後才拿到 token，每次都照 interval 等
        assertEquals(3, http.count("POST", "/oauth2/token"))
        assertEquals(listOf(5_000L, 5_000L, 5_000L), clock.sleeps)
        assertFalse(http.last("POST", "/oauth2/token")!!.form().containsKey("client_secret"))

        val accounts = withTimeout(5_000) { c.accounts.first { it.isNotEmpty() } }
        assertEquals(listOf(result.account), accounts)
        // token 沒有明文落地
        val raw = fx.rawFileText()
        assertFalse(raw.contains("at_0"))
        assertFalse(raw.contains("rt_0"))
        assertTrue(raw.contains("TwitchDev"))

        // 裝置碼只能用一次
        assertIs<LoginResult.Failed>(c.awaitLogin())
    }

    @Test
    fun streamKey403IsNotEligibleAndLeavesNoAccount() = runBlocking {
        twitch.streamKeyCode = 403
        val c = connector()
        c.beginLogin()
        val r = assertIs<LoginResult.NotEligible>(c.awaitLogin())
        assertEquals(TwitchConnector.DETAIL_NOT_ELIGIBLE, r.detailKey)
        assertTrue(fx.store.list().isEmpty())
        assertEquals(1, http.count("POST", "/oauth2/revoke"))
    }

    @Test
    fun expiredDeviceCodeIsCancelled() = runBlocking {
        twitch.pendingPolls = Int.MAX_VALUE
        val c = connector()
        c.beginLogin()
        assertEquals(LoginResult.Cancelled, c.awaitLogin())
        assertTrue(clock.sleeps.sum() <= 1_800_000L)
    }

    @Test
    fun resolveEndpointUsesCatalogIngestAndKey() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        val endpoint = assertNotNull(c.resolveEndpoint(id))
        assertEquals("rtmps://ingest.test/app", endpoint.url)
        assertEquals("live_141981764_secretkey", endpoint.streamKey)
        assertEquals("141981764", http.last("GET", "/helix/streams/key")!!.url.queryParameter("broadcaster_id"))
        assertNull(c.resolveEndpoint("twitch-unknown"))
    }

    @Test
    fun unauthorizedRefreshesOnceAndStoresRotatedRefreshToken() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        // 平台那邊把 token 作廢了（使用者改密碼之類）
        twitch.validTokens.clear()
        val endpoint = assertNotNull(c.resolveEndpoint(id))
        assertEquals("live_141981764_secretkey", endpoint.streamKey)
        assertEquals(1, twitch.issued.get())
        // 新的 refresh token 存回去了：再作廢一次還 refresh 得了（舊的 rt_0 已經不能用）
        twitch.validTokens.clear()
        assertNotNull(c.resolveEndpoint(id))
        assertEquals(2, twitch.issued.get())
        val secrets = assertNotNull(fx.store.secrets(id))
        assertEquals("rt_2", secrets.refreshToken)
        assertEquals("at_2", secrets.accessToken)
    }

    @Test
    fun concurrentUnauthorizedCallsRefreshOnlyOnce() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        twitch.validTokens.clear()
        val results = (1..5).map { async(Dispatchers.IO) { c.resolveEndpoint(id) } }.awaitAll()
        assertTrue(results.all { it?.streamKey == "live_141981764_secretkey" })
        // refresh token 一次性：五個一起 401，只能 refresh 一次，不然後面的會把帳號登出
        assertEquals(1, twitch.issued.get())
    }

    @Test
    fun invalidRefreshTokenLogsOut() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        twitch.validTokens.clear()
        twitch.refreshValid = false
        assertNull(c.resolveEndpoint(id))
        assertTrue(fx.store.list().isEmpty())
        assertNull(c.credentials(id))
    }

    @Test
    fun expiringTokenRefreshesProactivelyAndValidatesHourly() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        // 一小時後：先 validate 一次
        clock.now += TwitchConnector.VALIDATE_EVERY_MS
        assertNotNull(c.credentials(id))
        assertEquals(1, http.count("GET", "/oauth2/validate"))
        assertEquals(0, twitch.issued.get())
        // 快到期：不等 401，直接 refresh
        clock.now += 14_400_000L
        val creds = assertNotNull(c.credentials(id))
        assertEquals("at_1", creds.accessToken)
        assertEquals("cid", creds.clientId)
        assertEquals("141981764", creds.channelId)
        assertEquals("twitchdev", creds.channelLogin)
        assertFalse(creds.toString().contains("at_1"))
    }

    @Test
    fun networkErrorDuringRefreshKeepsAccount() = runBlocking<Unit> {
        var down = false
        val flaky = FakeHttp { r -> if (down) FakeReply(null) else twitch.handle(r) }
        val c = TwitchConnector(
            { clientId },
            TwitchApi(AuthHttp(flaky), "https://id.test/".toHttpUrl(), "https://api.test/helix/".toHttpUrl()),
            fx.store, { "rtmps://ingest.test/app" }, clock.clock, clock.sleep, fx.newScope(), Dispatchers.IO,
        )
        val id = c.loginOk()
        down = true
        clock.now += 20_000_000L
        assertNull(c.resolveEndpoint(id))
        assertEquals(1, fx.store.list().size)
        down = false
        assertNotNull(c.resolveEndpoint(id))
    }

    @Test
    fun broadcastInfoUpdateSearchAndViewers() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        val info = assertNotNull(c.broadcastInfo(id))
        assertEquals("old title", info.title)
        assertEquals("33214", info.category?.id)
        assertEquals("Fortnite", info.category?.name)

        assertTrue(c.updateBroadcast(id, "  New title  ", null))
        assertEquals("""{"title":"New title"}""", http.last("PATCH", "/helix/channels")!!.body)
        assertTrue(c.updateBroadcast(id, null, "509658"))
        assertEquals("""{"game_id":"509658"}""", http.last("PATCH", "/helix/channels")!!.body)
        // 都不改：不打 API
        val patches = http.count("PATCH", "/helix/channels")
        assertTrue(c.updateBroadcast(id, "   ", null))
        assertEquals(patches, http.count("PATCH", "/helix/channels"))

        val cats = c.searchCategories(id, "fort")
        assertEquals("Fortnite", cats.single().name)
        assertEquals("fort", http.last("GET", "/helix/search/categories")!!.url.queryParameter("query"))
        assertTrue(c.searchCategories(id, "  ").isEmpty())

        assertEquals(42, c.viewerCount(id))
        twitch.viewerCount = 50
        // 15 秒內走快取
        assertEquals(42, c.viewerCount(id))
        assertEquals(1, http.count("GET", "/helix/streams"))
        clock.now += TwitchConnector.VIEWER_TTL_MS
        assertEquals(50, c.viewerCount(id))
        twitch.viewerCount = null
        clock.now += TwitchConnector.VIEWER_TTL_MS
        assertNull(c.viewerCount(id))
    }

    @Test
    fun logoutRevokesAndForgets() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        c.logout(id)
        assertEquals(1, http.count("POST", "/oauth2/revoke"))
        assertEquals("at_0", http.last("POST", "/oauth2/revoke")!!.form()["token"])
        assertTrue(fx.store.list().isEmpty())
        assertNull(c.resolveEndpoint(id))
        // 重新登入同一個頻道拿回同一個代號（目的地不用重建）
        twitch.pendingPolls = 0
        assertEquals(id, c.loginOk())
    }

    @Test
    fun undecryptableTokensMeanLoggedOut() = runBlocking {
        val c = connector()
        val id = c.loginOk()
        // 還原備份後 Keystore 是另一把金鑰
        fx.keys.key = SwappableKeyProvider.newKey()
        assertNull(c.resolveEndpoint(id))
        assertNull(c.credentials(id))
        assertTrue(fx.store.list().isEmpty())
    }

    @Test
    fun keystoreUnavailableFailsLoginCleanly() = runBlocking {
        val c = connector()
        fx.keys.available = false
        c.beginLogin()
        assertEquals(LoginResult.Failed("keystore"), c.awaitLogin())
        assertTrue(fx.store.list().isEmpty())
    }
}
