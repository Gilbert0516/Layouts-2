package com.dylan.remotepad.core.live.output.mp4

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MuxTimelineTest {

    @Test
    fun `starts at first keyframe and drops earlier audio`() {
        val t = MuxTimeline()
        assertEquals(-1, t.audio(1_000))
        assertEquals(-1, t.video(1_000, keyFrame = false))
        assertEquals(0, t.video(5_000, keyFrame = true))
        assertEquals(-1, t.audio(4_999))
        assertEquals(1, t.audio(5_001))
        assertEquals(33_333, t.video(38_333, keyFrame = false))
        assertEquals(33_333, t.durationUs)
    }

    @Test
    fun `non increasing timestamps are nudged by one microsecond per track`() {
        val t = MuxTimeline()
        t.video(0, keyFrame = true)
        assertEquals(1, t.video(0, keyFrame = false))
        assertEquals(2, t.video(-10, keyFrame = false))
        assertEquals(100, t.video(100, keyFrame = false))
        assertEquals(10, t.audio(10))
        assertEquals(11, t.audio(10))
        assertEquals(12, t.audio(5))
    }
}

class ReplayRingTest {

    private fun v(ms: Long, key: Boolean = false, size: Int = 1000) = ReplayRing.Sample(true, ByteArray(size), ms * 1000, key)
    private fun a(ms: Long, size: Int = 100) = ReplayRing.Sample(false, ByteArray(size), ms * 1000, false)

    @Test
    fun `no keyframe means nothing to save`() {
        val r = ReplayRing(windowUs = 10_000_000, maxBytes = Long.MAX_VALUE)
        r.add(v(0))
        r.add(a(0))
        assertNull(r.snapshot())
    }

    @Test
    fun `keeps window from the last keyframe at or before newest minus window`() {
        val r = ReplayRing(windowUs = 5_000_000, maxBytes = Long.MAX_VALUE)
        // 30 fps，每 2 秒一張關鍵影格，共 12 秒；音訊 20ms 一幀、比視訊早到 50ms
        for (i in 0 until 360) {
            val ms = i * 1000L / 30
            r.add(a(ms + 50))
            r.add(v(ms, key = i % 60 == 0))
        }
        val snap = assertNotNull(r.snapshot())
        val head = snap.first()
        assertTrue(head.video && head.keyFrame)
        // 最新是音訊的 12016ms，往回 5 秒 = 7016ms；最後一張不晚於它的關鍵影格在 6000ms
        assertEquals(6_000_000, head.ptsUs)
        assertTrue(snap.none { !it.video && it.ptsUs < head.ptsUs })
        // 依 PTS 交錯
        assertEquals(snap.map { it.ptsUs }.sorted(), snap.map { it.ptsUs })
        assertTrue(r.spanUs in 5_000_000..7_000_000)
    }

    @Test
    fun `memory cap shortens the window one gop at a time`() {
        // 每張 10 KB、30 fps → 每 GOP（2 秒）約 600 KB；上限 1.3 MB 只留得下兩個 GOP
        val r = ReplayRing(windowUs = 30_000_000, maxBytes = 1_300_000)
        for (i in 0 until 300) r.add(v(i * 1000L / 30, key = i % 60 == 0, size = 10_000))
        assertTrue(r.bytes <= 1_300_000)
        val snap = assertNotNull(r.snapshot())
        assertEquals(6_000_000, snap.first().ptsUs)
    }

    @Test
    fun `a single gop over the cap clears everything instead of growing`() {
        val r = ReplayRing(windowUs = 30_000_000, maxBytes = 50_000)
        for (i in 0 until 100) r.add(v(i * 33L, key = i == 0, size = 1_000))
        assertTrue(r.bytes <= 50_000)
    }

    @Test
    fun `audio before any keyframe is bounded and clear resets`() {
        val r = ReplayRing(windowUs = 1_000_000, maxBytes = Long.MAX_VALUE)
        for (i in 0 until 500) r.add(a(i * 20L))
        assertTrue(r.spanUs <= 1_000_000)
        r.clear()
        assertEquals(0, r.bytes)
        assertNull(r.snapshot())
    }
}

class RecordingNameTest {
    @Test
    fun `sanitize keeps readable names`() {
        assertEquals("Relaypad 2026-11-16 21.30", RecordingStorage.sanitize("Relaypad 2026-11-16 21.30"))
        assertEquals("a_b_c", RecordingStorage.sanitize("a/b:c"))
        assertEquals("Relaypad", RecordingStorage.sanitize("  ..  "))
        assertEquals("直播_回放", RecordingStorage.sanitize("直播*回放"))
    }
}

class RecordingRulesTest {

    @Test
    fun `size limit only applies up to api 30`() {
        val limit = RecordingRules.LEGACY_SIZE_LIMIT_BYTES
        // 留給 moov 與容器開銷的餘裕：上限要明顯小於 4 GiB
        assertTrue(limit in 3_500_000_000L until (4L shl 30) - 200_000_000L)
        assertTrue(RecordingRules.overSizeLimit(26, limit))
        assertTrue(RecordingRules.overSizeLimit(30, limit + 1))
        kotlin.test.assertFalse(RecordingRules.overSizeLimit(30, limit - 1))
        kotlin.test.assertFalse(RecordingRules.overSizeLimit(31, limit * 2))
        kotlin.test.assertFalse(RecordingRules.overSizeLimit(36, Long.MAX_VALUE))
    }

    @Test
    fun `a file needs samples on both tracks to be kept`() {
        assertTrue(RecordingRules.hasPlayableTracks(began = true, videoSamples = 1, audioSamples = 1))
        // 很短的錄影：關鍵影格剛到就停，音訊一幀都還沒進
        kotlin.test.assertFalse(RecordingRules.hasPlayableTracks(began = true, videoSamples = 3, audioSamples = 0))
        kotlin.test.assertFalse(RecordingRules.hasPlayableTracks(began = true, videoSamples = 0, audioSamples = 5))
        kotlin.test.assertFalse(RecordingRules.hasPlayableTracks(began = false, videoSamples = 0, audioSamples = 0))
    }
}
