package com.dylan.remotepad.core.live.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * 解析平台 JSON 的小工具。用 kotlinx.serialization 的樹狀 API 而不是 org.json：
 * 後者在 JVM 單元測試裡是 android.jar 的空殼，測不了。
 *
 * 平台回來的格式隨時可能多欄位、少欄位或型別變了，這裡一律寬鬆讀，讀不到就是 null。
 */
internal object ChatJson {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseObject(text: String?): JsonObject? {
        if (text.isNullOrBlank()) return null
        return try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    /**
     * RFC3339 轉 epoch 毫秒。Twitch 給到奈秒、結尾是 `Z`；YouTube 給到微秒、結尾常是 `+00:00`。
     * `Instant.parse` 在較舊的 java.time（Android 26 那一版）只收 `Z`，所以用 OffsetDateTime，兩種都吃。
     */
    fun parseInstantMs(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

internal fun JsonObject.long(key: String): Long? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    // YouTube 的 uint64 欄位（amountMicros、banDurationSeconds）是字串
    return p.longOrNull ?: p.contentOrNull?.toLongOrNull()
}

internal fun JsonObject.int(key: String): Int? = long(key)?.let { it.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() }

internal fun JsonObject.bool(key: String): Boolean? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.booleanOrNull ?: p.contentOrNull?.toBooleanStrictOrNull()
}

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
