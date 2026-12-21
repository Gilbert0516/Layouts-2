package com.dylan.remotepad.core.media

/**
 * 使用者的解碼器偏好（01 §4.3）：自動／硬體／指定某一個。
 *
 * 為什麼要讓使用者自己選：同一顆晶片上常有多個解碼器，能力差很多，而「哪一個比較好」在
 * 各家韌體上不一致。02 §4 的要求是不能只看清單第一個（低延遲的那個常排在後面），
 * 自動模式會照那條規則挑；但遇到自動挑錯的機型，使用者要能自己指定。
 */
enum class DecoderPreference { AUTO, HARDWARE, NAMED }

/**
 * 一個可用的解碼器。
 *
 * @param lowLatency 有 `FEATURE_LowLatency`（Android 11+）**或**名稱裡帶 `low_latency`。
 *   後者是刻意的：部分機型有那個解碼器卻不回報 feature，只認 feature 會白白錯過它。
 * @param vendorLowLatencyFlag 這個解碼器認得的廠商私有低延遲旗標；沒有就是 null
 */
data class DecoderInfo(
    val name: String,
    val hardware: Boolean,
    val lowLatency: Boolean,
    val vendorLowLatencyFlag: String? = null,
)

/**
 * 挑選策略。
 *
 * @param blocklist 已知有問題的解碼器（Remote Config 下發，對照 moonlight-android 的 errata）
 * @param allowlist 即使被 [blocklist] 擋掉也要允許的——用來遠端修正誤擋，不必等發版
 */
data class DecoderPolicy(
    val preference: DecoderPreference = DecoderPreference.AUTO,
    val named: String? = null,
    val blocklist: Set<String> = emptySet(),
    val allowlist: Set<String> = emptySet(),
) {
    companion object {
        /**
         * Remote Config 的逗號分隔清單 → 集合。
         *
         * 容忍空白、換行與重複：遠端配置是人工填的，格式鬆一點比讓整份清單失效好。
         * 空字串回空集合，代表「沒有例外」。
         */
        fun parseList(raw: String?): Set<String> =
            raw.orEmpty()
                .split(',', '\n', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
    }
}

/**
 * 解碼器挑選（02 §4）。
 *
 * 抽成純函式是因為這一段在真機上很難驗：同一個 mime 在不同晶片上有 3 到 6 個候選，
 * 順序還跟能力不一致。挑錯了症狀是「延遲偏高」而不是壞掉，沒有單測就只能靠使用者回報。
 */
object DecoderSelector {

    /**
     * 從可用清單挑一個。
     *
     * @return 選中的解碼器；[available] 為空時回 null（呼叫端退回 `createDecoderByType`）
     */
    fun choose(available: List<DecoderInfo>, policy: DecoderPolicy): DecoderInfo? {
        if (available.isEmpty()) return null
        val usable = available.filter { it.isUsable(policy) }
        if (usable.isEmpty()) return null

        policy.namedOrNull()?.let { wanted ->
            usable.firstOrNull { it.name.equals(wanted, ignoreCase = true) }?.let { return it }
            // 指定的解碼器不在這台裝置上（換機、或 Remote Config 改了清單）：
            // 退回自動，不要讓使用者卡在「選了卻不能播」
        }

        if (policy.preference == DecoderPreference.HARDWARE) {
            usable.firstHardwareOrNull()?.let { return it }
            // 這台裝置沒有硬體解碼器：一樣退回自動，理由同上
        }

        // AUTO（以及上面兩條的退路）：低延遲硬體 → 任何硬體 → 軟體
        return usable.firstOrNull { it.hardware && it.lowLatency }
            ?: usable.firstOrNull { it.hardware }
            ?: usable.firstOrNull()
    }

    /**
     * 黑名單優先，白名單例外。
     *
     * 白名單的用途是「遠端推翻黑名單」：遠端配置把某個解碼器擋掉之後發現是誤判，
     * 加進白名單就能立刻恢復，不必等下一版。
     */
    private fun DecoderInfo.isUsable(policy: DecoderPolicy): Boolean {
        if (policy.allowlist.any { it.equals(name, ignoreCase = true) }) return true
        return policy.blocklist.none { it.equals(name, ignoreCase = true) }
    }

    private fun DecoderPolicy.namedOrNull(): String? =
        named?.takeIf { preference == DecoderPreference.NAMED && it.isNotBlank() }

    private fun List<DecoderInfo>.firstHardwareOrNull(): DecoderInfo? =
        firstOrNull { it.hardware && it.lowLatency } ?: firstOrNull { it.hardware }
}

/**
 * 廠商私有的低延遲旗標（Android 11 以下；02 §4）。
 *
 * `KEY_LOW_LATENCY` 是 API 30 才有的，在那之前只能靠各家自己的 key。這些是 MediaFormat 上
 * 的整數 key，不認得的編解碼器會忽略它們，所以「兩條都設」是安全的。
 */
object VendorLowLatencyFlags {

    /** Qualcomm。 */
    const val QTI: String = "vendor.qti-ext-dec-low-latency.enable"

    /** 通用（部分 MediaTek 與 Realtek 的堆疊吃這個）。 */
    const val RTC: String = "vendor.rtc-ext-dec-low-latency.enable"

    val All: List<String> = listOf(QTI, RTC)

    /** 名稱看得出是 Qualcomm 的堆疊。 */
    fun looksQualcomm(decoderName: String): Boolean {
        val lower = decoderName.lowercase()
        return lower.startsWith("c2.qti.") ||
            lower.startsWith("omx.qcom.") ||
            lower.contains(".qti.") ||
            lower.contains("qcom")
    }

    /**
     * 這台裝置要用哪些旗標。
     *
     * @param apiLevel 呼叫端傳 `Build.VERSION.SDK_INT`，讓這個判斷可以在 JVM 單測裡驗
     */
    fun forDevice(decoderName: String, apiLevel: Int): List<String> = when {
        // API 30 起有官方 key，不要再多設廠商旗標
        apiLevel >= 30 -> emptyList()
        looksQualcomm(decoderName) -> listOf(QTI, RTC)
        else -> listOf(RTC)
    }
}
