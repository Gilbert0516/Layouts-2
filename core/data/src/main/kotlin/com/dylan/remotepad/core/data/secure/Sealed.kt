package com.dylan.remotepad.core.data.secure

/** 一段 AES-GCM 密文與它的 IV；兩者一起落地到 Room。 */
class Sealed(
    val cipher: ByteArray,
    val iv: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Sealed) return false
        return cipher.contentEquals(other.cipher) && iv.contentEquals(other.iv)
    }

    override fun hashCode(): Int = 31 * cipher.contentHashCode() + iv.contentHashCode()

    override fun toString(): String = "Sealed(cipher=${cipher.size}B, iv=${iv.size}B)"
}
