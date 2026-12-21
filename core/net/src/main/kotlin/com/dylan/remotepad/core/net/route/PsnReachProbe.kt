package com.dylan.remotepad.core.net.route

import com.dylan.remotepad.core.session.SignalProxy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** 一個 PSN 端點的探測結果。 */
data class PsnEndpointReach(
    val url: String,
    val reachable: Boolean,
    val elapsedMs: Long,
)

/** 整體結論。 */
enum class PsnReachVerdict {
    /** 兩個端點都通，而且都在 [PsnReachProbe.SLOW_THRESHOLD_MS] 內回來。 */
    OK,

    /** 都通，但至少一個超過門檻：連得上，只是登入與打洞會等比較久。 */
    SLOW,

    /** 至少一個端點連不上。遠端連線兩個都要用到，缺一個就不會成功。 */
    FAIL,
}

/**
 * @param proxy 這次實際走的代理；null 代表直連
 */
data class PsnReachResult(
    val endpoints: List<PsnEndpointReach>,
    val verdict: PsnReachVerdict,
    val proxy: SignalProxy?,
) {
    /** 最慢那個端點的耗時；給 UI 顯示「多久」。 */
    val slowestMs: Long get() = endpoints.maxOfOrNull { it.elapsedMs } ?: 0L
}

/**
 * PSN 可達性探測（給連線醫生與設定頁「測試連線」）。
 *
 * 不帶 token：要回答的是「這支手機、這條代理，碰不碰得到 PSN」，跟帳號無關，
 * 沒登入的人也該能用它排查。兩個端點挑的是遠端連線真的會用到的兩類主機：
 * 帳號／session 管理（`web.np.playstation.com`）與推播 WebSocket 的位址查詢主機。
 */
@Singleton
class PsnReachProbe @Inject constructor(
    private val routes: RemoteRouteResolver,
) {

    /**
     * @param proxy 指定要測的代理（設定頁測手動代理時用）；null 代表照目前的 route
     *   （[RemoteRouteResolver.currentSignalProxy]，可能本來就是直連）。
     */
    suspend fun probe(proxy: SignalProxy? = null): PsnReachResult {
        val effective = proxy ?: routes.currentSignalProxy()
        val javaProxy = effective?.toJavaProxy()
        val endpoints = coroutineScope {
            ENDPOINTS.map { url ->
                async {
                    val reach = httpsReach(url, javaProxy, TIMEOUT_MS)
                    PsnEndpointReach(url = url, reachable = reach.reachable, elapsedMs = reach.elapsedMs)
                }
            }.awaitAll()
        }
        return PsnReachResult(endpoints = endpoints, verdict = verdictOf(endpoints), proxy = effective)
    }

    companion object {
        /** 超過這個值就算「慢」：PSN 的一次登入或打洞會串好幾個請求，每個都慢三秒就很明顯。 */
        const val SLOW_THRESHOLD_MS: Long = 3_000

        private const val TIMEOUT_MS = 8_000

        val ENDPOINTS: List<String> = listOf(
            "https://web.np.playstation.com/",
            "https://mobile-pushcl.np.communication.playstation.net/",
        )

        /** 純判定，方便單測。 */
        internal fun verdictOf(endpoints: List<PsnEndpointReach>): PsnReachVerdict = when {
            endpoints.isEmpty() || endpoints.any { !it.reachable } -> PsnReachVerdict.FAIL
            endpoints.any { it.elapsedMs > SLOW_THRESHOLD_MS } -> PsnReachVerdict.SLOW
            else -> PsnReachVerdict.OK
        }
    }
}
