package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 例外 → [PublishError] 的分類（docs/28 第四輪 F1 第 1 點）：網路抖動不能被判成不重連的錯。 */
class RtmpErrorClassifierTest {

    private fun c(t: Throwable, stage: RtmpStage) = RtmpErrorClassifier.classify(t, stage)

    private fun <T : Throwable> T.causedBy(cause: Throwable): T = apply { initCause(cause) }

    @Test
    fun `socket level errors are network problems in every stage after connecting`() {
        for (stage in listOf(RtmpStage.SETUP, RtmpStage.PUBLISH, RtmpStage.STREAMING)) {
            assertEquals(PublishError.NETWORK_LOST, c(SocketException("Connection reset"), stage), "$stage")
            assertEquals(PublishError.NETWORK_LOST, c(SocketException("Broken pipe"), stage), "$stage")
            assertEquals(PublishError.NETWORK_LOST, c(IOException("上行卡住"), stage), "$stage")
        }
    }

    @Test
    fun `timeouts are connect timeouts before streaming`() {
        assertEquals(PublishError.CONNECT_TIMEOUT, c(SocketTimeoutException("connect timed out"), RtmpStage.TCP))
        assertEquals(PublishError.CONNECT_TIMEOUT, c(SocketTimeoutException("RTMP 回應逾時"), RtmpStage.SETUP))
        assertEquals(PublishError.CONNECT_TIMEOUT, c(SocketTimeoutException("RTMP 回應逾時"), RtmpStage.PUBLISH))
        assertEquals(PublishError.NETWORK_LOST, c(SocketTimeoutException("x"), RtmpStage.STREAMING))
    }

    @Test
    fun `failing to connect is a connect timeout`() {
        assertEquals(PublishError.CONNECT_TIMEOUT, c(ConnectException("Connection refused"), RtmpStage.TCP))
        assertEquals(PublishError.CONNECT_TIMEOUT, c(SocketException("Network is unreachable"), RtmpStage.TCP))
        assertEquals(PublishError.DNS, c(UnknownHostException("a.rtmp.youtube.com"), RtmpStage.TCP))
        assertEquals(PublishError.DNS, c(IOException("wrapped").causedBy(UnknownHostException("x")), RtmpStage.TCP))
    }

    @Test
    fun `only explicit protocol rejections and clean close after publish are rejected`() {
        assertEquals(PublishError.REJECTED, c(RtmpRejectedException("NetStream.Publish.BadName", "x"), RtmpStage.PUBLISH))
        // Twitch 金鑰錯：publish 之後直接關連線（FIN）
        assertEquals(PublishError.REJECTED, c(EOFException("RTMP 連線被對方關閉"), RtmpStage.PUBLISH))
        // 同樣的 EOF 在 publish 之前或推流中都只是斷線
        assertEquals(PublishError.NETWORK_LOST, c(EOFException(), RtmpStage.SETUP))
        assertEquals(PublishError.NETWORK_LOST, c(EOFException(), RtmpStage.STREAMING))
        // reset 不是乾淨的關閉：就算在 publish 這一步也重連
        assertEquals(PublishError.NETWORK_LOST, c(SocketException("Connection reset"), RtmpStage.PUBLISH))
    }

    @Test
    fun `handshake only for version errors and connect rejections`() {
        assertEquals(PublishError.HANDSHAKE, c(RtmpProtocolException("伺服器回的 RTMP 版本是 6"), RtmpStage.SETUP))
        assertEquals(PublishError.HANDSHAKE, c(RtmpRejectedException("NetConnection.Connect.Rejected", "x"), RtmpStage.SETUP))
        assertEquals(PublishError.NETWORK_LOST, c(RtmpProtocolException("chunk 壞了"), RtmpStage.STREAMING))
        assertEquals(PublishError.CLOSED_BY_SERVER, c(RtmpServerClosedException("NetStream.Unpublish.Success"), RtmpStage.STREAMING))
    }

    @Test
    fun `tls only for certificate problems`() {
        assertEquals(PublishError.TLS, c(SSLHandshakeException("x").causedBy(CertificateException("expired")), RtmpStage.TCP))
        assertEquals(
            PublishError.TLS,
            c(SSLHandshakeException("x").causedBy(CertificateException("y").causedBy(CertPathValidatorException("Trust anchor"))), RtmpStage.TCP),
        )
        assertEquals(PublishError.TLS, c(SSLPeerUnverifiedException("憑證與主機名不符"), RtmpStage.TCP))
        // Conscrypt 有時只留訊息
        assertEquals(
            PublishError.TLS,
            c(SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found."), RtmpStage.TCP),
        )
        // 沒有任何線索的握手失敗：當 TLS（協定談不攏，重連也沒用）
        assertEquals(PublishError.TLS, c(SSLHandshakeException("Handshake failed"), RtmpStage.TCP))
        assertEquals(PublishError.TLS, c(SSLProtocolException("unsupported protocol"), RtmpStage.TCP))
    }

    @Test
    fun `ssl exceptions wrapping io errors are network problems`() {
        assertEquals(PublishError.NETWORK_LOST, c(SSLException("x").causedBy(SocketException("Connection reset")), RtmpStage.TCP))
        assertEquals(PublishError.NETWORK_LOST, c(SSLHandshakeException("Remote host terminated the handshake").causedBy(EOFException()), RtmpStage.TCP))
        assertEquals(PublishError.NETWORK_LOST, c(SSLException("x").causedBy(SocketException("Broken pipe")), RtmpStage.STREAMING))
        assertEquals(PublishError.CONNECT_TIMEOUT, c(SSLException("x").causedBy(SocketTimeoutException("Read timed out")), RtmpStage.TCP))
        // TLS 底下乾淨關、而且在 publish 之後：跟明文一樣算被拒
        assertEquals(PublishError.REJECTED, c(SSLException("x").causedBy(EOFException()), RtmpStage.PUBLISH))
    }

    @Test
    fun `conscrypt ssl exceptions without cause are classified by message`() {
        val messages = listOf(
            "SSL handshake aborted: ssl=0x7b2c: I/O error during system call, Connection reset by peer",
            "Read error: ssl=0x7b2c: I/O error during system call, Connection reset by peer",
            "Write error: ssl=0x7b2c: I/O error during system call, Broken pipe",
            "Connection closed by peer",
            "Software caused connection abort",
        )
        for (m in messages) {
            assertEquals(PublishError.NETWORK_LOST, c(SSLHandshakeException(m), RtmpStage.TCP), m)
            assertEquals(PublishError.NETWORK_LOST, c(SSLException(m), RtmpStage.STREAMING), m)
        }
        // 握手之後的不明 TLS 錯：當斷線讓引擎重連
        assertEquals(PublishError.NETWORK_LOST, c(SSLException("Failure in SSL library"), RtmpStage.STREAMING))
        assertEquals(PublishError.NETWORK_LOST, c(SSLException("Failure in SSL library"), RtmpStage.SETUP))
    }

    @Test
    fun `non io throwables are unknown and cyclic causes do not hang`() {
        assertEquals(PublishError.UNKNOWN, c(IllegalStateException("x"), RtmpStage.STREAMING))
        val a = SSLException("a")
        val b = SSLException("b", a)
        a.initCause(b)
        assertEquals(PublishError.TLS, c(a, RtmpStage.TCP))
    }
}

class RtmpTransportLogicTest {

    private fun ip(s: String): InetAddress = InetAddress.getByName(s)

    @Test
    fun `address families are interleaved starting with the resolver's first`() {
        val list = listOf(ip("2001:db8::1"), ip("2001:db8::2"), ip("192.0.2.1"), ip("192.0.2.2"), ip("192.0.2.3"))
        val out = RtmpSocketTransport.interleaveFamilies(list)
        assertEquals(listOf(ip("2001:db8::1"), ip("192.0.2.1"), ip("2001:db8::2"), ip("192.0.2.2"), ip("192.0.2.3")), out)
        assertEquals(listOf(ip("192.0.2.1")), RtmpSocketTransport.interleaveFamilies(listOf(ip("192.0.2.1"), ip("192.0.2.1"))))
    }

    @Test
    fun `attempt timeouts split the budget but never exceed it`() {
        assertEquals(10_000, RtmpSocketTransport.attemptTimeoutMs(10_000, 1))
        assertEquals(5_000, RtmpSocketTransport.attemptTimeoutMs(10_000, 2))
        assertEquals(RtmpSocketTransport.MIN_ATTEMPT_MS, RtmpSocketTransport.attemptTimeoutMs(10_000, 8))
        assertEquals(1_000, RtmpSocketTransport.attemptTimeoutMs(1_000, 3))
        // 全部加起來不超過總預算：每次都從剩下的時間裡分
        var remaining = 10_000
        var n = 6
        while (n > 0 && remaining > 0) {
            val t = RtmpSocketTransport.attemptTimeoutMs(remaining, n)
            assertTrue(t in 1..remaining)
            remaining -= t
            n--
        }
        assertTrue(remaining >= 0)
    }

    @Test
    fun `abort closes the underlying socket first`() {
        val order = ArrayList<String>()
        val raw = object : Socket() {
            override fun close() {
                order += "raw"
                super.close()
            }
        }
        val tls = object : Socket() {
            override fun close() {
                order += "tls"
                super.close()
            }
        }
        RtmpLink(tls, raw).abort()
        assertEquals(listOf("raw", "tls"), order)
        order.clear()
        RtmpLink(tls, raw).close()
        assertEquals(listOf("tls", "raw"), order)
    }
}
