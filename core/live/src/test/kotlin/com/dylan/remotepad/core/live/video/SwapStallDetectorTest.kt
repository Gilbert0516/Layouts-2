package com.dylan.remotepad.core.live.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SwapStallDetectorTest {

    private val ms = 1_000_000L

    @Test
    fun fastSwapsNeverSkip() {
        val detector = SwapStallDetector()
        repeat(100) { assertFalse(detector.onSwap(2 * ms)) }
        // 剛好等於門檻不算慢
        assertFalse(detector.onSwap(SwapStallDetector.DEFAULT_THRESHOLD_NS))
    }

    @Test
    fun occasionalSlowSwapIsTolerated() {
        val detector = SwapStallDetector()
        assertFalse(detector.onSwap(20 * ms))
        assertFalse(detector.onSwap(20 * ms))
        assertFalse(detector.onSwap(1 * ms))
        assertEquals(0, detector.streak)
        assertFalse(detector.onSwap(20 * ms))
    }

    @Test
    fun threeSlowInARowSkipsAndKeepsSkippingWhileSlow() {
        val detector = SwapStallDetector()
        assertFalse(detector.onSwap(16 * ms))
        assertFalse(detector.onSwap(16 * ms))
        assertTrue(detector.onSwap(16 * ms))
        // 跳過一拍之後下一次 swap 還是慢：再跳（卡住期間約剩一半幀率）
        assertTrue(detector.onSwap(16 * ms))
        // 一快回來立刻恢復
        assertFalse(detector.onSwap(1 * ms))
        assertFalse(detector.onSwap(16 * ms))
    }

    @Test
    fun customThresholdAndStreak() {
        val detector = SwapStallDetector(thresholdNs = 4 * ms, streakToSkip = 1)
        assertFalse(detector.onSwap(3 * ms))
        assertTrue(detector.onSwap(5 * ms))
    }
}
