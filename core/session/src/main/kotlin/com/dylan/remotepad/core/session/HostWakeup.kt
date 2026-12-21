package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 喚醒待機中的主機（一次性 UDP 封包，不需要探索服務）。
 */
object HostWakeup {

    /**
     * 由 regist key 推導喚醒封包要帶的 user credential。
     *
     * regist key 是 ASCII 十六進位字串，存在固定 16 bytes 裡並以 0 補尾；
     * 去掉尾端填充後以 16 進位解析成 64 位無號整數。與上游 Android 客戶端一致。
     *
     * @return 解析失敗（空字串或非十六進位）時回 null。
     */
    fun credentialFrom(registKey: ByteArray): Long? {
        val end = registKey.indexOfFirst { it == 0.toByte() }.let { if (it >= 0) it else registKey.size }
        if (end == 0) return null
        val text = String(registKey, 0, end, Charsets.US_ASCII)
        return runCatching { text.toULong(16).toLong() }.getOrNull()
    }

    /**
     * 送出喚醒封包。回傳 [Result.success] 只代表封包已送出，主機是否醒來要靠後續探索確認。
     */
    suspend fun wake(host: String, registKey: ByteArray, isPs5: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            val credential = credentialFrom(registKey)
                ?: return@withContext Result.failure(IllegalArgumentException("invalid regist key"))
            val error = ChiakiNative.discoveryWakeup(host, credential, isPs5)
            if (error == ERROR_SUCCESS) Result.success(Unit) else Result.failure(ChiakiException.of(error))
        }
}
