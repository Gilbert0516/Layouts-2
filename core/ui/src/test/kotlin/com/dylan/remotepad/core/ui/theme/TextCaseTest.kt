package com.dylan.remotepad.core.ui.theme

import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 大寫與字距的多語言規則（05 §4.3）。
 */
class TextCaseTest {

    private val english = Locale.forLanguageTag("en-US")
    private val german = Locale.forLanguageTag("de-DE")
    private val traditionalChinese = Locale.forLanguageTag("zh-TW")
    private val japanese = Locale.forLanguageTag("ja-JP")
    private val arabic = Locale.forLanguageTag("ar")

    @Test
    fun `拉丁語系轉大寫`() {
        assertEquals("WAKE", TextCase.displayCase("Wake", english))
        assertEquals("VERBINDEN", TextCase.displayCase("Verbinden", german))
    }

    @Test
    fun `中日阿語不轉大寫`() {
        assertEquals("喚醒主機", TextCase.displayCase("喚醒主機", traditionalChinese))
        assertEquals("スリープ解除", TextCase.displayCase("スリープ解除", japanese))
        assertEquals("تنشيط", TextCase.displayCase("تنشيط", arabic))
    }

    @Test
    fun `關閉大寫時原樣回傳`() {
        assertEquals("Wake", TextCase.displayCase("Wake", english, uppercase = false))
    }

    @Test
    fun `中日阿語字距歸零`() {
        listOf(traditionalChinese, japanese, arabic).forEach { locale ->
            assertEquals(
                "「${locale.language}」的字距沒有歸零",
                0.sp,
                TextCase.letterSpacing(2.sp, locale),
            )
        }
    }

    @Test
    fun `拉丁語系保留字距`() {
        assertEquals(2.sp, TextCase.letterSpacing(2.sp, english))
        assertEquals(1.5.sp, TextCase.letterSpacing(1.5.sp, german))
    }

    @Test
    fun `localize 只動字距`() {
        val hud = hudType()
        val zh = TextCase.localize(hud.title, traditionalChinese)
        assertEquals(0.sp, zh.letterSpacing)
        assertEquals(hud.title.fontSize, zh.fontSize)
        assertEquals(hud.title, TextCase.localize(hud.title, english))
    }

    @Test
    fun `非拉丁語言清單涵蓋規範列出的六種`() {
        listOf("zh", "ja", "ko", "th", "ar", "hi").forEach {
            assertFalse("$it 應該被視為非拉丁", TextCase.usesLatinTypography(it))
        }
        listOf("en", "de", "fr", "es", "pt", "it", "ru", "tr", "pl", "nl", "id", "vi").forEach {
            assertTrue("$it 應該被視為拉丁排版", TextCase.usesLatinTypography(it))
        }
    }

    @Test
    fun `語言標籤帶地區也判斷得出`() {
        assertFalse(TextCase.usesLatinTypography("zh-TW"))
        assertFalse(TextCase.usesLatinTypography("zh_CN"))
        assertTrue(TextCase.usesLatinTypography("pt-BR"))
        assertTrue(TextCase.usesLatinTypography(null))
    }

    @Test
    fun `兩套主題的數字樣式都用表格數字`() {
        listOf(hudType(), mechaType()).forEach { type ->
            assertEquals(TabularNumbers, type.number.fontFeatureSettings)
            assertEquals(TabularNumbers, type.numberUnit.fontFeatureSettings)
            assertEquals(TabularNumbers, type.mono.fontFeatureSettings)
        }
    }
}
