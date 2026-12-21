package com.dylan.remotepad.core.live.platform.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.dylan.remotepad.core.data.secure.SecretKeyProvider
import com.dylan.remotepad.core.data.secure.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Timeout
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStoreException
import java.util.Collections
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** 假伺服器的一筆回應；[code] 為 null 表示網路錯誤（onFailure）。 */
internal class FakeReply(val code: Int?, val body: String = "")

/** 記下來的一個請求（body 已讀成字串）。 */
internal class SeenRequest(val method: String, val url: okhttp3.HttpUrl, val headers: okhttp3.Headers, val body: String) {
    val path: String get() = url.encodedPath
    fun form(): Map<String, String> = body.split('&').filter { it.contains('=') }.associate {
        val (k, v) = it.split('=', limit = 2)
        java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
    }
}

/**
 * 不開 socket 的假 HTTP：[handler] 依請求決定回應。專案沒有 MockWebServer 依賴（brief 規定不加），
 * 換掉 [Call.Factory] 就能把 OAuth 與 API 的整條流程跑起來。
 */
internal class FakeHttp(private val handler: (SeenRequest) -> FakeReply) : Call.Factory {

    val requests: MutableList<SeenRequest> = Collections.synchronizedList(mutableListOf())

    fun count(method: String, pathSuffix: String): Int =
        synchronized(requests) { requests.count { it.method == method && it.path.endsWith(pathSuffix) } }

    fun last(method: String, pathSuffix: String): SeenRequest? =
        synchronized(requests) { requests.lastOrNull { it.method == method && it.path.endsWith(pathSuffix) } }

    override fun newCall(request: Request): Call = FakeCall(request)

    private inner class FakeCall(private val req: Request) : Call {
        override fun request(): Request = req

        override fun execute(): Response = respond()

        override fun enqueue(responseCallback: Callback) {
            val response = try {
                respond()
            } catch (e: IOException) {
                responseCallback.onFailure(this, e)
                return
            }
            responseCallback.onResponse(this, response)
        }

        private fun respond(): Response {
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val seen = SeenRequest(req.method, req.url, req.headers, body)
            requests += seen
            val reply = handler(seen)
            val code = reply.code ?: throw IOException("fake network down")
            return Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("fake")
                .body(reply.body.toResponseBody("application/json".toMediaType()))
                .build()
        }

        override fun cancel() = Unit
        override fun isExecuted(): Boolean = false
        override fun isCanceled(): Boolean = false
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = FakeCall(req)
    }
}

/** 記憶體裡的金鑰，可以換掉（模擬還原備份後 Keystore 重新產生）或抽掉。 */
internal class SwappableKeyProvider : SecretKeyProvider {
    var key: SecretKey = newKey()
    var available = true
    override fun key(): SecretKey = if (available) key else throw KeyStoreException("gone")

    companion object {
        fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(SecretStore.KEY_SIZE_BITS) }.generateKey()
    }
}

/** 一個測試用的帳號保管庫：真的 DataStore（暫存目錄）＋真的 AES-GCM。 */
internal class StoreFixture {
    val dir: File = Files.createTempDirectory("live-auth").toFile()
    val keys = SwappableKeyProvider()
    private val scopes = mutableListOf<CoroutineScope>()

    fun newScope(): CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }

    val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = newScope(),
        produceFile = { File(dir, "live_accounts.preferences_pb") },
    )

    val store = AuthAccountStore(dataStore, SecretStore(keys), newScope(), Dispatchers.IO)

    fun rawFileText(): String = File(dir, "live_accounts.preferences_pb").takeIf { it.exists() }?.readBytes()?.decodeToString().orEmpty()

    fun close() {
        scopes.forEach { it.cancel() }
        dir.deleteRecursively()
    }
}

/** 可以手動推進的時鐘；[sleep] 直接把時間往前撥，測試不用真的等。 */
internal class TestClock(var now: Long = 1_000_000L) {
    val sleeps: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val clock: () -> Long = { now }
    val sleep: suspend (Long) -> Unit = { ms ->
        sleeps += ms
        now += ms
    }
}
