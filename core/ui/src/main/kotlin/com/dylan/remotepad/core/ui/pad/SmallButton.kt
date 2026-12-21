package com.dylan.remotepad.core.ui.pad

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.RpMicIcon
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.glow
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 小長條鍵（Options／Share／Create）或圓鍵（PS、L3／R3、MIC）。只管外觀。
 *
 * @param round true 時畫成圓鍵。
 * @param showLabel 要不要把 [label] 畫在鍵面上。長條鍵預設要；圓鍵預設不要（PS 鍵維持空白），
 *   但 L3／R3 這種「兩顆長得一模一樣、只能靠字分辨」的圓鍵要傳 true（實機回饋 一-2）。
 * @param icon 有圖示時取代文字；參數是 (顏色, 邊長)，由這裡按鍵面大小算出來
 *   （MIC 鍵畫麥克風圖示，回饋 一-4「觸控板上方的按鈕是什麼？」）。
 */
@Composable
fun SmallButton(
    label: String,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    round: Boolean = false,
    showLabel: Boolean = !round,
    icon: (@Composable (Color, Dp) -> Unit)? = null,
    width: Dp = RemotePadDimens.smallPadWidth,
    height: Dp = RemotePadDimens.smallPadHeight,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val shape = if (round) shapes.pad else shapes.padShoulder
    val resolvedWidth = if (round) height else width

    val fill by animateColorAsState(
        targetValue = if (pressed) colors.padPressed else colors.padFill,
        animationSpec = tween(
            durationMillis = if (pressed) motion.padPressInMillis else motion.padPressOutMillis,
            easing = motion.pressEasing,
        ),
        label = "smallPadFill",
    )

    Box(
        modifier = modifier
            .size(resolvedWidth, height)
            .glow(
                color = colors.glow,
                shape = shape,
                radius = 12.dp,
                enabled = colors.hasGlow && pressed,
            )
            .background(fill, shape)
            .border(shapes.padStrokeWidth, colors.padStroke, shape)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val contentColor = if (pressed) colors.onPrimary else colors.textMuted
        when {
            // 圖示優先：畫在鍵面正中，邊長取鍵面短邊的一半，圓鍵邊框與圖示之間才留得住呼吸感
            icon != null -> icon(contentColor, minOf(resolvedWidth, height) * ICON_RATIO)

            showLabel -> {
                // 自動縮字：SHARE／OPTIONS 這種長標籤在 0.09 的按鈕寬度裡放不下，
                // 以前會被裁成 SHAR／OPTIO（實機回饋 一-2）。BasicText 的 autoSize 會在
                // 給定的寬度內逐步降字級，比硬編更小的字級更耐得住各語系與各螢幕密度。
                // 圓鍵（L3／R3）走同一套，字級規則不另開一份。
                BasicText(
                    text = label,
                    style = RemotePadTheme.type.label.localized().copy(color = contentColor),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = MIN_LABEL_SP,
                        maxFontSize = RemotePadTheme.type.label.fontSize,
                        stepSize = LABEL_STEP_SP,
                    ),
                    modifier = Modifier.padding(horizontal = LABEL_INSET),
                )
            }
        }
    }
}

@Preview(name = "SmallButton", showBackground = true)
@Composable
private fun SmallButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton(label = "Share", pressed = false)
            SmallButton(label = "Options", pressed = true)
            SmallButton(label = "PS", pressed = false, round = true, height = 30.dp)
            SmallButton(label = "L3", pressed = false, round = true, showLabel = true, height = 30.dp)
            SmallButton(
                label = "MIC",
                pressed = false,
                round = true,
                height = 30.dp,
                icon = { color, size -> RpMicIcon(color = color, size = size) },
            )
        }
    }
}

/** 標籤自動縮字的下限與級距（一-2）。 */
private val MIN_LABEL_SP = 6.sp
private val LABEL_STEP_SP = 0.5.sp

/** 圓鍵裡的字左右各留一點，autoSize 才不會把字頂到圓形邊框上。 */
private val LABEL_INSET = 2.dp

/** 圖示邊長相對鍵面短邊的比例。 */
private const val ICON_RATIO = 0.5f
