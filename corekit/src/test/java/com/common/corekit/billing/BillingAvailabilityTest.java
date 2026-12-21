package com.common.corekit.billing;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/**
 * 能不能購買的判定（docs/38 A4）與一次性商品購買選項的挑選（A3）。
 *
 * 重點：網路抖動之類的暫時性錯誤不能把付費牆鎖成「買不了」；只有 Play 明確說不支援，
 * 或連上且查詢成功但商品一個都查不到（俄羅斯 product_unfetched=2 的情況）才算。
 */
public class BillingAvailabilityTest {

    private static final int OK = 0;
    private static final int FEATURE_NOT_SUPPORTED = -2;
    private static final int SERVICE_DISCONNECTED = -1;
    private static final int SERVICE_UNAVAILABLE = 2;
    private static final int BILLING_UNAVAILABLE = 3;
    private static final int NETWORK_ERROR = 12;

    @Test
    public void setupUnsupportedIsUnavailable() {
        assertEquals(BillingAvailability.UNAVAILABLE,
                BillingAvailability.afterSetup(BILLING_UNAVAILABLE, BillingAvailability.UNKNOWN));
        assertEquals(BillingAvailability.UNAVAILABLE,
                BillingAvailability.afterSetup(FEATURE_NOT_SUPPORTED, BillingAvailability.AVAILABLE));
    }

    @Test
    public void setupOkWaitsForProductQuery() {
        assertEquals(BillingAvailability.UNKNOWN,
                BillingAvailability.afterSetup(OK, BillingAvailability.UNKNOWN));
        assertEquals(BillingAvailability.AVAILABLE,
                BillingAvailability.afterSetup(OK, BillingAvailability.AVAILABLE));
    }

    @Test
    public void transientSetupErrorsKeepCurrent() {
        for (int code : new int[]{SERVICE_DISCONNECTED, SERVICE_UNAVAILABLE, NETWORK_ERROR}) {
            assertEquals(BillingAvailability.UNKNOWN,
                    BillingAvailability.afterSetup(code, BillingAvailability.UNKNOWN));
            assertEquals(BillingAvailability.AVAILABLE,
                    BillingAvailability.afterSetup(code, BillingAvailability.AVAILABLE));
        }
    }

    @Test
    public void queryOkWithProductsIsAvailable() {
        assertEquals(BillingAvailability.AVAILABLE,
                BillingAvailability.afterProductQuery(OK, 2, BillingAvailability.UNKNOWN));
        // 只查到一個也算買得到：另一個可能只是還沒在該地區上架
        assertEquals(BillingAvailability.AVAILABLE,
                BillingAvailability.afterProductQuery(OK, 1, BillingAvailability.UNAVAILABLE));
    }

    @Test
    public void queryOkWithNoProductsIsUnavailable() {
        assertEquals(BillingAvailability.UNAVAILABLE,
                BillingAvailability.afterProductQuery(OK, 0, BillingAvailability.UNKNOWN));
        assertEquals(BillingAvailability.UNAVAILABLE,
                BillingAvailability.afterProductQuery(OK, 0, BillingAvailability.AVAILABLE));
    }

    @Test
    public void queryTransientErrorKeepsCurrent() {
        assertEquals(BillingAvailability.UNKNOWN,
                BillingAvailability.afterProductQuery(NETWORK_ERROR, 0, BillingAvailability.UNKNOWN));
        assertEquals(BillingAvailability.AVAILABLE,
                BillingAvailability.afterProductQuery(SERVICE_UNAVAILABLE, 0, BillingAvailability.AVAILABLE));
    }

    @Test
    public void queryUnsupportedIsUnavailable() {
        assertEquals(BillingAvailability.UNAVAILABLE,
                BillingAvailability.afterProductQuery(BILLING_UNAVAILABLE, 0, BillingAvailability.AVAILABLE));
    }

    @Test
    public void pickOfferEmptyIsNone() {
        assertEquals(-1, BillingAvailability.pickOfferIndex(null));
        assertEquals(-1, BillingAvailability.pickOfferIndex(Collections.emptyList()));
    }

    @Test
    public void pickOfferSingleOption() {
        // 現況：pro_live／pro_live_launch 各一個購買選項、沒有優惠
        assertEquals(0, BillingAvailability.pickOfferIndex(Collections.singletonList(null)));
        assertEquals(0, BillingAvailability.pickOfferIndex(Collections.singletonList("some-offer")));
    }

    @Test
    public void pickOfferPrefersBaseOptionWithoutOfferId() {
        assertEquals(1, BillingAvailability.pickOfferIndex(Arrays.asList("winter-sale", null, "other")));
    }

    @Test
    public void pickOfferFallsBackToFirstWhenAllHaveOfferId() {
        assertEquals(0, BillingAvailability.pickOfferIndex(Arrays.asList("a", "b")));
    }
}
