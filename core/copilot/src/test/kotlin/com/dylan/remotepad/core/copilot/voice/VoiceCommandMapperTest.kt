package com.dylan.remotepad.core.copilot.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandMapperTest {

    private val keywords = mapOf(
        VoiceCommandId.MAP to listOf("open the map", "map", "打開地圖", "地圖"),
        VoiceCommandId.PAUSE to listOf("pause", "暫停"),
        VoiceCommandId.SCREENSHOT to listOf("screenshot", "截圖"),
        VoiceCommandId.HOME to listOf("go home", "PS鍵"),
        VoiceCommandId.MIC to listOf("mute", "unmute", "靜音", "取消靜音"),
        VoiceCommandId.DESCRIBE to listOf("唸給我聽"),
    )

    private fun mapper(bindings: VoiceBindings = VoiceBindings.DEFAULT) = VoiceCommandMapper(keywords, bindings)

    @Test
    fun exactKeywordHits() {
        assertEquals(VoiceCommandId.MAP, mapper().match("打開地圖"))
        assertEquals(VoiceCommandId.PAUSE, mapper().match("pause"))
    }

    @Test
    fun punctuationAndSpacesAreIgnored() {
        assertEquals(VoiceCommandId.MAP, mapper().match("  Open the map! "))
        assertEquals(VoiceCommandId.SCREENSHOT, mapper().match("截圖。"))
    }

    @Test
    fun keywordWithFewExtraCharactersHits() {
        // 「幫我打開地圖吧」比「打開地圖」多 3 個字
        assertEquals(VoiceCommandId.MAP, mapper().match("幫我打開地圖吧"))
        assertEquals(VoiceCommandId.PAUSE, mapper().match("pause it"))
    }

    @Test
    fun tooLongUtteranceFallsThroughToModel() {
        assertNull(mapper().match("這個地圖上的紅點到底是什麼意思"))
        assertNull(mapper().match("how do I pause the boss fight timer"))
    }

    @Test
    fun disabledCommandIsSkipped() {
        val bindings = VoiceBindings.DEFAULT.withEntry(VoiceCommandId.MAP, VoiceBindingEntry(enabled = false))
        assertNull(mapper(bindings).match("打開地圖"))
        assertEquals(VoiceCommandId.PAUSE, mapper(bindings).match("暫停"))
    }

    @Test
    fun userSynonymHits() {
        val bindings = VoiceBindings.DEFAULT.withEntry(VoiceCommandId.SHARE, VoiceBindingEntry(synonyms = listOf("錄一段")))
        assertEquals(VoiceCommandId.SHARE, mapper(bindings).match("錄一段"))
        assertNull(mapper().match("錄一段"))
    }

    @Test
    fun fullWidthIsFoldedToHalfWidth() {
        assertEquals(VoiceCommandId.HOME, mapper().match("按ＰＳ鍵"))
        assertEquals(VoiceCommandId.PAUSE, mapper().match("ＰＡＵＳＥ"))
    }

    @Test
    fun caseIsIgnored() {
        assertEquals(VoiceCommandId.HOME, mapper().match("GO HOME"))
        assertEquals(VoiceCommandId.HOME, mapper().match("按ps鍵"))
    }

    @Test
    fun blankUtteranceMatchesNothing() {
        assertNull(mapper().match(""))
        assertNull(mapper().match("  ，。！ "))
    }

    @Test
    fun longestKeywordWins() {
        // 「幫我打開地圖」同時包含 map 的「打開地圖」與 pause 的同義詞「開地」：取最長的
        val bindings = VoiceBindings.DEFAULT.withEntry(VoiceCommandId.PAUSE, VoiceBindingEntry(synonyms = listOf("開地")))
        assertEquals(VoiceCommandId.MAP, mapper(bindings).match("幫我打開地圖"))
    }

    @Test
    fun shortKeywordNeedsShortUtterance() {
        // 「地圖」只有 2 個字：最多容忍到 6 個字
        assertEquals(VoiceCommandId.MAP, mapper().match("地圖給我看"))
        assertNull(mapper().match("地圖右上角那個是"))
        assertEquals(VoiceCommandId.DESCRIBE, mapper().match("唸給我聽"))
    }

    @Test
    fun normalizeKeepsCombiningMarks() {
        // 泰文母音記號（Mn）不能被當成標點刪掉
        assertEquals("แผนที่", VoiceCommandMapper.normalize("แผนที่"))
    }
}
