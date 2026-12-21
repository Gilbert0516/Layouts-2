package com.dylan.remotepad.core.data.secure

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 正式的金鑰來源：金鑰在系統金鑰庫裡產生，永遠不離開，也不隨自動備份走。
 *
 * 不要求使用者驗證（螢幕鎖），否則鎖屏變更會讓金鑰失效、既有配對全部作廢。
 */
class AndroidKeyStoreKeyProvider(
    private val alias: String = DEFAULT_ALIAS,
) : SecretKeyProvider {

    @Volatile
    private var cached: SecretKey? = null

    override fun key(): SecretKey {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: loadOrCreate().also { cached = it }
        }
    }

    private fun loadOrCreate(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val existing = store.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        existing?.secretKey?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(SecretStore.KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        /** 金鑰別名固定；換了等於既有密文全部解不開。 */
        const val DEFAULT_ALIAS: String = "remotepad.secret.v1"
        private const val PROVIDER = "AndroidKeyStore"
    }
}
