package com.dylan.remotepad.feature.stream.layout

/**
 * 純淨模式的版面切分（docs/28 §4.5）：手機只當導播台，一塊是遊戲預覽、其餘交給導播台。
 *
 * - 直向：預覽在上、導播台在下。預覽最多佔安全區高度的 [PORTRAIT_PREVIEW_MAX]，留給導播台的空間
 *   才夠放面板與按鈕。
 * - 橫向：預覽在左、導播台在右。預覽最多佔安全區寬度的 [LANDSCAPE_PREVIEW_MAX]。
 *
 * 預覽框一律是合成畫布的比例（[canvasAspect]），裡面仍是串流頁原本那一個 SurfaceView，只是框變了；
 * 合成器在它上面畫觀眾看到的合成結果。
 *
 * 邊襯區只在這裡處理一次：傳進來的是 safeDrawing 的四邊，切出來的兩塊都已經在安全區裡，
 * 交給導播台的那一塊不要再自己加 inset。純函式，單位是像素，與 [StreamLayoutPlanner] 同一套座標。
 */
object CaptureStageLayout {

    data class Plan(val preview: LayoutRect, val console: LayoutRect)

    /** 直向時預覽最多佔安全區高度的比例。 */
    const val PORTRAIT_PREVIEW_MAX = 0.5f

    /** 橫向時預覽最多佔安全區寬度的比例。 */
    const val LANDSCAPE_PREVIEW_MAX = 0.6f

    private val EMPTY = LayoutRect(0f, 0f, 0f, 0f)

    fun plan(
        width: Float,
        height: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float,
        canvasAspect: Float,
        gap: Float,
    ): Plan {
        val safe = LayoutRect(safeLeft, safeTop, width - safeRight, height - safeBottom)
        if (safe.isEmpty) return Plan(EMPTY, EMPTY)
        val aspect = if (canvasAspect > 0f && canvasAspect.isFinite()) canvasAspect else DEFAULT_ASPECT
        return if (safe.height >= safe.width) {
            val previewWidth = minOf(safe.width, safe.height * PORTRAIT_PREVIEW_MAX * aspect)
            val previewHeight = previewWidth / aspect
            val left = safe.centerX - previewWidth / 2f
            val preview = LayoutRect(left, safe.top, left + previewWidth, safe.top + previewHeight)
            val consoleTop = minOf(preview.bottom + gap, safe.bottom)
            Plan(preview, LayoutRect(safe.left, consoleTop, safe.right, safe.bottom))
        } else {
            val previewWidth = minOf(safe.width * LANDSCAPE_PREVIEW_MAX, safe.height * aspect)
            val previewHeight = previewWidth / aspect
            val top = safe.centerY - previewHeight / 2f
            val preview = LayoutRect(safe.left, top, safe.left + previewWidth, top + previewHeight)
            val consoleLeft = minOf(preview.right + gap, safe.right)
            Plan(preview, LayoutRect(consoleLeft, safe.top, safe.right, safe.bottom))
        }
    }

    private const val DEFAULT_ASPECT = 16f / 9f
}
