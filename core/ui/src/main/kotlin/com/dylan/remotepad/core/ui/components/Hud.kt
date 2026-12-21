package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 沉浸頁的 HUD 框架（05 §7）。
 *
 * 這一組元件的共同語言是「四角角標 + 等寬小字 + 一個狀態點」：沉浸頁要讓出畫面，
 * 所以資訊都做成貼著安全區、低干擾、可淡出的形式，而不是一般的卡片。
 *
 * 版面約定（控制器頁與串流頁共用）：
 * - 四角角標畫在 [hudSafeArea] 的四個角；
 * - 頂部資訊列同樣套 [hudSafeArea]，左右再內縮 [HudContentInset]，讓文字落在角標的橫線之後；
 * - 左下角的階段條用同一組內距。
 */

/** 按住退出的毫秒數；放開就取消。1.2 秒實機回報太久，0.6 秒仍足以擋掉誤觸。 */
private const val HOLD_TO_EXIT_MILLIS = 600f

/**
 * HUD 可點元件的點擊高度；05 §10 要求點擊區至少 48dp。
 * 看得到的外框只有 [HUD_CONTROL]，上下各多出一段透明的點擊區（實機回報 48dp 外框太大）。
 */
private val HUD_TOUCH = 48.dp

/** HUD 晶片與圖示按鈕看得到的外框高度。 */
private val HUD_CONTROL = 34.dp

/** 晶片與按住退出裡的圖示尺寸。 */
private val HUD_ICON = 16.dp

/** 設定晶片的最大寬度：佈局名很長時省略，不去擠左邊的連線狀態。 */
private val HUD_CHIP_MAX_WIDTH = 200.dp

/** 晶片與按住退出的字：比 label 小一級、字距收窄，外框才能跟著變薄。 */
@Composable
private fun hudControlText() = RemotePadTheme.type.label.localized().copy(
    fontSize = 10.sp,
    lineHeight = 12.sp,
    letterSpacing = 1.5.sp,
)

/** 分區小角標的長度（[HudPanel] 用）。 */
private val HUD_BRACKET = 14.dp

/** 畫面四角角標的長度。 */
private val HUD_FRAME_BRACKET = 28.dp

/** 角標與安全區邊緣之間的留白。 */
private val HUD_EDGE_MARGIN = 8.dp

/** 頂部資訊列相對角標的左右內縮：角標橫線長度再多一點，文字才不會壓在線上。 */
val HudContentInset: Dp = HUD_FRAME_BRACKET + 6.dp

/**
 * HUD 的安全區：只避開挖孔，再往內留一點邊。角標與資訊列都以它為準。
 *
 * 刻意不避系統手勢區：手勢區只攔「從邊緣往內滑」，點擊不受影響，而 HUD 上全是點擊與按住。
 * 算進手勢區時實機上四周多留了 40～60dp，角標離邊太遠（回饋）。
 */
fun Modifier.hudSafeArea(): Modifier = composed {
    windowInsetsPadding(WindowInsets.displayCutout).padding(HUD_EDGE_MARGIN)
}

/** HUD 共用的點擊判定：按下吃掉事件，放開在範圍內才算點擊。 */
private fun Modifier.hudTap(onClick: () -> Unit): Modifier = pointerInput(onClick) {
    awaitEachGesture {
        awaitFirstDown().consume()
        if (waitForUpOrCancellation() != null) onClick()
    }
}

/**
 * 角落框線：只畫四個角的 L 形短線，不做封閉外框。
 *
 * 封閉外框會把沉浸畫面切成一格一格的；只畫角就足夠暗示「這是一塊 HUD」。
 */
@Composable
fun HudBrackets(
    modifier: Modifier = Modifier,
    color: Color = RemotePadTheme.colors.outline,
    length: Dp = HUD_BRACKET,
    stroke: Dp = RemotePadTheme.shapes.padStrokeWidth,
) {
    Canvas(modifier) {
        val len = length.toPx()
        val w = size.width
        val h = size.height
        val s = stroke.toPx()
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(color, Offset(x, y), Offset(x + dx * len, y), s, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x, y + dy * len), s, StrokeCap.Square)
        }
        corner(0f, 0f, 1f, 1f)
        corner(w, 0f, -1f, 1f)
        corner(0f, h, 1f, -1f)
        corner(w, h, -1f, -1f)
    }
}

/**
 * 帶角落框線的資訊塊。
 *
 * @param content 內容由呼叫端決定（文字、圖示按鈕都可以）。
 */
@Composable
fun HudPanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = modifier
            .background(colors.surface.copy(alpha = 0.72f), RemotePadTheme.shapes.small)
            .border(RemotePadTheme.shapes.padStrokeWidth, colors.outline, RemotePadTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        content()
        // 必須用 matchParentSize：fillMaxSize 會把包內容的 Box 撐成整個可用空間，
        // 實機上左上狀態塊因此變成一整片大框，把右邊的設定與退出擠到只剩幾 px
        HudBrackets(modifier = Modifier.matchParentSize(), color = colors.primaryBright.copy(alpha = 0.55f))
    }
}

/**
 * 左上角的連線狀態：方形狀態點 + `LINK // 裝置名`，第二行是電量或階段文字。
 *
 * 不加底板：參考畫面的狀態是直接浮在畫面上的一行字，底板會讓左上角變成一塊卡片。
 *
 * @param linkText 完整的一行（例如 `LINK // PS5-101`），[hostName] 那一段會用主色標出來。
 * @param status 決定狀態點與 `LINK //` 的顏色：綠＝已連線、黃＝連線中、紅＝失敗／結束。
 */
@Composable
fun HudLinkStatus(
    linkText: String,
    hostName: String,
    secondaryText: String?,
    status: RpStatus,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val statusColor = hudStatusColor(status)
    val line = displayCase(linkText)
    val name = displayCase(hostName)
    val nameStart = if (name.isEmpty()) -1 else line.lastIndexOf(name)
    val annotated = buildAnnotatedString {
        if (nameStart < 0) {
            withStyle(SpanStyle(color = statusColor)) { append(line) }
        } else {
            withStyle(SpanStyle(color = statusColor)) { append(line.substring(0, nameStart)) }
            withStyle(SpanStyle(color = colors.primaryBright)) { append(name) }
            withStyle(SpanStyle(color = statusColor)) { append(line.substring(nameStart + name.length)) }
        }
    }
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(statusColor, RectangleShape),
            )
            Text(
                text = annotated,
                style = RemotePadTheme.type.label.localized(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (secondaryText != null) {
            Text(
                text = displayCase(secondaryText),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 對齊到狀態點右邊的文字起點（點 9dp + 間距 8dp）
                modifier = Modifier.padding(start = 17.dp),
            )
        }
    }
}

@Composable
private fun hudStatusColor(status: RpStatus): Color {
    val colors = RemotePadTheme.colors
    return when (status) {
        RpStatus.READY -> colors.ready
        RpStatus.IDLE -> colors.accent
        RpStatus.FAILED -> colors.error
    }
}

/**
 * 右上角的「按住退出」。
 *
 * 用按住而不是點一下：沉浸頁沒有系統列，一顆普通按鈕太容易在玩遊戲時誤觸。
 * 平常只是一行淡字（參考畫面的樣子），按住時字轉紅、下方一條進度線走完才退出，放開就取消。
 */
@Composable
fun HudHoldToExit(
    text: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    var progress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val animProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(120),
        label = "holdToExit",
    )
    val holding = animProgress > 0f
    val tint = if (holding) colors.error else colors.textSecondary

    Column(
        modifier = modifier
            .heightIn(min = HUD_TOUCH)
            // 進度線跟文字一樣寬：用內容的固有寬度，而不是上層給的 max（沉浸頁就是整個畫面寬）
            .width(IntrinsicSize.Max)
            .semantics {
                contentDescription = text
                role = Role.Button
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown().consume()
                    // 按住期間把進度推到 1，放開就取消；走完才真的退出
                    val job: Job = scope.launch {
                        progress = 0f
                        while (progress < 1f) {
                            delay(16)
                            progress = (progress + 16f / HOLD_TO_EXIT_MILLIS).coerceAtMost(1f)
                        }
                        onExit()
                    }
                    waitForUpOrCancellation()
                    job.cancel()
                    progress = 0f
                }
            }
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RpCloseIcon(color = tint, size = HUD_ICON)
            Text(
                text = displayCase(text),
                style = hudControlText(),
                color = tint,
                maxLines = 1,
            )
        }
        // 平常透明、只佔位，按住才看得到；佔位是為了按下時版面不跳
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (holding) colors.outline else Color.Transparent),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animProgress)
                    .height(2.dp)
                    .background(colors.error),
            )
        }
    }
}

/**
 * 設定入口晶片：等化器圖示 + 一段字（控制器頁是目前佈局名，串流頁是「快捷面板」）。
 *
 * 參考畫面把「現在用什麼」與「去設定」合成同一顆：看得到目前狀態，點下去就能改。
 */
@Composable
fun HudMenuChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit = { RpSlidersIcon(it, size = HUD_ICON) },
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    // 外層是 48dp 高的透明點擊區，裡面才是 34dp 的外框
    Box(
        modifier = modifier
            .height(HUD_TOUCH)
            .hudTap(onClick)
            .semantics {
                contentDescription = text
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(HUD_CONTROL)
                .widthIn(max = HUD_CHIP_MAX_WIDTH)
                .background(colors.surface.copy(alpha = 0.72f), shapes.small)
                .border(shapes.padStrokeWidth, colors.primary.copy(alpha = 0.6f), shapes.small)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon(colors.primaryBright)
            Text(
                text = displayCase(text),
                style = hudControlText(),
                color = colors.primaryBright,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * 純圖示的 HUD 按鈕（編輯佈局）。自繪圖示，不用 emoji。
 *
 * @param icon 由呼叫端傳入自繪圖示（見 `RpPencilIcon`）。
 */
@Composable
fun HudIconButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    // 外層 48×48dp 的透明點擊區，裡面才是 34dp 的方框。
    // 以前寬只有 42dp，沒到 05 §10 的 48dp 下限，實機上鉛筆鈕特別難點中（回饋 四-2）。
    Box(
        modifier = modifier
            .size(HUD_TOUCH)
            .hudTap(onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(HUD_CONTROL)
                .background(colors.surface.copy(alpha = 0.72f), shapes.small)
                .border(shapes.padStrokeWidth, colors.primary.copy(alpha = 0.6f), shapes.small),
            contentAlignment = Alignment.Center,
        ) {
            icon(colors.textSecondary)
        }
    }
}

/**
 * 畫面四角的角標。
 *
 * 呼叫端要讓它**畫在按鍵圖層的背後**，並套上 [hudSafeArea]：角標落在安全區的四個角，
 * 頂部資訊列與它共用同一個邊界，所以文字、晶片永遠在角標的範圍內。
 */
@Composable
fun HudScreenFrame(
    modifier: Modifier = Modifier,
    color: Color = RemotePadTheme.colors.primary.copy(alpha = 0.6f),
) {
    val strokeWidth = RemotePadTheme.shapes.focusWidth
    Canvas(modifier.fillMaxSize()) {
        val len = HUD_FRAME_BRACKET.toPx()
        val s = strokeWidth.toPx()
        // 線寬的一半往內收，線才不會有一半畫到安全區外面
        val half = s / 2f
        val w = size.width - half
        val h = size.height - half
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(color, Offset(x, y), Offset(x + dx * len, y), s, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x, y + dy * len), s, StrokeCap.Square)
        }
        corner(half, half, 1f, 1f)
        corner(w, half, -1f, 1f)
        corner(half, h, 1f, -1f)
        corner(w, h, -1f, -1f)
    }
}

/**
 * 左下角的連線階段條（參考畫面左下那三段斜切短條）。
 *
 * 每一段代表一個階段：亮起的段數＝走到第幾步；失敗時整組轉紅。
 * 它不是裝飾：一眼就能看出「卡在哪一步」，不必讀字。
 */
@Composable
fun HudStageBars(
    filled: Int,
    modifier: Modifier = Modifier,
    total: Int = 3,
    failed: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val lit = if (failed) colors.error else colors.primaryBright
    val dim = colors.outline
    Canvas(modifier.size(width = STAGE_BAR_WIDTH * total + STAGE_BAR_GAP * (total - 1), height = STAGE_BAR_HEIGHT)) {
        val barW = STAGE_BAR_WIDTH.toPx()
        val gap = STAGE_BAR_GAP.toPx()
        val h = size.height
        val skew = h
        repeat(total) { i ->
            val x = i * (barW + gap)
            val path = Path().apply {
                moveTo(x + skew, 0f)
                lineTo(x + barW, 0f)
                lineTo(x + barW - skew, h)
                lineTo(x, h)
                close()
            }
            // 已亮的段由亮到暗，跟參考畫面一樣有往右「流過去」的方向感
            val color = if (failed || i < filled) lit.copy(alpha = 1f - i * 0.22f) else dim
            drawPath(path, color)
        }
    }
}

private val STAGE_BAR_WIDTH = 20.dp
private val STAGE_BAR_HEIGHT = 5.dp
private val STAGE_BAR_GAP = 6.dp

/** 串流頁頂部的漸層蒙層：只墊在 HUD 資訊列後面，讓字在亮的遊戲畫面上也讀得到。 */
@Composable
fun HudTopScrim(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(HUD_SCRIM_HEIGHT)
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.62f),
                    1f to Color.Transparent,
                ),
            ),
    )
}

private val HUD_SCRIM_HEIGHT = 112.dp

/** 虛線分隔（目前只用在預覽，保留給後續的 HUD 分區）。 */
@Composable
fun HudDashedDivider(modifier: Modifier = Modifier) {
    val color = RemotePadTheme.colors.outline
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
        )
    }
}

@Preview(name = "Hud", showBackground = true, widthDp = 720)
@Composable
private fun HudPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudLinkStatus(
                    linkText = "LINK // Galaxy Tab S7",
                    hostName = "Galaxy Tab S7",
                    secondaryText = "BAT 100%",
                    status = RpStatus.READY,
                )
                HudMenuChip(text = "Default", onClick = {})
                HudIconButton(label = "Edit", onClick = {}, icon = { RpPencilIcon(it) })
                HudHoldToExit(text = "Hold to exit", onExit = {})
            }
            HudStageBars(filled = 2)
        }
    }
}
