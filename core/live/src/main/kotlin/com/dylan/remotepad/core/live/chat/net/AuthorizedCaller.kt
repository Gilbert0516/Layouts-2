package com.dylan.remotepad.core.live.chat.net

import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 帶憑證打平台 API，401 時向連接器重新要一次憑證再試一次（brief：token 過期 → 向
 * `PlatformConnector.credentials` 重新要）。連接器那一側負責真的去換 token；這裡只負責「換過才重試」。
 *
 * 結果三種：拿到回應、[Unauthorized]（換了憑證還是 401，或根本拿不到憑證）、網路錯誤（null 回應）。
 */
internal class AuthorizedCaller(
    private val http: ChatHttp,
    private val fetchCredentials: suspend () -> PlatformCredentials?,
) {
    sealed interface Result {
        class Response(val response: HttpResponse) : Result
        data object Unauthorized : Result
        data object NetworkError : Result
    }

    private val mutex = Mutex()
    private var cached: PlatformCredentials? = null

    suspend fun credentials(): PlatformCredentials? = mutex.withLock {
        cached ?: fetchCredentials()?.also { cached = it }
    }

    suspend fun call(build: (PlatformCredentials) -> HttpRequest): Result {
        val first = credentials() ?: return Result.Unauthorized
        val response = http.execute(build(first)) ?: return Result.NetworkError
        if (response.code != 401) return Result.Response(response)

        val fresh = refresh(first) ?: return Result.Unauthorized
        val retry = http.execute(build(fresh)) ?: return Result.NetworkError
        return if (retry.code == 401) Result.Unauthorized else Result.Response(retry)
    }

    /** 換一份新的；連接器給回同一把 token 表示它也換不了，就不要再試。 */
    private suspend fun refresh(stale: PlatformCredentials): PlatformCredentials? = mutex.withLock {
        val current = cached
        // 別的呼叫已經換過了：直接用新的
        if (current != null && current.accessToken != stale.accessToken) return@withLock current
        cached = null
        val fresh = fetchCredentials() ?: return@withLock null
        if (fresh.accessToken == stale.accessToken) return@withLock null
        cached = fresh
        fresh
    }
}
