package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.QuitReason
import com.dylan.remotepad.core.session.QuitReasonCategory
import com.dylan.remotepad.core.session.QuitReasonText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * 結束原因的歸因（回饋 二-12）。
 *
 * 這一組測的是「不要再掉進 UNKNOWN」：串流頁以前自己寫了一份 `when`，漏了
 * `PSN_REGIST_FAILED`，配對成功但主機拒絕連線時畫面只說「會話結束，原因不明」。
 */
class QuitReasonMappingTest {

    @Test
    fun `regist failure is attributed instead of falling into unknown`() {
        assertEquals(
            QuitReasonCategory.REGIST_FAILED,
            QuitReasonText.categorize(QuitReason.PSN_REGIST_FAILED),
        )
        assertEquals(StreamEndReason.REGIST_FAILED, QuitReason.PSN_REGIST_FAILED.toEndReason())
        assertNotEquals(StreamEndReason.UNKNOWN, QuitReason.PSN_REGIST_FAILED.toEndReason())
    }

    @Test
    fun `remote play switched off on the console has its own reason`() {
        // 主機回 0x80108b12 時 JNI 補分出來的那一種；以前畫面只說「原因不明」（二-12 回歸）
        assertEquals(
            QuitReasonCategory.REMOTE_PLAY_OFF,
            QuitReasonText.categorize(QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED),
        )
        assertEquals(
            StreamEndReason.REMOTE_PLAY_OFF,
            QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED.toEndReason(),
        )
    }

    @Test
    fun `none keeps its own category and reads as unreachable`() {
        // NONE 有自己的分類，UI 才有機會優先顯示原生那句 message
        assertEquals(QuitReasonCategory.NONE, QuitReasonText.categorize(QuitReason.NONE))
        assertEquals(StreamEndReason.UNREACHABLE, QuitReason.NONE.toEndReason())
        assertNotEquals(StreamEndReason.UNKNOWN, QuitReason.NONE.toEndReason())
    }

    @Test
    fun `only the genuinely unknown reasons stay unknown`() {
        val unknown = QuitReason.entries.filter { it.toEndReason() == StreamEndReason.UNKNOWN }
        assertEquals(
            setOf(
                QuitReason.SESSION_REQUEST_UNKNOWN,
                QuitReason.CTRL_UNKNOWN,
                QuitReason.SESSION_REQUEST_RP_CRASH,
            ),
            unknown.toSet(),
        )
    }

    @Test
    fun `existing attributions are unchanged by the shared table`() {
        assertEquals(StreamEndReason.USER_STOPPED, QuitReason.STOPPED.toEndReason())
        assertEquals(StreamEndReason.IN_USE, QuitReason.SESSION_REQUEST_RP_IN_USE.toEndReason())
        assertEquals(
            StreamEndReason.SHUTDOWN,
            QuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN.toEndReason(),
        )
        assertEquals(
            StreamEndReason.VERSION_MISMATCH,
            QuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH.toEndReason(),
        )
        assertEquals(StreamEndReason.UNREACHABLE, QuitReason.CTRL_CONNECT_FAILED.toEndReason())
        assertEquals(StreamEndReason.UNREACHABLE, QuitReason.CTRL_CONNECTION_REFUSED.toEndReason())
        assertEquals(
            StreamEndReason.UNREACHABLE,
            QuitReason.SESSION_REQUEST_CONNECTION_REFUSED.toEndReason(),
        )
        assertEquals(
            StreamEndReason.DISCONNECTED,
            QuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED.toEndReason(),
        )
        assertEquals(
            StreamEndReason.DISCONNECTED,
            QuitReason.STREAM_CONNECTION_UNKNOWN.toEndReason(),
        )
    }
}
