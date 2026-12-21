package com.dylan.remotepad.feature.live.login

import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.BroadcastInfo
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class OneClickLoginTest {

    private class FakeConnector(
        override val platformId: String = "twitch",
        override val available: Boolean = true,
        var challenge: LoginChallenge? = LoginChallenge.DeviceCode("ABCD-1234", "https://www.twitch.tv/activate", "https://www.twitch.tv/activate?device-code=ABCD1234", 600),
    ) : PlatformConnector {
        val result = CompletableDeferred<LoginResult>()
        override val accounts: StateFlow<List<PlatformAccount>> = MutableStateFlow(emptyList())
        override suspend fun beginLogin(): LoginChallenge? = challenge
        override suspend fun awaitLogin(): LoginResult = result.await()
        override fun onRedirect(uri: String): Boolean = false
        override suspend fun logout(accountId: String) = Unit
        override suspend fun resolveEndpoint(accountId: String): StreamEndpoint? = null
        override suspend fun broadcastInfo(accountId: String): BroadcastInfo? = null
        override suspend fun updateBroadcast(accountId: String, title: String?, categoryId: String?): Boolean = true
        override suspend fun searchCategories(accountId: String, query: String): List<BroadcastCategory> = emptyList()
        override suspend fun viewerCount(accountId: String): Int? = null
        override suspend fun credentials(accountId: String): PlatformCredentials? = null
    }

    private class FakeConnectors(private val list: List<PlatformConnector>) : PlatformConnectors {
        override val all: List<PlatformConnector> get() = list
        override fun forPlatform(platformId: String): PlatformConnector? = list.firstOrNull { it.platformId == platformId }
        override fun forAccount(accountId: String): PlatformConnector? = null
        override fun dispatchRedirect(uri: String): Boolean = false
    }

    private suspend fun settle() = repeat(10) { yield() }

    private fun CoroutineScope.login(connector: FakeConnector) =
        OneClickLogin(this, FakeConnectors(listOf(connector)), clock = { 1_000L })

    @Test
    fun successRunsCallbackThenGoesIdle() = runBlocking {
        val connector = FakeConnector()
        val login = login(connector)
        var got: PlatformAccount? = null
        login.start("twitch") { got = it }
        settle()
        val code = login.state.value
        assertTrue(code is LoginUi.DeviceCode)
        // 帶碼的網址有了就自動開，使用者不用再按一次
        assertEquals(1_000L + 600_000L, code.expiresAtElapsedMs)
        assertTrue(login.busy)
        connector.result.complete(LoginResult.Success(PlatformAccount("acc", "twitch", "Streamer")))
        settle()
        assertEquals("acc", got?.id)
        assertEquals(LoginUi.Idle(), login.state.value)
    }

    @Test
    fun notEligibleKeepsTheDetailKey() = runBlocking {
        val connector = FakeConnector()
        val login = login(connector)
        login.start("twitch") {}
        settle()
        connector.result.complete(LoginResult.NotEligible("live_auth_twitch_not_eligible"))
        settle()
        assertEquals(LoginUi.NotEligible("live_auth_twitch_not_eligible"), login.state.value)
    }

    @Test
    fun cancelledAndFailedComeBackWithANote() = runBlocking {
        val a = FakeConnector()
        val loginA = login(a)
        loginA.start("twitch") {}
        settle()
        a.result.complete(LoginResult.Cancelled)
        settle()
        assertEquals(LoginUi.Idle(LoginProblem.CANCELLED), loginA.state.value)

        val b = FakeConnector()
        val loginB = login(b)
        loginB.start("twitch") {}
        settle()
        b.result.complete(LoginResult.Failed("network"))
        settle()
        assertEquals(LoginUi.Idle(LoginProblem.FAILED), loginB.state.value)
    }

    @Test
    fun unavailableOrNoChallengeNeverWaits() = runBlocking {
        val off = FakeConnector(available = false)
        val loginOff = login(off)
        loginOff.start("twitch") {}
        settle()
        assertEquals(LoginUi.Idle(LoginProblem.UNAVAILABLE), loginOff.state.value)

        val noChallenge = FakeConnector(challenge = null)
        val loginNone = login(noChallenge)
        loginNone.start("twitch") {}
        settle()
        assertEquals(LoginUi.Idle(LoginProblem.FAILED), loginNone.state.value)
    }

    @Test
    fun userCancelGoesBackWithoutANote() = runBlocking {
        val connector = FakeConnector()
        val login = login(connector)
        login.start("twitch") {}
        settle()
        login.cancel()
        settle()
        assertEquals(LoginUi.Idle(), login.state.value)
    }

    @Test
    fun browserChallengeWaitsForTheRedirect() = runBlocking {
        val connector = FakeConnector(platformId = "youtube", challenge = LoginChallenge.Browser("app.liveauth://consent"))
        val login = login(connector)
        login.start("youtube") {}
        settle()
        assertEquals(LoginUi.Browser, login.state.value)
        login.cancel()
    }

    @Test
    fun notEligibleTableCoversEveryConnectorKey() {
        listOf(
            "live_auth_twitch_not_eligible",
            "live_auth_youtube_not_enabled",
            "live_auth_youtube_blocked",
            "live_auth_youtube_no_channel",
        ).forEach { key -> assertNotNull(NotEligibleText.res(key), key) }
        assertNull(NotEligibleText.res("something_new"))
        assertNull(NotEligibleText.res(null))
    }
}
