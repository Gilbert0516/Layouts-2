package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.QuitReason
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 遠端會話結束頁的歸因（[remoteEndReason]）。
 *
 * 2026-10-07 實機：強制走 PSN、資料通道已經打通，主機卻在串流建立途中回 "Server shutting down"，
 * 結束頁講的是「資料通道沒打通，檢查 VPN」或「主機關機了」，兩句都把人帶錯方向。
 */
class RemoteEndReasonTest {

    @Test
    fun `failure after the data channel opened but before any frame is a setup failure`() {
        listOf(
            StreamEndReason.UNREACHABLE,
            StreamEndReason.DISCONNECTED,
            StreamEndReason.SHUTDOWN,
            StreamEndReason.UNKNOWN,
        ).forEach { reason ->
            assertEquals(
                StreamEndReason.STREAM_SETUP_FAILED,
                remoteEndReason(reason, dataChannelOpened = true, hasConnected = false),
                "reason=$reason",
            )
        }
    }

    @Test
    fun `server shutting down during setup is no longer told as the console turning off`() {
        val base = QuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN.toEndReason()
        assertEquals(StreamEndReason.SHUTDOWN, base)
        assertEquals(
            StreamEndReason.STREAM_SETUP_FAILED,
            remoteEndReason(base, dataChannelOpened = true, hasConnected = false),
        )
    }

    @Test
    fun `data channel never opened keeps the original reason`() {
        assertEquals(
            StreamEndReason.UNREACHABLE,
            remoteEndReason(StreamEndReason.UNREACHABLE, dataChannelOpened = false, hasConnected = false),
        )
    }

    @Test
    fun `drops after streaming started keep the original reason`() {
        assertEquals(
            StreamEndReason.SHUTDOWN,
            remoteEndReason(StreamEndReason.SHUTDOWN, dataChannelOpened = true, hasConnected = true),
        )
        assertEquals(
            StreamEndReason.DISCONNECTED,
            remoteEndReason(StreamEndReason.DISCONNECTED, dataChannelOpened = true, hasConnected = true),
        )
    }

    @Test
    fun `explicit console answers are kept as they are accurate`() {
        listOf(
            StreamEndReason.USER_STOPPED,
            StreamEndReason.IN_USE,
            StreamEndReason.VERSION_MISMATCH,
            StreamEndReason.REGIST_FAILED,
            StreamEndReason.REMOTE_PLAY_OFF,
        ).forEach { reason ->
            assertEquals(reason, remoteEndReason(reason, dataChannelOpened = true, hasConnected = false))
        }
    }
}
