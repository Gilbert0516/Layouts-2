package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.NativeTarget

/**
 * 主機世代與韌體區間，對應 jni 契約的 NativeTarget。
 *
 * 使用者可見文案只說「第四代 / 第五代主機」，識別字本身不受命名約束（04 §5.6）。
 */
enum class ConsoleTarget(val nativeValue: Int) {
    PS4_UNKNOWN(NativeTarget.PS4_UNKNOWN),
    PS4_8(NativeTarget.PS4_8),
    PS4_9(NativeTarget.PS4_9),
    PS4_10(NativeTarget.PS4_10),
    PS5_UNKNOWN(NativeTarget.PS5_UNKNOWN),
    PS5_1(NativeTarget.PS5_1),
    ;

    /** 第五代主機。 */
    val isPs5: Boolean get() = nativeValue >= NativeTarget.PS5_UNKNOWN

    companion object {
        /** 由 native 值還原；未知值退到同世代的 UNKNOWN。 */
        fun fromNative(value: Int): ConsoleTarget =
            entries.firstOrNull { it.nativeValue == value }
                ?: if (value >= NativeTarget.PS5_UNKNOWN) PS5_UNKNOWN else PS4_UNKNOWN

        /**
         * 由探索回應的 system_version 推斷 target。
         *
         * 規則與上游 lib/src/discovery.c 的 chiaki_discovery_host_system_version_target 一致：
         * 版本字串以 C atoi 語意解析成整數後分段。
         */
        fun fromSystemVersion(systemVersion: String, isPs5: Boolean): ConsoleTarget {
            val version = atoi(systemVersion)
            return when {
                version >= 8_050_001 && isPs5 -> PS5_1
                version >= 8_050_000 && isPs5 -> PS5_UNKNOWN
                version >= 8_000_000 -> PS4_10
                version >= 7_000_000 -> PS4_9
                version > 0 -> PS4_8
                else -> PS4_UNKNOWN
            }
        }

        /** C atoi 語意：跳過前導空白，取可選正負號後的連續數字，其餘忽略；無法解析回 0。 */
        internal fun atoi(text: String): Int {
            val s = text.trimStart()
            var end = 0
            if (end < s.length && (s[end] == '+' || s[end] == '-')) end++
            val digitsStart = end
            while (end < s.length && s[end] in '0'..'9') end++
            if (end == digitsStart) return 0
            return s.substring(0, end).toIntOrNull() ?: Int.MAX_VALUE
        }
    }
}
