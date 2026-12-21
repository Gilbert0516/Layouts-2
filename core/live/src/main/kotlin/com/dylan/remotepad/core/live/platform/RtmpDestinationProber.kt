package com.dylan.remotepad.core.live.platform

import android.util.Log
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.output.rtmp.RtmpConnection
import com.dylan.remotepad.core.live.output.rtmp.RtmpDeadline
import com.dylan.remotepad.core.live.output.rtmp.RtmpErrorClassifier
import com.dylan.remotepad.core.live.output.rtmp.RtmpLink
import com.dylan.remotepad.core.live.output.rtmp.RtmpPublisherImpl
import com.dylan.remotepad.core.live.output.rtmp.RtmpSocketTransport
import com.dylan.remotepad.core.live.output.rtmp.RtmpStage
import com.dylan.remotepad.core.live.output.rtmp.RtmpTransport
import com.dylan.remotepad.core.live.output.rtmp.RtmpUrl
import com.dylan.remotepad.core.live.output.rtmp.TimeoutTolerantInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * 開播前連線探測（docs/33 §4.5）。協定層直接用正式推流的 [RtmpTransport]／[RtmpConnection]，
 * 只是走到 `connect` 就停（Twitch 多走 bandwidthtest 的 publish），不另寫一份協定。
 *
 * 判斷順序：
 * 1. 目的地不存在 → FAILED＋BAD_URL；一鍵登入（有 `accountId`）→ SKIPPED，不向連接器要位址：
 *    要位址本身就是驗證，而且 YouTube 那條會建立一場直播（`YouTubeConnector`）。
 * 2. 沒有金鑰 → FAILED＋MISSING_KEY；位址不是 rtmp(s) → FAILED＋BAD_URL。
 * 3. 連 TCP／TLS → RTMP 握手 → `connect`，被接受就是 REACHABLE。**不送 publish**：多數平台收到 publish 就真的開播。
 * 4. 只有 Twitch、而且金鑰裡沒有 `?`（已經帶參數的金鑰不能再接）：再送 releaseStream／FCPublish／createStream／publish，
 *    stream name 用「金鑰＋`?bandwidthtest=true`」——Twitch 官方文件的測頻寬參數，推上去不會對外開播。
 *    收到 `NetStream.Publish.Start` 是 KEY_ACCEPTED，馬上 FCUnpublish／deleteStream 正常關掉；被拒是 FAILED＋REJECTED。
 *
 * 整個過程最多 [PROBE_TIMEOUT_MS]，逾時是 FAILED＋CONNECT_TIMEOUT。阻塞的 socket 操作在自己的執行緒上跑，
 * 協程被取消（含逾時）時硬關 socket 把它叫醒；連線建到一半被取消時，那條執行緒一拿到 socket 就自己關掉。
 *
 * 金鑰只出現在 publish 系列指令的 payload 裡，log 只印 host 與錯誤分類（docs/28 §5.5）。
 */
class RtmpDestinationProber internal constructor(
    private val destinations: DestinationStore,
    private val transport: RtmpTransport,
    private val log: (String) -> Unit = {},
    private val timeoutMs: Long = PROBE_TIMEOUT_MS,
) : DestinationProber {

    @Inject
    constructor(destinations: DestinationStore) : this(
        destinations = destinations,
        // 單次連線的逾時也收在探測的總時限內；主機名驗證跟正式推流一樣用系統預設（RtmpPublisherFactoryImpl）
        transport = RtmpSocketTransport(
            connectTimeoutMs = PROBE_TIMEOUT_MS.toInt(),
            tlsHandshakeTimeoutMs = PROBE_TIMEOUT_MS.toInt(),
            hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
        ),
        log = { Log.i(TAG, it) },
    )

    override suspend fun probe(destinationId: String, streamKey: String?): DestinationProbe {
        val destination = lookup { destinations.find(destinationId) } ?: return failed(PublishError.BAD_URL)
        if (destination.accountId != null) return DestinationProbe(ProbeOutcome.SKIPPED)

        val pasted = streamKey?.trim()?.takeIf { it.isNotEmpty() }
        val url: String
        val key: String
        if (pasted != null) {
            url = destination.url
            key = pasted
        } else {
            val endpoint = lookup { destinations.endpoint(destinationId) }
                ?: return failed(if (destination.url.isBlank()) PublishError.BAD_URL else PublishError.MISSING_KEY)
            url = endpoint.url
            key = endpoint.streamKey.trim()
        }
        if (key.isEmpty()) return failed(PublishError.MISSING_KEY)
        val rtmpUrl = RtmpUrl.parse(url) ?: return failed(PublishError.BAD_URL)
        val testPublish = destination.platformId == TWITCH_ID && '?' !in key

        val result = withTimeoutOrNull(timeoutMs) { attempt(rtmpUrl, key, testPublish) }
        if (result == null) log("探測逾時 host=${rtmpUrl.host}")
        return result ?: failed(PublishError.CONNECT_TIMEOUT)
    }

    /** 讀存檔：例外（理論上不會有）當成查不到；取消照樣往外丟。 */
    private suspend fun <T> lookup(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 只記類別：例外訊息可能帶位址
        log("探測讀目的地失敗 ${e.javaClass.simpleName}")
        null
    }

    /** 在自己的執行緒上跑一次阻塞的探測；協程被取消時硬關 socket。 */
    private suspend fun attempt(url: RtmpUrl, key: String, testPublish: Boolean): DestinationProbe =
        suspendCancellableCoroutine { cont ->
            val attempt = Attempt(url, key, testPublish)
            cont.invokeOnCancellation { attempt.abort() }
            thread(name = "rtmp-probe", isDaemon = true) {
                val result = attempt.run()
                // 已經取消時這次 resume 會被忽略（CancellableContinuation 的約定），結果沒有人要
                if (cont.isActive) cont.resume(result)
            }
        }

    private inner class Attempt(
        private val url: RtmpUrl,
        private val key: String,
        private val testPublish: Boolean,
    ) {
        private val aborted = AtomicBoolean(false)

        @Volatile
        private var link: RtmpLink? = null

        @Volatile
        private var stage = RtmpStage.IDLE

        /** 任何執行緒都可以呼叫。連線還沒建好時關不到，由 [run] 拿到 socket 後自己檢查。 */
        fun abort() {
            aborted.set(true)
            link?.abort()
        }

        fun run(): DestinationProbe {
            var graceful = false
            try {
                if (aborted.get()) return failed(PublishError.CONNECT_TIMEOUT)
                stage = RtmpStage.TCP
                val opened = transport.open(url)
                link = opened
                // abort() 在 open 期間被呼叫時 link 還是 null，它關不到；這裡補（finally 硬關）
                if (aborted.get()) return failed(PublishError.CONNECT_TIMEOUT)
                val socket = opened.socket
                socket.soTimeout = POLL_MS
                val deadline = RtmpDeadline(timeoutMs)
                val input = TimeoutTolerantInputStream(socket.getInputStream()) {
                    if (aborted.get()) throw IOException("aborted")
                    deadline.check()
                }
                val conn = RtmpConnection(input, socket.getOutputStream(), log)

                stage = RtmpStage.SETUP
                conn.handshake()
                conn.setChunkSize(RtmpPublisherImpl.OUT_CHUNK_SIZE)
                conn.connect(url)
                if (!testPublish) {
                    graceful = true
                    return DestinationProbe(ProbeOutcome.REACHABLE)
                }

                // 從帶金鑰的指令起算 PUBLISH 階段：這裡被拒或被對方直接關掉（Twitch 金鑰錯的行為），都是金鑰的問題
                stage = RtmpStage.PUBLISH
                val testName = key + BANDWIDTH_TEST_SUFFIX
                conn.createStream(testName)
                conn.publish(testName)
                graceful = runCatching { conn.unpublish(testName) }.isSuccess
                return DestinationProbe(ProbeOutcome.KEY_ACCEPTED)
            } catch (t: Throwable) {
                val error = RtmpErrorClassifier.classify(t, stage)
                if (!aborted.get()) log("探測失敗 host=${url.host} stage=$stage error=$error (${t.javaClass.simpleName})")
                return failed(error)
            } finally {
                val l = link
                if (graceful) l?.close() else l?.abort()
            }
        }
    }

    companion object {
        /** 探測的總時限（docs/33 §4.5）。 */
        const val PROBE_TIMEOUT_MS = 6_000L

        /** Twitch 的測頻寬參數：接在金鑰後面推，不會對外開播（Twitch 官方文件）。 */
        internal const val BANDWIDTH_TEST_SUFFIX = "?bandwidthtest=true"

        private const val TWITCH_ID = "twitch"
        private const val POLL_MS = 500
        private const val TAG = "RelaypadProbe"

        private fun failed(error: PublishError) = DestinationProbe(ProbeOutcome.FAILED, error)
    }
}
