package com.dylan.remotepad.feature.hosts.account

import com.dylan.remotepad.core.session.SignalProxy
import kotlin.test.assertEquals
import org.junit.Test

/** 內嵌登入頁的代理規則字串：格式錯了 `ProxyConfig` 會直接丟例外，登入頁就退回直連。 */
class LoginWebViewProxyTest {

    @Test
    fun `http and socks5 schemes`() {
        assertEquals("http://127.0.0.1:7890", webViewProxyRule(SignalProxy(SignalProxy.Type.HTTP, "127.0.0.1", 7890)))
        // socks:// 在 Chromium 是 SOCKS4，必須明寫 socks5
        assertEquals("socks5://127.0.0.1:1080", webViewProxyRule(SignalProxy(SignalProxy.Type.SOCKS5, "127.0.0.1", 1080)))
    }

    @Test
    fun `ipv6 host is bracketed once`() {
        assertEquals("http://[::1]:7890", webViewProxyRule(SignalProxy(SignalProxy.Type.HTTP, "::1", 7890)))
        assertEquals("http://[::1]:7890", webViewProxyRule(SignalProxy(SignalProxy.Type.HTTP, "[::1]", 7890)))
    }
}
