package com.dylan.remotepad.core.live.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrameTickerTest {

    private val ms = 1_000_000L

    @Test
    fun firstTickFiresImmediately() {
        val ticker = FrameTicker(30, startNs = 1_000 * ms)
        assertTrue(ticker.onTick(1_000 * ms))
        assertEquals(1_000 * ms, ticker.lastFrameNs)
        assertEquals(0, ticker.lastSkipped)
    }

    @Test
    fun targetsDoNotDriftWhenTicksAreSlightlyLate() {
        // 每次都晚 3ms 醒，30 分鐘後目標時間仍然精準落在 anchor + k/fps
        val start = 0L
        val ticker = FrameTicker(60, start)
        var now = start
        val frames = 60 * 60 * 30
        repeat(frames) {
            assertTrue(ticker.onTick(now))
            assertEquals(0, ticker.lastSkipped)
            now = ticker.nextTargetNs + 3 * ms
        }
        assertEquals(start + frames.toLong() * 1_000_000_000L / 60, ticker.nextTargetNs)
    }

    @Test
    fun presentationTimesAreEvenlySpacedAndMonotonic() {
        val ticker = FrameTicker(30, 0)
        var previous = Long.MIN_VALUE
        var now = 0L
        repeat(100) { i ->
            assertTrue(ticker.onTick(now))
            assertTrue(ticker.lastFrameNs > previous)
            assertEquals(i.toLong() * 1_000_000_000L / 30, ticker.lastFrameNs)
            previous = ticker.lastFrameNs
            now = ticker.nextTargetNs + (i % 7) * ms
        }
    }

    @Test
    fun skipsMissedTicksInsteadOfQueueing() {
        val ticker = FrameTicker(30, 0)
        assertTrue(ticker.onTick(0))
        // 下一拍目標 33.3ms；GL 執行緒卡到 110ms 才醒：33.3、66.7 兩拍錯過，畫 100ms 那一拍
        assertTrue(ticker.onTick(110 * ms))
        assertEquals(2, ticker.lastSkipped)
        assertEquals(100 * ms, ticker.lastFrameNs)
        assertEquals(133_333_333L, ticker.nextTargetNs)
    }

    @Test
    fun lateLessThanOnePeriodIsNotASkip() {
        val ticker = FrameTicker(30, 0)
        ticker.onTick(0)
        assertTrue(ticker.onTick(60 * ms))
        assertEquals(0, ticker.lastSkipped)
        assertEquals(33_333_333L, ticker.lastFrameNs)
    }

    @Test
    fun earlyWakeupIsIgnored() {
        val ticker = FrameTicker(30, 0)
        ticker.onTick(0)
        assertFalse(ticker.onTick(20 * ms))
        assertEquals(33_333_333L, ticker.nextTargetNs)
        // 容許範圍內的早醒（毫秒排程的捨入）照樣畫
        assertTrue(ticker.onTick(32 * ms))
        assertEquals(33_333_333L, ticker.lastFrameNs)
    }

    @Test
    fun fpsChangeKeepsNextTargetAndStaysMonotonic() {
        val ticker = FrameTicker(60, 0)
        ticker.onTick(0)
        val next = ticker.nextTargetNs
        ticker.setFps(30)
        assertEquals(next, ticker.nextTargetNs)
        assertTrue(ticker.onTick(next))
        assertEquals(next, ticker.lastFrameNs)
        assertEquals(next + 33_333_333L, ticker.nextTargetNs)
        ticker.setFps(60)
        assertTrue(ticker.onTick(ticker.nextTargetNs))
        assertTrue(ticker.lastFrameNs > next)
    }

    @Test
    fun delayMillisRoundsUp() {
        assertEquals(0, FrameTicker.delayMillis(targetNs = 10 * ms, nowNs = 12 * ms))
        assertEquals(17, FrameTicker.delayMillis(targetNs = 16_666_667L, nowNs = 0))
        assertEquals(1, FrameTicker.delayMillis(targetNs = 1, nowNs = 0))
        assertEquals(5, FrameTicker.delayMillis(targetNs = 5 * ms, nowNs = 0))
    }
}
