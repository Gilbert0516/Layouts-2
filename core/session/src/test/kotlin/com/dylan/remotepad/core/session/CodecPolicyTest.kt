package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 編碼檔位的能力對照（02 §4）。
 *
 * 降級的組合比想像中多：裝置沒有 HEVC、有 HEVC 但沒有 Main10、有 Main10 但螢幕不支援 HDR10、
 * 遠端配置把 HEVC 關掉。每一種在使用者眼中的症狀都不一樣（黑畫面／顏色錯／只有聲音），
 * 而且都不是「按了就看得出來」的錯誤。
 */
class CodecPolicyTest {

    private val full = VideoCapability(h264 = true, hevc = true, hevcMain10 = true, displayHdr10 = true)
    private val noHevc = VideoCapability(h264 = true, hevc = false)
    private val hevcSdrOnly = VideoCapability(h264 = true, hevc = true, hevcMain10 = false, displayHdr10 = true)
    private val hevcMain10NoHdrDisplay = VideoCapability(h264 = true, hevc = true, hevcMain10 = true, displayHdr10 = false)

    @Test
    fun `h264 always plays as is`() {
        listOf(full, noHevc, hevcSdrOnly).forEach { capability ->
            val decision = CodecPolicy.resolve(VideoCodec.H264, capability)
            assertEquals(VideoCodec.H264, decision.codec)
            assertEquals(CodecFallback.NONE, decision.fallback)
            assertFalse(decision.downgraded)
        }
    }

    @Test
    fun `hevc plays when the device has it`() {
        val decision = CodecPolicy.resolve(VideoCodec.H265, full)
        assertEquals(VideoCodec.H265, decision.codec)
        assertFalse(decision.downgraded)
    }

    @Test
    fun `hevc falls back to h264 when the device cannot decode it`() {
        val decision = CodecPolicy.resolve(VideoCodec.H265, noHevc)
        assertEquals(VideoCodec.H264, decision.codec)
        assertEquals(CodecFallback.HEVC_UNAVAILABLE, decision.fallback)
    }

    @Test
    fun `hevc falls back when remote config turns it off`() {
        // 02 §15：HEVC 在特定機型上出問題時要能遠端關掉，不必等發版
        val decision = CodecPolicy.resolve(VideoCodec.H265, full, hevcEnabled = false)
        assertEquals(VideoCodec.H264, decision.codec)
        assertEquals(CodecFallback.HEVC_UNAVAILABLE, decision.fallback)
    }

    @Test
    fun `hdr needs both main10 and an hdr display`() {
        assertEquals(VideoCodec.H265_HDR, CodecPolicy.resolve(VideoCodec.H265_HDR, full).codec)

        // 解碼器只吃 Main8：降 HEVC（SDR），不是降 H.264——HEVC 本身還是比較好的
        val main8 = CodecPolicy.resolve(VideoCodec.H265_HDR, hevcSdrOnly)
        assertEquals(VideoCodec.H265, main8.codec)
        assertEquals(CodecFallback.HDR_UNAVAILABLE, main8.fallback)

        // 解碼器可以、螢幕不行：一樣降 SDR
        val noDisplay = CodecPolicy.resolve(VideoCodec.H265_HDR, hevcMain10NoHdrDisplay)
        assertEquals(VideoCodec.H265, noDisplay.codec)
        assertEquals(CodecFallback.HDR_UNAVAILABLE, noDisplay.fallback)
    }

    @Test
    fun `hdr drops all the way to h264 when hevc itself is unavailable`() {
        val decision = CodecPolicy.resolve(VideoCodec.H265_HDR, noHevc)
        assertEquals(VideoCodec.H264, decision.codec)
        assertEquals(CodecFallback.HEVC_UNAVAILABLE, decision.fallback)
    }

    @Test
    fun `a ps4 always streams h264 whatever the device can decode`() {
        // PS4 只送 H.264；不擋的話解碼器以 HEVC 開、收到 H.264，畫面一片黑（Reddit 回報，PS4 Slim）
        listOf(VideoCodec.H265, VideoCodec.H265_HDR).forEach { requested ->
            val decision = CodecPolicy.resolve(requested, full, isPs5 = false)
            assertEquals(VideoCodec.H264, decision.codec)
            assertEquals(CodecFallback.CONSOLE_UNSUPPORTED, decision.fallback)
        }
    }

    @Test
    fun `a ps4 with h264 requested is not a downgrade`() {
        val decision = CodecPolicy.resolve(VideoCodec.H264, full, isPs5 = false)
        assertEquals(CodecFallback.NONE, decision.fallback)
        assertFalse(decision.downgraded)
    }

    @Test
    fun `the console check comes before the device check`() {
        // 兩個都不行時要講主機那一條：換一支會解 HEVC 的手機也沒用，別讓使用者白換
        val decision = CodecPolicy.resolve(VideoCodec.H265, noHevc, isPs5 = false)
        assertEquals(CodecFallback.CONSOLE_UNSUPPORTED, decision.fallback)
    }

    @Test
    fun `an unknown capability only guarantees h264`() {
        val decision = CodecPolicy.resolve(VideoCodec.H265_HDR, VideoCapability.Unknown)
        assertEquals(VideoCodec.H264, decision.codec)
        assertTrue(decision.downgraded)
    }
}

/**
 * 能力資料本身的衍生結論。
 *
 * `canPlayHdr10` 是兩個條件的交集；只要寫成其中一個，症狀就是「畫面一片白」或「顏色灰掉」，
 * 而使用者不會知道那是 app 把 HDR 送給了不支援的螢幕。
 */
class VideoCapabilityTest {

    @Test
    fun `hdr requires hevc and main10 and an hdr display`() {
        assertTrue(VideoCapability(true, true, true, true).canPlayHdr10)
        assertFalse(VideoCapability(true, false, true, true).canPlayHdr10)
        assertFalse(VideoCapability(true, true, false, true).canPlayHdr10)
        assertFalse(VideoCapability(true, true, true, false).canPlayHdr10)
    }

    @Test
    fun `hevc playback only needs an hevc decoder`() {
        assertTrue(VideoCapability(true, true, false, false).canPlayHevc)
        assertFalse(VideoCapability(true, false, true, true).canPlayHevc)
    }

    @Test
    fun `unknown means h264 only`() {
        val unknown = VideoCapability.Unknown
        assertTrue(unknown.h264)
        assertFalse(unknown.canPlayHevc)
        assertFalse(unknown.canPlayHdr10)
    }
}
