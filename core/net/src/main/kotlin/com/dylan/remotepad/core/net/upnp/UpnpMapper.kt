package com.dylan.remotepad.core.net.upnp

import com.dylan.remotepad.core.session.UpnpGateway
import com.dylan.remotepad.core.session.UpnpGatewayApi
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 單一埠的映射結果。
 *
 * @param resultCode UPnP 的原始錯誤碼，0 是成功；另有我們自己的負數碼（[UpnpMapper.NO_GATEWAY]、
 *   [UpnpMapper.MISSING_ADDRESS]、[UpnpMapper.SKIPPED]）代表「這條根本沒送出去」
 * @param permanentLease 這條是以永久租期（lease = 0）成交的：路由器回 725
 *   （OnlyPermanentLeasesSupported）之後降級重試的結果（10 §2 P1-3）
 * @param alreadyAbsent 撤銷時路由器回 714（NoSuchEntryInArray）——本來就沒有這條映射，
 *   結果與「刪掉了」一樣，所以 [ok] 為 true
 */
data class UpnpEntry(
    val mapping: PortMapping,
    val resultCode: Int,
    val permanentLease: Boolean = false,
    val alreadyAbsent: Boolean = false,
) {
    /** 這條埠最後到底通不通。 */
    val ok: Boolean get() = resultCode == 0 || alreadyAbsent
}

/**
 * 一次映射或撤銷的完整結果。
 *
 * @param rolledBack 這一輪有條目失敗，已成功的那幾條被逐一撤回了（10 §2 P1-3）
 */
data class UpnpMapReport(
    val gatewayFound: Boolean,
    val wanAddress: String?,
    val lanAddress: String?,
    val leaseSeconds: Int,
    val entries: List<UpnpEntry>,
    val rolledBack: Boolean = false,
) {
    /** 全部成功。 */
    val allMapped: Boolean get() = gatewayFound && entries.isNotEmpty() && entries.all { it.ok }

    /** 有幾條失敗；UI 用來決定要不要講「有幾條被路由器拒絕」。 */
    val failedCount: Int get() = entries.count { !it.ok }

    /**
     * 這一輪有沒有用到永久租期。
     *
     * UI 要據此多講一句「這台路由器不接受有期限的映射，用完請手動移除」：永久映射不會自己
     * 過期，使用者刪掉 app 之後它還留在路由器上（07 §4.1 的租期決策）。
     */
    val usedPermanentLease: Boolean get() = entries.any { it.permanentLease }
}

/**
 * 探索一次閘道。
 *
 * 抽成介面只為了測試（10 §3 P2-2）：`UpnpMapper` 裡的租期降級、714 視為成功、部分失敗回滾
 * 這幾條規則全都在「路由器回了什麼碼」上分支，而真的路由器不可能在 CI 上重現這些碼。
 */
fun interface UpnpGatewayFactory {
    /** 探索失敗（配置不到記憶體之類）回 null；**「找不到閘道」不是 null**，見 [UpnpGateway.discover]。 */
    suspend fun discover(): UpnpGatewayApi?

    companion object {
        /** 正式實作：每次都真的做一次 SSDP 探索。 */
        val Real: UpnpGatewayFactory = UpnpGatewayFactory { UpnpGateway.discover() }
    }
}

/**
 * UPnP 一鍵映射（07 §4.1）。
 *
 * 四個刻意的設計決定：
 *
 * 1. **用有租期的映射**（預設 24 小時），不用永久映射。永久映射在使用者刪掉 app 之後會永遠
 *    留在路由器上，是安全隱患；而且不同路由器對永久映射的處理差異很大。租期到了映射自動
 *    消失，最壞情況是「下次要用時得再映射一次」，不會留下沒人記得的洞。**例外**是路由器
 *    明說它只吃永久租期（725）時降級重試一次，並在報告上標記，見 [UpnpMapReport.usedPermanentLease]。
 * 2. **每次呼叫都重新探索**。探索要 2 秒左右，但把手柄快取起來會遇到「換了 Wi-Fi 之後
 *    還拿著舊閘道」的情境，而那個失敗很難歸因。這裡選擇慢一點但每次都準。
 * 3. **部分失敗要回滾**（10 §2 P1-3）。五條埠成功三條，串流照樣連不上，可是路由器後台
 *    多了三條沒人認得的映射；使用者看到「部分成功」也不知道該做什麼。全有或全無的結果
 *    至少是可以複述、可以重試的。
 * 4. **撤銷時 714 視為成功**。NoSuchEntryInArray 的意思是「本來就沒有這條」，與「刪掉了」
 *    的結果完全一樣；把它當失敗會讓「移除映射」在第二次按下去時報錯。
 *
 * 這個類別不碰 UI 也不記狀態：要不要續期、要不要顯示「已映射」由呼叫端決定。
 */
@Singleton
class UpnpMapper(private val gatewayFactory: UpnpGatewayFactory) {

    /**
     * 給 Hilt 用的無參數建構子。
     *
     * 不把 [UpnpGatewayFactory] 寫成有預設值的注入參數：Dagger 看不見 Kotlin 的預設值，
     * 那樣會要求 graph 裡真的有一個 `UpnpGatewayFactory` binding，等於逼所有 component
     * 為了一個測試 seam 多掛一個 module。
     */
    @Inject
    constructor() : this(UpnpGatewayFactory.Real)

    /**
     * 把 [isPs5] 對應的埠全部映射到 [internalAddress]。
     *
     * 逐條依序加，任何一條最終失敗就停手並把這一輪已成功的撤回（[UpnpMapReport.rolledBack]）；
     * 沒試到的條目以 [SKIPPED] 回報，讓 UI 仍然列得出完整的埠清單。
     *
     * @param internalAddress 主機在區網的位址；空字串時不做任何事（寧可回一個全失敗的報告，
     *   也不要讓路由器把埠映射到手機自己身上）
     * @param leaseSeconds 租期秒數；路由器回 725 時這一條會降級成永久租期重試一次
     */
    suspend fun mapAll(
        isPs5: Boolean,
        internalAddress: String,
        leaseSeconds: Int = DEFAULT_LEASE_SECONDS,
    ): UpnpMapReport = withGateway(
        onMissing = {
            UpnpMapReport(
                gatewayFound = false,
                wanAddress = null,
                lanAddress = null,
                leaseSeconds = leaseSeconds,
                entries = UpnpPorts.forConsole(isPs5).map { UpnpEntry(it, NO_GATEWAY) },
            )
        },
    ) { gateway ->
        val mappings = UpnpPorts.forConsole(isPs5)
        val fixedFailure = when {
            !gateway.isAvailable -> NO_GATEWAY
            internalAddress.isBlank() -> MISSING_ADDRESS
            else -> null
        }
        if (fixedFailure != null) {
            return@withGateway UpnpMapReport(
                gatewayFound = gateway.isAvailable,
                wanAddress = gateway.wanAddress,
                lanAddress = gateway.lanAddress,
                leaseSeconds = leaseSeconds,
                entries = mappings.map { UpnpEntry(it, fixedFailure) },
            )
        }

        val entries = mutableListOf<UpnpEntry>()
        var failed = false
        for (mapping in mappings) {
            if (failed) {
                entries += UpnpEntry(mapping, SKIPPED)
                continue
            }
            val entry = addOne(gateway, mapping, internalAddress, leaseSeconds)
            entries += entry
            if (!entry.ok) failed = true
        }

        if (failed) {
            // 只撤自己這一輪加成功的；別人（或上一輪）留在路由器上的映射不歸我們管
            entries.filter { it.ok }.asReversed().forEach { entry ->
                gateway.deleteMapping(entry.mapping.protocol, entry.mapping.port)
            }
        }

        UpnpMapReport(
            gatewayFound = gateway.isAvailable,
            wanAddress = gateway.wanAddress,
            lanAddress = gateway.lanAddress,
            leaseSeconds = leaseSeconds,
            entries = entries,
            rolledBack = failed && entries.any { it.ok },
        )
    }

    /**
     * 加一條；路由器回 725 時以永久租期再試一次。
     *
     * 725（OnlyPermanentLeasesSupported）不是「這條埠不行」，是「這台路由器整台都不吃租期」，
     * 對它堅持租期只會讓一鍵映射在那些路由器上永遠失敗（10 §2 P1-3）。重試前要確認原本
     * 要的不是永久租期，否則就是拿同一個請求再打一次。
     */
    private suspend fun addOne(
        gateway: UpnpGatewayApi,
        mapping: PortMapping,
        internalAddress: String,
        leaseSeconds: Int,
    ): UpnpEntry {
        val code = gateway.addMapping(
            protocol = mapping.protocol,
            externalPort = mapping.port,
            internalPort = mapping.port,
            internalClient = internalAddress,
            description = DESCRIPTION_PREFIX + mapping.label,
            leaseSeconds = leaseSeconds,
        )
        if (code != ONLY_PERMANENT_LEASES || leaseSeconds == PERMANENT_LEASE_SECONDS) {
            return UpnpEntry(mapping, code)
        }
        val retry = gateway.addMapping(
            protocol = mapping.protocol,
            externalPort = mapping.port,
            internalPort = mapping.port,
            internalClient = internalAddress,
            description = DESCRIPTION_PREFIX + mapping.label,
            leaseSeconds = PERMANENT_LEASE_SECONDS,
        )
        return UpnpEntry(mapping, retry, permanentLease = retry == 0)
    }

    /** 撤銷 [isPs5] 對應的全部映射。714（本來就沒有）視為成功。 */
    suspend fun unmapAll(isPs5: Boolean): UpnpMapReport = withGateway(
        onMissing = {
            UpnpMapReport(
                gatewayFound = false,
                wanAddress = null,
                lanAddress = null,
                leaseSeconds = 0,
                entries = UpnpPorts.forConsole(isPs5).map { UpnpEntry(it, NO_GATEWAY) },
            )
        },
    ) { gateway ->
        val mappings = UpnpPorts.forConsole(isPs5)
        UpnpMapReport(
            gatewayFound = gateway.isAvailable,
            wanAddress = gateway.wanAddress,
            lanAddress = gateway.lanAddress,
            leaseSeconds = 0,
            entries = mappings.map { mapping ->
                if (!gateway.isAvailable) {
                    UpnpEntry(mapping, NO_GATEWAY)
                } else {
                    val code = gateway.deleteMapping(mapping.protocol, mapping.port)
                    UpnpEntry(
                        mapping = mapping,
                        resultCode = code,
                        alreadyAbsent = code == NO_SUCH_ENTRY,
                    )
                }
            },
        )
    }

    /** 只探測，不動映射：給連線醫生 v2 的「UPnP 可用性」那一列用（批次 5b）。 */
    suspend fun probe(): UpnpProbe = withGateway(
        onMissing = { UpnpProbe(available = false, igdStatus = 0, lanAddress = null, wanAddress = null) },
    ) { gateway ->
        UpnpProbe(
            available = gateway.isAvailable,
            igdStatus = gateway.igdStatus,
            behindAnotherNat = gateway.isBehindAnotherNat,
            lanAddress = gateway.lanAddress,
            wanAddress = gateway.wanAddress,
        )
    }

    /**
     * 探索一次、用完就關。
     *
     * @param onMissing 探索本身失敗（配置不到記憶體之類）時的結果。**「找不到閘道」不走這裡**
     *   ——那種情況 [UpnpGateway.discover] 會回一個 [UpnpGatewayApi.isAvailable] 為 false 的 handle，
     *   讓上層用同一條路徑處理，不必分辨兩種「沒有 UPnP」。
     */
    private suspend fun <T> withGateway(
        onMissing: () -> T,
        block: suspend (UpnpGatewayApi) -> T,
    ): T {
        val gateway = gatewayFactory.discover() ?: return onMissing()
        return try {
            block(gateway)
        } finally {
            gateway.close()
        }
    }

    companion object {
        /** 映射租期。到期自動消失，所以續期是「用之前再做一次」而不是必要的背景工作。 */
        const val DEFAULT_LEASE_SECONDS: Int = 24 * 60 * 60

        /** UPnP 的「永久映射」就是租期 0；只在路由器回 725 時才降級用它。 */
        const val PERMANENT_LEASE_SECONDS: Int = 0

        /** UPnP 錯誤碼 725 OnlyPermanentLeasesSupported：這台路由器只接受永久映射。 */
        const val ONLY_PERMANENT_LEASES: Int = 725

        /** UPnP 錯誤碼 714 NoSuchEntryInArray：要刪的映射本來就不存在。 */
        const val NO_SUCH_ENTRY: Int = 714

        const val NO_GATEWAY: Int = -1

        /** 區網位址是空的；不是路由器拒絕，而是我們沒東西可映射。 */
        const val MISSING_ADDRESS: Int = -2

        /** 前面有條目失敗、這一輪已經回滾，所以這一條連試都沒試。 */
        const val SKIPPED: Int = -3

        /** 寫進路由器後台的描述；使用者要能一眼認出這是誰加的。 */
        const val DESCRIPTION_PREFIX: String = "Relaypad "
    }
}

/**
 * 探測結果（不動映射）。
 *
 * @param available 只有 `igdStatus == 1` 才是 true（10 §2 P1-1）
 * @param igdStatus UPNP_GetValidIGD 的原始狀態碼，原封不動帶到醫生報告
 * @param behindAnotherNat `igdStatus == 2`：路由器自己的 WAN 是保留位址，也就是它上面還有
 *   一層 NAT——這是 CGNAT 最可靠的訊號（10 §2 P1-2 訊號③）
 */
data class UpnpProbe(
    val available: Boolean,
    val igdStatus: Int,
    val lanAddress: String?,
    val wanAddress: String?,
    val behindAnotherNat: Boolean = false,
)
