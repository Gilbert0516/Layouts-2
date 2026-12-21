package com.dylan.remotepad.core.net.route

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * 一次 HTTPS 可達性探測的結果。
 *
 * @param reachable TCP＋TLS（走代理時含代理隧道）都建立起來了；伺服器有沒有回話不影響
 * @param httpStatus 伺服器回的狀態碼；連不上、或連上了但在讀逾時內沒回話時為 null
 * @param elapsedMs 從開始連線到拿到狀態碼（或失敗）的耗時；連上但沒回話時是到連線建立為止的耗時
 */
internal data class HttpsReachResult(
    val reachable: Boolean,
    val httpStatus: Int?,
    val elapsedMs: Long,
)

/**
 * 在 IO 執行緒上跑一段阻塞的 [HttpURLConnection] 工作，協程被取消時立刻 `disconnect()`。
 *
 * 為什麼要自己接：`HttpURLConnection` 的阻塞讀寫不理執行緒中斷，只靠 `runInterruptible`
 * 的話，取消要等逾時（8 秒）才真的生效。旁邊掛一個只等取消的子協程，取消時把連線拆掉，
 * 阻塞中的讀寫就會立刻丟 IOException 出來。
 */
internal suspend fun <T> HttpURLConnection.blockingCancellable(block: (HttpURLConnection) -> T): T =
    coroutineScope {
        val connection = this@blockingCancellable
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                connection.disconnect()
            }
        }
        try {
            runInterruptible(Dispatchers.IO) { block(connection) }
        } finally {
            watcher.cancel()
        }
    }

/** 開一條連線；有代理就走代理。 */
internal fun openHttps(url: String, proxy: Proxy?, timeoutMs: Int): HttpURLConnection {
    val target = URL(url)
    val connection = (if (proxy != null) target.openConnection(proxy) else target.openConnection()) as HttpURLConnection
    return connection.apply {
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        instanceFollowRedirects = false
        useCaches = false
    }
}

/**
 * 對 [url] 發一次 GET，**TLS 握手完成就算連得上**。
 *
 * 要量的是「路通不通」：DNS、TCP、代理隧道、TLS 都過了，就代表大陸網路的幾道關卡都沒擋。
 * 分兩段判斷：
 * 1. `connect()`：Android 的 HttpURLConnection 在這一步就完成 TCP＋TLS（走代理時含 CONNECT
 *    或 SOCKS 握手）並送出請求標頭。**只有這一步丟的例外才算連不上**（逾時、DNS、TLS、代理拒絕）。
 * 2. `responseCode`：任何 HTTP 回應都照實記下（不帶 token 時回 401／403／404 很正常）。
 *    讀逾時（[SocketTimeoutException]）當成「通但沒回話」：推播 WebSocket 主機對一般 GET
 *    不一定會回應，以前把這種情況算成連不上，結果每個人都被誤判成 PSN_UNREACHABLE、
 *    遠端連線整個不能用。其他讀取階段的 IO 錯誤同理，握手已經證明路是通的。
 */
internal suspend fun httpsReach(url: String, proxy: Proxy?, timeoutMs: Int): HttpsReachResult {
    val started = System.nanoTime()
    fun elapsed() = (System.nanoTime() - started) / NANOS_PER_MS
    val connection = try {
        openHttps(url, proxy, timeoutMs)
    } catch (e: IOException) {
        return HttpsReachResult(reachable = false, httpStatus = null, elapsedMs = elapsed())
    } catch (e: IllegalArgumentException) {
        return HttpsReachResult(reachable = false, httpStatus = null, elapsedMs = elapsed())
    }
    return try {
        connection.blockingCancellable { conn ->
            try {
                conn.connect()
            } catch (e: IOException) {
                return@blockingCancellable HttpsReachResult(reachable = false, httpStatus = null, elapsedMs = elapsed())
            }
            // 連線已經建立：耗時先記在這裡，伺服器不回話時才不會把讀逾時那幾秒算成「路很慢」
            // （連線醫生拿 elapsedMs 判 SLOW）
            val connectedMs = elapsed()
            try {
                val status = conn.responseCode
                HttpsReachResult(reachable = true, httpStatus = status.takeIf { it > 0 }, elapsedMs = elapsed())
            } catch (e: SocketTimeoutException) {
                HttpsReachResult(reachable = true, httpStatus = null, elapsedMs = connectedMs)
            } catch (e: IOException) {
                HttpsReachResult(reachable = true, httpStatus = null, elapsedMs = connectedMs)
            }
        }
    } catch (e: IOException) {
        HttpsReachResult(reachable = false, httpStatus = null, elapsedMs = elapsed())
    } finally {
        connection.disconnect()
    }
}

private const val NANOS_PER_MS = 1_000_000L
