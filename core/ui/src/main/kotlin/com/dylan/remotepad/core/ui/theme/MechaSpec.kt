package com.dylan.remotepad.core.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

// 主題 02 機甲工業：近黑中性底、碳纖維紋理面板、單邊切角、2dp 實邊、黑黃警示條（05 §0）。

private val MechaPrimary = Color(0xFFFF6A1A)
private val MechaAccent = Color(0xFFFFC42D)
private val MechaBackground = Color(0xFF0C0C0C)
private val MechaOutline = Color(0xFF2E2E2E)
private val MechaTextMuted = Color(0xFF8C8780)

/** Mecha 色彩 token（05 §3.1）。 */
val MechaColors: RemotePadColors = RemotePadColors(
    background = MechaBackground,
    surface = Color(0xFF161616),
    surfaceElevated = Color(0xFF202020),
    outline = MechaOutline,
    primary = MechaPrimary,
    // Mecha 的深底主色文字與填色同一支
    primaryBright = MechaPrimary,
    primaryContainer = Color(0xFF4A2008),
    onPrimary = Color(0xFF1A0A00),
    secondary = MechaAccent,
    onSecondary = Color(0xFF1A1200),
    ready = MechaPrimary,
    readyContainer = Color(0xFF4A2008),
    accent = MechaAccent,
    onAccent = Color(0xFF1A1200),
    error = Color(0xFFFF3B3B),
    errorContainer = Color(0xFF3A0F0F),
    // 黑黃警示條那支黃（同 accent）：機甲主題的「警告」本來就是這個顏色
    warning = MechaAccent,
    warningContainer = Color(0xFF3A2C08),
    text = Color(0xFFF2EFEA),
    textSecondary = Color(0xFFBEB9B0),
    textMuted = MechaTextMuted,
    immersiveBackground = Color(0xFF050505),
    padFill = Color(0xFF161616),
    padStroke = MechaOutline,
    padStickRing = MechaOutline,
    padStickKnobFill = Color(0xFF202020),
    padStickKnobStroke = MechaTextMuted,
    padPressed = MechaPrimary,
    // Mecha 完全不發光
    glow = Color.Transparent,
    hasGlow = false,
    hasAccent = true,
)

/** Mecha 形狀（05 §5.1、§5.2）。 */
val MechaShapes: RemotePadShapes = RemotePadShapes(
    panel = CornerCutShape(14.dp),
    small = SquareShape,
    row = SquareShape,
    pad = CircleShape,
    padShoulder = CornerCutShape(8.dp),
    dialog = CornerCutShape(14.dp),
    field = SquareShape,
    dot = SquareShape,
    border = 2.dp,
    padStrokeWidth = 2.dp,
    iconStroke = 2.dp,
    iconCap = StrokeCap.Square,
    fieldFullBorder = true,
    cutSmall = 0.dp,
    cutLarge = 0.dp,
)

/** Mecha 紋理：面板碳纖 + 裝飾用警示條（05 §5.4）。 */
val MechaTexture: RemotePadTexture = RemotePadTexture(
    gridEnabled = false,
    gridCell = 24.dp,
    gridLineWidth = 1.dp,
    gridColor = Color.Transparent,
    carbonEnabled = true,
    carbonCell = 8.dp,
    carbonColor = Color.White.copy(alpha = 0.035f),
    hazardEnabled = true,
    hazardBand = 8.dp,
    hazardColor = MechaAccent,
    hazardBackground = MechaBackground,
)

/** Mecha 動效（05 §8.2）。 */
val MechaMotion: RemotePadMotion = RemotePadMotion(
    pressMillis = 80,
    padPressInMillis = 80,
    padPressOutMillis = 120,
)

/** 主題 02 機甲工業。 */
val MechaSpec: ThemeSpec = ThemeSpec(
    theme = UiTheme.MECHA,
    colors = MechaColors,
    type = mechaType(),
    shapes = MechaShapes,
    texture = MechaTexture,
    motion = MechaMotion,
)

/** 依偏好取得主題規格。 */
fun themeSpecOf(theme: UiTheme): ThemeSpec = when (theme) {
    UiTheme.HUD -> HudSpec
    UiTheme.MECHA -> MechaSpec
    UiTheme.SUNSET -> SunsetSpec
}
