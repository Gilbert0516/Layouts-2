package com.dylan.remotepad.core.live.platform.auth

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** 一次 HTTP 回應：狀態碼與整段 body（平台 API 的回應都是幾 KB 的 JSON）。 */
internal class HttpReply(val code: Int, val body: String) {
    val ok: Boolean get() = code in 200..299

    // body 可能帶 token（token 端點的回應），不能被誰順手印出來
    override fun toString(): String = "HttpReply(code=$code, body=${body.length}B)"
}

/**
 * 一鍵平台共用的 HTTP 出口（docs/28 §6.2）。
 *
 * - 自己一個 OkHttpClient，逾時寫死得比較短：登入與開播前的呼叫都在使用者面前，卡 30 秒不如早點失敗。
 * - 網路錯誤、讀 body 失敗一律回 null，不往外丟（`PlatformConnector` 的約定）。
 * - 協程取消時順手 cancel 底下的 Call，使用者關掉登入頁時輪詢不會在背景多跑一輪。
 * - 測試換成假的 [Call.Factory]，不用真的開 socket。
 */
@Singleton
class AuthHttp internal constructor(private val calls: Call.Factory) {

    @Inject
    constructor() : this(defaultClient())

    internal suspend fun send(request: Request): HttpReply? = suspendCancellableCoroutine { cont ->
        val call = try {
            calls.newCall(request)
        } catch (_: Exception) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use { HttpReply(it.code, it.body?.string().orEmpty()) }
                } catch (_: Exception) {
                    null
                }
                if (cont.isActive) cont.resume(reply)
            }
        })
    }

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            // token 端點的 302 都是錯誤頁，跟過去只會拿到 HTML
            .followRedirects(false)
            .build()
    }
}

internal object AuthJson {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    fun parseObject(body: String): JsonObject? = try {
        json.parseToJsonElement(body) as? JsonObject
    } catch (_: Exception) {
        null
    }

    fun body(obj: JsonObject): RequestBody = obj.toString().toRequestBody(JSON_TYPE)

    fun form(vararg pairs: Pair<String, String>): FormBody = FormBody.Builder().apply {
        // FormBody 自己做 URL 編碼；Twitch 文件特別提醒 refresh token 要編碼，不然會回 Invalid refresh token
        pairs.forEach { (k, v) -> add(k, v) }
    }.build()
}

// ---- JsonObject 小工具：平台回應欄位多、版本變動快，只挑要的欄位，型別不對就當沒有 ----

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

internal fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

internal fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.let { p ->
    p.intOrNull ?: p.contentOrNull?.toIntOrNull()
}

internal fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.let { p ->
    p.longOrNull ?: p.contentOrNull?.toLongOrNull()
}

internal fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

internal fun JsonArray.objects(): List<JsonObject> = mapNotNull { it as? JsonObject }

/** 陣列裡的字串；也接受一整條以空白分隔的字串（Twitch 的 scope 欄位兩種都出現過）。 */
internal fun JsonElement?.stringList(): List<String> = when (this) {
    is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    is JsonPrimitive -> contentOrNull?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
    else -> emptyList()
}
