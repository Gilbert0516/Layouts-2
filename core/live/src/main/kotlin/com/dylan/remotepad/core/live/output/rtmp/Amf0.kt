package com.dylan.remotepad.core.live.output.rtmp

import java.io.ByteArrayOutputStream

/**
 * AMF0 編解碼（RTMP 的 command 與 data 訊息用）。
 *
 * 只做推流用得到的範圍，值對應成 Kotlin 型別：
 * number ↔ [Double]（寫入時任何 [Number] 都轉 double）、boolean ↔ [Boolean]、string／long string ↔ [String]、
 * object ↔ `Map<String, Any?>`、ECMA array ↔ [EcmaArray]（讀回來也是 [EcmaArray]）、strict array ↔ [List]、
 * null ↔ `null`、undefined ↔ [Undefined]。
 *
 * 讀取端要能跳過伺服器送來的任何 AMF0 型別（typed object、date、xml），否則一個沒見過的欄位就讓整條
 * 連線判成協定錯誤。reference（0x07）在推流的回應裡沒看過，讀成 null。
 */
object Amf0 {
    const val NUMBER = 0x00
    const val BOOLEAN = 0x01
    const val STRING = 0x02
    const val OBJECT = 0x03
    const val NULL = 0x05
    const val UNDEFINED = 0x06
    const val REFERENCE = 0x07
    const val ECMA_ARRAY = 0x08
    const val OBJECT_END = 0x09
    const val STRICT_ARRAY = 0x0A
    const val DATE = 0x0B
    const val LONG_STRING = 0x0C
    const val UNSUPPORTED = 0x0D
    const val XML_DOCUMENT = 0x0F
    const val TYPED_OBJECT = 0x10
    const val AVMPLUS = 0x11

    /** ECMA array（`onMetaData` 用這個，不是 object）。 */
    class EcmaArray(val entries: Map<String, Any?>) {
        override fun equals(other: Any?): Boolean = other is EcmaArray && entries == other.entries
        override fun hashCode(): Int = entries.hashCode()
        override fun toString(): String = "EcmaArray($entries)"
    }

    object Undefined {
        override fun toString(): String = "undefined"
    }

    fun encode(vararg values: Any?): ByteArray {
        val out = ByteArrayOutputStream(128)
        for (v in values) writeValue(out, v)
        return out.toByteArray()
    }

    fun decodeAll(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<Any?> {
        val reader = Reader(bytes, offset, offset + length)
        val result = ArrayList<Any?>()
        while (reader.hasMore()) result.add(reader.readValue())
        return result
    }

    fun writeValue(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> out.write(NULL)
            Undefined -> out.write(UNDEFINED)
            is Boolean -> {
                out.write(BOOLEAN)
                out.write(if (value) 1 else 0)
            }
            is Number -> {
                out.write(NUMBER)
                writeLong(out, java.lang.Double.doubleToLongBits(value.toDouble()))
            }
            is String -> {
                val utf8 = value.toByteArray(Charsets.UTF_8)
                if (utf8.size <= 0xFFFF) {
                    out.write(STRING)
                    writeU16(out, utf8.size)
                } else {
                    out.write(LONG_STRING)
                    writeU32(out, utf8.size.toLong())
                }
                out.write(utf8)
            }
            is EcmaArray -> {
                out.write(ECMA_ARRAY)
                writeU32(out, value.entries.size.toLong())
                writeProperties(out, value.entries)
            }
            is Map<*, *> -> {
                out.write(OBJECT)
                writeProperties(out, value)
            }
            is List<*> -> {
                out.write(STRICT_ARRAY)
                writeU32(out, value.size.toLong())
                for (item in value) writeValue(out, item)
            }
            else -> throw IllegalArgumentException("AMF0 不支援 ${value::class.java.simpleName}")
        }
    }

    private fun writeProperties(out: ByteArrayOutputStream, map: Map<*, *>) {
        for ((k, v) in map) {
            val key = (k as? String ?: throw IllegalArgumentException("AMF0 物件的 key 要是字串"))
                .toByteArray(Charsets.UTF_8)
            require(key.isNotEmpty() && key.size <= 0xFFFF) { "AMF0 物件的 key 長度不對" }
            writeU16(out, key.size)
            out.write(key)
            writeValue(out, v)
        }
        // 空 key 加 object-end 標記
        writeU16(out, 0)
        out.write(OBJECT_END)
    }

    private fun writeU16(out: ByteArrayOutputStream, v: Int) {
        out.write(v ushr 8 and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Long) {
        out.write((v ushr 24 and 0xFF).toInt())
        out.write((v ushr 16 and 0xFF).toInt())
        out.write((v ushr 8 and 0xFF).toInt())
        out.write((v and 0xFF).toInt())
    }

    private fun writeLong(out: ByteArrayOutputStream, v: Long) {
        for (shift in 56 downTo 0 step 8) out.write((v ushr shift and 0xFF).toInt())
    }

    /** 從一段位元組裡依序讀值。格式錯丟 [RtmpProtocolException]。 */
    class Reader(private val buf: ByteArray, private var pos: Int, private val end: Int) {

        fun hasMore(): Boolean = pos < end

        fun readValue(): Any? {
            return when (val marker = u8()) {
                NUMBER -> java.lang.Double.longBitsToDouble(i64())
                BOOLEAN -> u8() != 0
                STRING -> utf8(u16())
                OBJECT -> readProperties()
                NULL, UNSUPPORTED -> null
                UNDEFINED -> Undefined
                REFERENCE -> {
                    u16()
                    null
                }
                ECMA_ARRAY -> {
                    // count 只是提示，有的伺服器填 0，實際以 object-end 為準
                    u32()
                    EcmaArray(readProperties())
                }
                STRICT_ARRAY -> {
                    val n = u32()
                    if (n > (end - pos)) throw RtmpProtocolException("AMF0 strict array 長度不合理")
                    List(n.toInt()) { readValue() }
                }
                DATE -> {
                    val ms = java.lang.Double.longBitsToDouble(i64())
                    u16() // 時區，規格要求填 0
                    ms
                }
                LONG_STRING, XML_DOCUMENT -> {
                    val n = u32()
                    if (n > Int.MAX_VALUE) throw RtmpProtocolException("AMF0 字串太長")
                    utf8(n.toInt())
                }
                TYPED_OBJECT -> {
                    utf8(u16()) // class name，用不到
                    readProperties()
                }
                AVMPLUS -> throw RtmpProtocolException("不支援 AMF3 的值")
                else -> throw RtmpProtocolException("未知的 AMF0 型別 0x${marker.toString(16)}")
            }
        }

        private fun readProperties(): LinkedHashMap<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            while (true) {
                val keyLen = u16()
                if (keyLen == 0) {
                    // 正常是緊接 0x09；少數實作直接結束，容忍
                    if (pos < end && buf[pos].toInt() and 0xFF == OBJECT_END) pos++
                    return map
                }
                val key = utf8(keyLen)
                map[key] = readValue()
            }
        }

        private fun need(n: Int) {
            if (n < 0 || pos + n > end) throw RtmpProtocolException("AMF0 資料被截斷")
        }

        private fun u8(): Int {
            need(1)
            return buf[pos++].toInt() and 0xFF
        }

        private fun u16(): Int {
            need(2)
            val v = (buf[pos].toInt() and 0xFF shl 8) or (buf[pos + 1].toInt() and 0xFF)
            pos += 2
            return v
        }

        private fun u32(): Long {
            need(4)
            var v = 0L
            repeat(4) { v = (v shl 8) or (buf[pos++].toLong() and 0xFF) }
            return v
        }

        private fun i64(): Long {
            need(8)
            var v = 0L
            repeat(8) { v = (v shl 8) or (buf[pos++].toLong() and 0xFF) }
            return v
        }

        private fun utf8(n: Int): String {
            need(n)
            val s = String(buf, pos, n, Charsets.UTF_8)
            pos += n
            return s
        }
    }
}
