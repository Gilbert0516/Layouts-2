package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

class FreeTierCapTest {

    private val pro = object : ProStateProvider { override val isPro: Boolean = true }

    @Test
    fun `parse accepts the documented formats`() {
        assertEquals(FreeTierCap(VideoResolution.RES_720P, 30), FreeTierCap.parse("720p30"))
        assertEquals(FreeTierCap(VideoResolution.RES_1080P, 60), FreeTierCap.parse(" 1080P60 "))
        assertEquals(FreeTierCap(VideoResolution.RES_540P, 30), FreeTierCap.parse("540p30"))
    }

    @Test
    fun `parse falls back to default on garbage`() {
        for (bad in listOf(null, "", "4k", "720p", "720p25", "999p30", "abc")) {
            assertEquals(FreeTierCap.Default, FreeTierCap.parse(bad), "input=$bad")
        }
    }

    @Test
    fun `cap widens the free tier when remote config allows when gated`() {
        val wanted = VideoProfile(1920, 1080, 60, 15000, VideoCodec.H265)
        // 免費層只在畫質收費時才存在（17 D10），所以明確傳全部收費的目錄
        val relaxed = StreamPolicy.enforce(wanted, ProStateProvider.Free, FreeTierCap.parse("1080p60"), ProGates.All)
        assertEquals(1920, relaxed.width)
        assertEquals(60, relaxed.maxFps)
        assertEquals(VideoCodec.H264, relaxed.codec, "codec stays H264 on the free tier")
        val strict = StreamPolicy.enforce(wanted, ProStateProvider.Free, FreeTierCap.parse("540p30"), ProGates.All)
        assertEquals(960, strict.width)
        assertEquals(30, strict.maxFps)
        assertEquals(6000, strict.bitrateKbps)
    }

    @Test
    fun `pro users are never capped even when gated`() {
        val wanted = VideoProfile(1920, 1080, 60, 15000, VideoCodec.H265)
        assertEquals(wanted, StreamPolicy.enforce(wanted, pro, FreeTierCap.parse("360p30"), ProGates.All))
    }
}
