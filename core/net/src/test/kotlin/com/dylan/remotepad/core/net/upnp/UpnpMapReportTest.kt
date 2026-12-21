package com.dylan.remotepad.core.net.upnp

import com.dylan.remotepad.core.session.UpnpProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 映射報告的衍生結論（07 §4.1）。
 *
 * UI 只看三個欄位：有沒有找到閘道、全部成功沒、失敗幾條。這三個判斷錯了，畫面就會出現
 * 「已轉發」但其實只成功一半，而使用者是照著那句話去路由器後台確認的。
 */
class UpnpMapReportTest {

    private val udp9302 = PortMapping(UpnpProtocol.UDP, 9302, UpnpPortRole.WAKE, "Wake")
    private val tcp9295 = PortMapping(UpnpProtocol.TCP, 9295, UpnpPortRole.CONTROL, "Control")

    private fun report(
        gatewayFound: Boolean = true,
        entries: List<UpnpEntry> = listOf(UpnpEntry(udp9302, 0), UpnpEntry(tcp9295, 0)),
    ) = UpnpMapReport(
        gatewayFound = gatewayFound,
        wanAddress = "203.0.113.7",
        lanAddress = "192.168.1.1",
        leaseSeconds = UpnpMapper.DEFAULT_LEASE_SECONDS,
        entries = entries,
    )

    @Test
    fun `all ports accepted counts as mapped`() {
        val report = report()
        assertTrue(report.allMapped)
        assertEquals(0, report.failedCount)
    }

    @Test
    fun `one refused port means not fully mapped`() {
        // 718 = ConflictInMappingEntry，是最常見的失敗
        val report = report(entries = listOf(UpnpEntry(udp9302, 0), UpnpEntry(tcp9295, 718)))
        assertFalse(report.allMapped)
        assertEquals(1, report.failedCount)
    }

    @Test
    fun `no gateway is never reported as mapped`() {
        // 沒有閘道時每一條都失敗，但就算有人不小心傳了全成功的 entries，
        // gatewayFound = false 也必須讓 allMapped 是 false
        assertFalse(report(gatewayFound = false).allMapped)
        assertFalse(report(gatewayFound = false, entries = emptyList()).allMapped)
    }

    @Test
    fun `an empty report is not a success`() {
        // entries 空的代表「什麼都沒做」，不能讓 UI 說「已轉發」
        assertFalse(report(entries = emptyList()).allMapped)
    }

    @Test
    fun `missing address is its own failure code`() {
        val entry = UpnpEntry(udp9302, UpnpMapper.MISSING_ADDRESS)
        assertFalse(entry.ok)
        // 與「路由器拒絕」分開：這一條是我們沒東西可映射，不是路由器說不
        assertTrue(UpnpMapper.MISSING_ADDRESS != UpnpMapper.NO_GATEWAY)
    }
}
