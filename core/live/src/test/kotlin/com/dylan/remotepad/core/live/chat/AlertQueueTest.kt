package com.dylan.remotepad.core.live.chat

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Alert 的時間軸：淡入三步、停留、淡出三步、共 4 秒；一次一個、中間留空檔；佇列滿丟最舊。 */
class AlertQueueTest {

    @Test
    fun stepTimeline() {
        assertEquals(1, AlertQueue.stepAt(0))
        assertEquals(1, AlertQueue.stepAt(99))
        assertEquals(2, AlertQueue.stepAt(100))
        assertEquals(3, AlertQueue.stepAt(250))
        assertEquals(4, AlertQueue.stepAt(300))
        assertEquals(4, AlertQueue.stepAt(3_699))
        assertEquals(3, AlertQueue.stepAt(3_700))
        assertEquals(2, AlertQueue.stepAt(3_800))
        assertEquals(1, AlertQueue.stepAt(3_999))
        assertNull(AlertQueue.stepAt(4_000))
        assertEquals(1f, AlertQueue.alphaOf(4))
        assertEquals(0.25f, AlertQueue.alphaOf(1))
    }

    @Test
    fun updatesAtMostTenPerSecondAndNoneWhileHolding() {
        val q = AlertQueue<String>()
        q.offer("a")
        var t = 0L
        val changes = ArrayList<Long>()
        var shown: Pair<String, Int>? = null
        while (true) {
            val f = q.frameAt(t)
            val now = f?.let { it.item to it.alphaStep }
            if (now != shown) {
                changes += t
                shown = now
            }
            t = q.nextChangeAt(t) ?: break
        }
        // 0、100、200 淡入；300 到頂；3700、3800、3900 淡出；4000 消失
        assertEquals(listOf(0L, 100L, 200L, 300L, 3_700L, 3_800L, 3_900L, 4_000L), changes)
        changes.zipWithNext().forEach { (a, b) -> assertTrue(b - a >= AlertQueue.STEP_MS) }
        assertTrue(q.isIdle)
    }

    @Test
    fun oneAtATimeWithGap() {
        val q = AlertQueue<String>()
        q.offer("a")
        q.offer("b")
        assertEquals("a", q.frameAt(0)?.item)
        assertEquals("a", q.frameAt(3_999)?.item)
        // 播完之後空 GAP_MS 才換下一個
        assertNull(q.frameAt(4_000))
        assertEquals(4_000 + AlertQueue.GAP_MS, q.nextChangeAt(4_000))
        assertNull(q.frameAt(4_000 + AlertQueue.GAP_MS - 1))
        val f = q.frameAt(4_000 + AlertQueue.GAP_MS)
        assertEquals("b", f?.item)
        assertEquals(1, f?.alphaStep)
    }

    @Test
    fun lateArrivalStartsImmediatelyWhenIdleLongEnough() {
        val q = AlertQueue<String>()
        q.offer("a")
        q.frameAt(0)
        assertNull(q.frameAt(10_000))
        q.offer("b")
        assertEquals("b", q.frameAt(10_000)?.item)
        assertEquals(10_100L, q.nextChangeAt(10_000))
    }

    @Test
    fun fullQueueDropsOldestPending() {
        val q = AlertQueue<Int>(maxPending = 3)
        q.offer(1)
        q.frameAt(0) // 1 開始播，不在待播裡
        q.offer(2)
        q.offer(3)
        q.offer(4)
        assertEquals(2, q.offer(5))
        val order = ArrayList<Int>()
        var t = 0L
        while (true) {
            q.frameAt(t)?.item?.let { if (order.lastOrNull() != it) order += it }
            t = q.nextChangeAt(t) ?: break
        }
        assertEquals(listOf(1, 3, 4, 5), order)
    }

    @Test
    fun clearStopsEverything() {
        val q = AlertQueue<String>()
        q.offer("a")
        q.offer("b")
        q.frameAt(0)
        q.clear()
        assertNull(q.frameAt(100))
        assertNull(q.nextChangeAt(100))
    }
}
