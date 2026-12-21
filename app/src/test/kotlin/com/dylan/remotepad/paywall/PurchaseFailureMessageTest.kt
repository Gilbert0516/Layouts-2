package com.dylan.remotepad.paywall

import org.junit.Assert.assertEquals
import org.junit.Test

/** 購買失敗提示（docs/38 A4）：BILLING_UNAVAILABLE（3）要講「此地區或裝置無法購買」，不是通用失敗。 */
class PurchaseFailureMessageTest {

    @Test
    fun `user canceled wins over code`() {
        assertEquals(PaywallMessage.PURCHASE_CANCELED, purchaseFailureMessage(userCanceled = true, responseCode = 1))
    }

    @Test
    fun `billing unavailable gets region message`() {
        assertEquals(PaywallMessage.BILLING_UNAVAILABLE, purchaseFailureMessage(userCanceled = false, responseCode = 3))
    }

    @Test
    fun `other failures stay generic`() {
        for (code in listOf(-1, 2, 4, 5, 6, 12)) {
            assertEquals(PaywallMessage.PURCHASE_FAILED, purchaseFailureMessage(userCanceled = false, responseCode = code))
        }
    }
}
