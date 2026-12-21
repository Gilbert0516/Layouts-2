package com.dylan.remotepad.core.net.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * 一輪 RTT 探測的統計（01 §4.5「到主機 RTT 與抖動」）。
 * 全部沒收到回應時 [min]、[avg]、[max]、[jitter] 皆為 0。
 */
data class RttSample(
    val min: Double,
    val avg: Double,
    val max: Double,
    /** 相鄰兩次往返時間差的平均絕對值。 */
    val jitter: Double,
    val lossCount: Int,
    /**
     * 這一輪**實際**發出幾次探測。
     *
     * 開了提前結束（[probeRtt] 的 `earlyExitAfterMisses`）之後它就不等於請求的次數了，
     * 而畫面上的「掉 n／N」與 `DoctorRules.rttStatus` 都要用這個分母——沿用請求次數的話，
     * 連掉三次就收手會被寫成「掉 3／10」，看起來像七成封包有到（10 §3 P2-8）。
     * 預設 0 只是為了讓手寫 [RttSample] 的測試不必每個都填；[RttStats.of] 一定會填實數。
     */
    val attempts: Int = 0,
)

/** RTT 統計的純函式部分，抽出來可單測。 */
object RttStats {

    /**
     * 由收到的往返時間（毫秒）算出統計值。
     *
     * @param samplesMs 有收到回應的往返時間，順序即探測順序。
     * @param attempts 這一輪總共探測幾次；[RttSample.lossCount] 為 `attempts - samplesMs.size`。
     */
    fun of(samplesMs: List<Double>, attempts: Int): RttSample {
        val loss = (attempts - samplesMs.size).coerceAtLeast(0)
        if (samplesMs.isEmpty()) return RttSample(0.0, 0.0, 0.0, 0.0, loss, attempts)
        val jitter = if (samplesMs.size < 2) {
            0.0
        } else {
            samplesMs.zipWithNext { a, b -> abs(b - a) }.average()
        }
        return RttSample(
            min = samplesMs.min(),
            avg = samplesMs.average(),
            max = samplesMs.max(),
            jitter = jitter,
            lossCount = loss,
            attempts = attempts,
        )
    }
}

/** 對主機做 TCP 連線探測的預設參數。 */
object RttProbe {
    /** 主機 ctrl 通道的 TCP 埠。 */
    const val DEFAULT_PORT: Int = 9295
    const val DEFAULT_ATTEMPTS: Int = 10
    const val DEFAULT_TIMEOUT_MS: Int = 1000

    /**
     * 連續掉幾次就認定主機不可達的建議值（10 §3 P2-8）。
     *
     * 三次是「夠說話、又不會被單發抖動騙到」的分界：家用 Wi-Fi 偶爾掉一發很常見，
     * 連掉三發幾乎只會是主機關機、位址換掉或被防火牆擋住。
     */
    const val UNREACHABLE_STREAK: Int = 3
}

/**
 * 對主機做最多 [attempts] 次 TCP 連線並統計往返時間。
 *
 * 連線被拒（收到 RST）一樣算一次成功往返，因為封包確實跑了一個來回；
 * 只有逾時或其他 IO 失敗才算掉包。整段跑在 [Dispatchers.IO]。
 *
 * @param earlyExitAfterMisses 連續掉幾次就停止，0（預設）代表不提前結束。
 *   主機關機或位址已經換掉時，十次預設探測會實打實吃滿十秒；連線醫生的第 7 項（VPN）
 *   還要等這一項的結論才算得出來，等於整份報告被一台不在的主機擋住。連掉三次已經足夠說
 *   「這台不可達」，再問七次不會有新資訊（10 §3 P2-8，建議值 [RttProbe.UNREACHABLE_STREAK]）。
 *   收到任何一次回應就把連續計數歸零——中途復原的主機不該被前面幾發掉包判死。
 *
 * @return 統計結果；[RttSample.attempts] 與 [RttSample.lossCount] 都以**實際**發出的次數為準，
 *   提前結束時不會虛報成請求的 [attempts]。
 */
suspend fun probeRtt(
    host: String,
    port: Int = RttProbe.DEFAULT_PORT,
    attempts: Int = RttProbe.DEFAULT_ATTEMPTS,
    timeoutMs: Int = RttProbe.DEFAULT_TIMEOUT_MS,
    earlyExitAfterMisses: Int = 0,
): RttSample = withContext(Dispatchers.IO) {
    val samples = ArrayList<Double>(attempts)
    var misses = 0
    var made = 0
    repeat(attempts) {
        coroutineContext.ensureActive()
        val start = System.nanoTime()
        val elapsed = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            elapsedMillis(start)
        } catch (_: SocketTimeoutException) {
            null
        } catch (_: ConnectException) {
            // 主機在但埠沒開：RST 也是一次完整往返。
            elapsedMillis(start)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        made++
        if (elapsed != null) {
            samples += elapsed
            misses = 0
        } else {
            misses++
            // 在 repeat 裡用 return@withContext 而不是 break：這一發已經計進 made，
            // 統計要用 made 而不是 attempts，否則掉包率的分母是假的
            if (earlyExitAfterMisses > 0 && misses >= earlyExitAfterMisses) {
                return@withContext RttStats.of(samples, made)
            }
        }
    }
    RttStats.of(samples, made)
}

private fun elapsedMillis(startNanos: Long): Double =
    (System.nanoTime() - startNanos) / NANOS_PER_MILLI

private const val NANOS_PER_MILLI = 1_000_000.0
