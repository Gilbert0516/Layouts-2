package com.dylan.remotepad.feature.stream.remote

import com.dylan.remotepad.core.session.RemotePhaseStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 四階段進度條的狀態（07 §7.3）。
 *
 * 這一段的錯誤只會在真機上、而且只在連線很慢的時候表現出來（畫面看起來卡住），
 * 所以用單測把「哪一列該亮」固定下來。
 */
class RemoteStepProgressTest {

    @Test
    fun `before anything starts all four steps are pending`() {
        // PREPARING 之前沒有更前面的步驟，四個都應該是「還沒到」
        assertEquals(
            RemoteStepStatus.PENDING,
            RemoteStepProgress.statusOf(RemotePhaseStep.PREPARING, RemotePhaseStep.REFRESHING_TOKEN),
        )
    }

    @Test
    fun `the current step is running and earlier ones are done`() {
        val current = RemotePhaseStep.SWAPPING_ADDRESSES
        assertEquals(RemoteStepStatus.DONE, RemoteStepProgress.statusOf(current, RemotePhaseStep.REFRESHING_TOKEN))
        assertEquals(RemoteStepStatus.DONE, RemoteStepProgress.statusOf(current, RemotePhaseStep.OPENING_SESSION))
        assertEquals(RemoteStepStatus.RUNNING, RemoteStepProgress.statusOf(current, RemotePhaseStep.SWAPPING_ADDRESSES))
        assertEquals(RemoteStepStatus.PENDING, RemoteStepProgress.statusOf(current, RemotePhaseStep.PUNCHING))
    }

    @Test
    fun `null current is treated as preparing`() {
        assertEquals(
            RemoteStepStatus.PENDING,
            RemoteStepProgress.statusOf(null, RemotePhaseStep.PUNCHING),
        )
    }

    @Test
    fun `every step is in the order table`() {
        // 順序表漏掉任何一個階段，那個階段就會被算成「還沒到」而且永遠不會亮
        RemotePhaseStep.entries.forEach { step ->
            assertTrue(
                RemoteStepProgress.Order.contains(step),
                "$step 不在 Order 裡，畫面上永遠不會亮",
            )
        }
        assertEquals(RemotePhaseStep.entries.size, RemoteStepProgress.Order.size)
    }

    @Test
    fun `order is a strict progression ending at ready`() {
        assertEquals(RemotePhaseStep.PREPARING, RemoteStepProgress.Order.first())
        assertEquals(RemotePhaseStep.READY, RemoteStepProgress.Order.last())
    }
}
