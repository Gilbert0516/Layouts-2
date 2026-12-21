package com.dylan.remotepad.core.net.stun

import java.security.SecureRandom

/**
 * RFC 5389 的最小實作：只做 Binding Request 與解 XOR-MAPPED-ADDRESS（07 §6.1）。
 *
 * 為什麼自己寫而不用 chiaki-ng 的 STUN：那組函式在 `lib/src/remote/stun.h`，是內部 header、
 * 多半是 `static`，唯一 export 的 `stun_port_allocation_test` 還得先有 holepunch session
 * 才拿得到結果。**連線醫生是免費功能，不該依賴 PSN 登入**，所以在 Kotlin 這一側獨立一份。
 *
 * 這一整支是純函式，可以在 JVM 單測直接餵位元組；真的碰網路的只有 [StunSocket]。
 */
object StunProtocol {

    /** 20 byte 標頭：type(2) + length(2) + magic cookie(4) + transaction id(12)。 */
    const val HEADER_SIZE: Int = 20
    const val TRANSACTION_ID_SIZE: Int = 12

    const val TYPE_BINDING_REQUEST: Int = 0x0001
    const val TYPE_BINDING_RESPONSE: Int = 0x0101

    /** 固定的 magic cookie；XOR 運算與標頭驗證都用它。 */
    const val MAGIC_COOKIE: Int = 0x2112A442

    const val ATTR_MAPPED_ADDRESS: Int = 0x0001
    const val ATTR_XOR_MAPPED_ADDRESS: Int = 0x0020

    const val FAMILY_IPV4: Int = 0x01
    const val FAMILY_IPV6: Int = 0x02

    private const val PORT_OFFSET_IN_ATTRIBUTE = 2
    private const val ADDRESS_OFFSET_IN_ATTRIBUTE = 4

    private val random = SecureRandom()

    /** 96 bit 的 transaction id。 */
    fun newTransactionId(): ByteArray = ByteArray(TRANSACTION_ID_SIZE).also { random.nextBytes(it) }

    /**
     * 組一個沒有 attribute 的 Binding Request。
     *
     * 標頭的 length 是「標頭之後的位元組數」，這裡是 0（RFC 5389 §6）。
     */
    fun bindingRequest(transactionId: ByteArray): ByteArray {
        require(transactionId.size == TRANSACTION_ID_SIZE) {
            "transaction id 必須是 $TRANSACTION_ID_SIZE bytes，收到 ${transactionId.size}"
        }
        val out = ByteArray(HEADER_SIZE)
        putShort(out, 0, TYPE_BINDING_REQUEST)
        putShort(out, 2, 0)
        putInt(out, 4, MAGIC_COOKIE)
        transactionId.copyInto(out, 8)
        return out
    }

    /**
     * 解一個 Binding Response；不是 binding response、cookie 不對或長度不足都回 null。
     *
     * 回傳的 [StunResponse.mapped] 可能為 null——伺服器回了成功回應但沒有位址屬性時，
     * 那是「這個網路看不到自己」的訊號，比整包解不開更有意義，所以不當成失敗。
     */
    fun parse(data: ByteArray): StunResponse? {
        if (data.size < HEADER_SIZE) return null
        val type = getShort(data, 0)
        if (type != TYPE_BINDING_RESPONSE) return null
        if (getInt(data, 4) != MAGIC_COOKIE) return null

        val transactionId = data.copyOfRange(8, HEADER_SIZE)
        val bodyLength = getShort(data, 2)
        val end = minOf(data.size, HEADER_SIZE + bodyLength)

        var mapped: StunMappedAddress? = null
        var offset = HEADER_SIZE
        while (offset + 4 <= end) {
            val attributeType = getShort(data, offset)
            val attributeLength = getShort(data, offset + 2)
            val valueStart = offset + 4
            if (valueStart + attributeLength > end) break

            val decoded = when (attributeType) {
                // XOR 版優先：RFC 5389 之後的伺服器幾乎都只回這一種
                ATTR_XOR_MAPPED_ADDRESS -> decodeAddress(data, valueStart, attributeLength, xor = true)
                ATTR_MAPPED_ADDRESS -> decodeAddress(data, valueStart, attributeLength, xor = false)
                else -> null
            }
            if (decoded != null && (mapped == null || attributeType == ATTR_XOR_MAPPED_ADDRESS)) {
                mapped = decoded
            }

            // attribute 以 4 bytes 對齊，補齊位元組不計入 length
            offset = valueStart + attributeLength
            offset += (4 - (attributeLength % 4)) % 4
        }

        return StunResponse(transactionId = transactionId, mapped = mapped)
    }

    /**
     * 解 MAPPED-ADDRESS / XOR-MAPPED-ADDRESS 的值段。
     *
     * XOR 版的埠與位址都跟 magic cookie（埠只取高 16 bit）做 XOR；IPv6 還要再接上
     * transaction id，但我們的目標網路是 IPv4-only（07 §3.7），IPv6 只做辨識、不做 XOR 還原。
     */
    private fun decodeAddress(
        data: ByteArray,
        start: Int,
        length: Int,
        xor: Boolean,
    ): StunMappedAddress? {
        if (length < ADDRESS_OFFSET_IN_ATTRIBUTE) return null
        val family = data[start + 1].toInt() and 0xFF
        val rawPort = getShort(data, start + PORT_OFFSET_IN_ATTRIBUTE)
        val port = if (xor) rawPort xor (MAGIC_COOKIE ushr 16) else rawPort

        return when (family) {
            FAMILY_IPV4 -> {
                if (length < 8) return null
                val addressStart = start + ADDRESS_OFFSET_IN_ATTRIBUTE
                val octets = IntArray(4) { index ->
                    val raw = data[addressStart + index].toInt() and 0xFF
                    val mask = if (xor) (MAGIC_COOKIE ushr (24 - index * 8)) and 0xFF else 0
                    raw xor mask
                }
                StunMappedAddress(
                    host = octets.joinToString("."),
                    port = port,
                    family = FAMILY_IPV4,
                )
            }

            FAMILY_IPV6 -> {
                // IPv6 的位址段不做 XOR 還原：我們只用它判斷「這個網路有沒有 IPv4」，
                // 而 07 §3.7 已經把 IPv6 打洞列為不做
                StunMappedAddress(host = "", port = port, family = FAMILY_IPV6)
            }

            else -> null
        }
    }

    private fun getShort(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun getInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    private fun putShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 1] = (value and 0xFF).toByte()
    }

    private fun putInt(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 24) and 0xFF).toByte()
        data[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        data[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 3] = (value and 0xFF).toByte()
    }
}

/** 解析後的 Binding Response。 */
data class StunResponse(
    val transactionId: ByteArray,
    /** 伺服器看到的我們的位址；null 代表回應裡沒有位址屬性。 */
    val mapped: StunMappedAddress?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StunResponse) return false
        return transactionId.contentEquals(other.transactionId) && mapped == other.mapped
    }

    override fun hashCode(): Int = 31 * transactionId.contentHashCode() + (mapped?.hashCode() ?: 0)
}

/** 伺服器回報的外部位址。[family] 為 [StunProtocol.FAMILY_IPV4] 或 FAMILY_IPV6。 */
data class StunMappedAddress(
    val host: String,
    val port: Int,
    val family: Int,
)
