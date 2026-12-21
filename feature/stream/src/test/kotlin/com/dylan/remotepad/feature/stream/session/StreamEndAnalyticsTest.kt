package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.ProxySource
import com.dylan.remotepad.core.session.RemoteRoute
import com.dylan.remotepad.core.session.SignalProxy
import kotlin.test.Test
import kotlin.test.assertEquals

/** `stream_end` 的值：格式固定、路由與代理用 `RemoteRouteTags` 的說法。 */
class StreamEndAnalyticsTest {

    private val vpnAutoProxy = RemoteRoute(
        vpnActive = true,
        bypassNetworkHandle = null,
        bypassInterface = null,
        signalProxy = SignalProxy(SignalProxy.Type.HTTP, "127.0.0.1", 7890),
        proxySource = ProxySource.AUTO_DETECTED,
    )

    @Test
    fun `remote value carries route and proxy`() {
        assertEquals(
            "remote|ctrl_unknown|vpn_no_bypass|proxy_auto|d<1m",
            StreamEndAnalytics.value(true, "ctrl_unknown", vpnAutoProxy, 30_000L),
        )
        assertEquals(
            "remote|stopped|direct|proxy_none|d1-10m",
            StreamEndAnalytics.value(true, "stopped", RemoteRoute.DIRECT, 5 * 60_000L),
        )
    }

    @Test
    fun `local sessions have no route`() {
        assertEquals(
            "local|abandoned|na|na|d<1m",
            StreamEndAnalytics.value(false, "abandoned", null, 0L),
        )
    }

    @Test
    fun `duration buckets`() {
        assertEquals("d<1m", StreamEndAnalytics.durationTag(59_999L))
        assertEquals("d1-10m", StreamEndAnalytics.durationTag(60_000L))
        assertEquals("d10m+", StreamEndAnalytics.durationTag(600_000L))
    }
}
