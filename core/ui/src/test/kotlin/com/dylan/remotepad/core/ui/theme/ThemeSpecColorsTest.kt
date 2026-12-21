package com.dylan.remotepad.core.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 各套主題的色彩 token 完整性（05 §11.3）。
 * 新增 token 時每套都必須補值，這裡會擋住漏補。
 */
class ThemeSpecColorsTest {

    /** token 名稱與取值方式；新增 token 要同步補一行，否則 [token 清單與資料類別同步] 會失敗。 */
    private val tokens: List<Pair<String, (RemotePadColors) -> Color>> = listOf(
        "background" to { it.background },
        "surface" to { it.surface },
        "surfaceElevated" to { it.surfaceElevated },
        "outline" to { it.outline },
        "primary" to { it.primary },
        "primaryBright" to { it.primaryBright },
        "primaryContainer" to { it.primaryContainer },
        "onPrimary" to { it.onPrimary },
        "secondary" to { it.secondary },
        "onSecondary" to { it.onSecondary },
        "ready" to { it.ready },
        "readyContainer" to { it.readyContainer },
        "accent" to { it.accent },
        "onAccent" to { it.onAccent },
        "error" to { it.error },
        "errorContainer" to { it.errorContainer },
        "warning" to { it.warning },
        "warningContainer" to { it.warningContainer },
        "text" to { it.text },
        "textSecondary" to { it.textSecondary },
        "textMuted" to { it.textMuted },
        "immersiveBackground" to { it.immersiveBackground },
        "padFill" to { it.padFill },
        "padStroke" to { it.padStroke },
        "padStickRing" to { it.padStickRing },
        "padStickKnobFill" to { it.padStickKnobFill },
        "padStickKnobStroke" to { it.padStickKnobStroke },
        "padPressed" to { it.padPressed },
        "glow" to { it.glow },
    )

    @Test
    fun `token 清單與資料類別同步`() {
        // Color 是 inline value class，在 JVM 上每個 token 對應一個 long 欄位
        val colorFieldCount = RemotePadColors::class.java.declaredFields
            .count { it.type == java.lang.Long.TYPE }
        assertEquals(
            "RemotePadColors 的 Color token 數量與測試清單不一致，請兩邊一起補",
            colorFieldCount,
            tokens.size,
        )
    }

    @Test
    fun `Hud 所有色彩 token 都有值`() {
        assertAllSpecified(HudColors, "Hud")
    }

    @Test
    fun `Mecha 所有色彩 token 都有值`() {
        assertAllSpecified(MechaColors, "Mecha")
    }

    @Test
    fun `Sunset 所有色彩 token 都有值`() {
        assertAllSpecified(SunsetColors, "Sunset")
    }

    @Test
    fun `Sunset 有發光也有獨立強調色`() {
        assertTrue(SunsetColors.hasGlow)
        assertTrue(SunsetColors.glow.alpha > 0f)
        assertTrue(SunsetColors.hasAccent)
        assertTrue(SunsetColors.accent != SunsetColors.primary)
    }

    @Test
    fun `Sunset 有天空漸層另兩套沒有`() {
        assertTrue(SunsetTexture.skyEnabled)
        assertTrue(SunsetTexture.skyHeight.value > 0f)
        assertFalse(HudTexture.skyEnabled)
        assertFalse(MechaTexture.skyEnabled)
    }

    @Test
    fun `Hud 有發光 Mecha 沒有`() {
        assertTrue(HudColors.hasGlow)
        assertTrue(HudColors.glow.alpha > 0f)
        assertFalse(MechaColors.hasGlow)
        assertEquals(0f, MechaColors.glow.alpha, 0.0001f)
    }

    @Test
    fun `Mecha 有獨立強調色 Hud 沒有`() {
        assertFalse(HudColors.hasAccent)
        assertEquals(HudColors.primary, HudColors.accent)
        assertTrue(MechaColors.hasAccent)
        assertTrue(MechaColors.accent != MechaColors.primary)
    }

    @Test
    fun `每套主題的 UiTheme 對應正確`() {
        assertEquals(UiTheme.HUD, HudSpec.theme)
        assertEquals(UiTheme.MECHA, MechaSpec.theme)
        assertEquals(UiTheme.SUNSET, SunsetSpec.theme)
        assertEquals(HudSpec, themeSpecOf(UiTheme.HUD))
        assertEquals(MechaSpec, themeSpecOf(UiTheme.MECHA))
        assertEquals(SunsetSpec, themeSpecOf(UiTheme.SUNSET))
    }

    @Test
    fun `UiTheme fromKey 讀不到就用預設`() {
        assertEquals(UiTheme.HUD, UiTheme.fromKey("hud"))
        assertEquals(UiTheme.MECHA, UiTheme.fromKey("mecha"))
        assertEquals(UiTheme.SUNSET, UiTheme.fromKey("sunset"))
        assertEquals(UiTheme.Default, UiTheme.fromKey(null))
        assertEquals(UiTheme.Default, UiTheme.fromKey(""))
        assertEquals(UiTheme.Default, UiTheme.fromKey("neon"))
        assertEquals(UiTheme.HUD, UiTheme.Default)
        assertEquals("hud", UiTheme.HUD.key)
        assertEquals("mecha", UiTheme.MECHA.key)
        assertEquals("sunset", UiTheme.SUNSET.key)
    }

    @Test
    fun `設定頁的主題順序 Sunset 排第一 其餘照宣告順序`() {
        assertEquals(listOf(UiTheme.SUNSET, UiTheme.HUD, UiTheme.MECHA), UiTheme.displayOrder)
        // 新增主題時不會被漏掉
        assertEquals(UiTheme.entries.toSet(), UiTheme.displayOrder.toSet())
    }

    @Test
    fun `關閉動畫時所有時長為零`() {
        listOf(HudMotion, MechaMotion, SunsetMotion).forEach { motion ->
            val off = motion.disabled()
            assertFalse(off.enabled)
            assertEquals(0, off.pressMillis)
            assertEquals(0, off.padPressInMillis)
            assertEquals(0, off.padPressOutMillis)
            assertEquals(0, off.stateMillis)
            assertEquals(0, off.screenMillis)
            assertEquals(0, off.stepMillis)
            assertEquals(0, off.overlayInMillis)
            assertEquals(0, off.overlayOutMillis)
            assertEquals(0, off.themeSwitchMillis)
        }
    }

    @Test
    fun `每套主題的按下時長依規範`() {
        assertEquals(120, HudMotion.pressMillis)
        assertEquals(120, HudMotion.padPressInMillis)
        assertEquals(160, HudMotion.padPressOutMillis)
        assertEquals(80, MechaMotion.pressMillis)
        assertEquals(80, MechaMotion.padPressInMillis)
        assertEquals(120, MechaMotion.padPressOutMillis)
        assertEquals(140, SunsetMotion.pressMillis)
        assertEquals(100, SunsetMotion.padPressInMillis)
        assertEquals(200, SunsetMotion.padPressOutMillis)
    }

    private fun assertAllSpecified(colors: RemotePadColors, themeName: String) {
        tokens.forEach { (name, get) ->
            assertTrue(
                "$themeName 的 $name 沒有值（Color.Unspecified）",
                get(colors) != Color.Unspecified,
            )
        }
    }
}
