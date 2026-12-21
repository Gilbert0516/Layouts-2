package com.dylan.remotepad.core.live.audio

import com.dylan.remotepad.core.session.RemoteSession
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MixMathTest {

    // ---- GainRamp ----

    @Test
    fun gainRampMovesLinearlyAndLandsOnTarget() {
        val ramp = GainRamp(0f, rampSamples = 4)
        ramp.setTarget(1f)
        val values = List(6) { ramp.next() }
        assertEquals(0.25f, values[0], 1e-6f)
        assertEquals(0.5f, values[1], 1e-6f)
        assertEquals(0.75f, values[2], 1e-6f)
        assertEquals(1f, values[3])
        assertEquals(1f, values[5])
    }

    @Test
    fun gainRampRetargetMidwayStartsFromCurrent() {
        val ramp = GainRamp(1f, rampSamples = 10)
        ramp.setTarget(0f)
        repeat(5) { ramp.next() }
        assertEquals(0.5f, ramp.current, 1e-5f)
        ramp.setTarget(1f)
        // 從 0.5 走回 1，10 個取樣，每步 0.05：沒有跳變
        assertEquals(0.55f, ramp.next(), 1e-5f)
        repeat(9) { ramp.next() }
        assertEquals(1f, ramp.current)
    }

    @Test
    fun gainRampSameTargetDoesNotRestart() {
        val ramp = GainRamp(0f, rampSamples = 4)
        ramp.setTarget(1f)
        ramp.next()
        ramp.setTarget(1f)
        ramp.next()
        assertEquals(0.5f, ramp.current, 1e-6f)
    }

    // ---- StereoLimiter ----

    @Test
    fun limiterLeavesQuietSignalUntouched() {
        val limiter = StereoLimiter(48_000)
        val buf = FloatArray(200) { i -> 0.5f * sin(i / 10.0).toFloat() }
        val copy = buf.copyOf()
        limiter.process(buf, 100)
        assertTrue(buf.contentEquals(copy))
        assertEquals(1f, limiter.gain)
    }

    @Test
    fun limiterNeverExceedsThresholdAndRecovers() {
        val limiter = StereoLimiter(48_000)
        // 兩路都滿刻度相加：峰值約 1.8，硬切的話會削平
        val loud = FloatArray(4800 * 2) { i -> 1.8f * sin(i / 2 / 7.0).toFloat() }
        limiter.process(loud, 4800)
        assertTrue(loud.all { abs(it) <= limiter.threshold + 1e-6f })
        assertTrue(limiter.gain < 0.6f)

        // 之後安靜下來，增益慢慢放回 1（150ms release，跑 1 秒）
        val quiet = FloatArray(48_000 * 2) { 0.1f }
        limiter.process(quiet, 48_000)
        assertTrue(limiter.gain > 0.99f, "gain ${limiter.gain}")
    }

    @Test
    fun limiterKeepsWaveShapeInsteadOfClipping() {
        val limiter = StereoLimiter(48_000)
        // 一段固定的大訊號：壓完之後各取樣之間的比例不變（整段一起變小聲，不是削頂）
        val buf = FloatArray(2000) { i -> if (i % 2 == 0) 1.5f * sin(i / 2 / 5.0).toFloat() else 0f }
        limiter.process(buf, 1000)
        val a = buf[2 * 900]
        val b = buf[2 * 901]
        val ra = 1.5f * sin(900 / 5.0).toFloat()
        val rb = 1.5f * sin(901 / 5.0).toFloat()
        if (abs(ra) > 0.1f && abs(rb) > 0.1f) assertEquals(ra / rb, a / b, 0.05f)
    }

    // ---- PeakMeter ----

    @Test
    fun peakMeterHoldsMaxAndDecays() {
        val meter = PeakMeter(decayPerFrame = 0.5f)
        meter.update(0.8f)
        assertEquals(0.8f, meter.level)
        meter.update(0.1f)
        assertEquals(0.4f, meter.level, 1e-6f)
        meter.update(2f)
        assertEquals(1f, meter.level)
    }

    // ---- StereoResampler ----

    private fun collect(resampler: StereoResampler, src: ShortArray, frames: Int, into: MutableList<Short>) {
        resampler.process(src, frames) { data, n -> for (i in 0 until n * 2) into.add(data[i]) }
    }

    @Test
    fun monoSameRateIsDuplicatedToStereo() {
        val r = StereoResampler(48_000, chunkFrames = 3)
        r.configure(48_000, 1)
        val out = mutableListOf<Short>()
        collect(r, shortArrayOf(1, 2, 3, 4, 5), 5, out)
        assertEquals(listOf<Short>(1, 1, 2, 2, 3, 3, 4, 4, 5, 5), out)
    }

    @Test
    fun stereoSameRatePassesThroughAndExtraChannelsAreDropped() {
        val r = StereoResampler(48_000)
        r.configure(48_000, 2)
        val out = mutableListOf<Short>()
        collect(r, shortArrayOf(1, -1, 2, -2), 2, out)
        assertEquals(listOf<Short>(1, -1, 2, -2), out)

        r.configure(48_000, 4)
        out.clear()
        collect(r, shortArrayOf(1, 2, 3, 4, 5, 6, 7, 8), 2, out)
        assertEquals(listOf<Short>(1, 2, 5, 6), out)
    }

    @Test
    fun upsamplingInterpolatesAndKeepsRateAcrossChunks() {
        val r = StereoResampler(48_000)
        r.configure(24_000, 1)
        val out = mutableListOf<Short>()
        // 0, 100, 200, ...：線性內插後應該是 0, 50, 100, 150, ...
        val src = ShortArray(100) { (it * 100).toShort() }
        // 切成不規則的幾塊，接縫不能多或少一個取樣
        collect(r, src.copyOfRange(0, 7), 7, out)
        collect(r, src.copyOfRange(7, 40), 33, out)
        collect(r, src.copyOfRange(40, 100), 60, out)
        val left = out.filterIndexed { i, _ -> i % 2 == 0 }
        // 輸入 100 個取樣、跨 99 段，每段 2 個輸出
        assertEquals(198, left.size)
        left.forEachIndexed { i, v -> assertEquals(i * 50, v.toInt(), "at $i") }
    }

    @Test
    fun downsamplingProducesExpectedCount() {
        val r = StereoResampler(48_000)
        r.configure(96_000, 2)
        val out = mutableListOf<Short>()
        val src = ShortArray(2000 * 2) { (it / 2).toShort() }
        collect(r, src, 2000, out)
        val frames = out.size / 2
        assertTrue(frames in 999..1000, "frames $frames")
        assertEquals(0, out[0].toInt())
        assertEquals(2, out[2].toInt())
    }

    @Test
    fun configureWithNewFormatResetsInterpolationState() {
        val r = StereoResampler(48_000)
        r.configure(24_000, 1)
        collect(r, shortArrayOf(1000), 1, mutableListOf())
        r.configure(48_000, 1)
        val out = mutableListOf<Short>()
        collect(r, shortArrayOf(7), 1, out)
        assertEquals(listOf<Short>(7, 7), out)
    }

    // ---- AudioPtsClock ----

    @Test
    fun ptsFollowsSampleCountFromAnchor() {
        val clock = AudioPtsClock(48_000, 1024)
        clock.start(5_000_000_000L)
        assertEquals(5_000_000L, clock.onFrameMixed())
        assertEquals(5_000_000L + 21_333L, clock.onFrameMixed())
        // 第 375 幀剛好是 8 秒（375 × 1024 = 384000 = 8 × 48000），整數推算沒有累積誤差
        assertEquals(5_000_000L + 8_000_000L, clock.inputPtsUs(375))
    }

    @Test
    fun framesDueTracksWallClockForCatchUpAndWait() {
        val clock = AudioPtsClock(48_000, 1024)
        val anchor = 1_000_000_000L
        clock.start(anchor)
        // 第一幀在 21.33ms 時才算滿
        assertEquals(0, clock.framesDue(anchor + 21_000_000L))
        assertEquals(1, clock.framesDue(anchor + 21_400_000L))
        // 卡了 100ms：該補 4 幀
        assertEquals(4, clock.framesDue(anchor + 100_000_000L))
        repeat(4) { clock.onFrameMixed() }
        assertEquals(0, clock.framesDue(anchor + 100_000_000L))
        // 下一幀的時刻：第 5 幀滿的時候 = 5 × 1024 / 48000 秒
        assertEquals(anchor + 106_666_666L, clock.nextDueNanos())
        // 牆上時間早於錨點（不會發生，但不能回負數）
        assertEquals(0, clock.framesDue(anchor - 1))
    }

    @Test
    fun outputPtsSubtractsPrimingAndLatencyCompensation() {
        val clock = AudioPtsClock(48_000, 1024, latencyCompensationUs = 80_000L)
        clock.start(10_000_000_000L)
        val first = clock.inputPtsUs(0)
        assertEquals(10_000_000L - 80_000L, first)
        // 輸出第 0 幀是 priming：比第一個輸入早 2048 取樣
        assertEquals(first - 42_666L, clock.outputPtsUs(0, 2048))
        // 輸出第 2 幀對應輸入第 0 幀
        assertEquals(first, clock.outputPtsUs(2, 2048))
        assertEquals(clock.inputPtsUs(10), clock.outputPtsUs(12, 2048))
    }

    @Test
    fun ptsMathDoesNotOverflowOnLongSessions() {
        val clock = AudioPtsClock(48_000, 1024)
        clock.start(Long.MAX_VALUE / 4)
        // 100 小時剛好是 16,875,000 幀
        val frames = 100L * 3600 * 48_000 / 1024
        assertEquals(clock.inputPtsUs(0) + 360_000_000_000L, clock.inputPtsUs(frames))
        // 1 小時後該混的幀數
        assertEquals(3600L * 48_000 / 1024, clock.framesDue(Long.MAX_VALUE / 4 + 3_600_000_000_000L))
    }

    // ---- SessionPcmSource ----

    @Test
    fun sessionPcmSourceDelegatesToTap() {
        var closed = false
        val tap = object : RemoteSession.AudioTap {
            override val sampleRate: Int get() = 48_000
            override val channels: Int get() = 2
            override fun read(dst: ByteBuffer): Int {
                dst.putShort(1).putShort(2)
                return 4
            }
            override fun close() {
                closed = true
            }
        }
        val source = SessionPcmSource(tap)
        assertEquals(48_000, source.sampleRate)
        assertEquals(2, source.channels)
        val buf = ByteBuffer.allocate(16)
        assertEquals(4, source.read(buf))
        assertEquals(4, buf.position())
        source.close()
        assertTrue(closed)
    }
}
