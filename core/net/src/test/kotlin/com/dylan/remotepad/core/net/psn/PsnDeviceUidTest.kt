package com.dylan.remotepad.core.net.psn

import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * duid 的格式釘死測試。
 *
 * 這條規則必須與 chiaki-ng 的 `chiaki_holepunch_generate_client_device_uid`
 * （`lib/src/remote/holepunch.c:713`）逐字一致。兩邊一旦對不上，症狀是遠端連線失敗
 * 而且錯誤碼完全看不出原因，所以格式靠單測擋，不靠真機除錯。
 */
class PsnDeviceUidTest {

    /** 固定種子，讓輸出可重現。 */
    private fun seededRandom(): SecureRandom = SecureRandom.getInstance("SHA1PRNG").apply { setSeed(42L) }

    @Test
    fun `generated uid has the documented shape`() {
        val duid = PsnDeviceUid.generate()
        assertEquals(48, duid.length)
        assertEquals(PsnDeviceUid.LENGTH, duid.length)
        assertTrue(duid.startsWith("0000000700410080"), duid)
        assertTrue(duid.all { it in '0'..'9' || it in 'a'..'f' }, duid)
    }

    @Test
    fun `random part is sixteen bytes of lowercase hex`() {
        val duid = PsnDeviceUid.generate(seededRandom())
        val randomPart = duid.removePrefix(PsnDeviceUid.PREFIX)
        assertEquals(32, randomPart.length)
        assertTrue(randomPart.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `generation is deterministic for a fixed seed`() {
        assertEquals(PsnDeviceUid.generate(seededRandom()), PsnDeviceUid.generate(seededRandom()))
    }

    @Test
    fun `two calls differ`() {
        assertTrue(PsnDeviceUid.generate() != PsnDeviceUid.generate())
    }

    @Test
    fun `generated values validate`() {
        repeat(16) { assertTrue(PsnDeviceUid.isValid(PsnDeviceUid.generate())) }
    }

    @Test
    fun `malformed values are rejected`() {
        assertFalse(PsnDeviceUid.isValid(null))
        assertFalse(PsnDeviceUid.isValid(""))
        // 長度不足
        assertFalse(PsnDeviceUid.isValid(PsnDeviceUid.PREFIX))
        // 長度正確但前綴不對
        assertFalse(PsnDeviceUid.isValid("0000000700410081" + "0".repeat(32)))
        // 大寫 hex 不是原生端的格式
        assertFalse(PsnDeviceUid.isValid(PsnDeviceUid.PREFIX + "A".repeat(32)))
        // 多一個字元
        assertFalse(PsnDeviceUid.isValid(PsnDeviceUid.PREFIX + "0".repeat(33)))
        // 非 hex 字元
        assertFalse(PsnDeviceUid.isValid(PsnDeviceUid.PREFIX + "z".repeat(32)))
    }
}
