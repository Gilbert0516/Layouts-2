package com.dylan.remotepad.core.session

/**
 * 這台裝置的解碼與顯示能力（02 §4）。
 *
 * 由 core-media 探測後填進來；這一層刻意只是資料，讓「要了 HEVC 但裝置不支援時該怎麼辦」
 * 可以在 JVM 單測裡驗——那條路徑只有在特定機型上才會走到，而且是使用者看不到原因的降級。
 */
data class VideoCapability(
    /** 一定有 H.264，留著是為了讓資料完整、也方便未來換編碼。 */
    val h264: Boolean = true,
    /** 有支援 `video/hevc` 的解碼器。 */
    val hevc: Boolean = false,
    /** 那個解碼器吃 HEVC Main10（HDR10 的必要條件）。 */
    val hevcMain10: Boolean = false,
    /** 螢幕支援 HDR10。 */
    val displayHdr10: Boolean = false,
) {
    /** HEVC 可以播。 */
    val canPlayHevc: Boolean get() = h264 && hevc

    /**
     * HDR10 可以播。
     *
     * 兩個條件都要成立：解碼器吃 Main10 **而且**螢幕支援 HDR10。只有一個的話，
     * 畫面會變成一片死白或灰掉——比直接降 SDR 更糟。
     */
    val canPlayHdr10: Boolean get() = canPlayHevc && hevcMain10 && displayHdr10

    companion object {
        /** 還不知道時的安全值：只保證 H.264。 */
        val Unknown: VideoCapability = VideoCapability()
    }
}

/** 為什麼沒有照使用者要的編碼走。 */
enum class CodecFallback {
    /** 照原樣。 */
    NONE,

    /** 裝置不支援 HEVC，或遠端配置把它關掉了。 */
    HEVC_UNAVAILABLE,

    /** HEVC 可以，但 HDR10 不行（解碼器或螢幕其中一邊不夠）。 */
    HDR_UNAVAILABLE,

    /**
     * 主機是 PS4，只會送 H.264（HEVC 與 HDR 都是 PS5 才有）。
     *
     * 這條和裝置能力無關：手機再會解 HEVC，主機不送也沒用。沒擋下來的症狀是解碼器以 HEVC
     * 開、收到的卻是 H.264，畫面一片黑且沒有任何提示（上游桌面版在 streamsession.cpp 也是
     * 對 PS4 一律強制 H.264）。
     */
    CONSOLE_UNSUPPORTED,
}

/** 對照裝置能力之後真正要用的編碼。 */
data class CodecDecision(val codec: VideoCodec, val fallback: CodecFallback) {
    val downgraded: Boolean get() = fallback != CodecFallback.NONE
}

/**
 * 編碼檔位的能力對照（02 §4）。
 *
 * 降級一律往「一定播得出來」的方向走：HDR → HEVC → H.264。反過來（例如螢幕不支援 HDR
 * 卻硬送 HDR10）的症狀不是黑畫面就是顏色錯，而使用者只會覺得「這台裝置很爛」。
 */
object CodecPolicy {

    /**
     * @param requested 使用者選的檔位
     * @param capability 這台裝置的能力
     * @param hevcEnabled Remote Config 的開關（02 §15：HEVC 出問題時可以遠端關掉）
     * @param isPs5 主機是不是 PS5；PS4 只送 H.264，先於裝置能力判定
     */
    fun resolve(
        requested: VideoCodec,
        capability: VideoCapability,
        hevcEnabled: Boolean = true,
        isPs5: Boolean = true,
    ): CodecDecision {
        // 主機先於裝置：PS4 連 HEVC 都不會送，再看手機能不能解沒有意義
        if (!isPs5 && requested != VideoCodec.H264) {
            return CodecDecision(VideoCodec.H264, CodecFallback.CONSOLE_UNSUPPORTED)
        }
        val hevcAllowed = hevcEnabled && capability.canPlayHevc
        return when (requested) {
            VideoCodec.H264 -> CodecDecision(VideoCodec.H264, CodecFallback.NONE)

            VideoCodec.H265 ->
                if (hevcAllowed) {
                    CodecDecision(VideoCodec.H265, CodecFallback.NONE)
                } else {
                    CodecDecision(VideoCodec.H264, CodecFallback.HEVC_UNAVAILABLE)
                }

            VideoCodec.H265_HDR -> when {
                !hevcAllowed -> CodecDecision(VideoCodec.H264, CodecFallback.HEVC_UNAVAILABLE)
                !capability.canPlayHdr10 ->
                    CodecDecision(VideoCodec.H265, CodecFallback.HDR_UNAVAILABLE)

                else -> CodecDecision(VideoCodec.H265_HDR, CodecFallback.NONE)
            }
        }
    }
}
