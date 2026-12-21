package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.NativeCodec
import com.dylan.remotepad.core.session.jni.NativeVideoPreset

/** 視訊編碼格式。 */
enum class VideoCodec(val nativeValue: Int, val mimeType: String) {
    H264(NativeCodec.H264, "video/avc"),
    H265(NativeCodec.H265, "video/hevc"),
    H265_HDR(NativeCodec.H265_HDR, "video/hevc"),
    ;

    val isH265: Boolean get() = this != H264

    companion object {
        const val MIME_H264: String = "video/avc"
        const val MIME_H265: String = "video/hevc"

        fun fromNative(value: Int): VideoCodec = entries.firstOrNull { it.nativeValue == value } ?: H264
    }
}

/** 解析度檔位。數值與上游 chiaki_connect_video_profile_preset 一致。 */
enum class VideoResolution(
    val nativePreset: Int,
    val width: Int,
    val height: Int,
    val bitrateKbps: Int,
) {
    RES_360P(NativeVideoPreset.RES_360P, 640, 360, 2000),
    RES_540P(NativeVideoPreset.RES_540P, 960, 540, 6000),
    RES_720P(NativeVideoPreset.RES_720P, 1280, 720, 10000),
    RES_1080P(NativeVideoPreset.RES_1080P, 1920, 1080, 15000),
}

/** 影格率檔位。 */
enum class VideoFps(val value: Int, val nativePreset: Int) {
    FPS_30(30, NativeVideoPreset.FPS_30),
    FPS_60(60, NativeVideoPreset.FPS_60),
}

/**
 * 一組串流畫質參數。
 */
data class VideoProfile(
    val width: Int,
    val height: Int,
    val maxFps: Int,
    val bitrateKbps: Int,
    val codec: VideoCodec,
) {
    companion object {
        /**
         * 依檔位產生 profile。
         *
         * 這裡的常數表與上游 chiaki_connect_video_profile_preset 一致
         * （360p 640×360 2000kbps、540p 960×540 6000、720p 1280×720 10000、1080p 1920×1080 15000），
         * 刻意用純 Kotlin 實作，讓 JVM 單測不必載入原生庫。
         * 要驗證兩邊是否仍然一致時用 [nativePreset]（需要真機或 instrumented test）。
         */
        fun preset(
            resolution: VideoResolution,
            fps: VideoFps,
            codec: VideoCodec = VideoCodec.H264,
        ): VideoProfile = VideoProfile(
            width = resolution.width,
            height = resolution.height,
            maxFps = fps.value,
            bitrateKbps = resolution.bitrateKbps,
            codec = codec,
        )

        /** 直接向原生層要 preset，用來對照 [preset] 的常數表是否還跟上游一致。 */
        fun nativePreset(
            resolution: VideoResolution,
            fps: VideoFps,
            codec: VideoCodec = VideoCodec.H264,
        ): VideoProfile {
            val values = ChiakiNative.videoProfilePreset(resolution.nativePreset, fps.nativePreset)
            return VideoProfile(values[0], values[1], values[2], values[3], codec)
        }
    }
}
