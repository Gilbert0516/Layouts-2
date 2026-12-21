package com.dylan.remotepad.core.net.stun

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [NatProbe] 的編排。
 *
 * 用 `runBlocking` 而不是 `runTest`：這幾條測試沒有任何延遲或虛擬時間要控制，
 * 而 core-net 目前沒有 kotlinx-coroutines-test 依賴，不值得為此多拉一個測試框架。
 *
 * 用假的 [StunSocket] 驗幾件真機上很難重現、但錯了就整段判定失準的事：
 * - 對稱 NAT 的判定必須**同一個本地 socket** 問多台伺服器（換 socket 就變成在量埠分配）；
 * - 埠分配的取樣必須**每次換一個新的本地 socket**（同一個 socket 問多次是同一條映射，量不到增量）；
 * - 第一台伺服器掛掉時，取樣要輪到還活著的那幾台（10 §2 P1-5）；
 * - 交易 id 不符的遲到封包不能把那一台記成沒回應（10 §2 P1-5）。
 */
class NatProbeTest {

    private val cloudflare = NatProbe.DEFAULT_SERVERS[0]
    private val google = NatProbe.DEFAULT_SERVERS[1]
    private val nextcloud = NatProbe.DEFAULT_SERVERS[2]

    @Test
    fun `healthy network is not symmetric and allocates sequential ports`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(
                // 第一個 socket：問三台，NAT 給同一個外部埠 → 不是對稱 NAT
                mapOf(
                    cloudflare.host to address(51820),
                    google.host to address(51820),
                    nextcloud.host to address(51820),
                ),
                // 之後每個 socket 各問一次，埠固定遞增 → 可預測
                mapOf(cloudflare.host to address(40000)),
                mapOf(google.host to address(40001)),
                mapOf(nextcloud.host to address(40002)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertEquals("203.0.113.7", profile.publicIpv4)
        assertFalse(profile.cgnat)
        assertEquals(false, profile.symmetric)
        assertEquals(PortAllocation.SEQUENTIAL, profile.allocation)
        assertEquals(3, profile.respondedServers)
        assertTrue(profile.measured)
        assertFalse(profile.needsPortGuessing)
        assertFalse(profile.likelyUnreachable)

        // 1 個 socket 給三台伺服器 + 每個取樣各 1 個
        assertEquals(1 + NatProbe.ALLOCATION_SAMPLES, factory.opened)
        assertEquals(factory.opened, factory.closed)
    }

    @Test
    fun `changing external port per server marks the nat symmetric`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(
                mapOf(
                    cloudflare.host to address(51820),
                    google.host to address(51821),
                    nextcloud.host to address(51822),
                ),
                mapOf(cloudflare.host to address(40000)),
                mapOf(google.host to address(40001)),
                mapOf(nextcloud.host to address(40002)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertEquals(true, profile.symmetric)
        assertTrue(profile.likelyUnreachable)
    }

    @Test
    fun `router wan mismatch is cgnat`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(
                mapOf(cloudflare.host to address(51820, ip = "203.0.113.7")),
                mapOf(cloudflare.host to address(40000)),
                mapOf(cloudflare.host to address(40001)),
                mapOf(cloudflare.host to address(40002)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS)
            .inspect(routerWanIpv4 = "198.51.100.4")

        assertTrue(profile.cgnat)
        assertTrue(profile.likelyUnreachable)
    }

    @Test
    fun `router behind another nat is cgnat even without a wan address`() = runBlocking {
        // igd_status == 2 時路由器不會回報 wanaddr，所以訊號② 沒有輸入，只能靠訊號③
        val factory = FakeSocketFactory(
            listOf(mapOf(cloudflare.host to address(51820))),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS)
            .inspect(routerWanIpv4 = null, routerBehindAnotherNat = true)

        assertTrue(profile.cgnat)
    }

    @Test
    fun `vpn suppresses the address mismatch signal`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(mapOf(cloudflare.host to address(51820, ip = "203.0.113.7"))),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS)
            .inspect(routerWanIpv4 = "198.51.100.4", vpnActive = true)

        assertFalse(profile.cgnat)
    }

    @Test
    fun `shared address space answer is cgnat without any upnp input`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(
                mapOf(cloudflare.host to address(51820, ip = "100.64.3.9")),
                mapOf(cloudflare.host to address(40000)),
                mapOf(cloudflare.host to address(40001)),
                mapOf(cloudflare.host to address(40002)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertTrue(profile.cgnat)
        assertEquals("100.64.3.9", profile.publicIpv4)
    }

    @Test
    fun `random allocation turns port guessing on`() = runBlocking {
        val factory = FakeSocketFactory(
            listOf(
                mapOf(cloudflare.host to address(51820)),
                mapOf(cloudflare.host to address(40000)),
                mapOf(cloudflare.host to address(41234)),
                mapOf(cloudflare.host to address(43001)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertEquals(PortAllocation.RANDOM, profile.allocation)
        assertTrue(profile.needsPortGuessing)
    }

    @Test
    fun `a dead first server still yields a port allocation verdict`() = runBlocking {
        // 第一台整輪不回應；取樣要輪到另外兩台，而不是對著死掉的那台打三次
        val factory = FakeSocketFactory(
            listOf(
                mapOf(google.host to address(51820), nextcloud.host to address(51820)),
                mapOf(google.host to address(40000)),
                mapOf(nextcloud.host to address(40001)),
                mapOf(google.host to address(40002)),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertEquals(2, profile.respondedServers)
        assertEquals(PortAllocation.SEQUENTIAL, profile.allocation)
        assertFalse(profile.needsPortGuessing)
        // 取樣的三個 socket 一次都沒去問那台死掉的伺服器
        assertFalse(factory.sentAfterFirstSocket.contains(cloudflare.host))
    }

    @Test
    fun `a stray packet with a foreign transaction id does not hide the answer`() = runBlocking {
        // 前一台遲到的回應會在問下一台時才抵達；收到就放棄等待的話，這一台會被記成沒回應
        val factory = FakeSocketFactory(
            listOf(
                mapOf(
                    cloudflare.host to address(51820),
                    google.host to address(51820),
                    nextcloud.host to address(51820),
                ),
                mapOf(cloudflare.host to address(40000)),
                mapOf(google.host to address(40001)),
                mapOf(nextcloud.host to address(40002)),
            ),
            strayBefore = mapOf(google.host to 2),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertEquals(3, profile.respondedServers)
        assertEquals(false, profile.symmetric)
    }

    @Test
    fun `no answers at all is reported as unmeasured`() = runBlocking {
        val factory = FakeSocketFactory(listOf(emptyMap(), emptyMap(), emptyMap(), emptyMap()))

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).inspect()

        assertFalse(profile.measured)
        assertFalse(profile.hasIpv4)
        assertEquals(0, profile.respondedServers)
        assertEquals(PortAllocation.UNKNOWN, profile.allocation)
        assertFalse(profile.needsPortGuessing)
        // 一台都沒回時不再花三次逾時取樣
        assertEquals(1, factory.opened)
    }

    @Test
    fun `an empty server list never opens a socket`() = runBlocking {
        val factory = FakeSocketFactory(emptyList())
        val profile = NatProbe(StunClient(factory), emptyList()).inspect()
        assertFalse(profile.measured)
        assertEquals(0, factory.opened)
    }

    @Test
    fun `quick inspect samples allocation in parallel with the symmetry probe`() = runBlocking {
        // 兩段併行 → socket 的開啟順序不保證，所以這個 fake 對每個 socket 給同一份答案
        val factory = FakeSocketFactory(
            emptyList(),
            fallback = mapOf(
                cloudflare.host to address(51820),
                google.host to address(51820),
                nextcloud.host to address(51820),
            ),
        )

        val profile = NatProbe(StunClient(factory), NatProbe.DEFAULT_SERVERS).quickInspect()

        assertEquals("203.0.113.7", profile.publicIpv4)
        assertEquals(false, profile.symmetric)
        // 三次取樣拿到同一個外部埠（delta 0）＝錐形 NAT，不必開埠猜測
        assertEquals(PortAllocation.SEQUENTIAL, profile.allocation)
        assertFalse(profile.needsPortGuessing)
        assertEquals(1 + NatProbe.ALLOCATION_SAMPLES, factory.opened)
        assertEquals(factory.opened, factory.closed)
    }

    private fun address(port: Int, ip: String = "203.0.113.7") =
        StunMappedAddress(host = ip, port = port, family = StunProtocol.FAMILY_IPV4)

    /**
     * 假 socket：第 n 次 [StunSocketFactory.open] 拿第 n 份答案表，表裡沒有的伺服器就當沒回應。
     *
     * @param fallback [perSocket] 沒有涵蓋到的 socket 用這一份；[NatProbe.quickInspect] 併行
     *   開 socket，開啟順序不可預期，所以那類測試改用這個與順序無關的路徑
     * @param strayBefore 在真正的回應之前，先塞幾個交易 id 對不上的封包（模擬前一台的遲到回應）
     */
    private class FakeSocketFactory(
        private val perSocket: List<Map<String, StunMappedAddress>>,
        private val fallback: Map<String, StunMappedAddress> = emptyMap(),
        private val strayBefore: Map<String, Int> = emptyMap(),
    ) : StunSocketFactory {

        private val lock = Any()

        var opened: Int = 0
            private set
        var closed: Int = 0
            private set

        /** 第一個 socket（對稱判定那一輪）之後，取樣到底問了哪幾台。 */
        val sentAfterFirstSocket: MutableList<String> = mutableListOf()

        override fun open(): StunSocket = synchronized(lock) {
            val index = opened
            val answers = perSocket.getOrElse(index) { fallback }
            opened++
            FakeSocket(index, answers)
        }

        private inner class FakeSocket(
            private val index: Int,
            private val answers: Map<String, StunMappedAddress>,
        ) : StunSocket {

            private val inbox = ArrayDeque<ByteArray>()

            override suspend fun send(server: StunServer, request: ByteArray): Boolean {
                synchronized(lock) {
                    if (index > 0) sentAfterFirstSocket += server.host
                }
                val mapped = answers[server.host] ?: return true
                repeat(strayBefore[server.host] ?: 0) {
                    inbox += encode(STRAY_TRANSACTION_ID, mapped)
                }
                inbox += encode(request.copyOfRange(8, 20), mapped)
                return true
            }

            override suspend fun receive(timeoutMs: Int): ByteArray? = inbox.removeFirstOrNull()

            override fun close() {
                synchronized(lock) { closed++ }
            }
        }
    }

    private companion object {
        /** 一個絕對不會跟 SecureRandom 產生的 id 相同的常數 id。 */
        val STRAY_TRANSACTION_ID = ByteArray(StunProtocol.TRANSACTION_ID_SIZE) { 0x7F }

        /** 組一個只帶 XOR-MAPPED-ADDRESS 的 binding response。 */
        fun encode(transactionId: ByteArray, mapped: StunMappedAddress): ByteArray {
            val value = ByteArray(8)
            value[0] = 0
            value[1] = StunProtocol.FAMILY_IPV4.toByte()
            val port = mapped.port xor (StunProtocol.MAGIC_COOKIE ushr 16)
            value[2] = ((port ushr 8) and 0xFF).toByte()
            value[3] = (port and 0xFF).toByte()
            val octets = mapped.host.split('.').map { it.toInt() }
            for (index in 0..3) {
                val mask = (StunProtocol.MAGIC_COOKIE ushr (24 - index * 8)) and 0xFF
                value[4 + index] = (octets[index] xor mask).toByte()
            }

            val out = ByteArray(20 + 4 + 8)
            out[0] = 0x01
            out[1] = 0x01
            out[3] = 12
            out[4] = 0x21
            out[5] = 0x12
            out[6] = 0xA4.toByte()
            out[7] = 0x42
            transactionId.copyInto(out, 8)
            out[21] = 0x20 // XOR-MAPPED-ADDRESS
            out[23] = 8
            value.copyInto(out, 24)
            return out
        }
    }
}
