package com.dylan.remotepad.core.net.route

import com.dylan.remotepad.core.session.SignalProxy
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible

/**
 * 找手機上代理 App 開的本機埠（設定頁「偵測本機代理」）。
 *
 * 只掃 127.0.0.1 上幾個常見的預設埠，全部併行，每個埠 [CONNECT_TIMEOUT_MS] 連線逾時。
 * 埠開著不代表是代理（別的 App 也可能聽 1080），所以連上之後還要做一次協定握手：
 * - HTTP 型送一個 `CONNECT web.np.playstation.com:443`，回任何 `HTTP/1.x <三位數>` 狀態行就算。
 *   不只認 200：代理本身在跑、但上游節點慢或掛了時會回 502／504，那仍然是「有代理」，
 *   使用者要的是把埠填進去，節點好不好由「測試連線」去講；判成「找不到代理」反而誤導。
 *   代價是本機剛好有個普通 HTTP 伺服器聽在候選埠上時會被當成代理（它會回 400／405），可以接受；
 * - SOCKS5 型送無認證的問候 `05 01 00`，回 `05 00` 才算。
 *
 * 握手整段（寫出請求到讀完回應）共用一個 [HANDSHAKE_TIMEOUT_MS] 的時限：`soTimeout` 是每次 read
 * 各算一次，對方一個 byte 一個 byte 慢慢吐的話，單靠它最壞要等 256 × 1.5 秒。
 *
 * 回傳偏好序中第一個握手成功的；全部失敗回 null。
 */
@Singleton
class LocalProxyDetector @Inject constructor() {

    suspend fun detect(): SignalProxy? = coroutineScope {
        CANDIDATES
            .map { candidate -> async { if (probe(candidate)) candidate else null } }
            .awaitAll()
            .firstOrNull { it != null }
    }

    private suspend fun probe(candidate: SignalProxy): Boolean = try {
        runInterruptible(Dispatchers.IO) {
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK, candidate.port), CONNECT_TIMEOUT_MS)
                val deadline = Deadline(socket, HANDSHAKE_TIMEOUT_MS)
                when (candidate.type) {
                    SignalProxy.Type.HTTP -> httpHandshake(socket, deadline)
                    SignalProxy.Type.SOCKS5 -> socksHandshake(socket, deadline)
                }
            }
        }
    } catch (e: IOException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private fun httpHandshake(socket: Socket, deadline: Deadline): Boolean {
        socket.getOutputStream().apply {
            write(HTTP_CONNECT_REQUEST.toByteArray(Charsets.US_ASCII))
            flush()
        }
        val statusLine = readLine(socket.getInputStream(), deadline) ?: return false
        return HTTP_STATUS_PATTERN.containsMatchIn(statusLine)
    }

    private fun socksHandshake(socket: Socket, deadline: Deadline): Boolean {
        socket.getOutputStream().apply {
            write(SOCKS5_GREETING)
            flush()
        }
        val input = socket.getInputStream()
        val version = deadline.read(input)
        val method = deadline.read(input)
        return version == SOCKS_VERSION && method == SOCKS_NO_AUTH
    }

    /**
     * 讀到第一個換行為止（最多 [MAX_STATUS_LINE] bytes）；什麼都沒讀到回 null。
     *
     * 時限到了還沒等到換行，就拿已經讀到的那一段回去判斷：狀態行只要開頭幾個字，
     * 對方把 `HTTP/1.1 200` 送完、後面的原因片語卡住，不該因此判成不是代理。
     */
    private fun readLine(input: InputStream, deadline: Deadline): String? {
        val buffer = StringBuilder()
        try {
            while (buffer.length < MAX_STATUS_LINE) {
                val next = deadline.read(input)
                if (next < 0 || next == '\n'.code) break
                buffer.append(next.toChar())
            }
        } catch (e: SocketTimeoutException) {
            // 落到下面用已讀到的部分判斷；一個字都沒有就是 null
        }
        return buffer.toString().trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 握手的整體時限。每次 read 前把 `soTimeout` 改成「剩下的時間」，用完就直接當逾時，
     * 不再給下一次 read 一個完整的 [HANDSHAKE_TIMEOUT_MS]。
     */
    private class Deadline(private val socket: Socket, timeoutMs: Int) {
        private val endNanos = System.nanoTime() + timeoutMs * NANOS_PER_MS

        fun read(input: InputStream): Int {
            val remainingMs = (endNanos - System.nanoTime()) / NANOS_PER_MS
            if (remainingMs <= 0) throw SocketTimeoutException("handshake deadline")
            // soTimeout = 0 代表無限等，剩不到 1ms 也至少給 1ms
            socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
            return input.read()
        }
    }

    companion object {
        private const val LOOPBACK = "127.0.0.1"

        /** 本機連線不是開著就是馬上被拒，300ms 已經很寬。 */
        const val CONNECT_TIMEOUT_MS = 300

        /**
         * 握手（寫出請求到讀完回應）的整體上限。比連線逾時長：HTTP 型代理有些要先連上目標才回 200，
         * 那一步會出到外網（大陸走代理節點時要幾百毫秒）。各埠併行，總耗時以最慢的那個為準。
         */
        const val HANDSHAKE_TIMEOUT_MS = 1_500

        private const val MAX_STATUS_LINE = 256
        private const val SOCKS_VERSION = 0x05
        private const val SOCKS_NO_AUTH = 0x00
        private val SOCKS5_GREETING = byteArrayOf(0x05, 0x01, 0x00)
        private const val HTTP_CONNECT_REQUEST =
            "CONNECT web.np.playstation.com:443 HTTP/1.1\r\nHost: web.np.playstation.com:443\r\n\r\n"
        private const val NANOS_PER_MS = 1_000_000L

        /** 任何 HTTP/1.x 狀態行（不限 200，理由見類別說明）。 */
        private val HTTP_STATUS_PATTERN = Regex("""^HTTP/1\.[01] [0-9]{3}\b""")

        /**
         * 候選埠，順序就是偏好序：
         * 7890 Clash 的 mixed 埠（HTTP 與 SOCKS 共用，用 HTTP 握手）、7897 Clash Verge、
         * 10809 v2rayNG 的 HTTP、7891 Clash 的 SOCKS、10808 v2rayNG 的 SOCKS、1080 通用 SOCKS、
         * 2080 sing-box 系的 HTTP。HTTP 排前面是因為原生 libcurl 對 HTTP 代理的相容性最穩。
         */
        val CANDIDATES: List<SignalProxy> = listOf(
            SignalProxy(SignalProxy.Type.HTTP, LOOPBACK, 7890),
            SignalProxy(SignalProxy.Type.HTTP, LOOPBACK, 7897),
            SignalProxy(SignalProxy.Type.HTTP, LOOPBACK, 10809),
            SignalProxy(SignalProxy.Type.SOCKS5, LOOPBACK, 7891),
            SignalProxy(SignalProxy.Type.SOCKS5, LOOPBACK, 10808),
            SignalProxy(SignalProxy.Type.SOCKS5, LOOPBACK, 1080),
            SignalProxy(SignalProxy.Type.HTTP, LOOPBACK, 2080),
        )
    }
}
