package com.dylan.remotepad.core.session

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 主機畫面不能串流的回呼（27 A3）：直接餵 [RemoteSession.callback]，不載原生庫。
 *
 * 要守住的是：連線階段（Connected 之前）報的 true 不會因為畫面晚訂閱而丟掉，
 * 以及會話結束時狀態歸零、不帶到下一場。
 */
class CantDisplayTest {

    private fun session(mode: SessionMode = SessionMode.STREAM) = RemoteSession(
        connectInfo = ConnectInfo(
            host = "192.0.2.10",
            isPs5 = true,
            registKey = ByteArray(16),
            morning = ByteArray(16),
            videoProfile = VideoProfile.preset(VideoResolution.RES_720P, VideoFps.FPS_30),
            mode = mode,
        ),
    )

    @Test
    fun `callback maps to event and state`() = runBlocking {
        val session = session()
        val events = async(start = CoroutineStart.UNDISPATCHED) {
            session.events.filterIsInstance<SessionEvent.CantDisplay>().take(2).toList()
        }
        session.callback.onCantDisplay(true)
        assertTrue(session.cantDisplay.value)
        session.callback.onCantDisplay(false)
        assertFalse(session.cantDisplay.value)
        assertEquals(listOf(SessionEvent.CantDisplay(true), SessionEvent.CantDisplay(false)), events.await())
    }

    @Test
    fun `prohibit before connected is kept as state for late subscribers`() {
        val session = session()
        // RP-Prohibit：ctrl 連線階段就報，這時還沒有任何人在收事件
        session.callback.onCantDisplay(true)
        session.callback.onConnected()
        assertTrue(session.cantDisplay.value, "state must survive until the console says otherwise")
    }

    @Test
    fun `quit resets the state`() {
        val session = session()
        session.callback.onCantDisplay(true)
        session.callback.onQuit(QuitReason.STOPPED.nativeValue, null)
        assertFalse(session.cantDisplay.value)
    }

    @Test
    fun `controller sessions report it too`() {
        // 手柄模式也會收到（主機照送），要不要提示交給上層決定
        val session = session(SessionMode.CONTROLLER)
        session.callback.onCantDisplay(true)
        assertTrue(session.cantDisplay.value)
    }
}
