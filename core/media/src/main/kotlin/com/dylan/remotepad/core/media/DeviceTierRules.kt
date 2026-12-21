package com.dylan.remotepad.core.media

/**
 * 裝置能力判定的結論（17 D4）。
 *
 * 只有兩種：[Ok] 與 [Warn]。刻意沒有「不能用」這一級——門檻是**軟提示不硬鎖**（17 D4），
 * 已經付費的使用者不該被 app 擋在門外，他只需要知道差在哪。
 */
sealed interface DeviceTierVerdict {

    /** 三項門檻都過。 */
    data object Ok : DeviceTierVerdict

    /** 至少命中一項；[reasons] 是全部命中的項目，畫面要把它們一起列給使用者看。 */
    data class Warn(val reasons: Set<Reason>) : DeviceTierVerdict

    /** 命中的原因。宣告順序就是嚴重度由低到高，[DeviceTierRules.analyticsValue] 靠它取最嚴重的一個。 */
    enum class Reason {
        /** 總記憶體低於 [DeviceTierRules.MIN_TOTAL_MEM_MB]。 */
        RAM,

        /** 系統自己承認是低記憶體裝置（`ActivityManager.isLowRamDevice`）。 */
        LOW_RAM_DEVICE,

        /** 沒有硬體 H.264 解碼器。 */
        NO_HW_H264,
    }
}

/**
 * 裝置能力的門檻（17 D4、17 §4.2）。純函式，不碰 Android，全部可單測。
 *
 * 採集在 [DeviceProfile.detect]；這裡只看結果。三項門檻都是「串流一定會難看」的直接原因，
 * 不用 OS 版本、不用機型白名單（17 D5：Android 8.x 的存量幾乎都是低 RAM 機，RAM 規則已經覆蓋）。
 */
object DeviceTierRules {

    /**
     * 總記憶體門檻（MB）。
     *
     * 為什麼是 3,500 而不是 4,096：Play Console 裝置目錄的排除規則用的是**標稱** RAM，我們
     * 在商店端擋的是「標稱小於 4 GB」；但 OS 回報的 `totalMem` 扣掉核心與保留區之後，標稱
     * 4 GB 的機器實測常只有 3.6 到 3.9 GB。用 4,096 當 app 內門檻，會把商店已經放行的機器
     * 再警示一次——買得到、裝得上、卻一開 app 就被說跑不動，那比不提示更傷（17 §4.2）。
     */
    const val MIN_TOTAL_MEM_MB = 3_500L

    /** 沒有命中任何一項就是 [DeviceTierVerdict.Ok]。 */
    fun evaluate(profile: DeviceProfile): DeviceTierVerdict {
        val reasons = buildSet {
            if (profile.totalMemMb < MIN_TOTAL_MEM_MB) add(DeviceTierVerdict.Reason.RAM)
            if (profile.lowRamDevice) add(DeviceTierVerdict.Reason.LOW_RAM_DEVICE)
            if (!profile.hardwareH264) add(DeviceTierVerdict.Reason.NO_HW_H264)
        }
        return if (reasons.isEmpty()) DeviceTierVerdict.Ok else DeviceTierVerdict.Warn(reasons)
    }

    /**
     * 給 `device_tier` 事件用的值：`ok`／`warn_ram`／`warn_low_ram`／`warn_decoder`。
     *
     * 多項命中時只回最嚴重的那一個（順序 decoder > low_ram > ram）——事件值是單一字串，
     * 這樣 Firebase 上的分佈才是互斥的四格，看得出「Play 排除規則漏了哪一類」（17 §4.4）。
     * 沒有硬體解碼器最嚴重：那是「畫面根本出不來或個位數 fps」，記憶體不足只是會卡與被殺。
     */
    fun analyticsValue(verdict: DeviceTierVerdict): String = when (verdict) {
        DeviceTierVerdict.Ok -> VALUE_OK
        is DeviceTierVerdict.Warn -> when (verdict.reasons.maxByOrNull { it.ordinal }) {
            DeviceTierVerdict.Reason.NO_HW_H264 -> VALUE_WARN_DECODER
            DeviceTierVerdict.Reason.LOW_RAM_DEVICE -> VALUE_WARN_LOW_RAM
            DeviceTierVerdict.Reason.RAM -> VALUE_WARN_RAM
            // Warn 的 reasons 依建構規則不可能為空；真的空了就當 ok，不要上報一個沒定義的值
            null -> VALUE_OK
        }
    }

    const val VALUE_OK = "ok"
    const val VALUE_WARN_RAM = "warn_ram"
    const val VALUE_WARN_LOW_RAM = "warn_low_ram"
    const val VALUE_WARN_DECODER = "warn_decoder"
}
