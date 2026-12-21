package com.dylan.remotepad.core.net.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build

/**
 * 目前 Wi‑Fi 連線的頻段（01 §4.5 第一列、02 §7）。
 *
 * 2.4GHz 與藍牙、微波爐共用頻段，本地串流品質最差；5GHz 與 6GHz 才算綠燈。
 */
enum class WifiBand {
    GHZ_2_4,
    GHZ_5,
    GHZ_6,
    UNKNOWN,
    ;

    /** 是否落在容易被干擾的擁擠頻段。 */
    val isCrowded: Boolean get() = this == GHZ_2_4

    companion object {
        /** 2.4GHz：channel 1 到 14。 */
        const val BAND_2_4_MIN_MHZ: Int = 2401
        const val BAND_2_4_MAX_MHZ: Int = 2495

        /** 5GHz：U-NII-1 到 U-NII-4。 */
        const val BAND_5_MIN_MHZ: Int = 5150
        const val BAND_5_MAX_MHZ: Int = 5895

        /** 6GHz：Wi‑Fi 6E。 */
        const val BAND_6_MIN_MHZ: Int = 5925
        const val BAND_6_MAX_MHZ: Int = 7125

        /**
         * 由 `WifiInfo.frequency`（MHz）判斷頻段；不在任何已知頻段時回 [UNKNOWN]。
         * 純函式，可單測。
         */
        fun fromFrequencyMhz(frequencyMhz: Int): WifiBand = when (frequencyMhz) {
            in BAND_2_4_MIN_MHZ..BAND_2_4_MAX_MHZ -> GHZ_2_4
            in BAND_5_MIN_MHZ..BAND_5_MAX_MHZ -> GHZ_5
            in BAND_6_MIN_MHZ..BAND_6_MAX_MHZ -> GHZ_6
            else -> UNKNOWN
        }
    }
}

/**
 * 讀目前連線的 Wi‑Fi 頻段。
 *
 * API 29 起從 `NetworkCapabilities.transportInfo` 取 `WifiInfo`；26 到 28 只能用已停用的
 * `WifiManager.connectionInfo`。沒有 Wi‑Fi、沒有 `ACCESS_WIFI_STATE` 或系統把欄位遮蔽時回
 * [WifiBand.UNKNOWN]，不丟例外。
 */
fun currentWifiBand(context: Context): WifiBand {
    val frequency = currentWifiFrequencyMhz(context) ?: return WifiBand.UNKNOWN
    return WifiBand.fromFrequencyMhz(frequency)
}

/** 目前 Wi‑Fi 的中心頻率（MHz）；讀不到時 null。 */
fun currentWifiFrequencyMhz(context: Context): Int? {
    val fromCapabilities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager?.activeNetwork
            val info = network?.let(manager::getNetworkCapabilities)?.transportInfo as? WifiInfo
            info?.frequency
        }.getOrNull()
    } else {
        null
    }
    if (fromCapabilities != null && fromCapabilities > 0) return fromCapabilities

    @Suppress("DEPRECATION")
    val legacy = runCatching {
        val manager = context.applicationContext.getSystemService(WifiManager::class.java)
        manager?.connectionInfo?.frequency
    }.getOrNull()
    return legacy?.takeIf { it > 0 }
}
