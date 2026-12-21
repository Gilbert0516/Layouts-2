package com.dylan.remotepad.core.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.R
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 等待面板的一行。
 *
 * core-ui 不依賴 core-session，所以日誌事件由 feature 端先翻成在地化文字再傳進來。
 *
 * @param elapsedMs 距離這一輪開始的毫秒數，顯示成 `00:12`。
 */
@Immutable
data class ConnectWaitLine(
    val elapsedMs: Long,
    val text: String,
)

/**
 * 長時間連線的等待面板（免 PIN 註冊、遠端連線共用；docs/16 §9 等待頁改版）。
 *
 * 打洞一跑二三十秒，中間一大段是等 PlayStation Network 把請求推給主機，App 端什麼都沒動。
 * 只放轉圈時使用者分不出「在做事」和「卡死了」，所以由上到下給四樣東西：
 * 分段進度與計時、終端機式的即時日誌、可展開的原始 log、輪播小提示。
 *
 * @param steps 每一段的標籤，一段一格。
 * @param currentStep 正在跑的那一段（從 0 起算）；前面的算完成，等於 `steps.size` 表示全部完成。
 * @param running 還在跑才閃游標、脈動目前段、計時往上走。
 * @param startedAtMs 這一輪開始時的 `SystemClock.elapsedRealtime()`；null 時不顯示計時。
 * @param lines 整理過的事件，舊到新。
 * @param rawLines 原始 log（英文），收在「詳細資料」裡。
 * @param tips 輪播提示；空的就不畫提示卡。
 * @param estimate 預估時間說明；null 時不顯示。
 */
@Composable
fun ConnectWaitPanel(
    steps: List<String>,
    currentStep: Int,
    running: Boolean,
    startedAtMs: Long?,
    lines: List<ConnectWaitLine>,
    rawLines: List<ConnectWaitLine>,
    tips: List<String>,
    modifier: Modifier = Modifier,
    estimate: String? = stringResource(R.string.rp_connect_wait_estimate),
) {
    var showRaw by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        WaitHeader(
            steps = steps,
            currentStep = currentStep,
            running = running,
            startedAtMs = startedAtMs,
            estimate = estimate,
        )
        ConnectWaitLog(
            lines = lines,
            running = running,
            // 新一輪（重試）時把「哪些行算新的」重新起算
            roundKey = startedAtMs,
            announceLatest = true,
        )
        Column {
            TextActionButton(
                text = stringResource(
                    if (showRaw) R.string.rp_connect_wait_details_hide else R.string.rp_connect_wait_details_show,
                ),
                onClick = { showRaw = !showRaw },
            )
            ExpandSection(visible = showRaw) {
                RawLogBlock(rawLines = rawLines)
            }
        }
        if (tips.isNotEmpty()) {
            TipCard(tips = tips)
        }
    }
}

/**
 * 失敗或取消之後的「看看剛才發生什麼事」：預設收合，只有一顆文字按鈕。
 *
 * 失敗文案只能講結論，想知道卡在哪一步的人（或要回報問題的人）需要看過程；
 * 但失敗頁的主角是下一步怎麼辦，所以這裡不放進度與提示，保持精簡。
 */
@Composable
fun ConnectLogDetails(
    lines: List<ConnectWaitLine>,
    rawLines: List<ConnectWaitLine>,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        TextActionButton(
            text = stringResource(
                if (expanded) R.string.rp_connect_wait_details_hide else R.string.rp_connect_wait_details_show,
            ),
            onClick = { expanded = !expanded },
        )
        ExpandSection(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                ConnectWaitLog(lines = lines, running = false, roundKey = null, announceLatest = false)
                if (rawLines.isNotEmpty()) {
                    RawLogBlock(rawLines = rawLines)
                }
            }
        }
    }
}

/**
 * 兩個頁面共用的提示清單。
 *
 * @param forSetup 註冊頁才放「只需設定一次」那條；遠端連線每次都要等，講這句反而是錯的。
 */
@Composable
fun connectWaitTips(forSetup: Boolean): List<String> {
    val setupOnce = stringResource(R.string.rp_connect_wait_tip_setup_once)
    val sameWifi = stringResource(R.string.rp_connect_wait_tip_same_wifi)
    val wake = stringResource(R.string.rp_connect_wait_tip_wake_settings)
    val psnWait = stringResource(R.string.rp_connect_wait_tip_psn_wait)
    val wifi5 = stringResource(R.string.rp_connect_wait_tip_5ghz)
    val mobile = stringResource(R.string.rp_connect_wait_tip_mobile_data)
    return remember(forSetup, setupOnce, sameWifi, wake, psnWait, wifi5, mobile) {
        buildList {
            if (forSetup) add(setupOnce)
            add(psnWait)
            add(sameWifi)
            add(wake)
            add(wifi5)
            add(mobile)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 標頭：目前段 + 計時 + 分段條 + 預估
// ---------------------------------------------------------------------------------------------

@Composable
private fun WaitHeader(
    steps: List<String>,
    currentStep: Int,
    running: Boolean,
    startedAtMs: Long?,
    estimate: String?,
) {
    val colors = RemotePadTheme.colors
    val type = RemotePadTheme.type
    val elapsed = rememberElapsedMs(startedAtMs, running)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val label = steps.getOrNull(currentStep.coerceIn(0, (steps.size - 1).coerceAtLeast(0)))
            Text(
                text = label.orEmpty(),
                style = type.titleSmall.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (elapsed != null) {
                Text(
                    text = formatElapsed(elapsed),
                    // 數字字型、標題字級：計時是看一眼的輔助，不能比目前步驟還搶眼
                    style = type.number.copy(
                        fontSize = type.titleSmall.fontSize,
                        lineHeight = type.titleSmall.lineHeight,
                    ),
                    color = colors.primaryBright,
                )
            }
        }
        SegmentBar(steps = steps, currentStep = currentStep, running = running)
        if (estimate != null) {
            Text(
                text = estimate,
                style = type.bodySmall.localized(),
                color = colors.textMuted,
            )
        }
    }
}

/** 一段一格的進度條；配色規則同 [StepIndicator]，目前段在跑的時候輕輕脈動。 */
@Composable
private fun SegmentBar(steps: List<String>, currentStep: Int, running: Boolean) {
    if (steps.isEmpty()) return
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val total = steps.size
    val description = stringResource(R.string.rp_step_of, (currentStep + 1).coerceIn(1, total), total)

    val pulse: State<Float>? = if (motion.enabled && running) {
        rememberInfiniteTransition(label = "segmentPulse").animateFloat(
            initialValue = PULSE_MIN_ALPHA,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                tween(PULSE_MILLIS, easing = motion.standardEasing),
                RepeatMode.Reverse,
            ),
            label = "segmentPulseAlpha",
        )
    } else {
        null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SEGMENT_HEIGHT)
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(total) { i ->
            val isCurrent = i == currentStep
            val target = when {
                i < currentStep -> colors.primary
                // Mecha 的 primary 與 primaryBright 同色，目前段改用 accent 才分得出來（同 StepIndicator）
                isCurrent -> if (colors.hasAccent) colors.accent else colors.primaryBright
                else -> colors.outline
            }
            val fill by animateColorAsState(
                target,
                tween(motion.stepMillis, easing = motion.standardEasing),
                label = "segmentFill",
            )
            Box(
                Modifier
                    .weight(1f)
                    .height(SEGMENT_HEIGHT)
                    .graphicsLayer {
                        // 只在繪製階段讀動畫值，脈動不會每幀觸發重組
                        alpha = if (isCurrent) pulse?.value ?: 1f else 1f
                    }
                    .background(fill, shapes.small),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 終端機日誌
// ---------------------------------------------------------------------------------------------

/**
 * 終端機式日誌：`00:12  文字`，新的在下面，自動捲到底，在跑的時候最後閃一個方塊游標。
 *
 * @param roundKey 換一輪時跟著變，用來重新判斷「哪些行是新進來的」要做進場動畫。
 * @param announceLatest 在跑的面板才讓 TalkBack 念最新一行；失敗後的回顧不需要被打斷。
 */
@Composable
private fun ConnectWaitLog(
    lines: List<ConnectWaitLine>,
    running: Boolean,
    roundKey: Long?,
    announceLatest: Boolean,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val style = RemotePadTheme.type.mono
    val metrics = rememberMonoMetrics(style)
    val scroll = rememberScrollState()
    // 第一次出現時已經在清單裡的行不做進場動畫（例如轉螢幕、從失敗頁展開），只動之後進來的
    val firstNewIndex = remember(roundKey) { lines.size }

    FollowBottom(scroll = scroll, animate = motion.enabled)

    val latest = lines.lastOrNull()?.text.orEmpty()
    val semanticsModifier = if (announceLatest) {
        Modifier.clearAndSetSemantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = latest
        }
    } else {
        Modifier
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LOG_MIN_HEIGHT, max = LOG_MAX_HEIGHT)
            .clip(shapes.panel)
            .background(colors.surfaceElevated)
            .border(shapes.hairline, colors.outline, shapes.panel)
            .then(semanticsModifier)
            .verticalScroll(scroll)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(LOG_ROW_GAP),
    ) {
        lines.forEachIndexed { index, line ->
            key(index) {
                LogRow(
                    line = line,
                    timeWidth = metrics.timeWidth,
                    style = style,
                    // 最新一行用主要文字色，舊的退一階，視線自然落在正在發生的事
                    textColorIsLatest = index == lines.lastIndex,
                    animateIn = motion.enabled && index >= firstNewIndex,
                )
            }
        }
        if (running || lines.isEmpty()) {
            CursorRow(metrics = metrics, blinking = running && motion.enabled)
        }
    }
}

@Composable
private fun LogRow(
    line: ConnectWaitLine,
    timeWidth: Dp,
    style: TextStyle,
    textColorIsLatest: Boolean,
    animateIn: Boolean,
) {
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val offsetPx = with(LocalDensity.current) { motion.screenOffset.toPx() }
    val progress = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) {
            progress.animateTo(1f, tween(motion.screenMillis, easing = motion.standardEasing))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = progress.value
                translationY = (1f - progress.value) * offsetPx
            },
        horizontalArrangement = Arrangement.spacedBy(LOG_TIME_GAP),
    ) {
        Text(
            text = formatElapsed(line.elapsedMs),
            style = style,
            color = colors.textMuted,
            modifier = Modifier.width(timeWidth),
            maxLines = 1,
        )
        Text(
            text = line.text,
            style = style,
            color = if (textColorIsLatest) colors.text else colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 最後一行後面的方塊游標；用 keyframes 做硬切換，像終端機而不是呼吸燈。 */
@Composable
private fun CursorRow(metrics: MonoMetrics, blinking: Boolean) {
    val colors = RemotePadTheme.colors
    val blink: State<Float>? = if (blinking) {
        rememberInfiniteTransition(label = "cursorBlink").animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = CURSOR_BLINK_MILLIS * 2
                    1f at 0
                    1f at CURSOR_BLINK_MILLIS - 1
                    0f at CURSOR_BLINK_MILLIS
                    0f at CURSOR_BLINK_MILLIS * 2 - 1
                },
                RepeatMode.Restart,
            ),
            label = "cursorBlinkAlpha",
        )
    } else {
        null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(metrics.lineHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(metrics.timeWidth + LOG_TIME_GAP))
        Box(
            Modifier
                .size(width = metrics.charWidth, height = metrics.lineHeight * CURSOR_HEIGHT_FRACTION)
                .graphicsLayer { alpha = blink?.value ?: 1f }
                .background(colors.primaryBright),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// 原始 log
// ---------------------------------------------------------------------------------------------

/** 原始 log：英文原文，更小更淡，固定 LTR（阿拉伯語介面下英文 log 靠右排會很難讀）。 */
@Composable
private fun RawLogBlock(rawLines: List<ConnectWaitLine>) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val base = RemotePadTheme.type.mono
    val style = remember(base) {
        base.copy(fontSize = base.fontSize * RAW_TEXT_SCALE, lineHeight = base.lineHeight * RAW_TEXT_SCALE)
    }
    val metrics = rememberMonoMetrics(style)
    val scroll = rememberScrollState()
    // 區塊強制 LTR 之前先記下介面方向：空狀態那句是在地化文字，要照介面方向排
    val outerDirection = LocalLayoutDirection.current
    FollowBottom(scroll = scroll, animate = motion.enabled)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = RAW_MAX_HEIGHT)
                .clip(shapes.panel)
                .background(colors.surface)
                .border(shapes.hairline, colors.outline, shapes.panel)
                .verticalScroll(scroll)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (rawLines.isEmpty()) {
                CompositionLocalProvider(LocalLayoutDirection provides outerDirection) {
                    Text(
                        text = stringResource(R.string.rp_connect_wait_details_empty),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.textMuted,
                    )
                }
            }
            rawLines.forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = formatElapsed(line.elapsedMs),
                        style = style,
                        color = colors.textMuted,
                        modifier = Modifier.width(metrics.timeWidth),
                        maxLines = 1,
                    )
                    Text(
                        text = line.text,
                        style = style,
                        color = colors.textMuted,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 提示卡
// ---------------------------------------------------------------------------------------------

/**
 * 輪播提示：每 6 秒換一條。動畫關閉時照樣換，只是沒有淡入淡出。
 *
 * 高度以最長那條撐開：不這樣做的話每換一條，下面的取消按鈕就跟著上下跳。
 */
@Composable
private fun TipCard(tips: List<String>) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    var index by rememberSaveable(tips.size) { mutableIntStateOf(0) }

    LaunchedEffect(tips.size) {
        if (tips.size < 2) return@LaunchedEffect
        while (true) {
            delay(TIP_ROTATE_MILLIS)
            index = (index + 1) % tips.size
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shapes.panel)
            .background(colors.surface)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = displayCase(stringResource(R.string.rp_connect_wait_tip_label)),
                style = RemotePadTheme.type.label.localized(),
                color = if (colors.hasAccent) colors.accent else colors.primaryBright,
                modifier = Modifier.weight(1f),
            )
            if (tips.size > 1) {
                TipDots(count = tips.size, selected = index)
            }
        }
        Box {
            // 隱形撐高：所有提示疊在一起量出最高的那條
            tips.forEach { tip ->
                Text(
                    text = tip,
                    style = RemotePadTheme.type.bodySmall.localized(),
                    modifier = Modifier
                        .alpha(0f)
                        .clearAndSetSemantics { },
                )
            }
            Crossfade(
                targetState = index.coerceIn(0, tips.lastIndex),
                animationSpec = tween(motion.themeSwitchMillis, easing = motion.standardEasing),
                label = "tipCrossfade",
            ) { i ->
                Text(
                    text = tips[i],
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun TipDots(count: Int, selected: Int) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    Row(
        modifier = Modifier.clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val fill by animateColorAsState(
                if (i == selected) colors.primaryBright else colors.outline,
                tween(motion.stateMillis, easing = motion.standardEasing),
                label = "tipDot",
            )
            Box(
                Modifier
                    .size(TIP_DOT_SIZE)
                    .background(fill, shapes.dot),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 共用小工具
// ---------------------------------------------------------------------------------------------

/** 收合區塊：動畫關閉時 motion 時長為 0，直接出現。 */
@Composable
private fun ExpandSection(visible: Boolean, content: @Composable () -> Unit) {
    val motion = RemotePadTheme.motion
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(motion.stateMillis)) + expandVertically(tween(motion.stepMillis)),
        exit = fadeOut(tween(motion.stateMillis)) + shrinkVertically(tween(motion.stepMillis)),
    ) {
        content()
    }
}

/**
 * 內容變高時跟著捲到底；使用者往上翻舊行時不把他拉回來，捲回底部才恢復跟隨。
 *
 * 註：[ScrollState.maxValue] 在第一次量測前是 Int.MAX_VALUE，那一次視為「在底部」。
 */
@Composable
private fun FollowBottom(scroll: ScrollState, animate: Boolean) {
    val slopPx = with(LocalDensity.current) { FOLLOW_SLOP.toPx() }
    LaunchedEffect(scroll, animate) {
        var lastMax = Int.MAX_VALUE
        snapshotFlow { scroll.maxValue }.collect { max ->
            val wasAtBottom = lastMax == Int.MAX_VALUE || scroll.value >= lastMax - slopPx
            lastMax = max
            if (wasAtBottom && max != Int.MAX_VALUE && scroll.value != max) {
                if (animate) scroll.animateScrollTo(max) else scroll.scrollTo(max)
            }
        }
    }
}

/** 經過時間：跑的時候每秒對齊整秒更新一次，停了就凍在最後的值。 */
@Composable
private fun rememberElapsedMs(startedAtMs: Long?, running: Boolean): Long? {
    val elapsed by produceState<Long?>(
        initialValue = startedAtMs?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) },
        startedAtMs,
        running,
    ) {
        if (startedAtMs == null) {
            value = null
            return@produceState
        }
        while (true) {
            val now = (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)
            value = now
            if (!running) break
            delay(1_000L - now % 1_000L)
        }
    }
    return elapsed
}

/** 等寬字的尺寸：時間欄寬以 `00:00` 實際量出來，字級放大時欄位跟著變寬，不會把時間擠成兩行。 */
@Immutable
private data class MonoMetrics(val timeWidth: Dp, val charWidth: Dp, val lineHeight: Dp)

@Composable
private fun rememberMonoMetrics(style: TextStyle): MonoMetrics {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(style, density) {
        val sample = measurer.measure(TIME_SAMPLE, style)
        with(density) {
            MonoMetrics(
                timeWidth = sample.size.width.toDp() + 1.dp,
                charWidth = (sample.size.width / TIME_SAMPLE.length).toDp(),
                lineHeight = sample.size.height.toDp(),
            )
        }
    }
}

/** `mm:ss`，超過一小時繼續累加分鐘；數字固定用 ASCII，欄寬才對得齊。 */
private fun formatElapsed(ms: Long): String {
    val totalSeconds = (ms / 1_000L).coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

private const val TIME_SAMPLE = "00:00"
private const val PULSE_MIN_ALPHA = 0.45f
private const val PULSE_MILLIS = 900
private const val CURSOR_BLINK_MILLIS = 530
private const val CURSOR_HEIGHT_FRACTION = 0.8f
private const val RAW_TEXT_SCALE = 0.9f
private const val TIP_ROTATE_MILLIS = 6_000L
private val SEGMENT_HEIGHT = 4.dp
private val LOG_MIN_HEIGHT = 120.dp
private val LOG_MAX_HEIGHT = 220.dp
private val RAW_MAX_HEIGHT = 180.dp
private val LOG_ROW_GAP = 4.dp
private val LOG_TIME_GAP = 10.dp
private val TIP_DOT_SIZE = 5.dp
private val FOLLOW_SLOP = 24.dp

@Preview(name = "ConnectWaitPanel", widthDp = 400, heightDp = 900, showBackground = true)
@Composable
private fun ConnectWaitPanelPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        ConnectWaitPanel(
            steps = listOf("Refreshing your account", "Opening a session", "Exchanging addresses", "Registering"),
            currentStep = 2,
            running = true,
            startedAtMs = SystemClock.elapsedRealtime() - 14_000L,
            estimate = "Usually takes 20–40 seconds",
            lines = listOf(
                ConnectWaitLine(400, "Account sign-in is still valid"),
                ConnectWaitLine(1_900, "Router has no UPnP, skipped"),
                ConnectWaitLine(2_600, "Public address: 113.87.*.*"),
                ConnectWaitLine(4_100, "Asked PlayStation Network to notify the console"),
                ConnectWaitLine(4_200, "Waiting for the console to answer…"),
            ),
            rawLines = listOf(
                ConnectWaitLine(1_900, "UPnP: no IGD found"),
                ConnectWaitLine(2_600, "STUN: public 113.87.x.x:40211"),
            ),
            tips = listOf(
                "You only set this up once. After that, Play on the home screen connects straight away.",
                "Most of this wait is PlayStation Network passing the request to your console. Nothing is stuck.",
            ),
        )
        ConnectLogDetails(
            lines = listOf(ConnectWaitLine(31_000, "Could not get through this time")),
            rawLines = emptyList(),
        )
    }
}
