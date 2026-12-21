package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.media.DecoderStats
import com.dylan.remotepad.core.session.SessionStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 效能疊層的數字（01 §4.3、02 §4）。
 *
 * 這些格式化看起來很瑣碎，但它們是使用者判斷「要怪網路還是怪手機」的唯一依據：
 * 位元率顯示成 0、丟包率顯示成 0.0%、渲染耗時沒量到卻顯示 0.0 ms——三個都會導出錯誤結論。
 */
class StreamStatsFormatTest {

    @Test
    fun `bitrate switches to mbps at a thousand`() {
        assertEquals("12.0 Mbps", StreamStatsFormat.bitrate(12_000))
        assertEquals("1.0 Mbps", StreamStatsFormat.bitrate(1_000))
        assertEquals("999 kbps", StreamStatsFormat.bitrate(999))
        assertEquals("2.5 Mbps", StreamStatsFormat.bitrate(2_500))
    }

    @Test
    fun `an unmeasured bitrate is a dash not a zero`() {
        // 顯示 0 會讓人以為網路斷了；「還沒量到」與「量到 0」是不同的事
        assertEquals("—", StreamStatsFormat.bitrate(0))
        assertEquals("—", StreamStatsFormat.bitrate(-1))
    }

    @Test
    fun `packet loss has three distinct readings`() {
        assertEquals("0%", StreamStatsFormat.loss(0.0))
        // 有小數但很小時不要進位成 0.0%：那看起來像沒問題
        assertEquals("<0.1%", StreamStatsFormat.loss(0.04))
        assertEquals("1.2%", StreamStatsFormat.loss(1.23))
    }

    @Test
    fun `milliseconds hide the unmeasured case`() {
        assertEquals("—", StreamStatsFormat.millis(0.0))
        assertEquals("16.7 ms", StreamStatsFormat.millis(16.66))
    }

    @Test
    fun `rtt and fps hide the unmeasured case`() {
        assertEquals("—", StreamStatsFormat.rtt(0))
        assertEquals("24 ms", StreamStatsFormat.rtt(24))
        assertEquals("—", StreamStatsFormat.fps(0))
        assertEquals("60", StreamStatsFormat.fps(60))
    }

    @Test
    fun `numbers always use a dot as the decimal separator`() {
        // 疊層是給人對照設定的（例如位元率設定值寫 15 Mbps），
        // 德語系把 12.0 寫成 12,0 會讓人對不起來
        assertEquals("12.0 Mbps", StreamStatsFormat.bitrate(12_000))
        assertTrue(StreamStatsFormat.millis(8.25).contains('.'))
    }
}

/** 兩份統計怎麼組出疊層要的數字。 */
class StreamStatsTest {

    @Test
    fun `fps falls back to the requested value before the decoder reports one`() {
        // 剛連上的一秒內解碼器還沒算出 fps，顯示 0 會讓人以為沒畫面
        val stats = StreamStats.of(
            width = 1920,
            height = 1080,
            codec = "HEVC",
            decoder = DecoderStats(outputFps = 0),
            session = null,
            fallbackFps = 60,
        )
        assertEquals(60, stats.fps)
        assertEquals("1920×1080 HEVC", stats.format)
    }

    @Test
    fun `decoder fps wins once it is measured`() {
        val stats = StreamStats.of(
            width = 1280,
            height = 720,
            codec = "H.264",
            decoder = DecoderStats(outputFps = 58),
            session = null,
            fallbackFps = 60,
        )
        assertEquals(58, stats.fps)
    }

    @Test
    fun `a missing session sample leaves the network numbers empty`() {
        val stats = StreamStats.of(
            width = 1280,
            height = 720,
            codec = "H.264",
            decoder = DecoderStats(averageDecodeMs = 4.0),
            session = null,
            fallbackFps = 30,
        )
        assertEquals(0, stats.bitrateKbps)
        assertEquals(0, stats.rttMs)
        assertEquals(0.0, stats.packetLossPercent)
        assertFalse(stats.hasRenderTime)
    }

    @Test
    fun `loss ratio becomes a percentage`() {
        val stats = StreamStats.of(
            width = 1280,
            height = 720,
            codec = "H.264",
            decoder = DecoderStats(),
            session = SessionStats(rttMs = 24, bitrateKbps = 12_000, packetsReceived = 990, packetsLost = 10),
            fallbackFps = 30,
        )
        assertEquals(1.0, stats.packetLossPercent, 0.001)
        assertEquals("1.0%", StreamStatsFormat.loss(stats.packetLossPercent))
    }

    @Test
    fun `a render time of zero means not measured`() {
        // 沒開量測時渲染耗時是 0，UI 要靠 hasRenderTime 決定整列不顯示，
        // 而不是畫成「0.0 ms」讓人以為渲染是免費的
        val measured = StreamStats.of(
            width = 1280,
            height = 720,
            codec = "H.264",
            decoder = DecoderStats(averageRenderMs = 6.5),
            session = null,
            fallbackFps = 30,
        )
        assertTrue(measured.hasRenderTime)
    }
}

/**
 * 總延遲與分級（15 §2.5 第 4 點）。
 *
 * 這一行是疊層上唯一「替使用者下判斷」的東西，所以分界值必須釘死在測試裡：
 * 60 與 100 兩個邊界一旦滑掉，同一條網路今天綠明天黃，數字就沒有參考價值了。
 */
class StreamLatencyTest {

    private fun stats(rtt: Int = 0, decode: Double = 0.0, render: Double = 0.0) = StreamStats(
        width = 1280,
        height = 720,
        fps = 60,
        bitrateKbps = 12_000,
        rttMs = rtt,
        packetLossPercent = 0.0,
        packetsLost = 0L,
        decodeMs = decode,
        renderMs = render,
        codec = "H.264",
    )

    @Test
    fun `total is rtt plus decode plus render, rounded`() {
        assertEquals(30, StreamLatency.totalLatencyMs(stats(rtt = 20, decode = 6.4, render = 3.2)))
        // 只量到一部分時仍然給和，不是整行不顯示
        assertEquals(20, StreamLatency.totalLatencyMs(stats(rtt = 20)))
        assertEquals(7, StreamLatency.totalLatencyMs(stats(decode = 6.5)))
    }

    @Test
    fun `negative or unmeasured parts count as zero`() {
        assertEquals(0, StreamLatency.totalLatencyMs(stats(rtt = -5, decode = -1.0)))
        assertFalse(StreamLatency.hasValue(stats()))
        assertTrue(StreamLatency.hasValue(stats(render = 0.5)))
    }

    @Test
    fun `grade boundaries are 60 and 100 inclusive on the fair side`() {
        assertEquals(LatencyGrade.GOOD, StreamLatency.grade(0))
        assertEquals(LatencyGrade.GOOD, StreamLatency.grade(59))
        assertEquals(LatencyGrade.FAIR, StreamLatency.grade(60))
        assertEquals(LatencyGrade.FAIR, StreamLatency.grade(100))
        assertEquals(LatencyGrade.POOR, StreamLatency.grade(101))
    }
}
