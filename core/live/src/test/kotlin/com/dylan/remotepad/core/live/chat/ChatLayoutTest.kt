package com.dylan.remotepad.core.live.chat

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 聊天疊加的排版：換行、長字切開、CJK 逐字斷、每則行數上限、由下往上排與擠掉。 */
class ChatLayoutTest {

    /** 每個 code point 寬 10（名字也一樣），算起來直觀。 */
    private val mono = TextMeasurer { text, _ -> text.codePointCount(0, text.length) * 10f }

    private fun lineTexts(lines: List<List<ChatRun>>) = lines.map { runs -> runs.joinToString("") { it.text } }

    @Test
    fun shortMessageOneLineWithNameRun() {
        val lines = ChatLayout.wrap("bob", "hello", maxWidth = 200f, maxLines = 4, measurer = mono)
        assertEquals(listOf("bob: hello"), lineTexts(lines))
        val runs = lines.single()
        assertEquals(ChatRun("bob:", 0f, name = true), runs[0])
        assertEquals(ChatRun(" hello", 40f, name = false), runs[1])
    }

    @Test
    fun wrapsAtSpaces() {
        // 寬 100 = 10 個字
        val lines = ChatLayout.wrap("bob", "aaa bbb ccc ddd", maxWidth = 100f, maxLines = 4, measurer = mono)
        assertEquals(listOf("bob: aaa", "bbb ccc", "ddd"), lineTexts(lines))
        lines.forEach { line -> assertTrue(line.sumOf { it.text.length } * 10 <= 100) }
    }

    @Test
    fun longWordIsSplit() {
        val lines = ChatLayout.wrap("", "x".repeat(25), maxWidth = 100f, maxLines = 4, measurer = mono)
        assertEquals(listOf("x".repeat(10), "x".repeat(10), "x".repeat(5)), lineTexts(lines))
    }

    @Test
    fun cjkBreaksAnywhere() {
        val lines = ChatLayout.wrap("", "今天的直播好好看喔大家晚安", maxWidth = 50f, maxLines = 4, measurer = mono)
        assertEquals(listOf("今天的直播", "好好看喔大", "家晚安"), lineTexts(lines))
    }

    @Test
    fun colonStaysWithName() {
        // 名字剛好塞滿一行時，冒號不能自己掉到下一行開頭
        val lines = ChatLayout.wrap("abcdefghi", "hey", maxWidth = 100f, maxLines = 4, measurer = mono)
        assertEquals("abcdefghi:", lineTexts(lines).first())
        assertTrue(lineTexts(lines).none { it.startsWith(":") })
    }

    @Test
    fun emojiZwjSequenceNotSplit() {
        val family = "👨‍👩‍👧"
        val pieces = ChatLayout.tokenize("hi $family!")
        assertTrue(family in pieces, pieces.toString())
    }

    @Test
    fun maxLinesWithEllipsis() {
        val lines = ChatLayout.wrap("", (1..20).joinToString(" ") { "word" }, maxWidth = 100f, maxLines = 2, measurer = mono)
        assertEquals(2, lines.size)
        assertTrue(lineTexts(lines).last().endsWith(ChatLayout.ELLIPSIS))
        assertTrue(lines.last().sumOf { it.text.length } * 10 <= 100)
    }

    private val spec = ChatLayout.Spec(width = 220f, height = 100f, padding = 10f, lineHeight = 20f, messageGap = 0f, maxLinesPerMessage = 4)

    @Test
    fun bottomUpNewestLast() {
        val entries = listOf(OverlayEntry("a", 0, "one"), OverlayEntry("b", 0, "two"))
        val r = ChatLayout.layout(entries, spec, mono)
        assertEquals(listOf(0, 1), r.lines.map { it.entryIndex })
        // 最新那一則貼著底部內距
        assertEquals(100f - 10f - 20f, r.lines.last().top)
        assertEquals(r.lines.first().top - 10f, r.contentTop)
    }

    @Test
    fun oldOnesPushedOutWhole() {
        // 可用高度 80 = 4 行
        val entries = listOf(
            OverlayEntry("old", 0, "x"),
            OverlayEntry("mid", 0, "aaaa bbbb cccc dddd eeee"), // 寬 200：名字＋內文要 2 行
            OverlayEntry("new", 0, "aaaa bbbb cccc dddd eeee"),
        )
        val r = ChatLayout.layout(entries, spec, mono)
        // mid 與 new 各 2 行剛好 4 行，old 整則擠掉（不畫半則）
        assertEquals(setOf(1, 2), r.lines.map { it.entryIndex }.toSet())
        assertTrue(r.lines.first().top >= 10f)
    }

    @Test
    fun hugeSingleMessageKeepsItsLastLines() {
        val tall = spec.copy(height = 50f, maxLinesPerMessage = 10) // 可用 30 = 1 行
        val r = ChatLayout.layout(listOf(OverlayEntry("n", 0, "aaaa bbbb cccc dddd eeee ffff gggg")), tall, mono)
        assertEquals(1, r.lines.size)
        assertTrue(r.lines.single().top >= 10f)
    }

    @Test
    fun emptyGivesNoContent() {
        val r = ChatLayout.layout(emptyList(), spec, mono)
        assertTrue(r.lines.isEmpty())
        assertNull(r.contentTop)
    }
}
