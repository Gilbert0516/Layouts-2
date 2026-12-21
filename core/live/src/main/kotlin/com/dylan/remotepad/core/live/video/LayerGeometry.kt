package com.dylan.remotepad.core.live.video

import com.dylan.remotepad.core.live.api.NormRect

/**
 * 一個圖層實際要畫的位置與取樣範圍。可變、由呼叫端持有一份重用（docs/28 §8.1：每拍不配置物件）。
 *
 * - `left／top／right／bottom`：畫布上的正規化座標，原點左上、y 往下（跟 [NormRect] 一樣）
 * - `u0／v0／u1／v1`：內容的取樣範圍，紋理座標、原點左下（GL 慣例）。只做置中裁切，上下對稱，
 *   所以 v 的方向對結果沒有影響
 */
internal class Placement {
    var left = 0f
    var top = 0f
    var right = 1f
    var bottom = 1f
    var u0 = 0f
    var v0 = 0f
    var u1 = 1f
    var v1 = 1f

    val isEmpty: Boolean get() = right <= left || bottom <= top
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun set(rect: NormRect) = set(rect.left, rect.top, rect.right, rect.bottom)

    fun set(left: Float, top: Float, right: Float, bottom: Float) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
        u0 = 0f
        v0 = 0f
        u1 = 1f
        v1 = 1f
    }

    /** GL 的 NDC：x 往右、y 往上，-1 到 1。給頂點著色器的 `uRect`（左、下、右、上）。 */
    val ndcLeft: Float get() = left * 2f - 1f
    val ndcRight: Float get() = right * 2f - 1f
    val ndcBottom: Float get() = 1f - bottom * 2f
    val ndcTop: Float get() = 1f - top * 2f
}

/**
 * 圖層矩形的換算（docs/28 §7.2）。比例一律用畫布的**像素**算：[NormRect] 兩軸各自正規化，
 * 直接拿正規化的寬高比會在 16:9 畫布上差 1.78 倍。
 */
internal object LayerGeometry {

    /**
     * 把 [contentWidth]×[contentHeight] 的內容放進畫布上的 [rect]。
     *
     * - [GameFit.FIT]：等比縮到放得進去、置中，取樣整張
     * - [GameFit.FILL]：位置就是 [rect]，取樣範圍置中裁掉多出來的那一邊
     *
     * 任何一個尺寸不合法時退回「拉伸填滿 [rect]」，畫面比例錯總比整層不見好查。
     */
    fun place(
        rect: NormRect,
        fit: GameFit,
        contentWidth: Int,
        contentHeight: Int,
        canvasWidth: Int,
        canvasHeight: Int,
        out: Placement,
    ) = place(rect.left, rect.top, rect.right, rect.bottom, fit, contentWidth, contentHeight, canvasWidth, canvasHeight, out)

    /** 同上，矩形拆成四個值傳（[out] 可以就是四個值的來源，會先讀完再寫）。 */
    fun place(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        fit: GameFit,
        contentWidth: Int,
        contentHeight: Int,
        canvasWidth: Int,
        canvasHeight: Int,
        out: Placement,
    ) {
        out.set(left, top, right, bottom)
        val rectWidthPx = (right - left) * canvasWidth
        val rectHeightPx = (bottom - top) * canvasHeight
        if (contentWidth <= 0 || contentHeight <= 0 || rectWidthPx <= 0f || rectHeightPx <= 0f) return
        val contentAspect = contentWidth.toFloat() / contentHeight
        val rectAspect = rectWidthPx / rectHeightPx
        when (fit) {
            GameFit.FIT -> {
                val drawWidthPx: Float
                val drawHeightPx: Float
                if (contentAspect > rectAspect) {
                    drawWidthPx = rectWidthPx
                    drawHeightPx = rectWidthPx / contentAspect
                } else {
                    drawHeightPx = rectHeightPx
                    drawWidthPx = rectHeightPx * contentAspect
                }
                val insetX = (rectWidthPx - drawWidthPx) / 2f / canvasWidth
                val insetY = (rectHeightPx - drawHeightPx) / 2f / canvasHeight
                out.left = left + insetX
                out.right = right - insetX
                out.top = top + insetY
                out.bottom = bottom - insetY
            }
            GameFit.FILL -> {
                if (contentAspect > rectAspect) {
                    // 內容比較寬：左右裁
                    val visible = rectAspect / contentAspect
                    out.u0 = (1f - visible) / 2f
                    out.u1 = 1f - out.u0
                } else {
                    val visible = contentAspect / rectAspect
                    out.v0 = (1f - visible) / 2f
                    out.v1 = 1f - out.v0
                }
            }
        }
    }

    /**
     * 圓形鏡頭用：[rect] 不是正方形時取置中、邊長等於短邊的正方形（畫成正圓，不是橢圓或膠囊）。
     */
    fun centeredSquare(rect: NormRect, canvasWidth: Int, canvasHeight: Int, out: Placement) {
        out.set(rect)
        val widthPx = rect.width * canvasWidth
        val heightPx = rect.height * canvasHeight
        if (widthPx <= 0f || heightPx <= 0f) return
        val side = minOf(widthPx, heightPx)
        val insetX = (widthPx - side) / 2f / canvasWidth
        val insetY = (heightPx - side) / 2f / canvasHeight
        out.left = rect.left + insetX
        out.right = rect.right - insetX
        out.top = rect.top + insetY
        out.bottom = rect.bottom - insetY
    }

    /**
     * 純淨模式的預覽：把 [contentWidth]×[contentHeight] 的畫布等比置中放進 [boxWidth]×[boxHeight]
     * 的螢幕，結果寫進 [out]（x、y、寬、高，GL 視窗座標，原點左下）。上下或左右對稱留黑，
     * 所以原點在左下還是左上算出來一樣。
     */
    fun letterbox(contentWidth: Int, contentHeight: Int, boxWidth: Int, boxHeight: Int, out: IntArray) {
        if (contentWidth <= 0 || contentHeight <= 0 || boxWidth <= 0 || boxHeight <= 0) {
            out[0] = 0
            out[1] = 0
            out[2] = boxWidth.coerceAtLeast(0)
            out[3] = boxHeight.coerceAtLeast(0)
            return
        }
        // 用長整數交叉相乘比較，避免浮點把 1920×1080 這種剛好相等的比例判成差一點點
        val width: Int
        val height: Int
        if (contentWidth.toLong() * boxHeight >= boxWidth.toLong() * contentHeight) {
            width = boxWidth
            height = ((boxWidth.toLong() * contentHeight + contentWidth / 2) / contentWidth).toInt().coerceIn(1, boxHeight)
        } else {
            height = boxHeight
            width = ((boxHeight.toLong() * contentWidth + contentHeight / 2) / contentHeight).toInt().coerceIn(1, boxWidth)
        }
        out[0] = (boxWidth - width) / 2
        out[1] = (boxHeight - height) / 2
        out[2] = width
        out[3] = height
    }
}
