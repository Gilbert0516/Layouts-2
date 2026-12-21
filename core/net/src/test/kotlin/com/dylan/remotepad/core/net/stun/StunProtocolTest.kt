package com.dylan.remotepad.core.net.stun

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * STUN 封包的組與解。
 *
 * 這條測試是整個打洞路徑裡唯一能離線驗證的部分，也是錯得最安靜的部分：cookie 或 XOR 遮罩
 * 寫錯不會有任何例外，只會在真機上表現成「連線醫生說沒有公網 IPv4」，然後使用者被建議
 * 去換網路。
 */
class StunProtocolTest {

    private val transactionId = ByteArray(12) { (it + 1).toByte() }

    @Test
    fun `binding request has the rfc 5389 header`() {
        val request = StunProtocol.bindingRequest(transactionId)
        assertEquals(20, request.size)
        // type = 0x0001
        assertEquals(0x00, request[0].toInt() and 0xFF)
        assertEquals(0x01, request[1].toInt() and 0xFF)
        // length = 0（沒有 attribute）
        assertEquals(0, request[2].toInt() and 0xFF)
        assertEquals(0, request[3].toInt() and 0xFF)
        // magic cookie = 0x2112A442
        assertEquals(0x21, request[4].toInt() and 0xFF)
        assertEquals(0x12, request[5].toInt() and 0xFF)
        assertEquals(0xA4, request[6].toInt() and 0xFF)
        assertEquals(0x42, request[7].toInt() and 0xFF)
        assertTrue(transactionId.contentEquals(request.copyOfRange(8, 20)))
    }

    @Test
    fun `binding request rejects a wrong sized transaction id`() {
        val failure = runCatching { StunProtocol.bindingRequest(ByteArray(8)) }
        assertTrue(failure.isFailure)
    }

    @Test
    fun `transaction ids differ`() {
        assertTrue(!StunProtocol.newTransactionId().contentEquals(StunProtocol.newTransactionId()))
    }

    @Test
    fun `xor mapped address is decoded`() {
        val response = StunProtocol.parse(
            bindingResponse(transactionId, port = 51234, ipv4 = "203.0.113.7", xor = true),
        )
        assertNotNull(response)
        assertTrue(transactionId.contentEquals(response.transactionId))
        val mapped = assertNotNull(response.mapped)
        assertEquals("203.0.113.7", mapped.host)
        assertEquals(51234, mapped.port)
        assertEquals(StunProtocol.FAMILY_IPV4, mapped.family)
    }

    @Test
    fun `plain mapped address is decoded as a fallback`() {
        val response = StunProtocol.parse(
            bindingResponse(
                transactionId,
                port = 1234,
                ipv4 = "198.51.100.9",
                xor = false,
                attributeType = StunProtocol.ATTR_MAPPED_ADDRESS,
            ),
        )
        val mapped = assertNotNull(assertNotNull(response).mapped)
        assertEquals("198.51.100.9", mapped.host)
        assertEquals(1234, mapped.port)
    }

    @Test
    fun `xor attribute wins when both are present`() {
        val xorOnly = bindingResponse(transactionId, port = 5000, ipv4 = "203.0.113.7", xor = true)
        val plain = bindingResponse(
            ByteArray(12),
            port = 1,
            ipv4 = "10.0.0.1",
            xor = false,
            attributeType = StunProtocol.ATTR_MAPPED_ADDRESS,
        )
        // 兩段屬性串在同一個 body 裡
        val combined = splice(xorOnly, plain)
        val mapped = assertNotNull(assertNotNull(StunProtocol.parse(combined)).mapped)
        assertEquals("203.0.113.7", mapped.host)
        assertEquals(5000, mapped.port)
    }

    @Test
    fun `unknown attributes before the address are skipped`() {
        // SOFTWARE 的值是 3 bytes，屬性要補到 4 的倍數；解析器必須跳過補齊位元組
        val data = withLeadingAttribute(
            leading = attribute(0x8022, byteArrayOf(1, 2, 3)),
            port = 7777,
            ipv4 = "203.0.113.7",
        )
        val mapped = assertNotNull(assertNotNull(StunProtocol.parse(data)).mapped)
        assertEquals(7777, mapped.port)
    }

    @Test
    fun `success response without an address decodes with a null mapping`() {
        val response = StunProtocol.parse(header(StunProtocol.TYPE_BINDING_RESPONSE, transactionId, 0))
        assertNotNull(response)
        assertNull(response.mapped)
    }

    @Test
    fun `wrong magic cookie is rejected`() {
        val data = bindingResponse(transactionId, port = 1, ipv4 = "203.0.113.7", xor = true)
        data[4] = 0x00
        assertNull(StunProtocol.parse(data))
    }

    @Test
    fun `non binding response is rejected`() {
        val data = bindingResponse(transactionId, port = 1, ipv4 = "203.0.113.7", xor = true)
        data[0] = 0x01
        data[1] = 0x11 // 0x0111，不是 binding response
        assertNull(StunProtocol.parse(data))
    }

    @Test
    fun `truncated packets are rejected or degraded safely`() {
        assertNull(StunProtocol.parse(ByteArray(0)))
        assertNull(StunProtocol.parse(ByteArray(19)))
        // 標頭完整但 body 被切掉：不能丟例外，解不出位址就當沒解到
        val full = bindingResponse(transactionId, port = 1, ipv4 = "203.0.113.7", xor = true)
        val truncated = full.copyOf(full.size - 4)
        val parsed = StunProtocol.parse(truncated)
        assertTrue(parsed == null || parsed.mapped == null)
    }

    @Test
    fun `ipv6 answers are recognised but not decoded`() {
        val body = attribute(
            StunProtocol.ATTR_XOR_MAPPED_ADDRESS,
            byteArrayOf(0, StunProtocol.FAMILY_IPV6.toByte(), 0x30, 0x39) + ByteArray(16),
        )
        val data = header(StunProtocol.TYPE_BINDING_RESPONSE, transactionId, body.size) + body
        val mapped = assertNotNull(assertNotNull(StunProtocol.parse(data)).mapped)
        assertEquals(StunProtocol.FAMILY_IPV6, mapped.family)
    }

    // ---- 測試用的封包組裝 ------------------------------------------------

    private fun header(type: Int, transactionId: ByteArray, bodyLength: Int): ByteArray {
        val out = ByteArray(20)
        out[0] = ((type ushr 8) and 0xFF).toByte()
        out[1] = (type and 0xFF).toByte()
        out[2] = ((bodyLength ushr 8) and 0xFF).toByte()
        out[3] = (bodyLength and 0xFF).toByte()
        out[4] = 0x21
        out[5] = 0x12
        out[6] = 0xA4.toByte()
        out[7] = 0x42
        transactionId.copyInto(out, 8)
        return out
    }

    private fun attribute(type: Int, value: ByteArray): ByteArray {
        val padding = (4 - (value.size % 4)) % 4
        val out = ByteArray(4 + value.size + padding)
        out[0] = ((type ushr 8) and 0xFF).toByte()
        out[1] = (type and 0xFF).toByte()
        out[2] = ((value.size ushr 8) and 0xFF).toByte()
        out[3] = (value.size and 0xFF).toByte()
        value.copyInto(out, 4)
        return out
    }

    private fun bindingResponse(
        transactionId: ByteArray,
        port: Int,
        ipv4: String,
        xor: Boolean,
        attributeType: Int = StunProtocol.ATTR_XOR_MAPPED_ADDRESS,
    ): ByteArray {
        val attr = attribute(attributeType, addressValue(port, ipv4, xor))
        return header(StunProtocol.TYPE_BINDING_RESPONSE, transactionId, attr.size) + attr
    }

    /** 一個帶前導屬性的 binding response，用來驗證解析器會正確跳過不認得的屬性。 */
    private fun withLeadingAttribute(leading: ByteArray, port: Int, ipv4: String): ByteArray {
        val body = leading + attribute(
            StunProtocol.ATTR_XOR_MAPPED_ADDRESS,
            addressValue(port, ipv4, xor = true),
        )
        return header(StunProtocol.TYPE_BINDING_RESPONSE, transactionId, body.size) + body
    }

    /** XOR-MAPPED-ADDRESS 的值段：1 byte 保留 + 1 byte family + 2 bytes 埠 + 4 bytes 位址。 */
    private fun addressValue(port: Int, ipv4: String, xor: Boolean): ByteArray {
        val value = ByteArray(8)
        value[0] = 0
        value[1] = StunProtocol.FAMILY_IPV4.toByte()
        val encodedPort = if (xor) port xor (StunProtocol.MAGIC_COOKIE ushr 16) else port
        value[2] = ((encodedPort ushr 8) and 0xFF).toByte()
        value[3] = (encodedPort and 0xFF).toByte()
        val octets = ipv4.split('.').map { it.toInt() }
        for (index in 0..3) {
            val mask = if (xor) (StunProtocol.MAGIC_COOKIE ushr (24 - index * 8)) and 0xFF else 0
            value[4 + index] = (octets[index] xor mask).toByte()
        }
        return value
    }

    /** 把兩份「標頭 + 一個屬性」的封包接成一個 body 有兩段屬性的封包。 */
    private fun splice(first: ByteArray, second: ByteArray): ByteArray {
        val firstBody = first.copyOfRange(20, first.size)
        val secondBody = second.copyOfRange(20, second.size)
        val body = firstBody + secondBody
        return header(StunProtocol.TYPE_BINDING_RESPONSE, first.copyOfRange(8, 20), body.size) + body
    }
}
