package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountIdTest {

    @Test
    fun `decode returns eight bytes`() {
        val bytes = AccountId.decode(SAMPLE_BASE64)
        assertEquals(AccountId.BYTE_LENGTH, bytes.size)
        assertContentEquals(SAMPLE_BYTES, bytes)
    }

    @Test
    fun `encode is the inverse of decode`() {
        assertEquals(SAMPLE_BASE64, AccountId.encode(AccountId.decode(SAMPLE_BASE64)))
        assertContentEquals(SAMPLE_BYTES, AccountId.decode(AccountId.encode(SAMPLE_BYTES)))
    }

    @Test
    fun `surrounding whitespace is tolerated`() {
        assertContentEquals(SAMPLE_BYTES, AccountId.decode("  $SAMPLE_BASE64\n"))
    }

    @Test
    fun `rejects wrong length`() {
        // 4 bytes 的合法 base64，但長度不對
        assertFailsWith<IllegalArgumentException> { AccountId.decode("AAAAAA==") }
        assertNull(AccountId.decodeOrNull("AAAAAA=="))
    }

    @Test
    fun `rejects malformed base64 and empty input`() {
        assertFailsWith<IllegalArgumentException> { AccountId.decode("not base64!!") }
        assertFailsWith<IllegalArgumentException> { AccountId.decode("   ") }
        assertFalse(AccountId.isValid("not base64!!"))
    }

    @Test
    fun `isValid accepts a well formed id`() {
        assertTrue(AccountId.isValid(SAMPLE_BASE64))
    }

    @Test
    fun `encode rejects wrong length input`() {
        assertFailsWith<IllegalArgumentException> { AccountId.encode(ByteArray(4)) }
    }

    private companion object {
        val SAMPLE_BYTES = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte())
        const val SAMPLE_BASE64 = "ASNFZ4mrze8="
    }
}
