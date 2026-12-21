package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.live.audio.PcmSource
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 遊戲聲分路的開關（docs/28 §7.4、§8.1 第 4 點；R2-A 第 3 點）。 */
class GameAudioTapTest {

    private class FakeSource(val n: Int) : PcmSource {
        var closed = false
        override val sampleRate = 48_000
        override val channels = 2
        override fun read(dst: ByteBuffer): Int = 0
        override fun close() {
            closed = true
        }
    }

    private val opened = mutableListOf<FakeSource>()
    private var running = false
    private var nativeAvailable = true

    private val tap = GameAudioTap(
        open = { if (nativeAvailable) FakeSource(opened.size).also { opened += it } else null },
        liveRunning = { running },
    )

    private fun fake(): FakeSource? = tap.get() as FakeSource?

    @Test
    fun notOpenedUntilEngineReads() {
        // 一般串流（沒開播）：一場直播都沒有時 release 什麼都不做，原生分路從沒開過
        assertFalse(tap.release())
        assertTrue(opened.isEmpty())
    }

    @Test
    fun twoStreamsInOneHostSession_secondStillHasGameAudio() {
        running = true
        val first = assertNotNull(fake())
        assertSame(first, tap.get(), "同一場重複讀是同一條")

        // 第一場收完：分路關掉，熱路徑不再多寫
        running = false
        assertTrue(tap.release())
        assertTrue(first.closed)

        // 同一個主機會話再開一場：重開一條新的，而且是開著的
        running = true
        val second = assertNotNull(fake())
        assertNotSame(first, second)
        assertFalse(second.closed)
        assertEquals(2, opened.size)
    }

    @Test
    fun releaseSkippedWhileNextStreamAlreadyRunning() {
        running = true
        val first = assertNotNull(fake())
        // 主執行緒看到上一場的 Ended 才來關，但引擎已經開始下一場並拿走了這一條：不能關
        assertFalse(tap.release())
        assertFalse(first.closed)
        assertSame(first, tap.get())
    }

    @Test
    fun closeIsFinal() {
        running = true
        val first = assertNotNull(fake())
        tap.close()
        assertTrue(first.closed)
        assertNull(tap.get())
        running = false
        assertFalse(tap.release())
        tap.close()
        assertEquals(1, opened.size)
    }

    @Test
    fun nativeUnavailable_noRetryWithinOneStream() {
        nativeAvailable = false
        running = true
        assertNull(tap.get())
        nativeAvailable = true
        assertNull(tap.get(), "同一場不重試")
        // 下一場重新試一次
        running = false
        tap.release()
        running = true
        assertNotNull(fake())
    }
}
