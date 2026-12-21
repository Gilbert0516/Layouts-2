package com.dylan.remotepad.core.data.secure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretStoreTest {

    private val provider = InMemoryKeyProvider()
    private val store = SecretStore(provider)

    @Test
    fun `encrypt then decrypt returns original bytes`() {
        val plain = ByteArray(16) { it.toByte() }

        val sealed = store.encrypt(plain, SecretField.HOST_REGIST_KEY)
        val restored = store.decrypt(sealed, SecretField.HOST_REGIST_KEY)

        assertContentEquals(plain, restored)
    }

    @Test
    fun `cipher text is not the plain text`() {
        val plain = "token-value".encodeToByteArray()

        val sealed = store.encrypt(plain, SecretField.ACCOUNT_TOKEN)

        assertFalse(sealed.cipher.contentEquals(plain))
        // GCM 標籤 128 bits，密文比明文多 16 bytes
        assertEquals(plain.size + 16, sealed.cipher.size)
        assertEquals(12, sealed.iv.size)
    }

    @Test
    fun `iv is random for every encryption`() {
        val plain = ByteArray(16)

        val first = store.encrypt(plain, SecretField.HOST_RP_KEY)
        val second = store.encrypt(plain, SecretField.HOST_RP_KEY)

        assertFalse(first.iv.contentEquals(second.iv), "IV 必須每次都不同")
        assertFalse(first.cipher.contentEquals(second.cipher), "同樣的明文不能產生同樣的密文")
        assertContentEquals(plain, store.decrypt(first, SecretField.HOST_RP_KEY))
        assertContentEquals(plain, store.decrypt(second, SecretField.HOST_RP_KEY))
    }

    @Test
    fun `decrypt with a different aad fails`() {
        val sealed = store.encrypt(ByteArray(16) { 7 }, SecretField.HOST_REGIST_KEY)

        val error = assertFailsWith<SecretUnavailableException> {
            // 密文被搬到另一個欄位
            store.decrypt(sealed, SecretField.HOST_RP_KEY)
        }

        assertEquals(SecretUnavailableException.Reason.DECRYPT_FAILED, error.reason)
    }

    @Test
    fun `decrypt with a different key fails`() {
        val sealed = store.encrypt("secret".encodeToByteArray(), SecretField.ACCOUNT_TOKEN)
        // 模擬還原備份：金鑰重新產生，舊密文永遠解不開
        val otherStore = SecretStore(InMemoryKeyProvider())

        val error = assertFailsWith<SecretUnavailableException> {
            otherStore.decrypt(sealed, SecretField.ACCOUNT_TOKEN)
        }

        assertEquals(SecretUnavailableException.Reason.DECRYPT_FAILED, error.reason)
    }

    @Test
    fun `missing key reports key unavailable`() {
        val sealed = store.encrypt(ByteArray(8), SecretField.HOST_RP_KEY)
        provider.available = false

        val onDecrypt = assertFailsWith<SecretUnavailableException> {
            store.decrypt(sealed, SecretField.HOST_RP_KEY)
        }
        val onEncrypt = assertFailsWith<SecretUnavailableException> {
            store.encrypt(ByteArray(8), SecretField.HOST_RP_KEY)
        }

        assertEquals(SecretUnavailableException.Reason.KEY_UNAVAILABLE, onDecrypt.reason)
        assertEquals(SecretUnavailableException.Reason.KEY_UNAVAILABLE, onEncrypt.reason)
    }

    @Test
    fun `corrupted cipher text fails`() {
        val sealed = store.encrypt(ByteArray(16) { 3 }, SecretField.HOST_REGIST_KEY)
        val tampered = Sealed(sealed.cipher.copyOf().also { it[0] = (it[0] + 1).toByte() }, sealed.iv)

        val error = assertFailsWith<SecretUnavailableException> {
            store.decrypt(tampered, SecretField.HOST_REGIST_KEY)
        }

        assertEquals(SecretUnavailableException.Reason.DECRYPT_FAILED, error.reason)
    }

    @Test
    fun `broken iv fails instead of crashing`() {
        val sealed = store.encrypt(ByteArray(16), SecretField.HOST_REGIST_KEY)

        val error = assertFailsWith<SecretUnavailableException> {
            store.decrypt(Sealed(sealed.cipher, ByteArray(0)), SecretField.HOST_REGIST_KEY)
        }

        assertTrue(error.reason == SecretUnavailableException.Reason.DECRYPT_FAILED)
    }
}
