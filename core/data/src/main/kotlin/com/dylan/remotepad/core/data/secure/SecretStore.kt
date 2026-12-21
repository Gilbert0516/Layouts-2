package com.dylan.remotepad.core.data.secure

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM 封裝層。
 *
 * IV 一律交給 provider 產生（金鑰庫的金鑰要求隨機化加密，不允許外部指定 IV），
 * 加密後把 IV 一起交出去存。
 */
class SecretStore(
    private val keyProvider: SecretKeyProvider,
) {

    /**
     * 加密 [plain]，並以 [aad] 綁定用途（見 [SecretField]）。
     */
    fun encrypt(plain: ByteArray, aad: String): Sealed {
        val key = obtainKey()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad.encodeToByteArray())
            Sealed(cipher = cipher.doFinal(plain), iv = cipher.iv)
        } catch (e: GeneralSecurityException) {
            throw SecretUnavailableException(SecretUnavailableException.Reason.ENCRYPT_FAILED, e)
        }
    }

    /**
     * 解密 [sealed]；[aad] 必須與加密時相同。
     *
     * 金鑰換過、密文毀損或 AAD 不符時拋 [SecretUnavailableException]。
     */
    fun decrypt(sealed: Sealed, aad: String): ByteArray {
        val key = obtainKey()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, sealed.iv))
            cipher.updateAAD(aad.encodeToByteArray())
            cipher.doFinal(sealed.cipher)
        } catch (e: GeneralSecurityException) {
            throw SecretUnavailableException(SecretUnavailableException.Reason.DECRYPT_FAILED, e)
        } catch (e: IllegalArgumentException) {
            // IV 長度不合法等資料毀損的情況
            throw SecretUnavailableException(SecretUnavailableException.Reason.DECRYPT_FAILED, e)
        }
    }

    private fun obtainKey(): SecretKey = try {
        keyProvider.key()
    } catch (e: Exception) {
        if (e is SecretUnavailableException) throw e
        throw SecretUnavailableException(SecretUnavailableException.Reason.KEY_UNAVAILABLE, e)
    }

    companion object {
        const val TRANSFORMATION: String = "AES/GCM/NoPadding"
        const val TAG_LENGTH_BITS: Int = 128
        const val KEY_SIZE_BITS: Int = 256
    }
}
