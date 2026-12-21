package com.dylan.remotepad.core.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

// 主題 01 競技 HUD：近黑冷色底、切角面板、1dp 描邊、背景格線、大寫壓縮字（05 §0）。

private val HudPrimary = Color(0xFF0070D1)
private val HudPrimaryBright = Color(0xFF3D9BFF)
private val HudBackground = Color(0xFF07090D)
private val HudText = Color(0xFFE8F4F8)

/** Hud 色彩 token（05 §3.1）。 */
val HudColors: RemotePadColors = RemotePadColors(
    background = HudBackground,
    surface = Color(0xFF0E1218),
    surfaceElevated = Color(0xFF151B24),
    outline = Color(0xFF1E2A36),
    primary = HudPrimary,
    primaryBright = HudPrimaryBright,
    primaryContainer = Color(0xFF003C70),
    onPrimary = Color(0xFFFFFFFF),
    secondary = HudPrimaryBright,
    onSecondary = HudBackground,
    ready = Color(0xFFB8FF47),
    // 05 §3.1：就緒 chip 的底沿用 primaryContainer
    readyContainer = Color(0xFF003C70),
    // Hud 沒有第二強調色，Pro 標籤用 primary
    accent = HudPrimary,
    onAccent = Color(0xFFFFFFFF),
    error = Color(0xFFFF4D6D),
    errorContainer = Color(0xFF3A1020),
    // 琥珀，取自 brand.json 的 warning；冷色底上跟藍主色、綠就緒、紅失敗都分得開
    warning = Color(0xFFD39B25),
    warningContainer = Color(0xFF3A2A08),
    text = HudText,
    textSecondary = Color(0xFFB8C7D2),
    textMuted = Color(0xFF7F93A3),
    immersiveBackground = Color(0xFF030405),
    padFill = HudText.copy(alpha = 0.04f),
    padStroke = HudText.copy(alpha = 0.28f),
    padStickRing = HudPrimaryBright.copy(alpha = 0.45f),
    padStickKnobFill = HudPrimary.copy(alpha = 0.35f),
    padStickKnobStroke = HudPrimaryBright.copy(alpha = 0.8f),
    padPressed = HudPrimary,
    glow = HudPrimaryBright.copy(alpha = 0.4f),
    hasGlow = true,
    hasAccent = false,
)

/** Hud 形狀（05 §5.1、§5.2）。 */
val HudShapes: RemotePadShapes = RemotePadShapes(
    panel = ChamferShape(10.dp),
    small = ChamferShape(6.dp),
    row = SquareShape,
    pad = CircleShape,
    padShoulder = ChamferShape(6.dp),
    dialog = ChamferShape(10.dp),
    field = SquareShape,
    dot = CircleShape,
    border = 1.dp,
    padStrokeWidth = 1.dp,
    iconStroke = 1.8.dp,
    iconCap = StrokeCap.Round,
    fieldFullBorder = false,
    cutSmall = 6.dp,
    cutLarge = 10.dp,
)

/** Hud 紋理：只在頁面底畫 24dp 格線（05 §5.4）。 */
val HudTexture: RemotePadTexture = RemotePadTexture(
    gridEnabled = true,
    gridCell = 24.dp,
    gridLineWidth = 1.dp,
    gridColor = HudPrimaryBright.copy(alpha = 0.09f),
    carbonEnabled = false,
    carbonCell = 8.dp,
    carbonColor = Color.Transparent,
    hazardEnabled = false,
    hazardBand = 8.dp,
    hazardColor = Color.Transparent,
    hazardBackground = Color.Transparent,
)

/** Hud 動效（05 §8.2）。 */
val HudMotion: RemotePadMotion = RemotePadMotion(
    pressMillis = 120,
    padPressInMillis = 120,
    padPressOutMillis = 160,
)

/** 主題 01 競技 HUD。 */
val HudSpec: ThemeSpec = ThemeSpec(
    theme = UiTheme.HUD,
    colors = HudColors,
    type = hudType(),
    shapes = HudShapes,
    texture = HudTexture,
    motion = HudMotion,
)
