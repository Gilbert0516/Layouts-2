package com.dylan.remotepad.paywall

import com.common.corekit.billing.RestoreResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 還原結果對應的付費牆提示（19 D3）。
 *
 * 連不上 Google Play 以前會落到「找不到購買紀錄」，已付款的人以為錢不見了；
 * pending 訂單也不能說找不到，要講「付清後自動解鎖」。
 */
class RestoreMessageTest {

    @Test
    fun `restored shows success`() {
        assertEquals(PaywallMessage.RESTORE_SUCCESS, restoreMessageFor(RestoreResult.Status.RESTORED))
    }

    @Test
    fun `none shows not found`() {
        assertEquals(PaywallMessage.RESTORE_NONE, restoreMessageFor(RestoreResult.Status.NONE))
    }

    @Test
    fun `pending does not say not found`() {
        assertEquals(PaywallMessage.RESTORE_PENDING, restoreMessageFor(RestoreResult.Status.PENDING))
    }

    @Test
    fun `error does not say not found`() {
        assertEquals(PaywallMessage.RESTORE_ERROR, restoreMessageFor(RestoreResult.Status.ERROR))
    }
}
