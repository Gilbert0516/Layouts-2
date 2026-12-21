package com.dylan.remotepad.core.data.prefs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 行動數據降 720p 的真源與舊 key 相容（19 A1）。
 *
 * 以前設定頁寫舊 key、會話讀新 key，兩邊各說各話；這裡守的是合併之後
 * 「使用者明確選過的值不會被預設蓋掉」與「什麼都沒選過就是開」。
 */
class CellularAuto720pTest {

    @Test
    fun `default is on when neither key was ever written`() {
        assertTrue(resolveCellularAuto720p(current = null, legacy = null))
        assertTrue(NetworkPreferences.DEFAULT_CELLULAR_AUTO_720P)
    }

    @Test
    fun `legacy settings switch is honoured when the new key is missing`() {
        // 使用者以前在設定頁手動關過：升級後不能被新預設值偷偷打開
        assertFalse(resolveCellularAuto720p(current = null, legacy = false))
        assertTrue(resolveCellularAuto720p(current = null, legacy = true))
    }

    @Test
    fun `new key always wins over the legacy key`() {
        // 舊的首次彈窗選「保持畫質」寫的是新 key 的 false，那是明確選擇
        assertFalse(resolveCellularAuto720p(current = false, legacy = true))
        assertTrue(resolveCellularAuto720p(current = true, legacy = false))
        assertEquals(false, resolveCellularAuto720p(current = false, legacy = null))
    }
}
