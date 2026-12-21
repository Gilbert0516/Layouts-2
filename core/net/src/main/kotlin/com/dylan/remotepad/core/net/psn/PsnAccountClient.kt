package com.dylan.remotepad.core.net.psn

import com.dylan.remotepad.core.net.route.RemoteRouteResolver
import com.dylan.remotepad.core.net.route.toJavaProxy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * PSN 帳號用戶端（02 §3.6）：授權碼換 token、由 token 取 Account ID、Online ID 公開查詢。
 * 只用平台內建的 HttpURLConnection，不引入 HTTP 函式庫。
 *
 * 每個請求都照 [RemoteRouteResolver.currentSignalProxy] 決定走不走代理：大陸使用者直連 PSN
 * 常常連不上或極慢，token 刷新失敗的話遠端連線連打洞都走不到。沒有代理時行為與以前完全相同。
 */
@Singleton
class PsnAccountClient @Inject constructor(
    private val routes: RemoteRouteResolver,
) {

    private val io: CoroutineDispatcher = Dispatchers.IO

    /** 路徑 A／B 的第二步：`code` → access token。 */
    suspend fun exchangeCode(code: String): PsnTokens = withContext(io) {
        val body = "grant_type=authorization_code&code=${URLEncoder.encode(code, "UTF-8")}" +
            "&redirect_uri=${PsnConstants.REDIRECT_URL}&"
        val json = try {
            request(
                url = PsnConstants.TOKEN_URL,
                method = "POST",
                basicAuth = true,
                body = body,
            )
        } catch (e: PsnException) {
            // 授權碼是一次性且短效的，過期或重複使用時 PSN 回 400。
            // 分出這一種失敗，UI 才能叫使用者重開登入頁，而不是顯示「服務沒有正常回應」
            // 再把他彈回三選一（實機回饋 二-4）。
            if (e.kind == PsnException.Kind.HTTP && e.status == HTTP_BAD_REQUEST) {
                throw PsnException(
                    PsnException.Kind.EXPIRED,
                    e.message ?: "authorization code rejected",
                    e,
                    status = e.status,
                )
            }
            throw e
        }
        json.toTokens()
    }

    /**
     * 用 refresh token 換一組新的 token（07 §3.4）。
     *
     * PSN 的 access token 只有約一小時，而遠端連線是「出門才用」的功能，使用者下次用到它時
     * token 幾乎一定過期，所以呼叫端要在打洞之前無條件刷新一次，不要等 401。
     *
     * 兩件事不能省：**完整的四項 scope**（漏帶會換到權限不足的 token，症狀是後面的
     * session manager 呼叫被拒），以及 `redirect_uri`。對照 chiaki-ng 的
     * `scripts/holepunch/refresh-go/psn-refresh.go`。
     *
     * refresh token 本身也會過期（數十天量級）；PSN 以 HTTP 400 回應，呼叫端要退回「重新登入」。
     */
    suspend fun refreshToken(refreshToken: String): PsnTokens = withContext(io) {
        val body = "grant_type=refresh_token" +
            "&refresh_token=${URLEncoder.encode(refreshToken, "UTF-8")}" +
            "&scope=${URLEncoder.encode(PsnConstants.SCOPE, "UTF-8")}" +
            "&redirect_uri=${PsnConstants.REDIRECT_URL}&"
        val json = request(
            url = PsnConstants.TOKEN_URL,
            method = "POST",
            basicAuth = true,
            body = body,
        )
        json.toTokens()
    }

    /**
     * token 端點的回應 → [PsnTokens]。
     *
     * 刷新時 PSN 不一定回新的 refresh token，這種情況要沿用舊的，不能把已存的那個蓋成 null。
     */
    private fun JSONObject.toTokens(): PsnTokens {
        val access = optString("access_token").takeIf { it.isNotBlank() }
            ?: throw PsnException(PsnException.Kind.PARSE, "access_token missing")
        val expiresIn = optLong("expires_in", -1L)
        return PsnTokens(
            accessToken = access,
            refreshToken = optString("refresh_token").takeIf { it.isNotBlank() },
            expiresAtMillis = if (expiresIn > 0) System.currentTimeMillis() + expiresIn * 1000 else null,
        )
    }

    /** 路徑 A／B 的第三步：token → `user_id`（→ Account ID）。 */
    suspend fun fetchAccount(accessToken: String): PsnAccountInfo = withContext(io) {
        val json = request(
            url = PsnConstants.TOKEN_URL + "/" + URLEncoder.encode(accessToken, "UTF-8"),
            method = "GET",
            basicAuth = true,
        )
        val userId = json.optString("user_id").toLongOrNull()
            ?: throw PsnException(PsnException.Kind.PARSE, "user_id missing")
        PsnAccountInfo(userId = userId, onlineId = json.optString("online_id").takeIf { it.isNotBlank() })
    }

    /**
     * 路徑 C：Online ID → Account ID（Base64）。找不到帳號時 kind 為 NOT_FOUND。
     *
     * 只有 4xx 讀內容（服務用它回「查無此人」）；5xx 直接是 HTTP（27 A2）。2026-11 這個第三方
     * 服務對任何 ID 都回 500 加空內容，以前空字串拿去解析，報成 PARSE，埋點看不出是服務掛了。
     */
    suspend fun lookupOnlineId(onlineId: String): String = withContext(io) {
        val json = request(
            url = PsnConstants.ONLINE_ID_LOOKUP_URL + URLEncoder.encode(onlineId.trim(), "UTF-8"),
            method = "GET",
            basicAuth = false,
            allowErrorBody = true,
        )
        val encoded = json.optString("encoded_id").takeIf { it.isNotBlank() }
        if (encoded == null) {
            val error = json.optString("error").ifBlank { "account not found" }
            throw PsnException(PsnException.Kind.NOT_FOUND, error)
        }
        encoded
    }

    /**
     * @param allowErrorBody 4xx 也照樣讀內容交給呼叫端判讀；5xx 不受影響，一律是 HTTP（見 [PsnResponses]）。
     */
    private suspend fun request(
        url: String,
        method: String,
        basicAuth: Boolean,
        body: String? = null,
        allowErrorBody: Boolean = false,
    ): JSONObject {
        // 讀不到路由就照舊直連：代理是加分項，不能變成登入的新失敗點。
        // 但取消要往外丟：吞掉的話協程已經取消了，下面還會照做一次最長 TIMEOUT_MS 的阻塞 IO
        val proxy = try {
            routes.currentSignalProxy()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }?.toJavaProxy()
        val connection = try {
            val target = URL(url)
            (if (proxy != null) target.openConnection(proxy) else target.openConnection()) as HttpURLConnection
        } catch (e: IOException) {
            throw PsnException(PsnException.Kind.NETWORK, e.message ?: "connection failed", e)
        }
        try {
            connection.apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                if (basicAuth) {
                    val credentials = "${PsnConstants.CLIENT_ID}:${PsnConstants.CLIENT_SECRET}"
                    setRequestProperty(
                        "Authorization",
                        "Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray()),
                    )
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                }
            }
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.US_ASCII)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = PsnResponses.bodyOrThrow(
                status = status,
                text = stream?.bufferedReader()?.use { it.readText() }.orEmpty(),
                allowErrorBody = allowErrorBody,
            )
            return try {
                JSONObject(text)
            } catch (e: Exception) {
                throw PsnException(PsnException.Kind.PARSE, "invalid response", e)
            }
        } catch (e: IOException) {
            throw PsnException(PsnException.Kind.NETWORK, e.message ?: "request failed", e)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
        const val USER_AGENT = "remoteplay Windows"
        const val HTTP_BAD_REQUEST = 400
    }
}

/**
 * 回應的狀態碼與內容 → 可以拿去解析的字串，或對應的 [PsnException]（27 A2）。
 *
 * 從 [PsnAccountClient] 拆出來是為了 JVM 單測：HttpURLConnection 測不了，`org.json` 在單測裡
 * 又只是 android.jar 的空殼，所以「該不該解析」的判斷放在這裡，不碰 JSON。
 */
internal object PsnResponses {

    /**
     * 規則三條：
     * 1. 非 2xx 一律是 HTTP，只有 [allowErrorBody] 而且是 4xx 時例外，內容照樣交給呼叫端判讀；
     * 2. 5xx 不論 [allowErrorBody] 都是 HTTP：服務端自己出錯，內容不會是能用的回應；
     * 3. 內容是空的就是 PARSE，不必等 JSON 解析器丟例外才知道。
     */
    fun bodyOrThrow(status: Int, text: String, allowErrorBody: Boolean): String {
        val ok = status in HTTP_OK_RANGE
        val readable = ok || (allowErrorBody && status in HTTP_CLIENT_ERROR_RANGE)
        if (!readable) {
            throw PsnException(
                PsnException.Kind.HTTP,
                "HTTP $status: ${text.take(ERROR_TEXT_LIMIT)}",
                status = status,
            )
        }
        if (text.isBlank()) {
            throw PsnException(PsnException.Kind.PARSE, "empty response (HTTP $status)")
        }
        return text
    }

    private val HTTP_OK_RANGE = 200..299
    private val HTTP_CLIENT_ERROR_RANGE = 400..499
    private const val ERROR_TEXT_LIMIT = 200
}
