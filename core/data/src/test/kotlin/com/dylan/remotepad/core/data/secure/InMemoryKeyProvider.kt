package com.dylan.remotepad.core.data.secure

import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 測試用金鑰來源：金鑰在記憶體，可以隨時抽掉來模擬「還原備份後金鑰庫沒有金鑰」。
 */
class InMemoryKeyProvider(
    private val secretKey: SecretKey = newKey(),
) : SecretKeyProvider {

    /** 設成 false 模擬取不到金鑰。 */
    var available: Boolean = true

    override fun key(): SecretKey =
        if (available) secretKey else throw KeyStoreException("key not found")

    companion object {
        fun newKey(): SecretKey = KeyGenerator.getInstance("AES")
            .apply { init(SecretStore.KEY_SIZE_BITS) }
            .generateKey()
    }
}
