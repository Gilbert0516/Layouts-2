package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.data.secure.SecretStore
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.BroadcastInfo
import com.dylan.remotepad.core.live.platform.KeystoreDestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `KeystoreDestinationStore.endpoint()` 對一鍵平台目的地改向連接器要位址（docs/28 §6.2）。 */
class OneClickDestinationTest {

    private val fx = StoreFixture()

    private class FakeConnector(override val platformId: String) : PlatformConnector {
        var endpoint: StreamEndpoint? = StreamEndpoint("rtmps://new.ingest/app", "fresh_key")
        val asked = mutableListOf<String>()
        val accountsFlow = MutableStateFlow<List<PlatformAccount>>(emptyList())
        override val available = true
        override val accounts: StateFlow<List<PlatformAccount>> = accountsFlow
        override suspend fun beginLogin(): LoginChallenge? = null
        override suspend fun awaitLogin(): LoginResult = LoginResult.Cancelled
        override fun onRedirect(uri: String) = false
        override suspend fun logout(accountId: String) = Unit
        override suspend fun resolveEndpoint(accountId: String): StreamEndpoint? = endpoint.also { asked += accountId }
        override suspend fun broadcastInfo(accountId: String): BroadcastInfo? = null
        override suspend fun updateBroadcast(accountId: String, title: String?, categoryId: String?) = false
        override suspend fun searchCategories(accountId: String, query: String): List<BroadcastCategory> = emptyList()
        override suspend fun viewerCount(accountId: String): Int? = null
        override suspend fun credentials(accountId: String): PlatformCredentials? = null
    }

    private val twitch = FakeConnector("twitch")
    private val connectors = DefaultPlatformConnectors(listOf(twitch, FakeConnector("youtube")))

    private val destStore = run {
        val ds = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            scope = fx.newScope(),
            produceFile = { java.io.File(fx.dir, "live_destinations.preferences_pb") },
        )
        KeystoreDestinationStore(ds, SecretStore(fx.keys), fx.newScope(), Dispatchers.IO, { connectors }) { 1_000L }
    }

    @After
    fun tearDown() = fx.close()

    private fun oneClick() = LiveDestination(
        id = "d1",
        platformId = "twitch",
        label = "TwitchDev",
        url = "rtmps://old.ingest/app",
        accountId = "twitch-abc",
    )

    @Test
    fun oneClickAsksConnectorAndWritesBackUrl() = runBlocking {
        destStore.save(oneClick(), null)
        // 帳號清單還沒載入（app 剛啟動）也找得到：退回用目的地的平台代號
        val endpoint = assertNotNull(destStore.endpoint("d1"))
        assertEquals("fresh_key", endpoint.streamKey)
        assertEquals("rtmps://new.ingest/app", endpoint.url)
        assertEquals(listOf("twitch-abc"), twitch.asked)
        val saved = withTimeout(5_000) { destStore.destinations.first { list -> list.any { it.url == "rtmps://new.ingest/app" } } }
        assertEquals("rtmps://new.ingest/app", saved.single().url)
    }

    @Test
    fun connectorFailureDoesNotFallBackToStoredKey() = runBlocking {
        // 就算目的地底下有一把舊金鑰，一鍵平台也不拿它推（可能是上一場的 broadcast）
        destStore.save(oneClick(), "stale_key")
        twitch.endpoint = null
        assertNull(destStore.endpoint("d1"))
    }

    @Test
    fun pasteKeyDestinationsAreUntouched() = runBlocking {
        destStore.save(LiveDestination(id = "d2", platformId = "restream", label = "Restream", url = "rtmp://live.restream.io/live"), "re_key_1")
        assertEquals("re_key_1", destStore.endpoint("d2")?.streamKey)
        assertTrue(twitch.asked.isEmpty())
    }

    @Test
    fun forAccountUsesLoadedAccounts() {
        assertNull(connectors.forAccount("twitch-abc"))
        twitch.accountsFlow.value = listOf(PlatformAccount("twitch-abc", "twitch", "TwitchDev"))
        assertEquals("twitch", connectors.forAccount("twitch-abc")?.platformId)
        assertEquals("youtube", connectors.forPlatform("youtube")?.platformId)
        assertNull(connectors.forPlatform("kick"))
    }
}
