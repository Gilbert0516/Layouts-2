package com.dylan.remotepad.core.live.chat.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import kotlin.coroutines.resume

/**
 * 聊天室用的 HTTP 與 WebSocket 小介面（docs/28 §15.2：OkHttp，不帶 Ktor）。
 *
 * 抽成介面是為了讓 Helix／YouTube 的呼叫與 EventSub 的狀態機能在 JVM 上測：測試換成假的實作，
 * 不用起伺服器。請求與回應裡有 token 與聊天內容，**整個物件都不可以進 log**（toString 已遮掉）。
 */
internal class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** JSON 本文；null 表示沒有本文。 */
    val body: String? = null,
) {
    override fun toString(): String = "HttpRequest($method ***)"
}

internal class HttpResponse(val code: Int, val body: String?) {
    val isSuccessful: Boolean get() = code in 200..299
    override fun toString(): String = "HttpResponse($code)"
}

internal fun interface ChatHttp {
    /** 網路錯誤（連不上、逾時、被取消以外的 IO 例外）回 null，不往外丟。 */
    suspend fun execute(request: HttpRequest): HttpResponse?
}

internal class OkHttpChatHttp(private val client: OkHttpClient) : ChatHttp {

    override suspend fun execute(request: HttpRequest): HttpResponse? = suspendCancellableCoroutine { cont ->
        val okRequest = try {
            buildRequest(request)
        } catch (_: IllegalArgumentException) {
            // 網址組壞了（不該發生）：當成網路錯誤，呼叫端會照重試規則走
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val call = client.newCall(okRequest)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use {
                        val text = try {
                            it.body?.string()
                        } catch (_: IOException) {
                            null
                        }
                        HttpResponse(it.code, text)
                    }
                    if (cont.isActive) cont.resume(result)
                }
            },
        )
    }

    private fun buildRequest(request: HttpRequest): Request {
        val builder = Request.Builder().url(request.url)
        for ((k, v) in request.headers) builder.header(k, v)
        val body: RequestBody? = request.body?.toRequestBody(JSON)
        // OkHttp 的 DELETE 可以沒有本文；POST 一定要有，沒給就送空 JSON
        val method = request.method.uppercase()
        val finalBody = when {
            body != null -> body
            method == "POST" || method == "PUT" || method == "PATCH" -> "{}".toRequestBody(JSON)
            else -> null
        }
        builder.method(method, finalBody)
        return builder.build()
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/** 一條 WebSocket 連線。只收不送（EventSub 不允許客戶端送訊息，送了會被 4001 關掉）。 */
internal interface ChatSocket {
    fun close()
}

internal interface ChatSocketFactory {

    /** 回呼可能在任何執行緒上；收的人自己切回自己的執行緒。 */
    interface Listener {
        fun onOpen() {}
        fun onText(text: String)
        fun onClosed(code: Int)
        fun onFailure()
    }

    fun open(url: String, listener: Listener): ChatSocket
}

internal class OkHttpChatSocketFactory(private val client: OkHttpClient) : ChatSocketFactory {

    override fun open(url: String, listener: ChatSocketFactory.Listener): ChatSocket {
        val request = try {
            Request.Builder().url(url).build()
        } catch (_: IllegalArgumentException) {
            listener.onFailure()
            return object : ChatSocket {
                override fun close() = Unit
            }
        }
        // ping／pong 由 OkHttp 自動回；升級成 WebSocket 後 OkHttp 會把讀取逾時關掉，斷線偵測靠 keepalive
        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()

                override fun onMessage(webSocket: WebSocket, text: String) = listener.onText(text)

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    // 對方要關：照協定回一個 close，之後 onClosed 會再來一次
                    webSocket.close(NORMAL_CLOSURE, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = listener.onClosed(code)

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = listener.onFailure()
            },
        )
        return object : ChatSocket {
            override fun close() {
                // cancel 而不是 close：close 要等對方回 close frame，舊連線我們已經不要了
                ws.cancel()
            }
        }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
