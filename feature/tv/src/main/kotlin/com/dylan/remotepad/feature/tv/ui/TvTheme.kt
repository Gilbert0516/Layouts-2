package com.dylan.remotepad.feature.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.tv.material3.ColorScheme
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import com.dylan.remotepad.core.ui.theme.RemotePadColors
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.RemotePadType

/**
 * TV 頁面的主題根（docs/11 D2）。必須放在 [RemotePadTheme] 之內。
 *
 * tv-material 的 Button、Surface、Card 讀的是 `androidx.tv.material3.MaterialTheme`，
 * 不是手機那份 M3；不映射的話，沒有明確傳色的地方會落回 tv-material 的預設紫色。
 * 這裡跟 core-ui 的 M3 映射一樣只做映射、不另訂 TV 專用色（05 §3.3）。
 *
 * 焦點態不在這裡處理：tv-material 預設是放大 1.1 倍加反白底，而 05 §8.1 規定描邊、不縮放，
 * 所以 [TvButton]、[TvFocusSurface] 都自己傳 scale 與 border。
 */
@Composable
fun TvTheme(content: @Composable () -> Unit) {
    val colors = RemotePadTheme.colors
    val type = RemotePadTheme.type
    val colorScheme = remember(colors) { colors.toTvColorScheme() }
    val typography = remember(type) { type.toTvTypography() }
    MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
}

private fun RemotePadColors.toTvColorScheme(): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = primaryBright,
    inversePrimary = primaryBright,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = primaryContainer,
    onSecondaryContainer = primaryBright,
    tertiary = ready,
    onTertiary = background,
    tertiaryContainer = readyContainer,
    onTertiaryContainer = ready,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceElevated,
    onSurfaceVariant = textMuted,
    surfaceTint = primary,
    // tv-material 的預設焦點底色取 inverseSurface／onSurface；我們的元件都自己傳色，
    // 這兩個只影響漏網的預設元件，映射成「浮起面板」而不是整塊反白，至少不會刺眼
    inverseSurface = surfaceElevated,
    inverseOnSurface = text,
    error = error,
    onError = background,
    errorContainer = errorContainer,
    onErrorContainer = error,
    border = outline,
    borderVariant = outline.copy(alpha = 0.6f),
    scrim = background,
)

private fun RemotePadType.toTvTypography(): Typography = Typography(
    displayLarge = display,
    displayMedium = display,
    displaySmall = display,
    headlineLarge = title,
    headlineMedium = title,
    headlineSmall = title,
    titleLarge = title,
    titleMedium = titleSmall,
    titleSmall = titleSmall,
    bodyLarge = body,
    bodyMedium = body,
    bodySmall = bodySmall,
    labelLarge = button,
    labelMedium = label,
    labelSmall = label,
)
