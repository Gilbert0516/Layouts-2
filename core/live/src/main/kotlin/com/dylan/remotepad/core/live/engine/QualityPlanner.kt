package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.PreflightResult
import com.dylan.remotepad.core.live.api.PreflightWarning
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.live.platform.PlatformEntry

/** 一個目的地所屬平台的上限（docs/28 §6.3 目錄裡的三個欄位）。 */
internal data class PlatformCaps(val maxBitrateKbps: Int, val maxShortSide: Int, val maxFps: Int) {
    companion object {
        fun of(entry: PlatformEntry): PlatformCaps =
            PlatformCaps(entry.maxBitrateKbps, entry.maxShortSide, entry.maxFps)
    }
}

/**
 * 檔位與碼率的選法（docs/28 §7.3、§4.2 第三步）。純函式。
 */
internal object QualityPlanner {

    /** AAC 那一路的碼率，算上行需求時要加上去（docs/28 §7.4）。 */
    const val AUDIO_KBPS = 160

    /** 上行提示值要比需求多留的餘裕：RTMP 的 TCP 重傳、聊天室、主機那一路的回報都擠在同一條上行。 */
    private const val UPLINK_HEADROOM = 1.25f

    /** 自適應碼率的下限比例（跟 [DegradeLadder] 同一個數）；連這樣都不夠就是明顯不夠。 */
    private const val FLOOR_RATIO = 0.4f

    /**
     * 不超過 [requested] 的解析度與幀率、也不超過任何一個平台上限的最高檔位。
     *
     * 刻意要求解析度與幀率「各自」不超過，而不是只比 ordinal：使用者要 1080p30 而平台只收 720p 時，
     * 給 720p30 而不是 720p60，幀率翻倍的 GPU 成本不是他選的。
     */
    fun pick(requested: LiveQuality, caps: List<PlatformCaps>): LiveQuality =
        LiveQuality.entries
            .filter { it.shortSide <= requested.shortSide && it.fps <= requested.fps }
            .filter { q -> caps.all { q.shortSide <= it.maxShortSide && q.fps <= it.maxFps } }
            .maxByOrNull { it.ordinal }
            ?: LiveQuality.entries.first()

    /** 目標碼率 = min(手調碼率或檔位預設, 所有平台的碼率上限)。 */
    fun targetBitrateKbps(quality: LiveQuality, manualKbps: Int?, caps: List<PlatformCaps>): Int {
        val wanted = manualKbps ?: quality.defaultBitrateKbps
        val cap = caps.minOfOrNull { it.maxBitrateKbps } ?: Int.MAX_VALUE
        return minOf(wanted, cap).coerceAtLeast(MIN_BITRATE_KBPS)
    }

    /** 兩個檔位取「解析度與幀率都不超過兩者」的最高檔位（`min(使用者設定, 裝置建議)`）。 */
    fun min(a: LiveQuality, b: LiveQuality): LiveQuality =
        pick(a, listOf(PlatformCaps(Int.MAX_VALUE, b.shortSide, b.fps)))

    data class DeviceSnapshot(
        val uplinkHintKbps: Int?,
        val batteryPercent: Int?,
        val charging: Boolean,
        val thermal: ThermalLevel?,
        val cellular: Boolean,
        val remoteSession: Boolean,
    )

    /**
     * 開播前檢查（docs/28 §4.2、§8.3）。
     *
     * 沒有伺服器可以量上行，[DeviceSnapshot.uplinkHintKbps] 是系統的估計值（`linkUpstreamBandwidthKbps`，
     * Wi-Fi 下常常是連結速率而不是實際上行），所以只拿來擋「明顯不夠」：連 720p30 的下限都塞不下才警告，
     * 而且只在自動選檔時往下調。開播後交給 [DegradeLadder] 的自適應接手。
     *
     * @param deviceMax 裝置自我檢測得出的上限（docs/28 §8.1 第 5 點）；還沒做檢測為 null
     */
    fun preflight(
        requested: LiveQuality,
        autoQuality: Boolean,
        manualKbps: Int?,
        caps: List<PlatformCaps>,
        device: DeviceSnapshot,
        deviceMax: LiveQuality? = null,
    ): PreflightResult {
        val warnings = mutableSetOf<PreflightWarning>()
        var quality = pick(requested, caps)

        if (autoQuality && deviceMax != null) quality = min(quality, deviceMax)

        val thermal = device.thermal
        if (thermal != null && thermal >= ThermalLevel.WARM) warnings += PreflightWarning.ALREADY_HOT
        // 已經燙了還開高檔位，幾分鐘內就會被熱降級打下來，不如一開始就用底檔
        if (autoQuality && thermal != null && thermal >= ThermalLevel.HOT) {
            quality = min(quality, LiveQuality.entries.first())
        }

        val uplink = device.uplinkHintKbps?.takeIf { it > 0 }
        if (uplink != null) {
            if (autoQuality) {
                while (needsKbps(quality, manualKbps, caps) > uplink) {
                    val lower = LiveQuality.entries
                        .filter { it.ordinal < quality.ordinal }
                        .filter { q -> q.shortSide <= quality.shortSide && q.fps <= quality.fps }
                        .maxByOrNull { it.ordinal } ?: break
                    quality = lower
                }
            }
            val floorNeed = (LiveQuality.entries.first().defaultBitrateKbps * FLOOR_RATIO + AUDIO_KBPS) * UPLINK_HEADROOM
            if (uplink < floorNeed) warnings += PreflightWarning.UPLINK_TOO_LOW
        }

        var bitrate = targetBitrateKbps(quality, manualKbps, caps)
        if (uplink != null) {
            val fits = ((uplink / UPLINK_HEADROOM) - AUDIO_KBPS).toInt()
            val floor = (bitrate * FLOOR_RATIO).toInt()
            bitrate = minOf(bitrate, fits).coerceAtLeast(floor)
        }

        if (!device.charging) warnings += PreflightWarning.NOT_CHARGING
        val battery = device.batteryPercent
        if (!device.charging && battery != null && battery <= LOW_BATTERY_PERCENT) warnings += PreflightWarning.LOW_BATTERY
        if (device.cellular) warnings += PreflightWarning.ON_CELLULAR
        if (device.remoteSession) warnings += PreflightWarning.REMOTE_CONNECTION

        return PreflightResult(
            uplinkKbps = uplink,
            suggestedQuality = quality,
            suggestedBitrateKbps = bitrate,
            warnings = warnings,
        )
    }

    private fun needsKbps(quality: LiveQuality, manualKbps: Int?, caps: List<PlatformCaps>): Float =
        (targetBitrateKbps(quality, manualKbps, caps) + AUDIO_KBPS) * UPLINK_HEADROOM

    const val LOW_BATTERY_PERCENT = 20
    private const val MIN_BITRATE_KBPS = 300
}
