package com.dylan.remotepad.core.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log

/**
 * 這台裝置上有哪些解碼器（02 §4）。
 *
 * 只負責「問系統」，挑選規則在 [DecoderSelector]。分開的理由是挑選規則可以單測，
 * `MediaCodecList` 不行。
 */
object DecoderCatalog {

    private const val TAG = "RemotePadDecoder"

    /** 名稱裡帶這個字樣的通常就是低延遲解碼器（例如 `c2.qti.hevc.decoder.low_latency`）。 */
    private const val LOW_LATENCY_MARKER = "low_latency"

    /**
     * 列出支援 [mime] 的解碼器，順序照系統回的順序（**不代表好壞**）。
     *
     * 回傳空清單代表問不到（模擬器、極舊裝置），呼叫端會退回 `createDecoderByType`。
     */
    fun available(mime: String): List<DecoderInfo> {
        val infos = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        } catch (e: Exception) {
            Log.w(TAG, "could not enumerate decoders", e)
            return emptyList()
        }

        return infos.mapNotNull { info ->
            if (info.isEncoder) return@mapNotNull null
            if (info.supportedTypes.none { it.equals(mime, ignoreCase = true) }) return@mapNotNull null
            val capabilities = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
                ?: return@mapNotNull null

            val featureLowLatency = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            DecoderInfo(
                name = info.name,
                hardware = isHardware(info),
                // feature 沒回報但名稱帶 low_latency 的，仍然當它是低延遲（02 §4 的 errata 情況）
                lowLatency = featureLowLatency || info.name.contains(LOW_LATENCY_MARKER, ignoreCase = true),
                vendorLowLatencyFlag = VendorLowLatencyFlags
                    .forDevice(info.name, Build.VERSION.SDK_INT)
                    .firstOrNull(),
            )
        }
    }

    /**
     * 是不是硬體解碼器。
     *
     * API 29 起有 `isHardwareAccelerated`；在那之前只能靠名稱——Google 的軟體解碼器命名是
     * `OMX.google.*` 與 `c2.android.*`，其餘當硬體。
     */
    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            !info.name.startsWith("OMX.google.", ignoreCase = true) &&
                !info.name.startsWith("c2.android.", ignoreCase = true)
        }
}
