package com.dylan.remotepad.core.data.secure

import javax.crypto.SecretKey

/**
 * 對稱金鑰來源。
 *
 * 抽成介面是為了讓 [SecretStore] 能在 JVM 單測裡跑（測試用 InMemoryKeyProvider），
 * 正式路徑一律走 [AndroidKeyStoreKeyProvider]。
 */
interface SecretKeyProvider {

    /**
     * 取得（必要時建立）加解密用的 AES 金鑰。
     *
     * 金鑰不存在且無法建立時直接拋例外，由 [SecretStore] 轉成 [SecretUnavailableException]。
     */
    fun key(): SecretKey
}
