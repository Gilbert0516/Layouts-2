package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/** 推流失敗時走到哪一步。只當分類的輔助，主要看例外本身（[RtmpErrorClassifier]）。 */
internal enum class RtmpStage {
    IDLE,

    /** TCP 連線與 TLS 握手。 */
    TCP,

    /** RTMP 握手、connect、createStream。 */
    SETUP,

    /** publish 已送出、還沒收到 `NetStream.Publish.Start`。 */
    PUBLISH,
    STREAMING,
}

/**
 * 失敗的例外 → [PublishError]（docs/28 §4.6 依它挑文案，引擎的 ReconnectPolicy 依它決定重不重連）。
 *
 * 第三輪是「看階段」：SETUP 的任何 IOException 都算 HANDSHAKE、PUBLISH 的都算 REJECTED、TCP 的 SSLException
 * 都算 TLS。這三個都不重連，結果網路抖一下重連就停了，畫面還叫使用者去檢查金鑰或位址。
 * 現在改成看例外本身，階段只在例外本身說不清時當輔助：
 * - 只有協定層明確的拒絕（[RtmpRejectedException]）、或 publish 送出後對方乾淨地關掉（EOF）才算 REJECTED。
 *   Twitch 金鑰錯不回 onStatus，就是直接關連線，所以 EOF 要算。
 * - 只有握手版本錯、connect／createStream 被 `_error` 才算 HANDSHAKE。
 * - 只有憑證問題（cause 鏈裡有 CertificateException／CertPathValidatorException，或 SSLPeerUnverifiedException）
 *   才算 TLS。
 * - reset、broken pipe、底下是一般 I/O 錯的 SSLException 都是 NETWORK_LOST，讓引擎重連。
 *
 * Android 的坑：Conscrypt 會把握手中的 I/O 錯誤包成 `SSLHandshakeException`，而且常常沒有 cause，
 * 只在訊息裡寫 "I/O error during system call, Connection reset by peer"。所以 cause 鏈看不出來時再看訊息。
 */
internal object RtmpErrorClassifier {

    fun classify(t: Throwable, stage: RtmpStage): PublishError {
        val connecting = stage == RtmpStage.IDLE || stage == RtmpStage.TCP
        when (t) {
            is RtmpServerClosedException -> return PublishError.CLOSED_BY_SERVER
            is RtmpRejectedException -> return when (stage) {
                RtmpStage.PUBLISH -> PublishError.REJECTED
                // 推流中才被拒（理論上不會走到，讀取執行緒收到的是 RtmpServerClosedException）：當伺服器結束
                RtmpStage.STREAMING -> PublishError.CLOSED_BY_SERVER
                else -> PublishError.HANDSHAKE
            }
            // 版本錯、connect 沒回 stream id 之類；推流中讀到看不懂的 chunk 多半是連線本身壞了
            is RtmpProtocolException -> return if (stage == RtmpStage.SETUP) PublishError.HANDSHAKE else PublishError.NETWORK_LOST
        }
        val chain = causeChain(t)
        if (chain.any { it is UnknownHostException }) return PublishError.DNS
        if (chain.any { it is SSLException }) return classifyTls(chain, stage)
        return when {
            t is SocketTimeoutException -> if (stage == RtmpStage.STREAMING) PublishError.NETWORK_LOST else PublishError.CONNECT_TIMEOUT
            t is EOFException -> if (stage == RtmpStage.PUBLISH) PublishError.REJECTED else PublishError.NETWORK_LOST
            // 連不上（refused、no route）：跟逾時同一類文案，都是「連不到 ingest」
            t is ConnectException || t is NoRouteToHostException || t is PortUnreachableException -> PublishError.CONNECT_TIMEOUT
            t is SocketException -> if (connecting) PublishError.CONNECT_TIMEOUT else PublishError.NETWORK_LOST
            t is IOException -> if (connecting) PublishError.CONNECT_TIMEOUT else PublishError.NETWORK_LOST
            else -> PublishError.UNKNOWN
        }
    }

    private fun classifyTls(chain: List<Throwable>, stage: RtmpStage): PublishError {
        if (chain.any { it is SSLPeerUnverifiedException || it is CertificateException || it is CertPathValidatorException }) {
            return PublishError.TLS
        }
        val messages = chain.mapNotNull { it.message?.lowercase() }
        // Conscrypt 的憑證錯誤有時只剩訊息（cause 被吃掉）："...CertPathValidatorException: Trust anchor for certification path not found."
        if (messages.any { m -> CERT_HINTS.any { it in m } }) return PublishError.TLS
        // TLS 底下乾淨地關（EOF）：跟明文時一樣，publish 送出後才發生就是被拒
        if (chain.any { it is EOFException }) {
            return if (stage == RtmpStage.PUBLISH) PublishError.REJECTED else PublishError.NETWORK_LOST
        }
        if (chain.any { it is SocketTimeoutException }) {
            return if (stage == RtmpStage.STREAMING) PublishError.NETWORK_LOST else PublishError.CONNECT_TIMEOUT
        }
        // 底下是一般 I/O 錯（reset、broken pipe）：網路問題，不是憑證
        if (chain.any { it is IOException && it !is SSLException }) return PublishError.NETWORK_LOST
        if (messages.any { m -> NETWORK_HINTS.any { it in m } }) return PublishError.NETWORK_LOST
        // 什麼線索都沒有：握手階段當 TLS（協定版本、加密套件談不攏，重連也沒用）；握手之後的 TLS 錯當斷線
        return if (stage == RtmpStage.IDLE || stage == RtmpStage.TCP) PublishError.TLS else PublishError.NETWORK_LOST
    }

    private fun causeChain(t: Throwable): List<Throwable> {
        val out = ArrayList<Throwable>(4)
        var cur: Throwable? = t
        while (cur != null && out.size < MAX_CHAIN && out.none { it === cur }) {
            out += cur
            cur = cur.cause
        }
        return out
    }

    private const val MAX_CHAIN = 10

    private val CERT_HINTS = listOf("certificate", "certpathvalidator", "trust anchor", "hostname", "peer not authenticated")

    /** Conscrypt／JSSE 把 socket 錯誤包成 SSLException 時訊息裡會出現的字樣（小寫比對）。 */
    private val NETWORK_HINTS = listOf(
        "i/o error",
        "connection reset",
        "reset by peer",
        "broken pipe",
        "connection closed",
        "closed by peer",
        "socket closed",
        "socket is closed",
        "connection abort",
        "connection timed out",
        "network is unreachable",
        "end of stream",
        "unexpected end",
        "remote host terminated",
    )
}
