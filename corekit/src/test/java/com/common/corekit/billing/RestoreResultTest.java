package com.common.corekit.billing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 还原结果与 pending 标记的判定（19 D2、D3）。
 *
 * 重点是「连不上」不能再和「没买过」混在一起：前者要叫用户检查网络与 Play 登录，
 * 后者才是真的没有记录；已付款但还在 pending 的人也不能被告知「找不到」。
 */
public class RestoreResultTest {

    private static final int OK = RestoreResult.RESPONSE_OK;
    private static final int SERVICE_UNAVAILABLE = 2;
    private static final int BILLING_UNAVAILABLE = 3;

    @Test
    public void nonOkResponseIsErrorEvenIfFlagsSaySomething() {
        RestoreResult result = RestoreResult.fromQuery(SERVICE_UNAVAILABLE, true, true);
        assertEquals(RestoreResult.Status.ERROR, result.getStatus());
        assertEquals(SERVICE_UNAVAILABLE, result.getResponseCode());
    }

    @Test
    public void ownedIsRestored() {
        assertEquals(RestoreResult.restored(), RestoreResult.fromQuery(OK, true, false));
    }

    @Test
    public void ownedWinsOverPending() {
        assertEquals(RestoreResult.Status.RESTORED, RestoreResult.fromQuery(OK, true, true).getStatus());
    }

    @Test
    public void pendingOnlyIsPending() {
        assertEquals(RestoreResult.pending(), RestoreResult.fromQuery(OK, false, true));
    }

    @Test
    public void nothingIsNone() {
        assertEquals(RestoreResult.none(), RestoreResult.fromQuery(OK, false, false));
    }

    @Test
    public void reportValues() {
        assertEquals("restored", RestoreResult.restored().toReportValue());
        assertEquals("none", RestoreResult.none().toReportValue());
        assertEquals("pending", RestoreResult.pending().toReportValue());
        assertEquals("error:3", RestoreResult.error(BILLING_UNAVAILABLE).toReportValue());
        assertEquals("error:-100", RestoreResult.error(RestoreResult.CODE_TIMEOUT).toReportValue());
    }

    @Test
    public void pendingFlagKeptWhenQueryFails() {
        assertTrue(RestoreResult.pendingAfterQuery(SERVICE_UNAVAILABLE, false, false, true));
        assertFalse(RestoreResult.pendingAfterQuery(SERVICE_UNAVAILABLE, false, true, false));
    }

    @Test
    public void pendingFlagClearedOncePaid() {
        assertFalse(RestoreResult.pendingAfterQuery(OK, true, true, true));
        assertFalse(RestoreResult.pendingAfterQuery(OK, true, false, true));
    }

    @Test
    public void pendingFlagFollowsQueryWhenOk() {
        assertTrue(RestoreResult.pendingAfterQuery(OK, false, true, false));
        // 付款被拒或取消：Play 移除订单，标记跟着清掉，购买按钮重新可用
        assertFalse(RestoreResult.pendingAfterQuery(OK, false, false, true));
    }
}
