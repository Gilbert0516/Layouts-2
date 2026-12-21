package com.dylan.remotepad.core.copilot.guide

import org.junit.Test
import kotlin.test.assertEquals

class SseParserTest {

    private fun feedAll(vararg chunks: String): List<SseEvent> {
        val parser = SseParser()
        return chunks.flatMap { parser.feed(it) } + parser.finish()
    }

    @Test
    fun splitInsideDataField() {
        val events = feedAll("event: a\nda", "ta: {\"x\"", ":1}\n\n")
        assertEquals(listOf(SseEvent("a", "{\"x\":1}")), events)
    }

    @Test
    fun splitInsideBlankLineSeparator() {
        val parser = SseParser()
        val first = parser.feed("data: one\n")
        val second = parser.feed("\ndata: two\n\n")
        assertEquals(emptyList(), first)
        assertEquals(listOf(SseEvent(null, "one"), SseEvent(null, "two")), second)
    }

    @Test
    fun crlfSplitAcrossChunks() {
        val events = feedAll("data: a\r", "\n\r\n", "data: b\r\n\r\n")
        assertEquals(listOf(SseEvent(null, "a"), SseEvent(null, "b")), events)
    }

    @Test
    fun multiLineDataJoinedWithNewline() {
        assertEquals(listOf(SseEvent("m", "line1\nline2")), feedAll("event: m\ndata: line1\ndata: line2\n\n"))
    }

    @Test
    fun commentsIdRetryIgnored() {
        val events = feedAll(": keep-alive\nid: 7\nretry: 100\ndata: x\n\n: ping\n\n")
        assertEquals(listOf(SseEvent(null, "x")), events)
    }

    @Test
    fun eventWithoutDataDropped() {
        assertEquals(emptyList(), feedAll("event: ping\n\n"))
    }

    @Test
    fun doneMarkerArrivesAsData() {
        val events = feedAll("data: {\"a\":1}\n\ndata: [DONE]\n\n")
        assertEquals(SseParser.DONE, events.last().data)
    }

    @Test
    fun trailingEventWithoutBlankLineFlushedOnFinish() {
        assertEquals(listOf(SseEvent(null, "tail")), feedAll("data: tail"))
    }
}
