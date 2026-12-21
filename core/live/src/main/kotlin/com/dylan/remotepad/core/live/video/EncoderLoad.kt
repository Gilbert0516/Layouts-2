package com.dylan.remotepad.core.live.video

/**
 * 編碼負載的算術（docs/28 §8.1 第 5 點，雙格式能不能開）。不依賴 Android。
 *
 * 硬體編碼器的能力是用「每秒幾個 16×16 macroblock」標的（`PerformancePoint` 與
 * `VideoCapabilities` 都是），兩路同時開的負載就是兩路 macroblock rate 相加。
 */
internal object EncoderLoad {

    private const val MACROBLOCK = 16

    fun macroblocksPerFrame(width: Int, height: Int): Long =
        ((width + MACROBLOCK - 1) / MACROBLOCK).toLong() * ((height + MACROBLOCK - 1) / MACROBLOCK)

    fun macroblocksPerSecond(width: Int, height: Int, fps: Int): Long =
        macroblocksPerFrame(width, height) * fps

    /**
     * 兩路合起來的負載，換算成「用比較大的那一張畫面要跑幾 fps」，好拿去問
     * `areSizeAndRateSupported`／`getAchievableFrameRatesFor` 這種只吃單一尺寸的 API。
     *
     * @return 依序是寬、高、等效 fps（無條件進位）
     */
    fun combinedAsLargest(first: VideoEncodeSpec, second: VideoEncodeSpec): Triple<Int, Int, Int> {
        val firstFrame = macroblocksPerFrame(first.size.width, first.size.height)
        val secondFrame = macroblocksPerFrame(second.size.width, second.size.height)
        val large = if (firstFrame >= secondFrame) first else second
        val largeFrame = maxOf(firstFrame, secondFrame).coerceAtLeast(1)
        val total = macroblocksPerSecond(first.size.width, first.size.height, first.fps) +
            macroblocksPerSecond(second.size.width, second.size.height, second.fps)
        val fps = ((total + largeFrame - 1) / largeFrame).toInt()
        return Triple(large.size.width, large.size.height, fps)
    }

    /**
     * 名稱看起來是軟體編碼器。API 29 起有 `MediaCodecInfo.isSoftwareOnly`，更舊的系統只能靠名稱：
     * AOSP 的軟體實作一律是 `OMX.google.` 或 `c2.android.` 開頭。
     */
    fun looksLikeSoftware(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("omx.google.") ||
            lower.startsWith("c2.android.") ||
            lower.contains(".sw.") ||
            lower.endsWith(".sw")
    }
}
