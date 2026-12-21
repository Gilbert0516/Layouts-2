package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 切模式、換畫質後主機回忙碌時的寬限重試（實機回饋：以前直接跳「主機忙碌中」）。
 */
class HostBusyRetryTest {

    @Test
    fun `busy right after the previous session closed is retried quietly`() {
        val retry = HostBusyRetry(retryIntervalMs = 2_000L, windowMs = 20_000L)
        assertEquals(2_000L, retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 1_000L))
        assertEquals(2_000L, retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 3_000L))
    }

    @Test
    fun `other reasons are left to the caller`() {
        val retry = HostBusyRetry()
        assertNull(retry.decide(QuitReason.CTRL_CONNECT_FAILED, now = 1_000L))
        assertNull(retry.decide(QuitReason.STOPPED, now = 1_000L))
    }

    @Test
    fun `gives up once the window is used`() {
        val retry = HostBusyRetry(retryIntervalMs = 2_000L, windowMs = 20_000L)
        assertEquals(2_000L, retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 0L + 1))
        assertEquals(2_000L, retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 18_001L))
        assertNull(retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 18_002L))
    }

    @Test
    fun `reset starts a fresh window`() {
        val retry = HostBusyRetry(retryIntervalMs = 2_000L, windowMs = 20_000L)
        retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 1L)
        assertNull(retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 30_000L))
        retry.reset()
        assertEquals(2_000L, retry.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, now = 30_000L))
    }
}
