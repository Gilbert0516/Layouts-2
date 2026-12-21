package com.dylan.remotepad.core.live.audio

import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 主機時鐘漂移的平滑修正（docs/28 第四輪 F1 第 8 點）：±100ppm 跑 30 分鐘，
 * 不能出現整塊丟棄或補零，深度維持在目標附近，輸出取樣數只跟牆上時間有關。
 */
class DriftControlTest {

    @Test
    fun controllerStartsOutsideTheBandAndStopsNearTheTarget() {
        val d = DriftController(targetFrames = 1000, bandFrames = 100, settleFrames = 20, smoothing = 1.0)
        assertEquals(0, d.update(1050))
        assertEquals(1, d.update(1101))
        // 遲滯：回到帶寬內但還沒到 settle 以內，繼續修
        assertEquals(1, d.update(1060))
        assertEquals(0, d.update(1015))
        assertEquals(-1, d.update(890))
        assertEquals(-1, d.update(970))
        assertEquals(0, d.update(985))
        d.reset(2000)
        assertEquals(0, d.direction)
        assertEquals(2000.0, d.averageFrames)
    }

    @Test
    fun controllerSmoothsOutBursts() {
        val d = DriftController(targetFrames = 1000, bandFrames = 100)
        d.reset(1000)
        // 一次尖峰（成批到達）不該觸發修正
        assertEquals(0, d.update(1600))
        repeat(5) { assertEquals(0, d.update(1000)) }
    }

    @Test
    fun spliceKeepsSignalContinuous() {
        val jb = JitterBuffer(1, capacityFrames = 400, primeFrames = 100, maxFrames = 300, dropToFrames = 100, dropOldestOnOverflow = true, driftBandFrames = 10)
        jb.write(ShortArray(250) { (it * 10).toShort() }, 0, 250)
        val out = ShortArray(20)
        // 第一次讀就深了 150 幀 > 帶寬：多吃一幀，中間兩個取樣併成平均
        assertEquals(20, jb.read(out, 20))
        assertEquals(1, jb.driftDroppedFrames)
        val expected = (0 until 10).map { it * 10 } + listOf(105) + (12 until 21).map { it * 10 }
        assertEquals(expected.map { it.toShort() }, out.toList())
        assertEquals(250 - 21, jb.depthFrames())
    }

    @Test
    fun fastHostClockIsAbsorbedWithoutBlockDrops() = simulateAndCheck(ppm = 100.0, seed = 1)

    @Test
    fun slowHostClockIsAbsorbedWithoutZeroFill() = simulateAndCheck(ppm = -100.0, seed = 2)

    @Test
    fun matchedClocksBarelyCorrect() {
        val r = simulate(ppm = 0.0, seed = 3, minutes = 10)
        assertEquals(0L, r.hardDrops)
        assertEquals(0L, r.underrunAfterWarmup)
        // 沒有漂移時只有起始深度偏離目標的那一點修正
        assertTrue(r.corrections < 1_500, "沒有漂移卻修了 ${r.corrections} 次")
    }

    // ------------------------------------------------------------------------------------------

    private class Result(
        val hardDrops: Long,
        val underrunAfterWarmup: Long,
        val minDepthMs: Double,
        val maxDepthMs: Double,
        val minAvgMs: Double,
        val maxAvgMs: Double,
        val netDropped: Long,
        val corrections: Long,
        val outputFramesAfterWarmup: Long,
        val readsAfterWarmup: Long,
        val discontinuities: Int,
    )

    private fun simulateAndCheck(ppm: Double, seed: Int) {
        val r = simulate(ppm, seed, minutes = 30)
        assertEquals(0L, r.hardDrops, "出現了整塊丟棄")
        assertEquals(0L, r.underrunAfterWarmup, "出現了補零")
        assertEquals(0, r.discontinuities, "波形有跳躍")
        // 輸出取樣數只看牆上時間：每次都拿到整幀
        assertEquals(r.readsAfterWarmup * FRAMES, r.outputFramesAfterWarmup)
        // 平滑後的深度在目標 ±(帶寬＋一點超調) 內；瞬間深度離硬限都還遠
        assertTrue(r.minAvgMs >= TARGET_MS - BAND_MS - 8 && r.maxAvgMs <= TARGET_MS + BAND_MS + 8, "平均深度 ${r.minAvgMs}..${r.maxAvgMs}ms")
        assertTrue(r.minDepthMs > 10 && r.maxDepthMs < MAX_MS, "瞬間深度 ${r.minDepthMs}..${r.maxDepthMs}ms")
        // 修掉的量就是漂移的量：100ppm × 48kHz × 1800 秒 = 8640 幀。差額是起點與終點的深度差：
        // 預充完成那一刻的深度可能比目標高一截，修正要等平均越過帶寬才開始，最後停在帶寬邊緣附近，
        // 所以最多差兩個帶寬再加一點
        val expected = ppm * 1e-6 * RATE * 30 * 60
        assertTrue(abs(r.netDropped - expected) < msToFrames(2 * BAND_MS + 10), "淨修正 ${r.netDropped}，預期約 $expected")
    }

    /**
     * 事件模擬：主機每 10ms（牆上時間）送一包，內容依它自己的時鐘是 48000·(1+ppm) 幀/秒；
     * 兩成的封包被 Wi-Fi 卡住、跟後面一到三包一起到。混音端每 1024 幀（依牆上時間）讀一次。
     * 取樣值是來源的幀序號（左聲道 n mod 20000、右聲道錯開半圈），拿來檢查輸出有沒有跳。
     */
    private fun simulate(ppm: Double, seed: Int, minutes: Int): Result {
        val rnd = Random(seed)
        val jb = JitterBuffer(
            channels = 2,
            capacityFrames = msToFrames(500),
            primeFrames = msToFrames(TARGET_MS),
            maxFrames = msToFrames(MAX_MS),
            dropToFrames = msToFrames(TARGET_MS),
            dropOldestOnOverflow = true,
            driftBandFrames = msToFrames(BAND_MS),
        )
        val totalUs = minutes * 60L * 1_000_000L
        val warmupUs = 10_000_000L
        val packetUs = 10_000L
        val producerRate = RATE * (1 + ppm * 1e-6)
        var produced = 0L
        var owed = 0.0
        var holdLeft = 0
        var pending = 0
        val packet = ShortArray(8192)
        val out = ShortArray(FRAMES * 2)

        var nextPacketUs = 0L
        var readIndex = 0L
        var underrunAtWarmup = -1L
        var minDepth = Int.MAX_VALUE
        var maxDepth = 0
        val window = ArrayDeque<Int>()
        var windowSum = 0L
        var minAvg = Double.MAX_VALUE
        var maxAvg = 0.0
        var outputAfter = 0L
        var readsAfter = 0L
        var discontinuities = 0
        var prevL = -1
        var prevR = -1

        while (true) {
            val readUs = (readIndex + 1) * FRAMES * 1_000_000L / RATE
            if (readUs > totalUs) break
            if (nextPacketUs <= readUs) {
                owed += producerRate * packetUs / 1_000_000.0
                pending++
                // 只在上一批送出之後才可能開始新的一次卡住：最多四包一起到
                if (holdLeft == 0 && pending == 1 && rnd.nextDouble() < 0.2) holdLeft = 1 + rnd.nextInt(3)
                if (holdLeft > 0) {
                    holdLeft--
                } else {
                    val n = owed.toInt()
                    owed -= n
                    for (i in 0 until n) {
                        val f = produced + i
                        packet[2 * i] = (f % 20_000).toShort()
                        packet[2 * i + 1] = ((f + 10_000) % 20_000).toShort()
                    }
                    jb.write(packet, 0, n)
                    produced += n
                    pending = 0
                }
                nextPacketUs += packetUs
                continue
            }
            val after = readUs > warmupUs
            if (after && underrunAtWarmup < 0) underrunAtWarmup = jb.underrunFrames
            val depth = jb.depthFrames()
            val got = jb.read(out, FRAMES)
            readIndex++
            if (!after) continue
            readsAfter++
            outputAfter += got
            minDepth = minOf(minDepth, depth)
            maxDepth = maxOf(maxDepth, depth)
            window.addLast(depth)
            windowSum += depth
            if (window.size > READS_PER_SECOND) windowSum -= window.removeFirst()
            if (window.size == READS_PER_SECOND) {
                val avg = windowSum.toDouble() / window.size
                minAvg = minOf(minAvg, avg)
                maxAvg = maxOf(maxAvg, avg)
            }
            for (i in 0 until FRAMES) {
                val l = out[2 * i].toInt()
                val r = out[2 * i + 1].toInt()
                if (prevL >= 0) {
                    // 正常差 1；併一幀時差 2、插一幀時差 0。兩個聲道錯開半圈，繞回的那一下另一聲道一定正常
                    val okL = l - prevL in 0..2
                    val okR = r - prevR in 0..2
                    if (!okL && !okR) discontinuities++
                }
                prevL = l
                prevR = r
            }
        }
        return Result(
            hardDrops = jb.droppedFrames,
            underrunAfterWarmup = jb.underrunFrames - underrunAtWarmup,
            minDepthMs = minDepth * 1000.0 / RATE,
            maxDepthMs = maxDepth * 1000.0 / RATE,
            minAvgMs = minAvg * 1000.0 / RATE,
            maxAvgMs = maxAvg * 1000.0 / RATE,
            netDropped = jb.driftDroppedFrames - jb.driftInsertedFrames,
            corrections = jb.driftDroppedFrames + jb.driftInsertedFrames,
            outputFramesAfterWarmup = outputAfter,
            readsAfterWarmup = readsAfter,
            discontinuities = discontinuities,
        )
    }

    private companion object {
        const val RATE = 48_000
        const val FRAMES = 1024
        const val TARGET_MS = 80
        const val MAX_MS = 160
        const val BAND_MS = 20
        const val READS_PER_SECOND = RATE / FRAMES

        fun msToFrames(ms: Int): Int = RATE * ms / 1000
    }
}
