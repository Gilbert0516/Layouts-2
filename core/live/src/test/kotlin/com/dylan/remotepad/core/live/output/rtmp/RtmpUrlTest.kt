package com.dylan.remotepad.core.live.output.rtmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RtmpUrlTest {

    private fun parse(s: String): RtmpUrl = assertNotNull(RtmpUrl.parse(s), "應該解析得了：$s")

    @Test
    fun `twitch`() {
        val u = parse("rtmp://live.twitch.tv/app")
        assertFalse(u.secure)
        assertEquals("live.twitch.tv", u.host)
        assertEquals(1935, u.port)
        assertEquals("app", u.app)
        assertEquals("rtmp://live.twitch.tv/app", u.tcUrl)
    }

    @Test
    fun `youtube rtmp and rtmps`() {
        val a = parse("rtmp://a.rtmp.youtube.com/live2")
        assertEquals("live2", a.app)
        assertEquals(1935, a.port)
        val b = parse("rtmps://a.rtmps.youtube.com:443/live2")
        assertTrue(b.secure)
        assertEquals(443, b.port)
        assertEquals("rtmps://a.rtmps.youtube.com:443/live2", b.tcUrl)
    }

    @Test
    fun `facebook trailing slash is dropped like ffmpeg`() {
        val u = parse("rtmps://live-api-s.facebook.com:443/rtmp/")
        assertEquals("rtmp", u.app)
        assertEquals("rtmps://live-api-s.facebook.com:443/rtmp", u.tcUrl)
    }

    @Test
    fun `kick without port defaults to 443 on rtmps`() {
        val u = parse("rtmps://fa723fc1b171.global-contribute.live-video.net/app/")
        assertEquals(443, u.port)
        assertEquals("app", u.app)
    }

    @Test
    fun `bilibili tiktok douyin style`() {
        assertEquals("live-bvc", parse("rtmp://live-push.bilivideo.com/live-bvc/").app)
        assertEquals("stage", parse("rtmp://push-rtmp-l11-va01.tiktokcdn.com/stage/").app)
        assertEquals("third", parse("rtmp://push-rtmp-f5.douyincdn.com/third").app)
    }

    @Test
    fun `multi level app and query stay in app and tcUrl`() {
        val a = parse("rtmp://example.com:1936/live/instance")
        assertEquals(1936, a.port)
        assertEquals("live/instance", a.app)
        assertEquals("rtmp://example.com:1936/live/instance", a.tcUrl)
        val b = parse("rtmp://example.com/app?token=abc&x=1")
        assertEquals("app?token=abc&x=1", b.app)
        assertEquals("rtmp://example.com/app?token=abc&x=1", b.tcUrl)
    }

    @Test
    fun `ipv6 user info case and whitespace`() {
        val v6 = parse("rtmp://[::1]:1935/live")
        assertEquals("::1", v6.host)
        assertEquals("rtmp://[::1]:1935/live", v6.tcUrl)
        assertEquals("example.com", parse("rtmp://user:pw@example.com/live").host)
        val upper = parse("  RTMPS://Example.com/Live  ")
        assertTrue(upper.secure)
        assertEquals("rtmps://Example.com/Live", upper.tcUrl)
    }

    @Test
    fun `rejects bad input`() {
        val bad = listOf(
            "", "live.twitch.tv/app", "http://example.com/app", "srt://example.com/app",
            "rtmp://example.com", "rtmp://example.com/", "rtmp:///app", "rtmp://:1935/app",
            "rtmp://example.com:abc/app", "rtmp://example.com:0/app", "rtmp://example.com:70000/app",
            "rtmp://example.com:/app", "rtmp://ex ample.com/app", "rtmp://::1/app", "rtmp://example.com/a b",
            "rtmp://[::1/app",
        )
        for (s in bad) assertNull(RtmpUrl.parse(s), "不該解析：'$s'")
    }

    @Test
    fun `toString never prints app or query`() {
        val u = parse("rtmp://example.com/app?token=supersecret")
        assertFalse(u.toString().contains("supersecret"))
        assertFalse(u.toString().contains("app"))
    }
}
