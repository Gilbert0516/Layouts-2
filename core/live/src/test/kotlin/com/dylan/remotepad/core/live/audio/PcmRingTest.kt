package com.dylan.remotepad.core.live.audio

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PcmRingTest {

    @Test
    fun ringWrapsAroundAndKeepsOrder() {
        val ring = ShortRing(8)
        assertEquals(6, ring.write(shortArrayOf(1, 2, 3, 4, 5, 6), 0, 6))
        val out = ShortArray(4)
        assertEquals(4, ring.read(out, 0, 4))
        assertEquals(listOf<Short>(1, 2, 3, 4), out.toList())
        // 寫過尾端，繞回開頭
        assertEquals(6, ring.write(shortArrayOf(7, 8, 9, 10, 11, 12), 0, 6))
        assertEquals(8, ring.available())
        val all = ShortArray(8)
        assertEquals(8, ring.read(all, 0, 8))
        assertEquals((5..12).map { it.toShort() }, all.toList())
    }

    @Test
    fun ringWriteStopsWhenFullAndSkipDropsOldest() {
        val ring = ShortRing(4)
        assertEquals(4, ring.write(shortArrayOf(1, 2, 3, 4, 5), 0, 5))
        assertEquals(0, ring.space())
        assertEquals(2, ring.skip(2))
        val out = ShortArray(2)
        ring.read(out, 0, 2)
        assertEquals(listOf<Short>(3, 4), out.toList())
        assertEquals(0, ring.skip(10))
    }

    private fun stereoFrames(start: Int, frames: Int): ShortArray =
        ShortArray(frames * 2) { i -> (start + i / 2).toShort() }

    @Test
    fun jitterZeroFillsUntilPrimed() {
        val jb = JitterBuffer(2, capacityFrames = 100, primeFrames = 10, maxFrames = 40, dropToFrames = 10, dropOldestOnOverflow = true)
        jb.write(stereoFrames(1, 5), 0, 5)
        val out = ShortArray(8) { 99 }
        assertEquals(0, jb.read(out, 4))
        assertTrue(out.all { it == 0.toShort() })
        assertFalse(jb.isPrimed)
        assertEquals(4, jb.underrunFrames)

        jb.write(stereoFrames(6, 5), 0, 5)
        assertEquals(4, jb.read(out, 4))
        assertTrue(jb.isPrimed)
        // 預充期間沒有拿走資料：從第一幀開始
        assertEquals(listOf<Short>(1, 1, 2, 2, 3, 3, 4, 4), out.toList())
    }

    @Test
    fun jitterUnderrunPadsZerosAndReprimes() {
        val jb = JitterBuffer(2, capacityFrames = 100, primeFrames = 4, maxFrames = 40, dropToFrames = 4, dropOldestOnOverflow = true)
        jb.write(stereoFrames(1, 6), 0, 6)
        val out = ShortArray(16)
        assertEquals(6, jb.read(out, 8))
        assertEquals(listOf<Short>(5, 5, 6, 6, 0, 0, 0, 0), out.toList().subList(8, 16))
        assertEquals(2, jb.underrunFrames)
        assertFalse(jb.isPrimed)
    }

    @Test
    fun jitterDropsOldestWhenTooDeep() {
        val jb = JitterBuffer(2, capacityFrames = 100, primeFrames = 4, maxFrames = 20, dropToFrames = 8, dropOldestOnOverflow = true)
        jb.write(stereoFrames(1, 30), 0, 30)
        val out = ShortArray(2)
        assertEquals(1, jb.read(out, 1))
        // 30 幀 > 上限 20：丟到剩 8 幀，拿到的是第 23 幀
        assertEquals(22, jb.droppedFrames)
        assertEquals(23.toShort(), out[0])
        assertEquals(7, jb.depthFrames())
    }

    @Test
    fun jitterOverflowDropsOldestInSameThreadMode() {
        val jb = JitterBuffer(1, capacityFrames = 10, primeFrames = 1, maxFrames = 9, dropToFrames = 5, dropOldestOnOverflow = true)
        jb.write(ShortArray(8) { (it + 1).toShort() }, 0, 8)
        jb.write(shortArrayOf(9, 10, 11, 12), 0, 4)
        assertEquals(2, jb.droppedFrames)
        assertEquals(10, jb.depthFrames())
        val out = ShortArray(1)
        jb.read(out, 1)
        // 讀之前深度 10 > 9：再丟到 5，最新的 5 幀是 8..12
        assertEquals(8.toShort(), out[0])
    }

    @Test
    fun jitterOverflowDropsNewestInCrossThreadMode() {
        val jb = JitterBuffer(1, capacityFrames = 10, primeFrames = 1, maxFrames = 9, dropToFrames = 5, dropOldestOnOverflow = false)
        jb.write(ShortArray(8) { (it + 1).toShort() }, 0, 8)
        jb.write(shortArrayOf(9, 10, 11, 12), 0, 4)
        assertEquals(2, jb.overflowDroppedFrames)
        assertEquals(0, jb.droppedFrames)
        assertEquals(10, jb.depthFrames())
    }

    @Test
    fun jitterNeverSplitsStereoFrames() {
        val jb = JitterBuffer(2, capacityFrames = 5, primeFrames = 1, maxFrames = 4, dropToFrames = 2, dropOldestOnOverflow = false)
        jb.write(stereoFrames(1, 3), 0, 3)
        jb.write(stereoFrames(4, 3), 0, 3) // 只寫得下 2 幀
        assertEquals(5, jb.depthFrames())
        assertEquals(1, jb.overflowDroppedFrames)
        jb.reset()
        assertEquals(0, jb.depthFrames())
        assertFalse(jb.isPrimed)
    }
}
