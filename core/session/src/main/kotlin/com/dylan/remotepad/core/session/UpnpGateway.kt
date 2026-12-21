package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.CreateResult
import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** UPnP 映射用的協定（miniupnpc 收字串）。 */
enum class UpnpProtocol(val nativeValue: String) {
    TCP("TCP"),
    UDP("UDP"),
}

/**
 * 閘道能做的事（07 §4.1）。
 *
 * 抽成介面純粹是為了可測（10 §3 P2-2）：[UpnpGateway] 是 final、建構子私有、身上掛著一個
 * JNI handle，單測不可能 fake 它，於是 `UpnpMapper` 的租期降級、714 視為成功、部分失敗回滾
 * 這幾條規則在 R2 之前一條測試都沒有。介面只列 `UpnpMapper` 真的會用到的成員，不是
 * [UpnpGateway] 的完整鏡像——例如 `externalIp()` 沒有進來，它只有診斷用途。
 */
interface UpnpGatewayApi : Closeable {

    /** UPNP_GetValidIGD 的原始狀態碼；語意見 [UpnpGateway.igdStatus]。 */
    val igdStatus: Int

    /** 路由器現在有沒有真的可用的閘道服務。 */
    val isAvailable: Boolean

    /** 路由器自己的 WAN 位址是保留位址（igdStatus == 2），也就是它上面還有一層 NAT。 */
    val isBehindAnotherNat: Boolean

    /** 路由器在區網這一側的位址；拿不到回 null。 */
    val lanAddress: String?

    /** 路由器自己回報的 WAN 位址；拿不到回 null。 */
    val wanAddress: String?

    /** 加一條映射，回傳原始錯誤碼，0 是成功。 */
    suspend fun addMapping(
        protocol: UpnpProtocol,
        externalPort: Int,
        internalPort: Int,
        internalClient: String,
        description: String,
        leaseSeconds: Int,
    ): Int

    /** 撤銷一條映射，回傳原始錯誤碼，0 是成功。 */
    suspend fun deleteMapping(protocol: UpnpProtocol, externalPort: Int): Int
}

/**
 * 路由器閘道（IGD）的封裝（07 §4.1）。
 *
 * 只管「這個閘道能不能用、怎麼加減映射」；要映射哪些埠、租期多長，屬於產品政策，
 * 放在 core-net 的 `UpnpMapper`。
 *
 * 生命週期很單純：探索一次拿到 handle，用完 [close]。**沒有 detach 那套約定**——
 * 這個 handle 不會交給別人，跟 [HolepunchSession] 不一樣。
 *
 * 執行緒（10 §3 P2-2）：[handle] 是 `@Volatile`，而且每次要用它都先在 [lock] 內讀成區域變數
 * 再出鎖呼叫原生。32 位元 ABI 上 `long` 的讀寫不保證是一次完成的，另一條執行緒正在 [close]
 * 時非同步讀到「半個指標」就會拿一個亂數去解參照；原生呼叫本身不進鎖，是因為 SOAP 要走一次
 * HTTP 往返，持鎖等網路會把 [close] 擋住。
 */
class UpnpGateway private constructor(initialHandle: Long) : UpnpGatewayApi {

    /** 原生 handle；[close] 之後是 0。 */
    @Volatile
    private var handle: Long = initialHandle

    /** 守 [handle] 的讀寫；只在鎖內做指標的取與清，不在鎖內等網路。 */
    private val lock = Any()

    /**
     * UPNP_GetValidIGD 的狀態：-1 配置記憶體失敗、0 找不到、1 已連線的 IGD、
     * 2 已連線但 WAN 是保留位址、3 是 IGD 但回報未連線、4 是 UPnP 裝置但不是 IGD。
     */
    override val igdStatus: Int
        get() = handleOrNull()?.let { ChiakiNative.upnpIgdStatus(it) } ?: 0

    /** 路由器在區網這一側的位址；拿不到回 null。 */
    override val lanAddress: String?
        get() = handleOrNull()?.let { ChiakiNative.upnpLanAddress(it) }

    /**
     * 路由器自己回報的 WAN 位址。
     *
     * 注意這個值在 `igdStatus == 2` 時是空的（`miniupnpc.c` 只有 state 1 會去填），
     * 所以 07 §6.2 的 CGNAT 訊號②「STUN IP ≠ 路由器 WAN IP」在最該命中的雙層 NAT 環境
     * 反而拿不到輸入——那種情況改看 [isBehindAnotherNat]（10 §2 P1-2）。
     */
    override val wanAddress: String?
        get() = handleOrNull()?.let { ChiakiNative.upnpWanAddress(it) }

    /**
     * 路由器現在有沒有可用的閘道服務。
     *
     * **只認 1**（10 §2 P1-1）。舊寫法是 `!= 0`，於是 -1（連 urls 都沒填）、3（是 IGD 但自己
     * 都說沒連上網）、4（根本不是 IGD，可能是印表機或 NAS）全被當成「UPnP 可用」，
     * 醫生因此會對一台印表機說「你的路由器支援 UPnP」，接著每一條映射都失敗。
     */
    override val isAvailable: Boolean get() = igdStatus == IGD_CONNECTED

    /**
     * 路由器自己的 WAN 位址是保留位址（`igd_status == 2`）。
     *
     * 這就是雙層 NAT／CGNAT 的直接證據，比「STUN IP ≠ WAN IP」可靠得多（10 §2 P1-2 訊號③）。
     */
    override val isBehindAnotherNat: Boolean get() = igdStatus == IGD_RESERVED_WAN

    /** 實際查詢對外 IP；失敗或路由器也沒拿到時回 null。 */
    suspend fun externalIp(): String? = withContext(Dispatchers.IO) {
        val ptr = handleOrNull() ?: return@withContext null
        ChiakiNative.upnpExternalIp(ptr)
    }

    /**
     * 加一條映射。
     *
     * @return UPNP_AddPortMapping 的原始錯誤碼，0 是成功。718 代表埠已經被別的映射佔用，
     *   725 代表這台路由器只接受永久映射（我們的租期要求被拒）。
     */
    override suspend fun addMapping(
        protocol: UpnpProtocol,
        externalPort: Int,
        internalPort: Int,
        internalClient: String,
        description: String,
        leaseSeconds: Int,
    ): Int = withContext(Dispatchers.IO) {
        val ptr = handleOrNull() ?: return@withContext NO_GATEWAY
        ChiakiNative.upnpAddMapping(
            ptr = ptr,
            protocol = protocol.nativeValue,
            externalPort = externalPort,
            internalPort = internalPort,
            internalClient = internalClient,
            description = description,
            leaseSeconds = leaseSeconds,
        )
    }

    /** 撤銷一條映射；回傳原始錯誤碼，0 是成功，714 代表本來就沒有這條。 */
    override suspend fun deleteMapping(protocol: UpnpProtocol, externalPort: Int): Int =
        withContext(Dispatchers.IO) {
            val ptr = handleOrNull() ?: return@withContext NO_GATEWAY
            ChiakiNative.upnpDeleteMapping(ptr, protocol.nativeValue, externalPort)
        }

    override fun close() {
        val ptr = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (ptr != 0L) ChiakiNative.upnpFree(ptr)
    }

    private fun handleOrNull(): Long? = synchronized(lock) { handle.takeIf { it != 0L } }

    companion object {
        /** 沒有閘道時 addMapping／deleteMapping 的回傳值；與 miniupnpc 的錯誤碼不重疊（那些是正數）。 */
        const val NO_GATEWAY: Int = -1

        /** UPNP_GetValidIGD：找到一台已連線的 IGD，只有這個值代表真的能用。 */
        const val IGD_CONNECTED: Int = 1

        /** UPNP_GetValidIGD：IGD 已連線，但它自己的 WAN 位址是保留位址（雙層 NAT）。 */
        const val IGD_RESERVED_WAN: Int = 2

        /**
         * 探索一次。**找不到閘道也會回一個 handle**（[isAvailable] 為 false），
         * 讓呼叫端用同一條路徑處理「沒有 UPnP」這種常見狀態。
         *
         * @return 探索成功（不管有沒有找到閘道）；配置失敗回 null
         */
        suspend fun discover(): UpnpGateway? = withContext(Dispatchers.IO) {
            val result = CreateResult()
            ChiakiNative.upnpDiscover(result)
            if (result.ptr == 0L) null else UpnpGateway(result.ptr)
        }
    }
}
