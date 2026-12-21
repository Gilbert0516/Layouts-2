package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.QuitReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ReconnectPolicyTest {

    private val policy = ReconnectPolicy()

    @Test
    fun `retryable reasons retry from the first drop`() {
        val reasons = listOf(
            QuitReason.CTRL_UNKNOWN,
            QuitReason.CTRL_CONNECT_FAILED,
            QuitReason.CTRL_CONNECTION_REFUSED,
            QuitReason.SESSION_REQUEST_CONNECTION_REFUSED,
            QuitReason.STREAM_CONNECTION_UNKNOWN,
            QuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED,
        )
        for (reason in reasons) {
            val decision = policy.decide(reason, attempts = 0)
            assertIs<ReconnectPolicy.Decision.Retry>(decision, "expected retry for $reason")
            assertEquals(2_000L, decision.delayMs)
            assertEquals(1, decision.attempt)
        }
    }

    @Test
    fun `backoff doubles across the three attempts`() {
        val first = policy.decide(QuitReason.CTRL_UNKNOWN, attempts = 0)
        val second = policy.decide(QuitReason.CTRL_UNKNOWN, attempts = 1, elapsedMs = 2_000L)
        val third = policy.decide(QuitReason.CTRL_UNKNOWN, attempts = 2, elapsedMs = 6_000L)

        assertEquals(2_000L, assertIs<ReconnectPolicy.Decision.Retry>(first).delayMs)
        assertEquals(4_000L, assertIs<ReconnectPolicy.Decision.Retry>(second).delayMs)
        assertEquals(8_000L, assertIs<ReconnectPolicy.Decision.Retry>(third).delayMs)
        assertEquals(3, assertIs<ReconnectPolicy.Decision.Retry>(third).attempt)
    }

    @Test
    fun `gives up after three attempts`() {
        assertEquals(
            ReconnectPolicy.Decision.GiveUp,
            policy.decide(QuitReason.CTRL_UNKNOWN, attempts = 3, elapsedMs = 14_000L),
        )
    }

    @Test
    fun `total backoff of three attempts stays under thirty seconds`() {
        val total = (0 until policy.maxAttempts).sumOf { policy.delayFor(it) }
        assertTrue(total <= 30_000L, "total backoff was $total")
    }

    @Test
    fun `gives up when the delay would pass the thirty second budget`() {
        assertEquals(
            ReconnectPolicy.Decision.GiveUp,
            policy.decide(QuitReason.CTRL_UNKNOWN, attempts = 1, elapsedMs = 29_000L),
        )
    }

    @Test
    fun `console in use never retries`() {
        assertEquals(
            ReconnectPolicy.Decision.NoRetry,
            policy.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, attempts = 0),
        )
    }

    @Test
    fun `console shutdown never retries`() {
        assertEquals(
            ReconnectPolicy.Decision.NoRetry,
            policy.decide(QuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN, attempts = 0),
        )
    }

    @Test
    fun `user stop never retries`() {
        assertEquals(
            ReconnectPolicy.Decision.NoRetry,
            policy.decide(QuitReason.STOPPED, attempts = 0),
        )
    }

    @Test
    fun `version mismatch never retries`() {
        assertEquals(
            ReconnectPolicy.Decision.NoRetry,
            policy.decide(QuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH, attempts = 0),
        )
    }

    @Test
    fun `other reasons never retry`() {
        for (reason in QuitReason.entries) {
            if (reason in ReconnectPolicy.RetryableReasons) continue
            assertEquals(
                ReconnectPolicy.Decision.NoRetry,
                policy.decide(reason, attempts = 0),
                "expected no retry for $reason",
            )
        }
    }

    @Test
    fun `delay never overflows for absurd attempt counts`() {
        assertTrue(policy.delayFor(Int.MAX_VALUE) > 0L)
        assertTrue(policy.delayFor(-5) == 2_000L)
    }
}
