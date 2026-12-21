package com.dylan.remotepad.core.live.output.rtmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RtmpSendQueueTest {

    private fun v(ptsMs: Long, key: Boolean = false, size: Int = 10) = MediaPacket(true, ByteArray(size), ptsMs * 1000, key, 1)
    private fun a(ptsMs: Long, size: Int = 4) = MediaPacket(false, ByteArray(size), ptsMs * 1000, false, 1)

    private fun drain(q: RtmpSendQueue): List<String> {
        val out = ArrayList<String>()
        while (true) {
            val p = q.poll() ?: break
            out += (if (p.video) "v" else "a") + (p.ptsUs / 1000)
        }
        return out
    }

    @Test
    fun `interleaves by pts when both tracks have data`() {
        val q = RtmpSendQueue()
        // 音訊先到、視訊晚到（編碼延遲）
        for (t in listOf(0L, 21, 42, 64, 85)) q.offer(a(t))
        q.offer(v(0, key = true))
        q.offer(v(33))
        q.offer(v(66))
        assertEquals(listOf("v0", "a0", "a21", "v33", "a42", "a64", "v66"), drain(q))
        // a85 還在等：視訊最後見到的是 66，還沒追上
        assertEquals(1, q.size)
    }

    @Test
    fun `single track waits for the other then gives up after the interleave window`() {
        val q = RtmpSendQueue(interleaveWaitUs = 300_000)
        q.offer(v(0, key = true))
        q.offer(v(33))
        assertNull(q.poll(), "音訊還沒出現過、時間差也不到 300ms，要等")
        q.offer(a(40))
        assertEquals(listOf("v0", "v33"), drain(q).take(2))
        // 音訊停了：視訊一路累積，超過 300ms 的那些放行
        val q2 = RtmpSendQueue(interleaveWaitUs = 300_000)
        for (i in 0..12) q2.offer(v(i * 33L, key = i == 0))
        val out = drain(q2)
        // 最新 396ms，放行 PTS ≤ 96ms 的
        assertEquals((0..2).map { "v${it * 33}" }, out)
    }

    @Test
    fun `drops the oldest gop when span exceeds limit`() {
        val wanted = IntArray(1)
        val q = RtmpSendQueue(maxSpanUs = 3_000_000, onKeyFrameWanted = { wanted[0]++ })
        // 30fps、每 2 秒一張關鍵影格；音訊每 20ms
        val events = (0..155).map { a(it * 20L) } + (0..93).map { v(it * 33L, key = it % 60 == 0) }
        for (p in events.sortedBy { it.ptsUs }) q.offer(p)
        val first = q.poll()!!
        assertTrue(first.video && first.keyFrame, "頭應該是下一張關鍵影格")
        assertEquals(1980_000L, first.ptsUs)
        assertEquals(60, q.droppedVideoFrames)
        assertEquals(0, wanted[0])
        assertTrue(q.spanUs <= 3_000_000)
        // 音訊也一起丟到同一個時間點
        val nextAudio = generateSequence { q.poll() }.first { !it.video }
        assertTrue(nextAudio.ptsUs >= 1_980_000)
    }

    @Test
    fun `without a later keyframe all video goes and non key frames wait for the next key`() {
        var wanted = 0
        val q = RtmpSendQueue(maxSpanUs = 1_000_000, onKeyFrameWanted = { wanted++ })
        for (i in 0..31) q.offer(v(i * 33L, key = i == 0))
        // 第 31 張（1023ms）讓時間差超過 1 秒，全部 32 張丟掉
        assertEquals(32, q.droppedVideoFrames)
        assertEquals(1, wanted)
        assertEquals(0, q.size)
        q.offer(v(1100))
        q.offer(v(1133))
        assertEquals(34, q.droppedVideoFrames)
        assertEquals(0, q.size)
        q.offer(v(1166, key = true))
        assertEquals(1, q.size)
        q.offer(a(1170))
        assertEquals(listOf("v1166"), drain(q))
    }

    @Test
    fun `audio only queue is trimmed by time`() {
        val q = RtmpSendQueue(maxSpanUs = 1_000_000)
        var t = 0L
        while (t <= 2_000) {
            q.offer(a(t))
            t += 20
        }
        assertTrue(q.spanUs <= 1_000_000)
        assertEquals(0, q.droppedVideoFrames)
    }

    @Test
    fun `trim to latest keyframe before starting`() {
        val q = RtmpSendQueue()
        for (i in 0..70) q.offer(v(i * 33L, key = i % 30 == 0))
        for (t in 0L..2_400L step 20) q.offer(a(t))
        q.trimToLatestKeyFrame()
        val first = q.poll()!!
        assertTrue(first.video && first.keyFrame)
        assertEquals(60 * 33_000L, first.ptsUs)
        assertEquals(0, q.droppedVideoFrames, "開始前的修剪不算掉幀")
        assertTrue(drain(q).none { it.startsWith("a") && it.drop(1).toLong() < 1980 })
    }

    @Test
    fun `take times out and wake returns early`() {
        val q = RtmpSendQueue()
        val t0 = System.nanoTime()
        assertNull(q.take(50))
        assertTrue(System.nanoTime() - t0 >= 40_000_000)
        Thread {
            Thread.sleep(50)
            q.wake()
        }.start()
        val t1 = System.nanoTime()
        assertNull(q.take(5_000))
        assertTrue(System.nanoTime() - t1 < 2_000_000_000)
    }

    @Test
    fun `byte accounting returns to zero`() {
        val q = RtmpSendQueue()
        q.offer(v(0, key = true, size = 100))
        q.offer(a(0, size = 7))
        assertEquals(107, q.bytes)
        drain(q)
        assertEquals(0, q.bytes)
    }
}
