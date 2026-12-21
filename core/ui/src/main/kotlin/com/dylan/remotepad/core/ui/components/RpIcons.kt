package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme

/**
 * 元件內建的線條圖示（05 §6）。全部自繪，不用 emoji、不用 Material 填色圖示。
 * 線寬與線端由主題決定：Hud 1.8dp 圓端、Mecha 2dp 方端。
 */

/** 勾（連線醫生通過）。 */
@Composable
fun RpCheckIcon(
    color: Color = RemotePadTheme.colors.ready,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.18f, h * 0.52f), Offset(w * 0.42f, h * 0.78f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.42f, h * 0.78f), Offset(w * 0.84f, h * 0.22f), stroke, shapes.iconCap)
    }
}

/** 叉（連線醫生失敗）。 */
@Composable
fun RpCrossIcon(
    color: Color = RemotePadTheme.colors.error,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.22f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), stroke, shapes.iconCap)
    }
}

/** 進行中（未判定）：中間一橫。 */
@Composable
fun RpPendingIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        drawLine(
            color,
            Offset(this.size.width * 0.2f, this.size.height * 0.5f),
            Offset(this.size.width * 0.8f, this.size.height * 0.5f),
            stroke,
            shapes.iconCap,
        )
    }
}

/**
 * 展開收合箭頭；[pointingDown] 為 true 時朝下（可展開），否則朝上（可收合）。
 * 點了會進子頁的列請改用 [RpChevronEndIcon]。
 */
@Composable
fun RpChevronIcon(
    pointingDown: Boolean,
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        val top = if (pointingDown) h * 0.38f else h * 0.62f
        val bottom = if (pointingDown) h * 0.62f else h * 0.38f
        drawLine(color, Offset(w * 0.24f, top), Offset(w * 0.5f, bottom), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.5f, bottom), Offset(w * 0.76f, top), stroke, shapes.iconCap)
    }
}

/**
 * 導航箭頭：指向行尾（LTR 朝右、RTL 朝左），用在點了會進子頁或跳出去的設定列。
 * 展開收合的列請改用 [RpChevronIcon]。
 */
@Composable
fun RpChevronEndIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        // 與 RpChevronIcon 同樣的長寬比，只是轉了 90 度；RTL 左右鏡像
        val near = if (rtl) w * 0.62f else w * 0.38f
        val far = if (rtl) w * 0.38f else w * 0.62f
        drawLine(color, Offset(near, h * 0.24f), Offset(far, h * 0.5f), stroke, shapes.iconCap)
        drawLine(color, Offset(far, h * 0.5f), Offset(near, h * 0.76f), stroke, shapes.iconCap)
    }
}

/** 左右對調（把佈局編輯器的面板換到另一側）：上下兩條反向箭頭。 */
@Composable
fun RpSwapSidesIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        // 上：往左；下：往右
        drawLine(color, Offset(w * 0.24f, h * 0.34f), Offset(w * 0.76f, h * 0.34f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.38f, h * 0.20f), Offset(w * 0.24f, h * 0.34f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.24f, h * 0.34f), Offset(w * 0.38f, h * 0.48f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.24f, h * 0.66f), Offset(w * 0.76f, h * 0.66f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.62f, h * 0.52f), Offset(w * 0.76f, h * 0.66f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.76f, h * 0.66f), Offset(w * 0.62f, h * 0.80f), stroke, shapes.iconCap)
    }
}

/** 佔位方框圖示，供頁面尚未提供自家圖示時使用。 */
@Composable
fun RpPlaceholderIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconCard,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val inset = stroke / 2f
        drawRect(
            color = color,
            topLeft = Offset(inset + this.size.width * 0.12f, inset + this.size.height * 0.12f),
            size = androidx.compose.ui.geometry.Size(
                this.size.width * 0.76f - stroke,
                this.size.height * 0.76f - stroke,
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = shapes.iconCap),
        )
    }
}

/** 設定／等化器：三條縱線各帶一個節點（HUD 的設定入口）。 */
@Composable
fun RpSlidersIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        val xs = listOf(w * 0.24f, w * 0.5f, w * 0.76f)
        val knobs = listOf(h * 0.34f, h * 0.66f, h * 0.42f)
        xs.forEachIndexed { index, x ->
            drawLine(color, Offset(x, h * 0.12f), Offset(x, h * 0.88f), stroke, shapes.iconCap)
            drawCircle(color, radius = w * 0.11f, center = Offset(x, knobs[index]))
        }
    }
}

/** 鉛筆（編輯目前佈局）。 */
@Composable
fun RpPencilIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        // 筆身：左下到右上的一條斜線，右下加一撇當筆尖
        drawLine(color, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.72f, h * 0.16f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.72f, h * 0.16f), Offset(w * 0.86f, h * 0.30f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.34f, h * 0.78f), stroke, shapes.iconCap)
    }
}

/** 叉（HUD 的「按住退出」）。 */
@Composable
fun RpCloseIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), stroke, shapes.iconCap)
    }
}


/**
 * 麥克風（虛擬手柄的 MIC 鍵）。
 *
 * 回饋 一-4 的原話是「觸控板上方的按鈕是什麼？」：那顆圓鍵以前一片空白，寫「MIC」三個字
 * 在圓鍵直徑裡會縮到幾乎讀不到，所以改畫圖示。線條版本，與其他 Rp* 圖示同一套語彙。
 */
@Composable
fun RpMicIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        // 上半：膠囊形的收音頭（兩條直邊 + 上下兩個半圓弧）
        val capsuleLeft = w * 0.36f
        val capsuleRight = w * 0.64f
        val capsuleTop = h * 0.14f
        val capsuleBottom = h * 0.56f
        val radius = (capsuleRight - capsuleLeft) / 2f
        drawLine(color, Offset(capsuleLeft, capsuleTop + radius), Offset(capsuleLeft, capsuleBottom - radius), stroke, shapes.iconCap)
        drawLine(color, Offset(capsuleRight, capsuleTop + radius), Offset(capsuleRight, capsuleBottom - radius), stroke, shapes.iconCap)
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(capsuleLeft, capsuleTop),
            size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = shapes.iconCap),
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(capsuleLeft, capsuleBottom - radius * 2f),
            size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = shapes.iconCap),
        )
        // 下半：托住收音頭的 U 形支架 + 一小段立柱
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, h * 0.40f),
            size = androidx.compose.ui.geometry.Size(w * 0.56f, h * 0.42f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke, cap = shapes.iconCap),
        )
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.88f), stroke, shapes.iconCap)
    }
}
