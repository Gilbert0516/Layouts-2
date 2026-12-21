package com.dylan.remotepad.core.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dylan.remotepad.core.ui.R

/** Chakra Petch 500／600／700（Hud 標題與數字，OFL 1.1）。 */
val ChakraPetch: FontFamily = FontFamily(
    Font(R.font.chakra_petch_medium, FontWeight.Medium),
    Font(R.font.chakra_petch_semibold, FontWeight.SemiBold),
    Font(R.font.chakra_petch_bold, FontWeight.Bold),
)

/** Barlow 400／500／600（Hud 內文，OFL 1.1）。 */
val Barlow: FontFamily = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
)

/** Saira 400／500／600（Mecha 內文，OFL 1.1）。 */
val Saira: FontFamily = FontFamily(
    Font(R.font.saira_regular, FontWeight.Normal),
    Font(R.font.saira_medium, FontWeight.Medium),
    Font(R.font.saira_semibold, FontWeight.SemiBold),
)

/** Saira Condensed 600／700／800（Mecha 標題與數字，OFL 1.1）。 */
val SairaCondensed: FontFamily = FontFamily(
    Font(R.font.saira_condensed_semibold, FontWeight.SemiBold),
    Font(R.font.saira_condensed_bold, FontWeight.Bold),
    Font(R.font.saira_condensed_extrabold, FontWeight.ExtraBold),
)

/** 表格數字：延遲、位元率、倒數才會對齊（05 §4.1）。 */
internal const val TabularNumbers = "tnum"

/** Hud 字級表（05 §4.2）。 */
internal fun hudType(): RemotePadType = RemotePadType(
    display = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = 1.sp,
    ),
    title = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = 1.5.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    body = TextStyle(
        fontFamily = Barlow,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Barlow,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    label = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 2.sp,
    ),
    button = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 1.5.sp,
    ),
    number = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    numberUnit = TextStyle(
        fontFamily = ChakraPetch,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
)

/** Mecha 字級表（05 §4.2）。 */
internal fun mechaType(): RemotePadType = RemotePadType(
    display = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = 1.sp,
    ),
    title = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        letterSpacing = 2.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    body = TextStyle(
        fontFamily = Saira,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Saira,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    label = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 14.sp,
        letterSpacing = 2.4.sp,
    ),
    button = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 2.sp,
    ),
    number = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 26.sp,
        lineHeight = 28.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    numberUnit = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
)

/**
 * Sunset 字級表（05 §4.2）。
 *
 * 草案階段不新增字型檔，沿用既有四個家族的新組合：標題走 Saira Condensed、內文走 Barlow，
 * 字距比另兩套更寬，做霓虹招牌的橫向拉伸感。正式排期時再評估是否換成幾何寬體標題字。
 */
internal fun sunsetType(): RemotePadType = RemotePadType(
    display = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = 2.5.sp,
    ),
    title = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 3.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = 1.sp,
    ),
    body = TextStyle(
        fontFamily = Barlow,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Barlow,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    label = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 3.sp,
    ),
    button = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 2.5.sp,
    ),
    number = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        letterSpacing = 1.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    numberUnit = TextStyle(
        fontFamily = SairaCondensed,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
    mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TabularNumbers,
    ),
)
