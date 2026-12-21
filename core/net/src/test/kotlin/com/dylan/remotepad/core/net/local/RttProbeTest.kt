package com.dylan.remotepad.core.net.local

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * RTT 探測的提前結束（10 §3 P2-8）。
 *
 * 為什麼要釘死：主機關機或位址換掉時，十次預設探測會實打實吃滿十秒，而連線醫生的 VPN 那一項
 * 要等它的結論才算得出來——整份報告被一台不在的主機擋住。提前結束是為了省這段時間，
 * 但省下來的次數**不能**從掉包率的分母裡消失，否則「掉 3／10」看起來像七成封包有到，
 * 使用者會以為只是訊號差。
 *
 * 兩個測法都不碰真實網路：
 * - 必定失敗：用超出範圍的埠，`InetSocketAddress` 在 try 裡就丟 `IllegalArgumentException`，
 *   走的是與逾時同一條「這一發沒回應」的分支。不用不可達位址，是因為那會隨執行環境
 *   （有沒有網、防火牆怎麼設）在「逾時」與「立刻拒絕」之間漂，而後者在這裡算成功往返。
 * - 必定成功：在 loopback 上開一個真的 `ServerSocket`。
 */
class RttProbeTest {

    /** 保證每一發都失敗，且完全不發封包（埠號超出 0..65535）。 */
    private val unreachablePort = 70_000

    @Test
    fun `three misses in a row stop the probe and attempts is what was actually sent`() {
        val sample = runBlocking {
            probeRtt(
                host = "127.0.0.1",
                port = unreachablePort,
                attempts = 10,
                timeoutMs = 10,
                earlyExitAfterMisses = 3,
            )
        }

        // 只發了 3 發就收手，而不是請求的 10 發
        assertEquals(3, sample.attempts)
        // 掉包數的分母跟著縮到 3，不是虛報的 10
        assertEquals(3, sample.lossCount)
        assertEquals(0.0, sample.avg)
    }

    @Test
    fun `zero means no early exit`() {
        val sample = runBlocking {
            probeRtt(
                host = "127.0.0.1",
                port = unreachablePort,
                attempts = 5,
                timeoutMs = 10,
                earlyExitAfterMisses = 0,
            )
        }

        // 預設值 0 要維持舊行為：問滿為止。醫生以外的呼叫端（頻寬、區網探測）都靠這個
        assertEquals(5, sample.attempts)
        assertEquals(5, sample.lossCount)
    }

    @Test
    fun `a reachable host is never cut short`() {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            val sample = runBlocking {
                probeRtt(
                    host = server.inetAddress.hostAddress!!,
                    port = server.localPort,
                    attempts = 6,
                    timeoutMs = 500,
                    earlyExitAfterMisses = 3,
                )
            }

            // 開了提前結束也不影響連得到的主機：六發全發、零掉包
            assertEquals(6, sample.attempts)
            assertEquals(0, sample.lossCount)
            assertTrue(sample.avg >= 0.0)
        }
    }
}
