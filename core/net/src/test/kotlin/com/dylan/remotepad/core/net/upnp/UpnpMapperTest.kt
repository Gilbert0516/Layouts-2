package com.dylan.remotepad.core.net.upnp

import com.dylan.remotepad.core.session.UpnpGatewayApi
import com.dylan.remotepad.core.session.UpnpProtocol
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [UpnpMapper] 對路由器回應的處理（07 §4.1、10 §2 P1-3）。
 *
 * 這一整組測試的存在理由：這些分支全都由「路由器回了哪個錯誤碼」決定，而 725
 * （只吃永久租期）、714（本來就沒有這條）、718（埠被佔用）都要換一台特定型號的路由器
 * 才重現得出來，真機驗不了。假閘道走 [UpnpGatewayApi]（10 §3 P2-2 為此抽的介面）。
 */
class UpnpMapperTest {

    @Test
    fun `a router that only accepts permanent leases is retried with lease zero`() = runBlocking {
        val gateway = FakeGateway(
            addCode = { call -> if (call.leaseSeconds != 0) UpnpMapper.ONLY_PERMANENT_LEASES else 0 },
        )

        val report = mapper(gateway).mapAll(isPs5 = true, internalAddress = HOST)

        assertTrue(report.allMapped)
        assertTrue(report.usedPermanentLease)
        assertTrue(report.entries.all { it.permanentLease })
        assertFalse(report.rolledBack)
        // 每一條都是「先照租期問一次、被拒才降級」，不是一開始就用永久租期
        assertEquals(UpnpPorts.PS5.size * 2, gateway.adds.size)
        assertEquals(
            listOf(UpnpMapper.DEFAULT_LEASE_SECONDS, 0),
            gateway.adds.take(2).map { it.leaseSeconds },
        )
    }

    @Test
    fun `the requested lease reaches the gateway`() = runBlocking {
        val gateway = FakeGateway()

        val report = mapper(gateway).mapAll(isPs5 = false, internalAddress = HOST, leaseSeconds = 600)

        assertTrue(report.allMapped)
        assertFalse(report.usedPermanentLease)
        assertEquals(600, report.leaseSeconds)
        assertTrue(gateway.adds.all { it.leaseSeconds == 600 })
        assertTrue(gateway.adds.all { it.internalClient == HOST })
        // 描述要讓使用者在路由器後台認得出是誰加的
        assertTrue(gateway.adds.all { it.description.startsWith(UpnpMapper.DESCRIPTION_PREFIX) })
    }

    @Test
    fun `a failure on the fourth port rolls the first three back`() = runBlocking {
        val ports = UpnpPorts.PS5
        val failing = ports[3]
        val gateway = FakeGateway(
            addCode = { call -> if (call.port == failing.port && call.protocol == failing.protocol) 718 else 0 },
        )

        val report = mapper(gateway).mapAll(isPs5 = true, internalAddress = HOST)

        assertFalse(report.allMapped)
        assertTrue(report.rolledBack)
        // 前三條加成功了、第四條被拒、第五條連試都沒試
        assertEquals(listOf(true, true, true, false, false), report.entries.map { it.ok })
        assertEquals(718, report.entries[3].resultCode)
        assertEquals(UpnpMapper.SKIPPED, report.entries[4].resultCode)
        assertEquals(4, gateway.adds.size)
        // 半套映射比沒有映射更難除錯：成功的三條要原路撤回
        assertEquals(
            ports.take(3).map { it.protocol to it.port }.reversed(),
            gateway.deletes.map { it.protocol to it.port },
        )
    }

    @Test
    fun `nothing is rolled back when the very first port fails`() = runBlocking {
        val gateway = FakeGateway(addCode = { 718 })

        val report = mapper(gateway).mapAll(isPs5 = true, internalAddress = HOST)

        assertFalse(report.allMapped)
        // 沒有任何一條成功，就沒有東西要撤；rolledBack 不該對著空集合亮
        assertFalse(report.rolledBack)
        assertTrue(gateway.deletes.isEmpty())
        assertEquals(1, gateway.adds.size)
    }

    @Test
    fun `deleting a mapping that was never there counts as removed`() = runBlocking {
        val gateway = FakeGateway(deleteCode = { UpnpMapper.NO_SUCH_ENTRY })

        val report = mapper(gateway).unmapAll(isPs5 = true)

        assertTrue(report.allMapped)
        assertEquals(0, report.failedCount)
        assertTrue(report.entries.all { it.alreadyAbsent })
        // 714 的原始碼要留著，報告與客服信裡才看得出路由器實際講了什麼
        assertTrue(report.entries.all { it.resultCode == UpnpMapper.NO_SUCH_ENTRY })
    }

    @Test
    fun `a real delete failure is still a failure`() = runBlocking {
        val gateway = FakeGateway(deleteCode = { 501 })

        val report = mapper(gateway).unmapAll(isPs5 = true)

        assertFalse(report.allMapped)
        assertEquals(UpnpPorts.PS5.size, report.failedCount)
        assertTrue(report.entries.none { it.alreadyAbsent })
    }

    @Test
    fun `an unusable igd status never sends a single soap call`() = runBlocking {
        // 3 = 是 IGD 但自己回報沒連上網；4 = 根本不是 IGD（印表機、NAS）
        listOf(-1, 0, 2, 3, 4).forEach { status ->
            val gateway = FakeGateway(igdStatus = status)
            val report = mapper(gateway).mapAll(isPs5 = true, internalAddress = HOST)

            assertFalse(report.gatewayFound, "igdStatus=$status")
            assertFalse(report.allMapped, "igdStatus=$status")
            assertTrue(report.entries.all { it.resultCode == UpnpMapper.NO_GATEWAY }, "igdStatus=$status")
            assertTrue(gateway.adds.isEmpty(), "igdStatus=$status")
        }
    }

    @Test
    fun `a blank internal address is our own failure not the router's`() = runBlocking {
        val gateway = FakeGateway()

        val report = mapper(gateway).mapAll(isPs5 = true, internalAddress = "  ")

        assertTrue(report.gatewayFound)
        assertFalse(report.allMapped)
        assertTrue(report.entries.all { it.resultCode == UpnpMapper.MISSING_ADDRESS })
        assertTrue(gateway.adds.isEmpty())
    }

    @Test
    fun `probe carries the raw igd status and the double nat signal`() = runBlocking {
        val probe = mapper(FakeGateway(igdStatus = 2)).probe()

        assertFalse(probe.available)
        assertEquals(2, probe.igdStatus)
        assertTrue(probe.behindAnotherNat)

        val healthy = mapper(FakeGateway(igdStatus = 1)).probe()
        assertTrue(healthy.available)
        assertFalse(healthy.behindAnotherNat)
    }

    @Test
    fun `a gateway that cannot even be allocated reports no gateway`() = runBlocking {
        val report = UpnpMapper { null }.mapAll(isPs5 = true, internalAddress = HOST)

        assertFalse(report.gatewayFound)
        assertEquals(UpnpPorts.PS5.size, report.failedCount)
    }

    @Test
    fun `the gateway is closed after every round`() = runBlocking {
        // 每次呼叫都重新探索，所以每次也都要關；漏關會把 miniupnpc 的 UPNPUrls 留在原地
        val gateway = FakeGateway()
        mapper(gateway).mapAll(isPs5 = true, internalAddress = HOST)
        assertEquals(1, gateway.closes)
    }

    private fun mapper(gateway: FakeGateway) = UpnpMapper { gateway }

    private data class AddCall(
        val protocol: UpnpProtocol,
        val port: Int,
        val internalClient: String,
        val description: String,
        val leaseSeconds: Int,
    )

    private data class DeleteCall(val protocol: UpnpProtocol, val port: Int)

    /**
     * 假閘道：把路由器的回應寫成函式，測試才講得出「第四條回 718」這種情境。
     */
    private class FakeGateway(
        override val igdStatus: Int = 1,
        private val addCode: (AddCall) -> Int = { 0 },
        private val deleteCode: (DeleteCall) -> Int = { 0 },
    ) : UpnpGatewayApi {

        val adds: MutableList<AddCall> = mutableListOf()
        val deletes: MutableList<DeleteCall> = mutableListOf()
        var closes: Int = 0
            private set

        override val isAvailable: Boolean get() = igdStatus == 1
        override val isBehindAnotherNat: Boolean get() = igdStatus == 2
        override val lanAddress: String get() = "192.168.1.1"
        override val wanAddress: String get() = "203.0.113.7"

        override suspend fun addMapping(
            protocol: UpnpProtocol,
            externalPort: Int,
            internalPort: Int,
            internalClient: String,
            description: String,
            leaseSeconds: Int,
        ): Int {
            val call = AddCall(protocol, externalPort, internalClient, description, leaseSeconds)
            adds += call
            return addCode(call)
        }

        override suspend fun deleteMapping(protocol: UpnpProtocol, externalPort: Int): Int {
            val call = DeleteCall(protocol, externalPort)
            deletes += call
            return deleteCode(call)
        }

        override fun close() {
            closes++
        }
    }

    private companion object {
        const val HOST = "192.168.1.20"
    }
}
