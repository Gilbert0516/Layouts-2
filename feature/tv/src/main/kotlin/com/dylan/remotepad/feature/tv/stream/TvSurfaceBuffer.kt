package com.dylan.remotepad.feature.tv.stream

/**
 * TV 上串流 Surface 的緩衝區上限（docs/11 §4 風險：TV 盒 GPU 弱，FSR 放大到 4K 掉幀）。
 *
 * FSR 的 GL 路徑以「螢幕 Surface 的尺寸」當 EASU 的輸出尺寸（`GlVideoRenderer.readOutputSize`）。
 * 4K 電視上 SurfaceView 量到 3840×2160，EASU 與 RCAS 就得每格處理 830 萬個像素。
 * 把 SurfaceView 的緩衝區固定在 1080p 以內，EGL 拿到的輸出就是 1080p，
 * 放大到 4K 交給顯示合成器（硬體縮放，不吃 GPU 著色）。
 *
 * 直出路徑不受影響：串流本身最高 1080p，解碼器的緩衝區尺寸由 MediaCodec 自己決定。
 *
 * @return 需要固定的緩衝區尺寸（寬、高，保持原比例、取偶數）；不需要限制或尺寸無效時回 null。
 */
internal fun tvSurfaceBufferSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width <= 0 || height <= 0) return null
    if (width <= MAX_BUFFER_WIDTH && height <= MAX_BUFFER_HEIGHT) return null
    val scale = minOf(MAX_BUFFER_WIDTH.toDouble() / width, MAX_BUFFER_HEIGHT.toDouble() / height)
    // 取偶數：部分 GPU 驅動遇到奇數寬高的 window surface 會在邊緣多出一條雜色
    val cappedWidth = ((width * scale).toInt() / 2 * 2).coerceAtLeast(2)
    val cappedHeight = ((height * scale).toInt() / 2 * 2).coerceAtLeast(2)
    return cappedWidth to cappedHeight
}

internal const val MAX_BUFFER_WIDTH = 1920
internal const val MAX_BUFFER_HEIGHT = 1080
