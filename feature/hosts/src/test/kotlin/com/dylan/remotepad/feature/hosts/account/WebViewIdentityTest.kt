package com.dylan.remotepad.feature.hosts.account

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/**
 * 內嵌登入頁 UA 的單測（docs/16 §2.3 第 2 條）。
 *
 * 這條測試守的是一個只在實機上才看得到的失敗：UA 裡只要留下任何一個 WebView 的身分標記，
 * 登入頁就走不支援的分支，畫面是一片白、沒有任何錯誤文字。
 */
class WebViewIdentityTest {

    @Test
    fun buildsFullChromeMobileUa() {
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/130.0.0.0 Mobile Safari/537.36",
            buildChromeMobileUa("15", "Pixel 8", 130),
        )
    }

    /** 兩個 WebView 身分標記都不能出現，少去一個等於沒去（docs/16 §2.2 H1、H2）。 */
    @Test
    fun dropsWebViewMarkers() {
        val ua = buildChromeMobileUa("14", "SM-S918B", 124)
        assertFalse(ua.contains("; wv"), "UA 不該有 wv 標記：$ua")
        assertFalse(ua.contains("Version/4.0"), "UA 不該有 Version/4.0：$ua")
        assertTrue(ua.contains("Mobile Safari/537.36"), "UA 少了手機版標記：$ua")
    }

    /** 空的系統版本或機型不能讓括號裡出現空欄位，那比原本的 UA 更可疑。 */
    @Test
    fun fillsInBlankDeviceFields() {
        val ua = buildChromeMobileUa("", "", 131)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36",
            ua,
        )
    }

    /** 拿不到 WebView 版本時退回固定主版號，不能組出 Chrome/0。 */
    @Test
    fun fallsBackWhenMajorIsUnusable() {
        assertTrue(buildChromeMobileUa("15", "Pixel 8", 0).contains("Chrome/$FALLBACK_CHROME_MAJOR."))
        assertTrue(buildChromeMobileUa("15", "Pixel 8", -3).contains("Chrome/$FALLBACK_CHROME_MAJOR."))
    }

    @Test
    fun readsMajorVersionFromWebViewPackage() {
        assertEquals(130, chromeMajorOf("130.0.6723.107"))
        assertEquals(99, chromeMajorOf("99"))
        assertEquals(FALLBACK_CHROME_MAJOR, chromeMajorOf(null))
        assertEquals(FALLBACK_CHROME_MAJOR, chromeMajorOf(""))
        assertEquals(FALLBACK_CHROME_MAJOR, chromeMajorOf("dev-build"))
    }
}
