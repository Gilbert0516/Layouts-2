package com.dylan.remotepad.core.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * 大寫與字距的多語言規則（05 §4.3）。
 *
 * 大寫與字距只對拉丁字生效；下列語言原樣顯示且字距歸零，否則字會散開。
 */
object TextCase {

    /** 不套用大寫、字距歸零的語言（ISO 639-1）。 */
    val NonLatinLanguages: Set<String> = setOf("zh", "ja", "ko", "th", "ar", "hi")

    /** 判斷該語言是否適用大寫與字距。 */
    fun usesLatinTypography(language: String?): Boolean {
        val code = language?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_')
        if (code.isNullOrBlank()) return true
        return code !in NonLatinLanguages
    }

    /** 判斷該 locale 是否適用大寫與字距。 */
    fun usesLatinTypography(locale: Locale): Boolean = usesLatinTypography(locale.language)

    /**
     * 顯示用大小寫：拉丁語系轉大寫，其餘原樣回傳。
     * 不寫進 strings.xml，一律在 UI 層做。
     */
    fun displayCase(text: String, locale: Locale, uppercase: Boolean = true): String =
        if (uppercase && usesLatinTypography(locale)) text.uppercase(locale) else text

    /** 字距：非拉丁語系歸零。 */
    fun letterSpacing(base: TextUnit, locale: Locale): TextUnit =
        if (usesLatinTypography(locale)) base else 0.sp

    /** 依 locale 調整字距的樣式。 */
    fun localize(style: TextStyle, locale: Locale): TextStyle =
        if (usesLatinTypography(locale)) style else style.copy(letterSpacing = 0.sp)
}

/** 目前 locale。 */
@Composable
fun currentLocale(): Locale {
    val configuration = LocalConfiguration.current
    return remember(configuration) {
        configuration.locales.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    }
}

/**
 * 顯示用文字：拉丁語系轉大寫，其他語言原樣（05 §4.3）。
 * `PRO`、`FREE`、`PING`、`MS`、按鍵名等不翻譯詞（04 §5.1）本來就是拉丁大寫，不受影響。
 */
@Composable
fun displayCase(text: String, uppercase: Boolean = true): String {
    val locale = currentLocale()
    return remember(text, uppercase, locale) { TextCase.displayCase(text, locale, uppercase) }
}

/** 依目前 locale 修正字距後的樣式。 */
@Composable
fun TextStyle.localized(): TextStyle {
    val locale = currentLocale()
    return remember(this, locale) { TextCase.localize(this, locale) }
}
