package com.dylan.remotepad.core.session

import java.nio.ByteBuffer

/**
 * 視訊存取單元的去處，由 core-media 實作。
 *
 * 這是唯一會在原生執行緒上被呼叫的對外介面：它必須同步回傳結果，沒有轉手的餘地。
 * 實作要短、不阻塞，也不可以動 UI。
 */
interface VideoSink {

    /**
     * 一個完整的存取單元（Annex-B，可能含多個 NAL）。
     *
     * [buffer] 包住原生記憶體，只在本次呼叫期間有效，回傳前必須拷走。
     *
     * @return false 代表沒送進解碼器，原生層會回報 corrupt frame 並請求 IDR。
     */
    fun onVideoSample(buffer: ByteBuffer, framesLost: Int, frameRecovered: Boolean): Boolean

    /** 會話結束，可以收掉解碼器。 */
    fun onStreamStopped()
}
