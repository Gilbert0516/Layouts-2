package com.dylan.remotepad.core.data.secure

/**
 * 密文無法還原。
 *
 * 最常見的成因是系統自動備份還原後裝置金鑰庫裡沒有原本的金鑰（金鑰不隨備份走），
 * 此時舊密文永遠解不開，上層要引導使用者重新配對（02 §8、04 §5.4）。
 */
class SecretUnavailableException(
    val reason: Reason,
    cause: Throwable? = null,
) : Exception("secret unavailable: $reason", cause) {

    enum class Reason {
        /** 取不到金鑰（金鑰庫損毀、無法建立）。 */
        KEY_UNAVAILABLE,

        /** 加密失敗。 */
        ENCRYPT_FAILED,

        /**
         * 解密失敗：金鑰已換過（還原備份後重新產生）、密文毀損，或 AAD 不符（密文被搬到別的欄位）。
         * 這三種情況在密碼學上無法區分，上層的處置也相同。
         */
        DECRYPT_FAILED,
    }
}
