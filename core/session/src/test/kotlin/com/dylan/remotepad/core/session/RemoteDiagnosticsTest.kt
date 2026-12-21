package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 診斷文字（[RemoteDiagnostics.exportText]）會被使用者貼到信裡、論壇上，
 * 這裡守「公網位址一定遮掉」與「欄位有出來」兩件事。
 */
class RemoteDiagnosticsTest {

    private fun snapshot(
        rawLines: List<String> = emptyList(),
        proxy: SignalProxy = SignalProxy(SignalProxy.Type.SOCKS5, "203.0.113.50", 7890),
    ) = RemoteDiagnostics.Snapshot(
        startedAtMillis = 1_000L,
        finishedAtMillis = 31_000L,
        networkKind = NetworkKind.OTHER,
        route = RemoteRoute(
            vpnActive = true,
            bypassNetworkHandle = 42L,
            bypassInterface = "wlan0",
            signalProxy = proxy,
            proxySource = ProxySource.MANUAL,
        ),
        bypassStats = UdpBypassStats(ok = 3, failed = 0, lastErrno = 0),
        nat = NatHint(symmetric = false, cgnat = false, needsPortGuessing = false, publicIpv4 = "198.51.100.23"),
        preflight = PushPreflightResult.OK,
        preflightCached = true,
        attempts = listOf(
            RemoteDiagnostics.AttemptRecord(1, false, HolepunchStage.PUNCHING_CONTROL, ChiakiErrors.HOST_UNREACH, RemoteFailure.PUNCH_FAILED),
        ),
        outcome = "failed:punch_failed",
        console = ConsoleNetworkObservation(
            observedAtMillis = 0L,
            candidates = listOf(
                ConsoleCandidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", 9295, null, 0),
                ConsoleCandidate(ConsoleCandidate.Type.STUN, "203.0.113.7", 41000, null, 0),
                ConsoleCandidate(ConsoleCandidate.Type.STUN, "2408:8456:1234:5678::1", 41000, null, 0),
            ),
            natType = 2,
        ),
        rawLines = rawLines,
    )

    @Test
    fun `public addresses never leave unmasked`() {
        RemoteDiagnostics.record(snapshot(rawLines = listOf("Sent response to 203.0.113.7:41000")))
        val text = RemoteDiagnostics.exportText()

        listOf("203.0.113.50", "198.51.100.23", "203.0.113.7", "2408:8456").forEach {
            assertFalse(text.contains(it), "$it 應該被遮掉")
        }
        // 區網位址保留：判斷有沒有走區網的關鍵線索
        assertTrue(text.contains("192.168.1.20"))
        assertTrue(text.contains("203.0.*.*"))
        assertTrue(text.contains("2408:*"))
    }

    @Test
    fun `the key facts are all there`() {
        RemoteDiagnostics.record(snapshot())
        RemoteDiagnostics.recordStreamEnd("STREAM_CONNECTION_REMOTE_DISCONNECTED", 12_345L)
        val text = RemoteDiagnostics.exportText()
        listOf(
            "route.vpn_active: true",
            "route.udp_bypass: on (wlan0)",
            "route.proxy_source: MANUAL",
            "udp_bypass.stats: ok=3 failed=0",
            "push_preflight: OK (cached)",
            "attempt[1]:",
            "9(HOST_UNREACH)",
            "console.nat_type: 2",
            "multi_layer_nat=",
            "stream_end.reason: STREAM_CONNECTION_REMOTE_DISCONNECTED",
            "stream_end.duration_ms: 12345",
        ).forEach { assertTrue(text.contains(it), "少了 $it：\n$text") }
    }

    @Test
    fun `account data in raw lines never leaves even if it slipped into the snapshot`() {
        // 正常路徑在 DiagnosticRawLines 就濾掉了；這裡模擬「沒走那條路寫進快照」，exportText 自己也要擋
        RemoteDiagnostics.record(
            snapshot(
                rawLines = listOf(
                    "session_message_parse: Failed to decode skey: 'c2Vzc2lvbmtleQ=='",
                    "  \"accountId\": \"1234567890123456789\",",
                    "}",
                    "Sent response to 192.168.1.20:9303",
                ),
            ),
        )
        val text = RemoteDiagnostics.exportText()
        listOf("c2Vzc2lvbmtleQ==", "1234567890123456789", "accountId", "skey").forEach {
            assertFalse(text.contains(it), "$it 不該出現：\n$text")
        }
        assertTrue(text.contains("Sent response to 192.168.1.20:9303"))
        assertTrue(text.contains("--- native log (last 1 lines) ---"))
    }

    @Test
    fun `public ipv6 proxy address is masked`() {
        RemoteDiagnostics.record(snapshot(proxy = SignalProxy(SignalProxy.Type.HTTP, "2408:8456:1234:5678::7", 3128)))
        val text = RemoteDiagnostics.exportText()
        assertFalse(text.contains("8456:1234"), text)
        assertTrue(text.contains("route.proxy: http://[2408:*]:3128"), text)
    }

    @Test
    fun `times are not mistaken for ipv6`() {
        assertEquals("at 12:34:56", RemoteDiagnostics.maskIpv6("at 12:34:56"))
        assertEquals("fe80::1", RemoteDiagnostics.maskIpv6("fe80::1"))
        assertEquals("2001:*", RemoteDiagnostics.maskIpv6("2001:db8::1"))
    }
}
