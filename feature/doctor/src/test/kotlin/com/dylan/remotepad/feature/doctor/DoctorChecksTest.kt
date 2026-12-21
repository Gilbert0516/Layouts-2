package com.dylan.remotepad.feature.doctor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * 連線醫生的項目清單（19 C8）。
 *
 * 項目數寫在 FAQ（`doctor_what` 那一題）與商店文案裡，順序也是報告的編號；
 * 少一項或多一項都要有人同步改文案，所以用單測鎖住。
 */
class DoctorChecksTest {

    @Test
    fun `console wired or wireless is no longer checked`() {
        // 探索回應沒有這個欄位，永遠只能顯示「沒有回報」
        assertFalse("console_link" in DoctorChecks.Order)
    }

    @Test
    fun `doctor runs eighteen checks in a fixed order`() {
        assertEquals(18, DoctorChecks.Order.size)
        assertEquals(DoctorChecks.Order.size, DoctorChecks.Order.toSet().size)
        // 裝置能力（17 D4）排第一：本地即判、不等任何 I/O，一按下去就有一列結果
        assertEquals(DoctorChecks.DEVICE_CAPABILITY, DoctorChecks.Order[0])
        assertEquals(DoctorChecks.REMOTE_PLAY, DoctorChecks.Order[4])
        assertEquals(DoctorChecks.RTT, DoctorChecks.Order[5])
    }

    /** 畫面在主機網路第一項前面插分區標題，三項必須排在最後而且連在一起。 */
    @Test
    fun `console network checks come last and together`() {
        assertEquals(DoctorChecks.HostNetwork, DoctorChecks.Order.takeLast(DoctorChecks.HostNetwork.size))
        assertEquals(DoctorChecks.PSN_REACH, DoctorChecks.Order[DoctorChecks.Order.indexOf(DoctorChecks.PUBLIC_IPV4) + 1])
    }

    @Test
    fun `placeholders cover every check in order`() {
        assertEquals(DoctorChecks.Order, DoctorChecks.pending().map { it.id })
    }
}
