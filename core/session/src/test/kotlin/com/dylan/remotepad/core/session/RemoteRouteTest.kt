package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

/** [SignalProxy] 的 URL 字串與 [RemoteRouteTags] 的埋點說法。 */
class RemoteRouteTest {

    // ---- SignalProxy ----

    @Test
    fun `ipv4 and host names are used as is`() {
        assertEquals("http://127.0.0.1:7890", SignalProxy(SignalProxy.Type.HTTP, "127.0.0.1", 7890).curlUrl())
        assertEquals("socks5h://localhost:1080", SignalProxy(SignalProxy.Type.SOCKS5, "localhost", 1080).curlUrl())
        assertEquals("socks5://127.0.0.1:7891", SignalProxy(SignalProxy.Type.SOCKS5, "127.0.0.1", 7891).display())
    }

    @Test
    fun `ipv6 hosts are bracketed`() {
        assertEquals("http://[::1]:7890", SignalProxy(SignalProxy.Type.HTTP, "::1", 7890).curlUrl())
        assertEquals(
            "socks5h://[2408:8456::1]:1080",
            SignalProxy(SignalProxy.Type.SOCKS5, "2408:8456::1", 1080).curlUrl(),
        )
        assertEquals("http://[::1]:7890", SignalProxy(SignalProxy.Type.HTTP, "::1", 7890).display())
        assertEquals("socks5://[fe80::1]:1080", SignalProxy(SignalProxy.Type.SOCKS5, "fe80::1", 1080).display())
    }

    @Test
    fun `already bracketed hosts are not wrapped twice`() {
        assertEquals("http://[::1]:7890", SignalProxy(SignalProxy.Type.HTTP, "[::1]", 7890).curlUrl())
    }

    // ---- RemoteRouteTags ----

    private fun route(
        vpn: Boolean,
        bypass: Long? = null,
        proxy: SignalProxy? = null,
        source: ProxySource = ProxySource.NONE,
    ) = RemoteRoute(
        vpnActive = vpn,
        bypassNetworkHandle = bypass,
        bypassInterface = bypass?.let { "wlan0" },
        signalProxy = proxy,
        proxySource = source,
    )

    private val localProxy = SignalProxy(SignalProxy.Type.HTTP, "127.0.0.1", 7890)

    @Test
    fun `route tag follows vpn and bypass`() {
        assertEquals("direct", RemoteRouteTags.route(null))
        assertEquals("direct", RemoteRouteTags.route(RemoteRoute.DIRECT))
        assertEquals("vpn_bypass", RemoteRouteTags.route(route(vpn = true, bypass = 100L)))
        assertEquals("vpn_no_bypass", RemoteRouteTags.route(route(vpn = true)))
    }

    @Test
    fun `proxy tag uses one vocabulary`() {
        assertEquals("proxy_none", RemoteRouteTags.proxy(null))
        assertEquals("proxy_manual", RemoteRouteTags.proxy(route(false, proxy = localProxy, source = ProxySource.MANUAL)))
        // 以前 remote_route 這裡叫 proxy_auto_detected，stream_end 叫 proxy_auto
        assertEquals("proxy_auto", RemoteRouteTags.proxy(route(false, proxy = localProxy, source = ProxySource.AUTO_DETECTED)))
    }

    @Test
    fun `combined tag only appends proxy when there is one`() {
        assertEquals("direct", RemoteRouteTags.combined(RemoteRoute.DIRECT))
        assertEquals("vpn_bypass", RemoteRouteTags.combined(route(vpn = true, bypass = 100L)))
        assertEquals(
            "vpn_no_bypass+proxy_auto",
            RemoteRouteTags.combined(route(vpn = true, proxy = localProxy, source = ProxySource.AUTO_DETECTED)),
        )
        assertEquals(
            "direct+proxy_manual",
            RemoteRouteTags.combined(route(vpn = false, proxy = localProxy, source = ProxySource.MANUAL)),
        )
    }
}
