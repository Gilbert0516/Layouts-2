package com.dylan.remotepad.core.media

/**
 * 解碼器即時統計，供 PoC 疊層顯示。
 *
 * @param outputFps 最近一秒的輸出影格數。
 * @param averageDecodeMs 最近一秒「送進解碼器到輸出」的平均耗時。
 * @param averageRenderMs 最近一秒「交出影格到下一個 vsync」的平均時間；沒開啟量測時是 0。
 * @param framesLost 原生層累計回報的遺失影格數。
 * @param framesDecoded 累計輸出影格數。
 */
data class DecoderStats(
    val outputFps: Int = 0,
    val averageDecodeMs: Double = 0.0,
    val averageRenderMs: Double = 0.0,
    val framesLost: Long = 0L,
    val framesDecoded: Long = 0L,
)
