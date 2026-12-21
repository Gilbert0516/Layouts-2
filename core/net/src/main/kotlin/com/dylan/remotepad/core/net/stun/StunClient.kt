package com.dylan.remotepad.core.net.stun

import android.net.Network
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一台 STUN 伺服器。 */
data class StunServer(val host: String, val port: Int = DEFAULT_PORT) {
    companion object {
        const val DEFAULT_PORT: Int = 3478
    }
}

/**
 * 一次探測用的本地 socket。
 *
 * 只有兩個動作、而且是分開的（10 §2 P1-5）：[send] 與 [receive] 沒有合併成一次 exchange，
 * 是因為「收到交易 id 不符的封包要繼續收」與「第一次逾時後重傳一次」這兩條規則屬於協定政策，
 * 應該放在 [StunClient] 裡才測得到；socket 這一層只負責把位元組送出去、把位元組收回來。
 *
 * 抽成介面是為了讓 [NatProbe] 可以在 JVM 單測裡餵假回應：對稱 NAT 與埠分配行為的判定
 * 全靠「同一個本地 socket 問多台伺服器」與「多個本地 socket 各問一次」這兩件事，
 * 而那正是最需要測、又最不可能在 CI 上真的連外網的部分。
 */
interface StunSocket : Closeable {

    /**
     * 送一個請求出去。
     *
     * @return 送出去了沒。false 代表這台位址解不出來或網路不可達，呼叫端不必再等逾時——
     *   這跟「送出去了但沒人回」是兩件事，後者才需要等滿。
     */
    suspend fun send(server: StunServer, request: ByteArray): Boolean

    /**
     * 等下一個封包，最多 [timeoutMs] 毫秒。
     *
     * **收到什麼就回什麼**：過濾交易 id 是 [StunClient] 的事。逾時或網路錯誤回 null。
     */
    suspend fun receive(timeoutMs: Int): ByteArray?
}

/** 開一個新的本地 socket（新的本地埠）。 */
fun interface StunSocketFactory {
    /** 開不起來時丟 [IOException]，由 [StunClient] 轉成「這次探測失敗」。 */
    fun open(): StunSocket
}

/**
 * hostname → IPv4 的短期快取（10 §2 P1-5）。
 *
 * 兩個理由：
 * - 一輪探測會為了量埠分配連開三個 socket 問同一台伺服器，每個 socket 各解一次 DNS 是
 *   白白多兩次往返，慢的 DNS 甚至會讓「1 秒逾時」變成解析就吃掉 1 秒；
 * - 三次取樣之間如果解到不同的 IP（公開 STUN 多半是 anycast 或多 A 記錄），量到的就不是
 *   同一台伺服器眼中的埠，埠分配的增量會失去意義。
 *
 * 有 TTL 是因為手機會換網路：Wi-Fi 切到行動數據之後舊的解析結果可能整段不通。
 */
class StunDnsCache(private val ttlMs: Long = DEFAULT_TTL_MS) {

    private class Entry(val address: Inet4Address?, val atMs: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /**
     * 解析成 IPv4。
     *
     * **只取 A 記錄**：偏好 IPv6 的雙棧網路上 `InetAddress.getByName` 常常先回 AAAA，
     * 於是我們對著 IPv6 位址送 STUN、拿回 IPv6 的 mapped address，整輪被判成「這個網路
     * 沒有公網 IPv4」，醫生就對一個好好的 Wi-Fi 亮紅燈（10 §2 P1-5）。
     *
     * 解不出來也會被快取（記成 null），免得每個 socket 都重吃一次 DNS 逾時。
     */
    fun resolve(host: String): Inet4Address? {
        val now = System.nanoTime() / NANOS_PER_MS
        entries[host]?.takeIf { now - it.atMs < ttlMs }?.let { return it.address }
        val resolved = try {
            InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().firstOrNull()
        } catch (e: UnknownHostException) {
            null
        } catch (e: SecurityException) {
            null
        }
        entries[host] = Entry(resolved, now)
        return resolved
    }

    companion object {
        /** 一輪醫生或一次連線前探測都遠短於這個值；久到足以跨越一次網路切換就沒意義了。 */
        const val DEFAULT_TTL_MS: Long = 60_000

        private const val NANOS_PER_MS = 1_000_000L
    }
}

/**
 * 預設實作：一個綁在隨機本地埠的 UDP socket。
 *
 * @param timeoutMs 這個 socket 願意等的上限。[StunClient] 每次 [StunSocket.receive] 會傳自己
 *   算出來的剩餘時間，實際等的是兩者取小——呼叫端可以等更短，但不能超過建構時講好的上限。
 * @param network VPN 開著時要綁上的實體網路（見 core-net 的 `RemoteRouteResolver`）；null 不綁。
 *   STUN 量的必須是打洞與串流真正走的那條路：UDP 會繞過 VPN 時，NAT 判定也要繞過，
 *   否則量到的是 VPN 出口的 NAT，埠猜測與 CGNAT 結論全都對不上。
 */
class UdpStunSocketFactory(
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val dns: StunDnsCache = StunDnsCache(),
    private val network: Network? = null,
) : StunSocketFactory {
    override fun open(): StunSocket = UdpStunSocket(timeoutMs, dns, network)

    companion object {
        /** 單次往返的等待上限。STUN 是輕量請求，超過這個值就是這台伺服器不可用。 */
        const val DEFAULT_TIMEOUT_MS: Int = 1_500
    }
}

private class UdpStunSocket(
    private val timeoutMs: Int,
    private val dns: StunDnsCache,
    network: Network?,
) : StunSocket {

    private val socket = DatagramSocket().also { socket ->
        // 綁不上（VPN 沒開 allowBypass，系統回 EPERM）就照舊走預設路由：
        // 量到 VPN 出口總比整輪探測失敗好，而正式連線的 UDP 在同樣情況下也會留在隧道裡
        if (network != null) runCatching { network.bindSocket(socket) }
    }

    override suspend fun send(server: StunServer, request: ByteArray): Boolean =
        withContext(Dispatchers.IO) {
            val address = dns.resolve(server.host) ?: return@withContext false
            try {
                socket.send(DatagramPacket(request, request.size, address, server.port))
                true
            } catch (e: IOException) {
                false
            }
        }

    override suspend fun receive(timeoutMs: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (timeoutMs <= 0) return@withContext null
        try {
            socket.soTimeout = minOf(timeoutMs, this@UdpStunSocket.timeoutMs)
            val buffer = ByteArray(MAX_RESPONSE_BYTES)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            buffer.copyOf(packet.length)
        } catch (e: SocketTimeoutException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 1_500
    }
}

/**
 * 問一組 STUN 伺服器，拿回「它們各自看到我們的哪個位址」。
 *
 * 三件事是這個類別的重點：
 * - [probeAll] 期間**只用一個本地 socket**，所以外部埠的差異只可能來自 NAT 行為，
 *   這是 07 §6.2 判定對稱 NAT 的前提。
 * - 每次呼叫 [probeAll] 都是新的本地 socket，所以連續呼叫可以量到埠分配的增量。
 * - 收到交易 id 不符的封包會**繼續收**，不當成「這台沒回應」：同一個 socket 依序問三台時，
 *   第一台遲到的回應會在問第二台的時候才到，舊寫法會把它當成第二台的答案並判定失敗，
 *   於是第二台被記成沒回應、對稱 NAT 的樣本也少一個（10 §2 P1-5）。
 *
 * @param timeoutMs **單次嘗試**等回應的上限；逾時會重傳一次，所以單台伺服器最壞會花
 *   兩倍這個時間。預設與 [UdpStunSocketFactory.DEFAULT_TIMEOUT_MS] 一致；socket 自己的
 *   上限更短時以較短的為準。
 */
class StunClient(
    private val socketFactory: StunSocketFactory = UdpStunSocketFactory(),
    private val timeoutMs: Int = UdpStunSocketFactory.DEFAULT_TIMEOUT_MS,
    private val transactionId: () -> ByteArray = StunProtocol::newTransactionId,
) {

    /**
     * 依序問每一台伺服器，回傳對應的結果（問不到就是 null）。
     *
     * 回傳的清單與 [servers] 等長且同序，呼叫端可以據此知道**是哪幾台**回了——
     * 埠分配取樣要拿這個來輪詢活著的伺服器（10 §2 P1-5）。
     */
    suspend fun probeAll(servers: List<StunServer>): List<StunMappedAddress?> {
        if (servers.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val socket = try {
                socketFactory.open()
            } catch (e: IOException) {
                return@withContext List(servers.size) { null }
            }
            socket.use {
                servers.map { server -> probeOnce(it, server) }
            }
        }
    }

    /** 用一個新的本地 socket 問一台伺服器。 */
    suspend fun probeOne(server: StunServer): StunMappedAddress? = probeAll(listOf(server)).firstOrNull()

    /**
     * 問一台：送出去、等回應、逾時就重傳一次。
     *
     * 重傳只做一次是 UDP 診斷的常識取捨：STUN 請求 20 bytes，丟包重送幾乎不花成本，
     * 但重傳兩次以上會讓「三台伺服器都不通」的網路把醫生卡住十幾秒。
     */
    private suspend fun probeOnce(socket: StunSocket, server: StunServer): StunMappedAddress? {
        val id = transactionId()
        val request = StunProtocol.bindingRequest(id)
        repeat(1 + RETRANSMITS) {
            if (!socket.send(server, request)) return null
            val deadline = nowMs() + timeoutMs
            while (true) {
                val remaining = deadline - nowMs()
                if (remaining <= 0) break
                val response = socket.receive(remaining.toInt()) ?: break
                val parsed = StunProtocol.parse(response) ?: continue
                // 別台遲到的回應：丟掉繼續等，剩下的時間還是這一台的
                if (!parsed.transactionId.contentEquals(id)) continue
                return parsed.mapped
            }
        }
        return null
    }

    private fun nowMs(): Long = System.nanoTime() / NANOS_PER_MS

    companion object {
        /** 逾時後重傳幾次。1 次＝最壞兩倍逾時。 */
        const val RETRANSMITS: Int = 1

        private const val NANOS_PER_MS = 1_000_000L
    }
}
