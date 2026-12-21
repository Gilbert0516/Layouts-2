package com.dylan.remotepad.core.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing

/**
 * 一套主題的完整規格（05 §2.2）。兩套主題是同一個資料類別的兩個實例，token 名稱一致。
 */
@Immutable
data class ThemeSpec(
    val theme: UiTheme,
    val colors: RemotePadColors,
    val type: RemotePadType,
    val shapes: RemotePadShapes,
    val texture: RemotePadTexture,
    val motion: RemotePadMotion,
)

/**
 * 色彩 token（05 §3.1）。所有值必須是具體顏色，不允許 [Color.Unspecified]。
 */
@Immutable
data class RemotePadColors(
    /** 頁面底 */
    val background: Color,
    /** 面板、卡片、列 */
    val surface: Color,
    /** 次級按鈕、輸入框、浮起面板 */
    val surfaceElevated: Color,
    /** 描邊、分隔線 */
    val outline: Color,
    /** 主按鈕填色、選中態 */
    val primary: Color,
    /** 深底上的主色文字、數字、描邊、格線 */
    val primaryBright: Color,
    /** 主色狀態 chip 的底 */
    val primaryContainer: Color,
    /** 主色上的文字與圖示 */
    val onPrimary: Color,
    /** 第二強調（供 M3 secondary 映射） */
    val secondary: Color,
    /** secondary 上的文字 */
    val onSecondary: Color,
    /** 就緒、通過、連線中 */
    val ready: Color,
    /** 就緒 chip 的底 */
    val readyContainer: Color,
    /** 警示色（Pro 標籤、警示條）；Hud 無獨立強調色時等於 primary */
    val accent: Color,
    /** accent 上的文字 */
    val onAccent: Color,
    /** 失敗 */
    val error: Color,
    /** 失敗 chip 的底 */
    val errorContainer: Color,
    /** 警告、降級、重連中（介於就緒與失敗之間的「還在但不好」，例如直播膠囊訊號弱）；文字、點、描邊 */
    val warning: Color,
    /** 警告 chip 的底 */
    val warningContainer: Color,
    /** 主要文字 */
    val text: Color,
    /** 說明文字 */
    val textSecondary: Color,
    /** 標籤、輔助、停用 */
    val textMuted: Color,
    /** 沉浸頁底 */
    val immersiveBackground: Color,
    /** 手柄按鍵平常填色 */
    val padFill: Color,
    /** 手柄按鍵描邊 */
    val padStroke: Color,
    /** 搖桿外環 */
    val padStickRing: Color,
    /** 搖桿頭填色 */
    val padStickKnobFill: Color,
    /** 搖桿頭描邊 */
    val padStickKnobStroke: Color,
    /** 按下填色 */
    val padPressed: Color,
    /** 發光顏色；不發光的主題為透明 */
    val glow: Color,
    /** 本主題是否使用發光（05 §5.3） */
    val hasGlow: Boolean,
    /** 本主題是否有獨立於 primary 的強調色 */
    val hasAccent: Boolean,
) {
    /** 停用態 alpha（05 §8.1） */
    val disabledAlpha: Float get() = 0.38f
}

/**
 * 字級表（05 §4.2）。
 */
@Immutable
data class RemotePadType(
    val display: TextStyle,
    val title: TextStyle,
    val titleSmall: TextStyle,
    val body: TextStyle,
    val bodySmall: TextStyle,
    val label: TextStyle,
    val button: TextStyle,
    val number: TextStyle,
    val numberUnit: TextStyle,
    val mono: TextStyle,
)

/**
 * 形狀與描邊寬度（05 §5.1、§5.2、§6）。
 */
@Immutable
data class RemotePadShapes(
    /** 卡片、面板、大按鈕 */
    val panel: Shape,
    /** chip、小按鈕、標籤 */
    val small: Shape,
    /** 列表列 */
    val row: Shape,
    /** 手柄圓鍵、搖桿 */
    val pad: Shape,
    /** 肩鍵 */
    val padShoulder: Shape,
    /** 對話框、底部面板 */
    val dialog: Shape,
    /** 輸入框 */
    val field: Shape,
    /** 狀態點：Hud 圓、Mecha 方 */
    val dot: Shape,
    /** 1dp 分隔線與面板描邊 */
    val hairline: Dp = 1.dp,
    /** 次級按鈕描邊：Hud 1dp、Mecha 2dp */
    val border: Dp,
    /** 手柄按鍵描邊 */
    val padStrokeWidth: Dp,
    /** 焦點描邊（TV） */
    val focusWidth: Dp = 2.dp,
    /** 圖示線寬 */
    val iconStroke: Dp,
    /** 圖示線端 */
    val iconCap: StrokeCap,
    /**
     * 面鍵符號在轉折點的斷口大小，單位是線寬的倍數（05 §6）。
     * 綁線寬而不是綁符號尺寸，48dp 與 96dp 的斷口節奏才一致；
     * 實際斷口會再補上線端半徑，所以 Round 與 Square cap 的視覺斷口一致。
     */
    val padSymbolGap: Float = 1.2f,
    /** 輸入框是否全邊描邊（false 表示只有底線） */
    val fieldFullBorder: Boolean,
    /** 給 M3 內建元件近似用的小切角量 */
    val cutSmall: Dp,
    /** 給 M3 內建元件近似用的大切角量 */
    val cutLarge: Dp,
)

/**
 * 紋理（05 §5.4）。用 drawBehind 畫線，不用 bitmap。
 */
@Immutable
data class RemotePadTexture(
    val gridEnabled: Boolean,
    val gridCell: Dp,
    val gridLineWidth: Dp,
    val gridColor: Color,
    val carbonEnabled: Boolean,
    val carbonCell: Dp,
    val carbonColor: Color,
    val hazardEnabled: Boolean,
    val hazardBand: Dp,
    val hazardColor: Color,
    val hazardBackground: Color,
    /** 頁面頂部天空漸層帶（Sunset）；不用的主題為 false */
    val skyEnabled: Boolean = false,
    /** 漸層帶高度 */
    val skyHeight: Dp = 0.dp,
    /** 帶頂顏色 */
    val skyTop: Color = Color.Transparent,
    /** 帶中段顏色 */
    val skyMid: Color = Color.Transparent,
    /** 帶底顏色，一般為透明讓它化進背景 */
    val skyBottom: Color = Color.Transparent,
)

/**
 * 動效（05 §8.2）。系統「移除動畫」開啟時以 [disabled] 取得全零版本。
 */
@Immutable
data class RemotePadMotion(
    /** 按鈕按下回饋 */
    val pressMillis: Int,
    /** 手柄鍵按下淡入 */
    val padPressInMillis: Int,
    /** 手柄鍵按下淡出 */
    val padPressOutMillis: Int,
    /** 狀態換色、發光 */
    val stateMillis: Int = 200,
    /** 頁面轉場 */
    val screenMillis: Int = 220,
    /** 頁面轉場上移距離 */
    val screenOffset: Dp = 8.dp,
    /** 精靈步驟切換 */
    val stepMillis: Int = 260,
    /** 疊層淡入 */
    val overlayInMillis: Int = 160,
    /** 疊層淡出 */
    val overlayOutMillis: Int = 120,
    /** 主題交叉淡化 */
    val themeSwitchMillis: Int = 250,
    val pressEasing: Easing = FastOutLinearInEasing,
    val standardEasing: Easing = FastOutSlowInEasing,
    val linearEasing: Easing = LinearEasing,
    /** 是否啟用動畫；false 時所有時長為 0 */
    val enabled: Boolean = true,
) {
    /** 系統關閉動畫時使用：所有時長歸零，觸覺與狀態切換仍然發生。 */
    fun disabled(): RemotePadMotion = copy(
        pressMillis = 0,
        padPressInMillis = 0,
        padPressOutMillis = 0,
        stateMillis = 0,
        screenMillis = 0,
        stepMillis = 0,
        overlayInMillis = 0,
        overlayOutMillis = 0,
        themeSwitchMillis = 0,
        enabled = false,
    )
}
