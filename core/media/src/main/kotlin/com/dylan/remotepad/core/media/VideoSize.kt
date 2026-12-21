package com.dylan.remotepad.core.media

/**
 * 解碼器實際輸出的畫面尺寸（01 §4.3）。
 *
 * 只在 [MediaCodecVideoDecoder] 拿到輸出格式後才知道，並且已經套用過 crop：
 * 編碼器常把高度對齊到 16 的倍數（1080 變 1088），不裁回去畫面比例就會差一點點。
 */
data class VideoSize(val width: Int, val height: Int) {

    /** 寬高比；尺寸不合法時退回 16:9。 */
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) width.toFloat() / height.toFloat() else DEFAULT_ASPECT_RATIO

    companion object {
        const val DEFAULT_ASPECT_RATIO: Float = 16f / 9f
    }
}
