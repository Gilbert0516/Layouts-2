package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 喚醒封包的 user credential 推導。regist key 是 ASCII 十六進位字串放在 16 bytes 裡、以 0 補尾。
 */
class HostWakeupCredentialTest {

    @Test
    fun `parses padded ascii hex regist key`() {
        val key = registKey("12345678")
        assertEquals(0x12345678L, HostWakeup.credentialFrom(key))
    }

    @Test
    fun `parses lower case hex`() {
        assertEquals(0xdeadbeefL, HostWakeup.credentialFrom(registKey("deadbeef")))
    }

    @Test
    fun `uses the full sixteen bytes when there is no padding`() {
        // 測試用的十六進位樣本，不是任何真實金鑰。行尾的標記是給發版前的秘密掃描看的
        // （scripts/publish-source.sh 步驟 3），否則 gitleaks 會把它當 generic-api-key 命中。
        val key = "0123456789abcdef".toByteArray(Charsets.US_ASCII) // gitleaks:allow
        assertEquals(16, key.size)
        // 0x0123456789abcdef 落在 Long 正值範圍
        assertEquals(0x0123456789abcdefL, HostWakeup.credentialFrom(key))
    }

    @Test
    fun `values above Long MAX_VALUE wrap to the same bit pattern`() {
        val key = "ffffffffffffffff".toByteArray(Charsets.US_ASCII)
        assertEquals(-1L, HostWakeup.credentialFrom(key))
    }

    @Test
    fun `rejects empty and non hex keys`() {
        assertNull(HostWakeup.credentialFrom(ByteArray(16)))
        assertNull(HostWakeup.credentialFrom(registKey("zzzzzzzz")))
        assertNull(HostWakeup.credentialFrom(ByteArray(0)))
    }

    private fun registKey(text: String): ByteArray {
        val out = ByteArray(16)
        text.toByteArray(Charsets.US_ASCII).copyInto(out)
        return out
    }
}
