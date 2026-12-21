package com.dylan.remotepad.core.net.psn

import java.security.SecureRandom

/**
 * 客戶端裝置識別碼（duid）。
 *
 * 格式與 chiaki-ng 的 `chiaki_holepunch_generate_client_device_uid` 逐字一致
 * （`chiaki-ng/lib/src/remote/holepunch.c:713`）：固定的 8 bytes 前綴加上 16 bytes 隨機值的小寫 hex，
 * 共 48 個字元（原生端的緩衝常數 `CHIAKI_DUID_STR_SIZE` 是 49，多的那一個是結尾的 NUL）。
 *
 * 這個值只在 OAuth **授權當下**有意義：它必須出現在授權 URL 上，PSN 會把它綁進換到的 access token，
 * 事後補不了（`chiaki-ng/lib/include/chiaki/remote/holepunch.h:185`）。因此登入前就要先備好，
 * 而且整條流程只有登入 URL 會用到它——授權完成後 token 走 refresh 續期，duid 不會再被讀取，
 * 所以我們不必把它傳進原生層。
 *
 * 生成與驗證刻意寫成純函式，可以在 JVM 單測把格式釘死；原生端與 Kotlin 端要是哪天對不上，
 * 症狀是遠端連線直接失敗而且錯誤碼看不出原因，靠單測擋比靠真機除錯便宜。
 */
object PsnDeviceUid {

    /** 前綴，對應 `holepunch.c` 的 `DUID_PREFIX`。 */
    const val PREFIX: String = "0000000700410080"

    private const val RANDOM_BYTES = 16
    private const val HEX = "0123456789abcdef"

    /** 完整長度：16 個字元的前綴加上 32 個字元的 hex。 */
    const val LENGTH: Int = PREFIX.length + RANDOM_BYTES * 2

    /** 產生一個新的 duid。 */
    fun generate(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(RANDOM_BYTES)
        random.nextBytes(bytes)
        return buildString(LENGTH) {
            append(PREFIX)
            for (byte in bytes) {
                val value = byte.toInt() and 0xFF
                append(HEX[value ushr 4])
                append(HEX[value and 0x0F])
            }
        }
    }

    /**
     * 是不是我們認得的格式。
     *
     * 持久化回來的值一律先過這一關：duid 存在 DataStore 裡，人為改檔或舊版寫壞的內容
     * 若直接塞進登入 URL，PSN 只會回一個難以歸因的失敗。
     */
    fun isValid(value: String?): Boolean =
        value != null &&
            value.length == LENGTH &&
            value.startsWith(PREFIX) &&
            value.all { it in '0'..'9' || it in 'a'..'f' }
}
