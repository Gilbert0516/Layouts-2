package com.dylan.remotepad.core.session

import java.util.Base64

/**
 * PSN Account ID 工具。
 *
 * Account ID 本身是 8 bytes，使用者拿到的形式是它的 Base64 字串（12 字元，尾端一個 '='）。
 */
object AccountId {

    const val BYTE_LENGTH: Int = 8

    /** Base64 字串轉 8 bytes。格式錯誤時丟 [IllegalArgumentException]。 */
    fun decode(base64: String): ByteArray {
        val trimmed = base64.trim()
        require(trimmed.isNotEmpty()) { "account id is empty" }
        val bytes = try {
            Base64.getDecoder().decode(trimmed)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("account id is not valid base64", e)
        }
        require(bytes.size == BYTE_LENGTH) { "account id must decode to $BYTE_LENGTH bytes" }
        return bytes
    }

    /** 同 [decode]，格式錯誤回 null。 */
    fun decodeOrNull(base64: String): ByteArray? = runCatching { decode(base64) }.getOrNull()

    /** 8 bytes 轉 Base64 字串。 */
    fun encode(bytes: ByteArray): String {
        require(bytes.size == BYTE_LENGTH) { "account id must be $BYTE_LENGTH bytes" }
        return Base64.getEncoder().encodeToString(bytes)
    }

    /** 是否為合法的 Account ID Base64 字串。 */
    fun isValid(base64: String): Boolean = decodeOrNull(base64) != null
}
