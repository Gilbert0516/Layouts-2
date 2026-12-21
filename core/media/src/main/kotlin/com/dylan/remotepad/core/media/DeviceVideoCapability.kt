package com.dylan.remotepad.core.media

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import android.view.Display
import com.dylan.remotepad.core.session.VideoCapability

/**
 * 探測這台裝置能不能播 HEVC 與 HDR10（02 §4）。
 *
 * 分成「問系統」與「判斷」兩半：判斷在 [from] 裡，是純函式、可以單測；問系統那半在真機上
 * 才有意義。這樣「HEVC Main10 有解碼器但螢幕不支援 HDR10 要降 SDR」這種組合可以在 CI 上驗。
 */
object DeviceVideoCapability {

    private const val TAG = "RemotePadDecoder"

    // 模組內共用（[DeviceProfile] 也要問這兩個 mime，17 D4）：mime 字串全模組只寫一次
    internal const val MIME_HEVC = "video/hevc"
    internal const val MIME_H264 = "video/avc"

    /** HDR10 的 `Display.HdrCapabilities` 型別值（API 24 起）。 */
    private const val HDR_TYPE_HDR10 = 3

    /**
     * 探測一次。
     *
     * 螢幕的 HDR 能力要 Context；拿不到就當「不支援」——寧可降 SDR，也不要送一份螢幕解不開的
     * 訊號出去。
     */
    fun detect(context: Context): VideoCapability {
        val profiles = runCatching { hevcProfiles() }.getOrDefault(emptyList())
        val hdrTypes = runCatching { displayHdrTypes(context) }.getOrNull()
        val capability = from(profiles, hdrTypes)
        Log.i(
            TAG,
            "capability: hevc=${capability.hevc} main10=${capability.hevcMain10} hdr10=${capability.displayHdr10}",
        )
        return capability
    }

    /**
     * 純判斷。
     *
     * @param hevcProfiles 所有 HEVC 解碼器回報的 profile 值（`CodecProfileLevel.profile`）
     * @param supportedHdrTypes 螢幕支援的 HDR 型別；null 代表問不到
     */
    fun from(hevcProfiles: List<Int>, supportedHdrTypes: IntArray?): VideoCapability {
        val main10 = MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
        return VideoCapability(
            h264 = true,
            hevc = hevcProfiles.isNotEmpty(),
            hevcMain10 = hevcProfiles.any { it == main10 },
            displayHdr10 = supportedHdrTypes?.any { it == HDR_TYPE_HDR10 } == true,
        )
    }

    /** 有沒有支援這個 mime 的解碼器（HEVC 檔位的門檻）。 */
    fun supportsMime(mime: String): Boolean = DecoderCatalog.available(mime).isNotEmpty()

    private fun hevcProfiles(): List<Int> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(MIME_HEVC, ignoreCase = true) }
            }
            .flatMap { info ->
                runCatching { info.getCapabilitiesForType(MIME_HEVC).profileLevels.toList() }
                    .getOrDefault(emptyList())
            }
            .map { it.profile }

    private fun displayHdrTypes(context: Context): IntArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        val manager = context.getSystemService(DisplayManager::class.java) ?: return null
        val display = manager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        return display.hdrCapabilities?.supportedHdrTypes
    }

    /** 有 H.264 解碼器（幾乎一定成立，留著當 sanity check）。 */
    fun supportsH264(): Boolean = supportsMime(MIME_H264)
}
