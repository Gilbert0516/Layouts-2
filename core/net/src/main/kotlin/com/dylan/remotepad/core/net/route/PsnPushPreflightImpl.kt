package com.dylan.remotepad.core.net.route

import com.dylan.remotepad.core.session.PsnPushPreflight
import com.dylan.remotepad.core.session.PushPreflightResult
import com.dylan.remotepad.core.session.RemoteRoute
import java.io.IOException
import java.net.HttpURLConnection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * 打洞前先探一次 PSN 推播 WebSocket（契約與「為什麼要先探」見 [PsnPushPreflight]）。
 *
 * 走的是原生 chiaki-ng 會走的同一組端點、同一個 header（`holepunch.c` 的 `ws_fqdn_api_url`、
 * `make_oauth2_header` 的 `Authorization: Bearer %s`），也走同一條代理，
 * 這樣「這裡通」才代表「原生那邊也會通」：
 * 1. GET 位址查詢端點，拿 WebSocket 主機的 `fqdn`。這一步要**真的拿到回應**（要讀 body）；
 * 2. 對 `https://<fqdn>/` 做一次 HTTPS 連線，**TLS 握手完成就算通**（[httpsReach]），
 *    伺服器回什麼狀態碼、甚至在讀逾時內不回話都一樣算通。推播主機是給 WebSocket 升級用的，
 *    對一般 GET 不一定回應；以前要求「回了任何狀態碼」，讀逾時就被當成連不上，等於把所有人都
 *    判成 PSN_UNREACHABLE、根本不交給原生去試。
 *
 * 第二步不真的升級成 WebSocket：要量的是「路通不通」，升級成功與否是原生那邊的事，
 * 在這裡多建一條推播連線反而會在 PSN 那邊留下一個多餘的訂閱者。萬一握手通了、升級卻失敗，
 * 還有建立會話的看門狗兜底（`HolepunchSession` 看到 WebSocket 失敗的那行 log 就放棄）。
 */
@Singleton
class PsnPushPreflightImpl @Inject constructor() : PsnPushPreflight {

    override suspend fun check(accessToken: String, route: RemoteRoute): PushPreflightResult =
        withContext(Dispatchers.IO) {
            val proxy = route.signalProxy?.toJavaProxy()
            val fqdn = when (val lookup = lookupFqdn(accessToken, proxy)) {
                is FqdnLookup.Found -> lookup.fqdn
                FqdnLookup.Unauthorized -> return@withContext PushPreflightResult.UNAUTHORIZED
                FqdnLookup.Unreachable -> return@withContext PushPreflightResult.UNREACHABLE
                FqdnLookup.Unknown -> return@withContext PushPreflightResult.UNKNOWN
            }
            val reach = httpsReach("https://$fqdn/", proxy, TIMEOUT_MS)
            if (reach.reachable) PushPreflightResult.OK else PushPreflightResult.UNREACHABLE
        }

    private sealed interface FqdnLookup {
        data class Found(val fqdn: String) : FqdnLookup
        data object Unauthorized : FqdnLookup
        data object Unreachable : FqdnLookup
        data object Unknown : FqdnLookup
    }

    private suspend fun lookupFqdn(accessToken: String, proxy: java.net.Proxy?): FqdnLookup {
        val connection = try {
            openHttps(SERVER_ADDR_URL, proxy, TIMEOUT_MS).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
            }
        } catch (e: IOException) {
            return FqdnLookup.Unreachable
        } catch (e: IllegalArgumentException) {
            return FqdnLookup.Unreachable
        }
        return try {
            connection.blockingCancellable { conn ->
                val status = conn.responseCode
                when {
                    status == HttpURLConnection.HTTP_UNAUTHORIZED ||
                        status == HttpURLConnection.HTTP_FORBIDDEN -> FqdnLookup.Unauthorized
                    // 伺服器回了話但不是 2xx：路是通的，只是不知道它想表達什麼，交給原生自己走
                    status !in 200..299 -> FqdnLookup.Unknown
                    else -> parseFqdn(conn.inputStream.bufferedReader().use { it.readText() })
                }
            }
        } catch (e: IOException) {
            FqdnLookup.Unreachable
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 只收看起來像主機名稱的 `fqdn`（可帶埠）：這個值會被拼進下一個 URL，
     * 回應格式出乎意料時寧可回 UNKNOWN 讓原生照常走，也不要拿一段怪字串去連。
     */
    private fun parseFqdn(body: String): FqdnLookup {
        val fqdn = try {
            JSONObject(body).optString("fqdn")
        } catch (e: JSONException) {
            return FqdnLookup.Unknown
        }
        return if (FQDN_PATTERN.matches(fqdn)) FqdnLookup.Found(fqdn) else FqdnLookup.Unknown
    }

    private companion object {
        /** 與 `holepunch.c` 的 `ws_fqdn_api_url` 一字不差。 */
        const val SERVER_ADDR_URL =
            "https://mobile-pushcl.np.communication.playstation.net/np/serveraddr" +
                "?version=2.1&fields=keepAliveStatus&keepAliveStatusType=3"

        /** 連線與讀取各自的上限。大陸走代理的 TLS 握手偶爾要好幾秒，太短會把慢當成不通。 */
        const val TIMEOUT_MS = 8_000

        val FQDN_PATTERN = Regex("""^[A-Za-z0-9]([A-Za-z0-9.-]{0,252})(:\d{1,5})?$""")
    }
}
