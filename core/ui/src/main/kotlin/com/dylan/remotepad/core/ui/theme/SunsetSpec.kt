package com.dylan.remotepad.core.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

// 主題 03 日落大道：深紫黑底、頂部日落漸層帶、圓角面板、洋紅配青的霓虹發光。
// 美學取自 1980s 邁阿密霓虹與 synthwave（公共美學），不引用任何遊戲的商標、字體或圖形資產。

private val SunsetPrimary = Color(0xFFFF2E88)
private val SunsetPrimaryBright = Color(0xFFFF7AB8)
private val SunsetCyan = Color(0xFF00E5FF)
private val SunsetBackground = Color(0xFF100A1C)
private val SunsetText = Color(0xFFFFF0F8)

/** Sunset 色彩 token（05 §3.1）。 */
val SunsetColors: RemotePadColors = RemotePadColors(
    background = SunsetBackground,
    surface = Color(0xFF1A1030),
    surfaceElevated = Color(0xFF251742),
    outline = Color(0xFF3E2560),
    primary = SunsetPrimary,
    primaryBright = SunsetPrimaryBright,
    primaryContainer = Color(0xFF4A0E30),
    // 洋紅亮度偏高，白字只有 3.0:1，主色上必須壓深色文字
    onPrimary = Color(0xFF1A0210),
    // 第二強調走日落金，與洋紅、青構成日落三色
    secondary = Color(0xFFFFB627),
    onSecondary = Color(0xFF2A1A00),
    ready = Color(0xFF00FFA3),
    readyContainer = Color(0xFF0A3B2C),
    // Pro 標籤與警示條走霓虹青
    accent = SunsetCyan,
    onAccent = Color(0xFF00222A),
    error = Color(0xFFFF3D6E),
    errorContainer = Color(0xFF3A0E22),
    // 日落金（同 secondary），不跟洋紅主色、青色 accent 撞
    warning = Color(0xFFFFB627),
    warningContainer = Color(0xFF3A2410),
    text = SunsetText,
    textSecondary = Color(0xFFD3BFD8),
    textMuted = Color(0xFF9B87A8),
    immersiveBackground = Color(0xFF060310),
    padFill = SunsetText.copy(alpha = 0.05f),
    padStroke = SunsetText.copy(alpha = 0.32f),
    // 洋紅外環配青色搖桿頭
    padStickRing = SunsetPrimaryBright.copy(alpha = 0.5f),
    padStickKnobFill = SunsetPrimary.copy(alpha = 0.35f),
    padStickKnobStroke = SunsetCyan.copy(alpha = 0.85f),
    padPressed = SunsetPrimary,
    glow = SunsetPrimaryBright.copy(alpha = 0.45f),
    hasGlow = true,
    hasAccent = true,
)

/** Sunset 形狀（05 §5.1、§5.2）：圓角，與 Hud 的切角、Mecha 的單邊切角區隔。 */
val SunsetShapes: RemotePadShapes = RemotePadShapes(
    panel = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(8.dp),
    row = RoundedCornerShape(10.dp),
    pad = CircleShape,
    padShoulder = RoundedCornerShape(10.dp),
    dialog = RoundedCornerShape(18.dp),
    field = RoundedCornerShape(8.dp),
    dot = CircleShape,
    border = 1.5.dp,
    padStrokeWidth = 1.5.dp,
    iconStroke = 2.dp,
    iconCap = StrokeCap.Round,
    fieldFullBorder = true,
    cutSmall = 8.dp,
    cutLarge = 14.dp,
)

/** Sunset 紋理：頂部日落漸層帶 + 洋紅地平線格線（05 §5.4）。 */
val SunsetTexture: RemotePadTexture = RemotePadTexture(
    gridEnabled = true,
    gridCell = 28.dp,
    gridLineWidth = 1.dp,
    gridColor = SunsetPrimary.copy(alpha = 0.10f),
    carbonEnabled = false,
    carbonCell = 8.dp,
    carbonColor = Color.Transparent,
    hazardEnabled = false,
    hazardBand = 8.dp,
    hazardColor = Color.Transparent,
    hazardBackground = Color.Transparent,
    skyEnabled = true,
    skyHeight = 220.dp,
    skyTop = SunsetPrimary.copy(alpha = 0.22f),
    skyMid = Color(0xFF7B2CBF).copy(alpha = 0.14f),
    skyBottom = Color.Transparent,
)

/** Sunset 動效：比 Hud 稍慢，霓虹淡出留得久一點（05 §8.2）。 */
val SunsetMotion: RemotePadMotion = RemotePadMotion(
    pressMillis = 140,
    padPressInMillis = 100,
    padPressOutMillis = 200,
)

/** 主題 03 日落大道。 */
val SunsetSpec: ThemeSpec = ThemeSpec(
    theme = UiTheme.SUNSET,
    colors = SunsetColors,
    type = sunsetType(),
    shapes = SunsetShapes,
    texture = SunsetTexture,
    motion = SunsetMotion,
)
