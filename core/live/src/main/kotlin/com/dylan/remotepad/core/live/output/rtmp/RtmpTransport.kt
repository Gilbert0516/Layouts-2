package com.dylan.remotepad.core.live.output.rtmp

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 一條開好的連線。[socket] 拿來讀寫（rtmps 時是 SSLSocket），[raw] 是底下的 TCP socket（明文時兩個是同一個）。
 *
 * 分兩種關法，是因為 TLS 寫入卡住時（上行塞死）`SSLSocket.close()` 不保證叫得醒被擋住的那個 write：
 * 它要送 close_notify，得先拿到 TLS 層的寫鎖，而寫鎖就在卡住的那條執行緒手上。直接關底層的普通 socket
 * 才一定會讓卡在 read／write 的執行緒拿到 SocketException 醒來。
 */
class RtmpLink(val socket: Socket, private val raw: Socket = socket) {

    /** 正常收尾（收尾指令已經送完）：SSLSocket 照規矩送 close_notify。 */
    fun close() {
        runCatching { socket.close() }
        if (raw !== socket) runCatching { raw.close() }
    }

    /** 硬關：先關底層 TCP 把卡住的讀寫叫醒，再關 TLS 那層收拾資源。可以從任何執行緒呼叫。 */
    fun abort() {
        runCatching { raw.close() }
        if (raw !== socket) runCatching { socket.close() }
    }
}

/** 開一條到 ingest 的連線（rtmps 時已完成 TLS 握手）。測試用假的換掉。 */
fun interface RtmpTransport {
    fun open(url: RtmpUrl): RtmpLink
}

/**
 * 預設的 TCP／TLS 連線。
 *
 * DNS：ingest 多半有好幾個位址（IPv4＋IPv6、多個 PoP）。只連第一個的話，那個位址剛好不通（常見的是
 * 手機拿到 IPv6 位址但這個 Wi-Fi 的 IPv6 是壞的）就直接失敗。這裡逐一嘗試，IPv4 與 IPv6 交錯排（保留系統
 * resolver 的順序，第一個用哪一族就從哪一族開始），全部加起來仍守住 [connectTimeoutMs]：每個位址分到
 * 剩餘時間的一份（至少 [MIN_ATTEMPT_MS]），最後一個拿全部剩下的。
 *
 * TLS：先用普通 socket 連（才有連線逾時），再包成 SSLSocket。SNI 與主機名驗證都要明確設：
 * - SNI：各家 ingest 都在 CDN 後面，沒帶 SNI 會拿到預設憑證而握手失敗。
 * - 主機名驗證：`SSLSocket` 本身不驗主機名（Android 文件特別警告過）。設 `endpointIdentificationAlgorithm = HTTPS`
 *   讓 JSSE／Conscrypt 在握手時驗；Android 上另外再用 [hostnameVerifier] 驗一次，兩層都過才算。
 *
 * @param hostnameVerifier Android 傳 `HttpsURLConnection.getDefaultHostnameVerifier()`；JVM 的預設 verifier
 *   一律回 false，所以 JVM 測試傳 null、只靠 endpoint identification
 * @param resolver 測試用；預設 `InetAddress.getAllByName`
 */
class RtmpSocketTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val tlsHandshakeTimeoutMs: Int = 10_000,
    private val sslSocketFactory: () -> SSLSocketFactory = { SSLSocketFactory.getDefault() as SSLSocketFactory },
    private val hostnameVerifier: HostnameVerifier? = null,
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : RtmpTransport {

    override fun open(url: RtmpUrl): RtmpLink {
        val addresses = resolver(url.host)
        if (addresses.isEmpty()) throw UnknownHostException(url.host)
        val plain = connectAny(interleaveFamilies(addresses), url.port)
        if (!url.secure) return RtmpLink(plain)

        val ssl = try {
            sslSocketFactory().createSocket(plain, url.host, url.port, true) as SSLSocket
        } catch (t: Throwable) {
            runCatching { plain.close() }
            throw t
        }
        try {
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            // IP 位址不能當 SNI（SNIHostName 會丟例外），那種情況就不帶
            if (!isIpLiteral(url.host)) {
                runCatching { params.serverNames = listOf(SNIHostName(url.host)) }
            }
            ssl.sslParameters = params
            ssl.soTimeout = tlsHandshakeTimeoutMs
            ssl.startHandshake()
            val verifier = hostnameVerifier
            if (verifier != null && !verifier.verify(url.host, ssl.session)) {
                throw SSLPeerUnverifiedException("憑證與主機名不符")
            }
            return RtmpLink(ssl, plain)
        } catch (t: Throwable) {
            // 握手卡住時一樣先關底層
            runCatching { plain.close() }
            runCatching { ssl.close() }
            throw t
        }
    }

    private fun connectAny(addresses: List<InetAddress>, port: Int): Socket {
        val startNs = System.nanoTime()
        var last: IOException? = null
        for ((i, address) in addresses.withIndex()) {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000).toInt()
            val remainingMs = connectTimeoutMs - elapsedMs
            if (remainingMs <= 0) break
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(address, port), attemptTimeoutMs(remainingMs, addresses.size - i))
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                last?.let { e.addSuppressed(it) }
                last = e
            } catch (t: Throwable) {
                runCatching { s.close() }
                throw t
            }
        }
        throw last ?: SocketTimeoutException("連線逾時")
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' }

    internal companion object {
        /** 有下一個位址可以試時，每個位址至少給這麼久：行動網路的 TCP 握手偶爾就要 1 到 2 秒。 */
        const val MIN_ATTEMPT_MS = 2_500

        /** 這一次嘗試給多久：剩餘時間平分給還沒試的位址，但不少於 [MIN_ATTEMPT_MS]；最後一個拿全部。 */
        fun attemptTimeoutMs(remainingMs: Int, attemptsLeft: Int): Int {
            if (attemptsLeft <= 1) return remainingMs
            return maxOf(remainingMs / attemptsLeft, MIN_ATTEMPT_MS).coerceAtMost(remainingMs)
        }

        /**
         * IPv4／IPv6 交錯（類似 Happy Eyeballs 的排序，但一次只連一個）。族內保留 resolver 的順序，
         * 從第一個位址的那一族開始；重複的位址拿掉。
         */
        fun interleaveFamilies(addresses: List<InetAddress>): List<InetAddress> {
            val unique = addresses.distinct()
            if (unique.isEmpty()) return unique
            val firstIs4 = unique.first() is Inet4Address
            val a = unique.filter { (it is Inet4Address) == firstIs4 }
            val b = unique.filter { (it is Inet4Address) != firstIs4 }
            val out = ArrayList<InetAddress>(unique.size)
            for (i in 0 until maxOf(a.size, b.size)) {
                if (i < a.size) out += a[i]
                if (i < b.size) out += b[i]
            }
            return out
        }
    }
}
