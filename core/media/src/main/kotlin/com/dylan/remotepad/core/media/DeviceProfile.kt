package com.dylan.remotepad.core.media

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * 這台裝置「跑不跑得動串流」的硬體事實（17 D4、17 §4.2）。
 *
 * 只負責採集，判定在 [DeviceTierRules]——分開的理由和 [DeviceVideoCapability] 一樣：
 * `ActivityManager` 與 `MediaCodecList` 在 JVM 單測裡問不到，門檻規則卻是最需要鎖住的那半。
 *
 * @param totalMemMb 系統回報的總記憶體（MB）；問不到時是 [Long.MAX_VALUE]，見 [detect]
 * @param lowRamDevice 系統自己承認這是低記憶體裝置（`ActivityManager.isLowRamDevice`）
 * @param hardwareH264 有硬體 H.264 解碼器；串流的必要條件，軟解 1080p 會掉到個位數 fps
 * @param hardwareHevc 有硬體 HEVC 解碼器；只進報告不參與判定（HEVC 走不通還有 H.264）
 * @param sdkInt 系統版本；只進報告，不靠它篩機器（17 D5）
 */
data class DeviceProfile(
    val totalMemMb: Long,
    val lowRamDevice: Boolean,
    val hardwareH264: Boolean,
    val hardwareHevc: Boolean,
    val sdkInt: Int,
) {

    companion object {

        private const val TAG = "RemotePadDevice"

        private const val BYTES_PER_MB = 1024L * 1024L

        /**
         * 問一次系統。
         *
         * 每一項各自 `runCatching`，失敗時取「**不會**觸發 WARN」的保守值：警示條與醫生黃燈
         * 是給真的跑不動的機器看的，讓一次 API 例外去嚇一台其實沒問題的手機，比漏報糟糕得多。
         * 所以記憶體問不到取 [Long.MAX_VALUE]、低記憶體旗標取 false、硬體解碼器取 true。
         */
        fun detect(context: Context): DeviceProfile {
            val manager = runCatching { context.getSystemService(ActivityManager::class.java) }
                .onFailure { Log.w(TAG, "could not get ActivityManager", it) }
                .getOrNull()

            val totalMemMb = runCatching {
                val info = ActivityManager.MemoryInfo()
                requireNotNull(manager).getMemoryInfo(info)
                info.totalMem / BYTES_PER_MB
            }.getOrElse {
                Log.w(TAG, "could not read totalMem, assuming it is plenty", it)
                Long.MAX_VALUE
            }

            val lowRam = runCatching { requireNotNull(manager).isLowRamDevice }.getOrElse {
                Log.w(TAG, "could not read isLowRamDevice, assuming false", it)
                false
            }

            val profile = DeviceProfile(
                totalMemMb = totalMemMb,
                lowRamDevice = lowRam,
                hardwareH264 = hasHardwareDecoder(DeviceVideoCapability.MIME_H264, unknownIsFine = true),
                // HEVC 問不到就是真的沒有：不參與判定，不必給它保守值
                hardwareHevc = hasHardwareDecoder(DeviceVideoCapability.MIME_HEVC, unknownIsFine = false),
                sdkInt = Build.VERSION.SDK_INT,
            )
            Log.i(
                TAG,
                "profile: totalMem=${profile.totalMemMb}MB lowRam=${profile.lowRamDevice} " +
                    "hwAvc=${profile.hardwareH264} hwHevc=${profile.hardwareHevc} sdk=${profile.sdkInt}",
            )
            return profile
        }

        /**
         * 有沒有支援 [mime] 的硬體解碼器。
         *
         * [DecoderCatalog.available] 把列舉失敗也回成空清單（見該處註解：模擬器與極舊裝置就是
         * 問不到），所以「空清單」分不出「沒有解碼器」與「問不到」。[unknownIsFine] 為 true 時
         * 把空清單當「問不到」並回 true，這是 [detect] 那條保守取值的規則。
         */
        private fun hasHardwareDecoder(mime: String, unknownIsFine: Boolean): Boolean {
            val decoders = runCatching { DecoderCatalog.available(mime) }.getOrElse {
                Log.w(TAG, "could not enumerate $mime decoders", it)
                emptyList()
            }
            if (decoders.isEmpty()) {
                if (unknownIsFine) Log.w(TAG, "no $mime decoder reported, assuming hardware is there")
                return unknownIsFine
            }
            return decoders.any { it.hardware }
        }
    }
}
