package com.dylan.remotepad.core.ui.theme

import android.provider.Settings
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/** 目前主題偏好。 */
val LocalUiTheme = staticCompositionLocalOf { UiTheme.Default }

/** 色彩 token（05 §3）。 */
val LocalRemotePadColors = staticCompositionLocalOf { HudColors }

/** 字級表（05 §4）。 */
val LocalRemotePadType = staticCompositionLocalOf { hudType() }

/** 形狀與描邊（05 §5）。 */
val LocalRemotePadShapes = staticCompositionLocalOf { HudShapes }

/** 紋理（05 §5.4）。 */
val LocalRemotePadTexture = staticCompositionLocalOf { HudTexture }

/** 動效（05 §8.2）。 */
val LocalRemotePadMotion = staticCompositionLocalOf { HudMotion }

/**
 * 主題唯一入口（05 §2.2）。app、tv 與所有 feature 的根都用它。
 *
 * 兩套主題皆為深色，不跟隨系統淺色模式，Material 3 動態色關閉（04 §5.3）。
 *
 * @param theme 主題偏好，由 core-data 讀出的字串 key 還原（[UiTheme.fromKey]）。
 * @param animationsEnabled 系統是否允許動畫；預設讀系統設定，預覽與測試可注入。
 */
@Composable
fun RemotePadTheme(
    theme: UiTheme = UiTheme.Default,
    animationsEnabled: Boolean = rememberAnimationsEnabled(),
    content: @Composable () -> Unit,
) {
    val spec = remember(theme) { themeSpecOf(theme) }
    val motion = remember(spec, animationsEnabled) {
        if (animationsEnabled) spec.motion else spec.motion.disabled()
    }
    val colorScheme = remember(spec) { spec.colors.toMaterialColorScheme() }
    val typography = remember(spec) { spec.type.toMaterialTypography() }
    val materialShapes = remember(spec) { spec.shapes.toMaterialShapes() }

    CompositionLocalProvider(
        LocalUiTheme provides theme,
        LocalRemotePadColors provides spec.colors,
        LocalRemotePadType provides spec.type,
        LocalRemotePadShapes provides spec.shapes,
        LocalRemotePadTexture provides spec.texture,
        LocalRemotePadMotion provides motion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = materialShapes,
            content = content,
        )
    }
}

/** token 存取物件；頁面與元件一律透過它取值，不硬編顏色、圓角、字型（05 §2.2）。 */
object RemotePadTheme {
    val theme: UiTheme
        @Composable @ReadOnlyComposable get() = LocalUiTheme.current

    val colors: RemotePadColors
        @Composable @ReadOnlyComposable get() = LocalRemotePadColors.current

    val type: RemotePadType
        @Composable @ReadOnlyComposable get() = LocalRemotePadType.current

    val shapes: RemotePadShapes
        @Composable @ReadOnlyComposable get() = LocalRemotePadShapes.current

    val texture: RemotePadTexture
        @Composable @ReadOnlyComposable get() = LocalRemotePadTexture.current

    val motion: RemotePadMotion
        @Composable @ReadOnlyComposable get() = LocalRemotePadMotion.current

    /** 間距與尺寸（05 §6），兩套共用。 */
    val dimens: RemotePadDimens get() = RemotePadDimens
}

/**
 * 讀系統「移除動畫」設定（05 §8.2）。
 * `ANIMATOR_DURATION_SCALE` 為 0 時代表使用者關閉動畫，所有時長歸零。
 */
@Composable
fun rememberAnimationsEnabled(): Boolean {
    if (LocalInspectionMode.current) return true
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f) != 0f
    }
}

/** 對 Material 3 colorScheme 的映射（05 §3.3）。只做映射，不另訂 M3 專用值。 */
private fun RemotePadColors.toMaterialColorScheme() = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = primaryBright,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = primaryContainer,
    onSecondaryContainer = primaryBright,
    tertiary = ready,
    onTertiary = background,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceElevated,
    onSurfaceVariant = textMuted,
    outline = outline,
    outlineVariant = outline.copy(alpha = 0.6f),
    error = error,
    onError = background,
    errorContainer = errorContainer,
    onErrorContainer = error,
    scrim = background,
)

private fun RemotePadType.toMaterialTypography() = Typography(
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

/**
 * M3 內建元件（Switch、Slider、AlertDialog）用的形狀。
 * M3 的 [Shapes] 只吃 CornerBasedShape，容不下自繪的單邊／對角切角，
 * 因此用等效切角量的 [CutCornerShape] 近似；自家元件仍讀 [RemotePadShapes]。
 */
private fun RemotePadShapes.toMaterialShapes() = Shapes(
    extraSmall = CutCornerShape(cutSmall),
    small = CutCornerShape(cutSmall),
    medium = CutCornerShape(cutLarge),
    large = CutCornerShape(cutLarge),
    extraLarge = CutCornerShape(cutLarge),
)
