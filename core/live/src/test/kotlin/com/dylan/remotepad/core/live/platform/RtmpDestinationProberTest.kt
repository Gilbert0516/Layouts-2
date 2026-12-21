package com.dylan.remotepad.core.live.platform

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.rtmp.FakeRtmpServer
import com.dylan.remotepad.core.live.output.rtmp.RtmpSocketTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 開播前連線探測（docs/33 §4.5）：分支判斷、只有 Twitch 會送 publish、逾時、金鑰不進 log。
 * 連線那幾條接 [FakeRtmpServer]（正式的 chunk 編解碼），走真的 loopback socket。
 */
class RtmpDestinationProberTest {

    private val key = "live_123456_SecretKey"
    private val logs = CopyOnWriteArrayList<String>()
    private val servers = ArrayList<FakeRtmpServer>()

    private class Store(
        list: List<LiveDestination>,
        private val keys: Map<String, String>,
    ) : DestinationStore {
        var endpointCalls = 0
        override val destinations = MutableStateFlow(list)
        override suspend fun save(destination: LiveDestination, streamKey: String?): LiveDestination = destination
        override suspend fun delete(id: String) = Unit
        override suspend fun hasKey(id: String): Boolean = keys[id] != null
        override suspend fun endpoint(id: String): StreamEndpoint? {
            endpointCalls++
            val d = destinations.value.firstOrNull { it.id == id } ?: return null
            if (d.url.isBlank()) return null
            return keys[id]?.let { StreamEndpoint(d.url, it) }
        }
    }

    private fun server(b: FakeRtmpServer.Behavior = FakeRtmpServer.Behavior()) = FakeRtmpServer(b).also { servers += it }

    private fun destination(id: String = "d", platformId: String = "kick", url: String, accountId: String? = null) =
        LiveDestination(id = id, platformId = platformId, label = id, url = url, accountId = accountId)

    private fun prober(store: DestinationStore, timeoutMs: Long = 3_000) = RtmpDestinationProber(
        destinations = store,
        transport = RtmpSocketTransport(connectTimeoutMs = 3_000),
        log = { logs += it },
        timeoutMs = timeoutMs,
    )

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
        val leaked = logs.filter { it.contains(key) }
        assertTrue(leaked.isEmpty(), "金鑰跑進 log：$leaked")
    }

    // ---- 不連線就有答案的分支 ----

    @Test
    fun missingDestinationIsBadUrl() = runBlocking {
        val p = prober(Store(emptyList(), emptyMap())).probe("nope")
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.BAD_URL), p)
    }

    @Test
    fun oneClickDestinationIsSkippedWithoutResolvingEndpoint() = runBlocking {
        val store = Store(listOf(destination(platformId = "youtube", url = "rtmps://a.rtmps.youtube.com/live2", accountId = "acc")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.SKIPPED), prober(store).probe("d"))
        // 向連接器要位址會在 YouTube 建一場直播：探測不可以碰 endpoint()
        assertEquals(0, store.endpointCalls)
    }

    @Test
    fun noKeyIsMissingKey() = runBlocking {
        val store = Store(listOf(destination(url = "rtmp://127.0.0.1:1/app")), emptyMap())
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.MISSING_KEY), prober(store).probe("d"))
        // 貼了空白的金鑰等於沒貼，退回已存的（也沒有）
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.MISSING_KEY), prober(store).probe("d", "   "))
    }

    @Test
    fun badServerAddressIsBadUrl() = runBlocking {
        val store = Store(listOf(destination(url = "https://example.com/live")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.BAD_URL), prober(store).probe("d"))
        val blank = Store(listOf(destination(url = "")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.BAD_URL), prober(blank).probe("d"))
    }

    // ---- 真的連線 ----

    @Test
    fun nonTwitchStopsAfterConnect() = runBlocking {
        val srv = server()
        val store = Store(listOf(destination(platformId = "kick", url = "rtmp://127.0.0.1:${srv.port}/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.REACHABLE), prober(store).probe("d"))
        srv.join()
        // publish 會讓多數平台真的開播：連 releaseStream／FCPublish 都不能送
        assertEquals(listOf("connect"), srv.commands.map { it.name })
    }

    @Test
    fun pastedKeyIsUsedInsteadOfStoredOne() = runBlocking {
        val srv = server()
        val store = Store(listOf(destination(platformId = "twitch", url = "rtmp://127.0.0.1:${srv.port}/app")), emptyMap())
        assertEquals(DestinationProbe(ProbeOutcome.KEY_ACCEPTED), prober(store).probe("d", " $key "))
        assertEquals(0, store.endpointCalls)
        srv.join()
        val publish = srv.commands.first { it.name == "publish" }
        assertEquals(key + RtmpDestinationProber.BANDWIDTH_TEST_SUFFIX, publish.values[3])
    }

    @Test
    fun twitchPublishesBandwidthTestAndClosesCleanly() = runBlocking {
        val srv = server()
        val store = Store(listOf(destination(platformId = "twitch", url = "rtmp://127.0.0.1:${srv.port}/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.KEY_ACCEPTED), prober(store).probe("d"))
        srv.join()
        val names = srv.commands.map { it.name }
        assertEquals(listOf("connect", "releaseStream", "FCPublish", "createStream", "publish", "FCUnpublish", "deleteStream"), names)
        val testName = key + RtmpDestinationProber.BANDWIDTH_TEST_SUFFIX
        // 每一個帶金鑰的指令都要帶測試參數，不能有一個用到裸金鑰
        for (cmd in srv.commands.filter { it.name in setOf("releaseStream", "FCPublish", "publish", "FCUnpublish") }) {
            assertEquals(testName, cmd.values[3], cmd.name)
        }
    }

    @Test
    fun twitchKeyThatAlreadyHasQueryIsOnlyConnected() = runBlocking {
        val srv = server()
        val store = Store(listOf(destination(platformId = "twitch", url = "rtmp://127.0.0.1:${srv.port}/app")), mapOf("d" to "$key?foo=1"))
        assertEquals(DestinationProbe(ProbeOutcome.REACHABLE), prober(store).probe("d"))
        srv.join()
        assertFalse(srv.commands.any { it.name == "publish" })
    }

    @Test
    fun twitchRejectedKey() = runBlocking {
        // Twitch 金鑰錯：publish 之後直接斷線
        val srv = server(FakeRtmpServer.Behavior(publishStatus = null))
        val store = Store(listOf(destination(platformId = "twitch", url = "rtmp://127.0.0.1:${srv.port}/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.REJECTED), prober(store).probe("d"))

        val badName = server(FakeRtmpServer.Behavior(publishStatus = "NetStream.Publish.BadName", publishLevel = "error"))
        val store2 = Store(listOf(destination(platformId = "twitch", url = "rtmp://127.0.0.1:${badName.port}/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.REJECTED), prober(store2).probe("d"))
    }

    @Test
    fun connectRejectedIsHandshake() = runBlocking {
        val srv = server(FakeRtmpServer.Behavior(connectError = true))
        val store = Store(listOf(destination(url = "rtmp://127.0.0.1:${srv.port}/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.HANDSHAKE), prober(store).probe("d"))
    }

    @Test
    fun silentServerTimesOut() = runBlocking {
        // 接受 TCP（backlog）但永遠不回握手
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
            val store = Store(listOf(destination(url = "rtmp://127.0.0.1:${silent.localPort}/app")), mapOf("d" to key))
            val started = System.nanoTime()
            val p = prober(store, timeoutMs = 800).probe("d")
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.CONNECT_TIMEOUT), p)
            assertTrue(elapsedMs < 3_000, "逾時要守住總時限：$elapsedMs ms")
        }
    }

    @Test
    fun nothingListeningIsConnectTimeout() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val store = Store(listOf(destination(url = "rtmp://127.0.0.1:$port/app")), mapOf("d" to key))
        assertEquals(DestinationProbe(ProbeOutcome.FAILED, PublishError.CONNECT_TIMEOUT), prober(store).probe("d"))
    }
}
