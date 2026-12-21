package com.dylan.remotepad.core.data.prefs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 手動代理欄位的正規化與驗證。
 *
 * 守的是兩件事：使用者照代理 App 畫面整串貼進來（帶協定、帶埠、帶結尾斜線）時能存成乾淨的值，
 * 不會再組出 `http://http://…` 或 `…:7890:7890`；以及格式不對的主機一律不合格，交給 core-net
 * 當作沒設定，而不是帶著壞位址去連 PSN。
 */
class PsnManualProxyTest {

    @Test
    fun `scheme prefix is stripped`() {
        val proxy = PsnManualProxy.fromInput(PsnProxyType.HTTP, "http://127.0.0.1", "7890")
        assertEquals(PsnManualProxy(PsnProxyType.HTTP, "127.0.0.1", 7890), proxy)
        assertTrue(proxy.isValid)

        val socks = PsnManualProxy.fromInput(PsnProxyType.SOCKS5, "socks5://localhost", "1080")
        assertEquals("localhost", socks.host)
    }

    @Test
    fun `trailing slash is stripped`() {
        assertEquals("127.0.0.1", PsnManualProxy.normalizeHost("127.0.0.1/").host)
        assertEquals(NormalizedProxyHost("127.0.0.1", 7890), PsnManualProxy.normalizeHost("http://127.0.0.1:7890/"))
    }

    @Test
    fun `embedded port fills an empty port field`() {
        val proxy = PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1:10809", "")
        assertEquals(PsnManualProxy(PsnProxyType.HTTP, "127.0.0.1", 10809), proxy)
    }

    @Test
    fun `port field wins over embedded port and host never keeps the port`() {
        // 以前會組出 127.0.0.1:7890:7890
        val same = PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1:7890", "7890")
        assertEquals(PsnManualProxy(PsnProxyType.HTTP, "127.0.0.1", 7890), same)

        // 埠欄預設帶 7890，貼整串時主機欄的埠才是使用者的意思
        val different = PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1:10809", "7890")
        assertEquals(PsnManualProxy(PsnProxyType.HTTP, "127.0.0.1", 10809), different)
    }

    @Test
    fun `ipv6 literals are accepted and brackets are dropped`() {
        assertEquals(NormalizedProxyHost("::1", 7890), PsnManualProxy.normalizeHost("[::1]:7890"))
        assertEquals(NormalizedProxyHost("::1", null), PsnManualProxy.normalizeHost("[::1]"))
        assertEquals(NormalizedProxyHost("fe80::1", null), PsnManualProxy.normalizeHost("http://[fe80::1]/"))
        // 沒方括號的 IPv6 分不出最後一段是不是埠，整串當位址
        assertEquals(NormalizedProxyHost("::1", null), PsnManualProxy.normalizeHost("::1"))

        assertTrue(PsnManualProxy(host = "::1", port = 7890).isValid)
        assertTrue(PsnManualProxy(host = "[::1]", port = 7890).isValid)
        assertTrue(PsnManualProxy(host = "::ffff:192.168.1.2", port = 7890).isValid)
        assertTrue(PsnManualProxy.fromInput(PsnProxyType.SOCKS5, "[::1]:1080", "").isValid)
    }

    @Test
    fun `hostnames and ipv4 are valid`() {
        assertTrue(PsnManualProxy.isValidHost("127.0.0.1"))
        assertTrue(PsnManualProxy.isValidHost("proxy.example-1.com"))
        assertTrue(PsnManualProxy.isValidHost("localhost"))
    }

    @Test
    fun `malformed hosts are rejected`() {
        assertFalse(PsnManualProxy.isValidHost(""))
        assertFalse(PsnManualProxy.isValidHost("my host"))
        assertFalse(PsnManualProxy.isValidHost("user@127.0.0.1"))
        assertFalse(PsnManualProxy.isValidHost("127.0.0.1/path"))
        assertFalse(PsnManualProxy.isValidHost("127.0.0.1:"))
        assertFalse(PsnManualProxy.isValidHost("[::1"))
        // 舊版沒正規化就存進去的值：讀出來當作沒設定
        assertFalse(PsnManualProxy(host = "http://127.0.0.1", port = 7890).isValid)
        assertFalse(PsnManualProxy(host = "127.0.0.1:7890", port = 7890).isValid)
        assertFalse(PsnManualProxy.fromInput(PsnProxyType.HTTP, "   ", "7890").isValid)
    }

    @Test
    fun `port must be a number in range`() {
        assertFalse(PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1", "").isValid)
        assertFalse(PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1", "0").isValid)
        assertFalse(PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1", "65536").isValid)
        assertTrue(PsnManualProxy.fromInput(PsnProxyType.HTTP, "127.0.0.1", " 65535 ").isValid)
        // 主機欄裡的「埠」不是數字時不拆，整串留給驗證擋
        assertEquals(NormalizedProxyHost("127.0.0.1:abc", null), PsnManualProxy.normalizeHost("127.0.0.1:abc"))
    }
}
