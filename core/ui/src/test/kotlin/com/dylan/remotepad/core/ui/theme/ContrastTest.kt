package com.dylan.remotepad.core.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * 05 §3.2 的對比檢核。以 WCAG 相對亮度公式算一次，避免日後改色破壞對比。
 * 半透明的前景先合成在對應底色上再算。
 */
class ContrastTest {

    private data class Case(
        val name: String,
        val foreground: Color,
        val background: Color,
        val minimum: Double,
    )

    private fun cases(colors: RemotePadColors, themeName: String) = listOf(
        Case("$themeName text on background", colors.text, colors.background, 4.5),
        Case("$themeName textMuted on surface", colors.textMuted, colors.surface, 4.5),
        Case("$themeName textSecondary on surface", colors.textSecondary, colors.surface, 4.5),
        Case("$themeName primaryBright on background", colors.primaryBright, colors.background, 4.5),
        Case("$themeName onPrimary on primary", colors.onPrimary, colors.primary, 4.5),
        // 用於數字與點，屬大字與 UI 元件
        Case("$themeName ready on background", colors.ready, colors.background, 3.0),
        Case("$themeName error on errorContainer", colors.error, colors.errorContainer, 4.5),
        Case("$themeName warning on warningContainer", colors.warning, colors.warningContainer, 4.5),
        Case("$themeName warning on background", colors.warning, colors.background, 4.5),
        Case("$themeName primaryBright on primaryContainer", colors.primaryBright, colors.primaryContainer, 3.0),
        Case("$themeName onAccent on accent", colors.onAccent, colors.accent, 4.5),
        // 裝飾線，不承載資訊，只確認看得出來
        Case("$themeName outline on background", colors.outline, colors.background, 1.2),
    )

    @Test
    fun `Hud 對比達標`() {
        cases(HudColors, "Hud").forEach(::assertContrast)
    }

    @Test
    fun `Mecha 對比達標`() {
        cases(MechaColors, "Mecha").forEach(::assertContrast)
    }

    @Test
    fun `Sunset 對比達標`() {
        cases(SunsetColors, "Sunset").forEach(::assertContrast)
    }

    @Test
    fun `手柄按鍵描邊在沉浸底上看得見`() {
        listOf(
            HudColors to "Hud",
            MechaColors to "Mecha",
            SunsetColors to "Sunset",
        ).forEach { (colors, name) ->
            assertContrast(
                Case("$name padStroke on immersiveBackground", colors.padStroke, colors.immersiveBackground, 1.5),
            )
        }
    }

    private fun assertContrast(case: Case) {
        val ratio = contrastRatio(case.foreground, case.background)
        assertTrue(
            "${case.name}：對比 ${"%.2f".format(ratio)}:1 低於門檻 ${case.minimum}:1",
            ratio >= case.minimum,
        )
    }

    /** 半透明前景先以 alpha 合成在底色上。 */
    private fun composite(foreground: Color, background: Color): Color {
        val a = foreground.alpha
        if (a >= 1f) return foreground
        return Color(
            red = foreground.red * a + background.red * (1 - a),
            green = foreground.green * a + background.green * (1 - a),
            blue = foreground.blue * a + background.blue * (1 - a),
            alpha = 1f,
        )
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val solidBackground = composite(background, Color.Black)
        val solidForeground = composite(foreground, solidBackground)
        val lf = relativeLuminance(solidForeground)
        val lb = relativeLuminance(solidBackground)
        val lighter = maxOf(lf, lb)
        val darker = minOf(lf, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** WCAG 2.x 相對亮度。 */
    private fun relativeLuminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) +
            0.7152 * channel(color.green) +
            0.0722 * channel(color.blue)
    }
}
