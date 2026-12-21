package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.NormRect

/**
 * 鏡頭小窗的位置計算（docs/28 §5.1「拖曳與縮放、四角吸附」、§7.5「位置存成相對座標，橫直各一份」）。
 *
 * 座標是 0 到 1 的相對值，但畫布不是正方形：橫式畫布上 x 的 0.02 比 y 的 0.02 長 16/9 倍。
 * 所以邊距與長寬比一律換算成「像素上相等」再算，否則吸到右下角時右邊距和下邊距看起來不一樣，
 * 拉大小窗時小窗會被壓扁。
 */
object CameraPlacement {

    /** 吸附到角落時離畫布邊緣的距離，以畫布寬度為單位。 */
    const val EDGE_MARGIN: Float = 0.02f

    /** 畫布寬高比（寬／高）。 */
    fun canvasAspect(orientation: LiveOrientation): Float = when (orientation) {
        LiveOrientation.LANDSCAPE -> 16f / 9f
        LiveOrientation.PORTRAIT -> 9f / 16f
    }

    /** 小窗寬度（相對畫布寬）可以調的範圍：橫式小窗不該蓋掉半個遊戲畫面，直式下半部本來就留給鏡頭。 */
    fun widthRange(orientation: LiveOrientation): ClosedFloatingPointRange<Float> = when (orientation) {
        LiveOrientation.LANDSCAPE -> 0.14f..0.45f
        LiveOrientation.PORTRAIT -> 0.30f..0.95f
    }

    /**
     * 聊天疊加框的寬度範圍（docs/28 §5.1「位置與透明度可調」）。橫式太窄一行放不下幾個字，
     * 直式下方本來就是整條給聊天。位置與大小沿用鏡頭小窗那一套四角吸附，只有範圍不同。
     */
    fun chatWidthRange(orientation: LiveOrientation): ClosedFloatingPointRange<Float> = when (orientation) {
        LiveOrientation.LANDSCAPE -> 0.20f..0.50f
        LiveOrientation.PORTRAIT -> 0.50f..0.95f
    }

    /** 小窗中心落在哪一個象限。 */
    fun cornerOf(rect: NormRect): Corner {
        val cx = (rect.left + rect.right) / 2f
        val cy = (rect.top + rect.bottom) / 2f
        return when {
            cx < 0.5f && cy < 0.5f -> Corner.TOP_LEFT
            cx >= 0.5f && cy < 0.5f -> Corner.TOP_RIGHT
            cx < 0.5f -> Corner.BOTTOM_LEFT
            else -> Corner.BOTTOM_RIGHT
        }
    }

    /** 保持大小，貼到 [corner]。 */
    fun snap(rect: NormRect, corner: Corner, orientation: LiveOrientation): NormRect {
        val aspect = canvasAspect(orientation)
        val mx = EDGE_MARGIN
        val my = EDGE_MARGIN * aspect
        val w = rect.width.coerceIn(0.01f, 1f - 2 * mx)
        val h = rect.height.coerceIn(0.01f, 1f - 2 * my)
        val left = when (corner) {
            Corner.TOP_LEFT, Corner.BOTTOM_LEFT -> mx
            Corner.TOP_RIGHT, Corner.BOTTOM_RIGHT -> 1f - mx - w
        }
        val top = when (corner) {
            Corner.TOP_LEFT, Corner.TOP_RIGHT -> my
            Corner.BOTTOM_LEFT, Corner.BOTTOM_RIGHT -> 1f - my - h
        }
        return NormRect(left, top, left + w, top + h)
    }

    /** 放開手指時吸到最近的角落。 */
    fun snapToNearest(rect: NormRect, orientation: LiveOrientation): NormRect =
        snap(rect, cornerOf(rect), orientation)

    /**
     * 改寬度，保持像素上的長寬比，並且靠著原本所在的角落長大或縮小（拉大時不會往畫布外長）。
     *
     * @param width 新的寬度，相對畫布寬；會被夾在 [widthRange] 與畫布能放下的範圍內
     */
    fun resize(rect: NormRect, width: Float, orientation: LiveOrientation): NormRect =
        resize(rect, width, orientation, widthRange(orientation))

    /** 同上，寬度範圍由呼叫端給（聊天疊加的框比鏡頭小窗寬，[chatWidthRange]）。 */
    fun resize(rect: NormRect, width: Float, orientation: LiveOrientation, range: ClosedFloatingPointRange<Float>): NormRect {
        val aspect = canvasAspect(orientation)
        // 像素長寬比 = (w·W)/(h·H) = (w/h)·aspect；新高度 = 新寬度·aspect／像素長寬比
        val pixelRatio = if (rect.height > 0f) rect.width / rect.height * aspect else aspect
        val maxH = 1f - 2 * EDGE_MARGIN * aspect
        var w = width.coerceIn(range.start, range.endInclusive)
        var h = w * aspect / pixelRatio
        if (h > maxH) {
            h = maxH
            w = h * pixelRatio / aspect
        }
        val corner = cornerOf(rect)
        return snap(NormRect(rect.left, rect.top, rect.left + w, rect.top + h), corner, orientation)
    }

    /** 拖曳中：平移，整個小窗留在畫布內。 */
    fun move(rect: NormRect, dx: Float, dy: Float): NormRect {
        val w = rect.width
        val h = rect.height
        val left = (rect.left + dx).coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val top = (rect.top + dy).coerceIn(0f, (1f - h).coerceAtLeast(0f))
        return NormRect(left, top, left + w, top + h)
    }
}
