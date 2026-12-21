package com.dylan.remotepad.core.live.platform.auth

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Google 授權的結果。 */
internal sealed interface GoogleAuth {
    class Granted(val accessToken: String) : GoogleAuth {
        override fun toString(): String = "Granted(***)"
    }

    /**
     * 要使用者在 Google 的系統畫面上選帳號或按同意。[launch] 是 GMS 給的 `PendingIntent`，只有 Activity 開得了
     * （[LiveAuthActivity]）。型別寫 Any 是為了讓連接器的 JVM 單測不用碰 Android 類別。
     */
    class NeedsUser(val launch: Any) : GoogleAuth

    data object Cancelled : GoogleAuth

    class Failed(val reason: String) : GoogleAuth
}

/**
 * YouTube 授權的抽象（docs/28 §6.2）。正式實作是 [GmsGoogleAuthorizer]，單測換成假的。
 */
internal interface GoogleAuthorizer {
    /** 裝置上有沒有可用的 Google Play 服務（沒有就不顯示 YouTube 一鍵登入）。 */
    fun isAvailable(): Boolean

    /**
     * [account] 為 null 時用預設帳號；[selectAccount] 為 true 時一定讓使用者選帳號（登入第二個頻道用）。
     * 已經授權過、而且不要求選帳號時，會直接回 [GoogleAuth.Granted]，不跳畫面。
     */
    suspend fun authorize(account: String?, selectAccount: Boolean): GoogleAuth

    /** token 被 API 退回（401）時清掉 GMS 的本機快取，下一次 [authorize] 才會去拿新的。 */
    suspend fun clearToken(token: String)

    /** 撤銷這個 Google 帳號對本 app 的所有授權（GIS 的 revokeAccess 一律全部撤）。 */
    suspend fun revoke(account: String?)
}

/**
 * Google Identity Services 的 `AuthorizationClient`（play-services-auth）。
 *
 * 為什麼不用 PKCE＋自訂 scheme 回跳（brief 的方案 b）：2026-11 Google 的原生應用文件寫明
 * 「Custom URI schemes are no longer supported on Android」，loopback 對 Android client 也已棄用；
 * 新建的 Android OAuth client 只剩 GIS 這條路。它靠套件名＋簽章 SHA-1 認 client，不需要 client secret，
 * 直接回 access token（約一小時），過期就再呼叫一次 [authorize]，已授權過的帳號不會跳畫面。
 * 拿不到 refresh token（那要後端拿 server auth code 去換，我們沒有後端，也不該在裝置上存 refresh token）。
 */
internal class GmsGoogleAuthorizer(private val context: Context) : GoogleAuthorizer {

    private val client by lazy { Identity.getAuthorizationClient(context) }

    override fun isAvailable(): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (_: Exception) {
        false
    }

    override suspend fun authorize(account: String?, selectAccount: Boolean): GoogleAuth {
        val request = try {
            AuthorizationRequest.builder()
                .setRequestedScopes(YOUTUBE_SCOPES.map(::Scope))
                .apply {
                    account?.let { setAccount(Account(it, GOOGLE_ACCOUNT_TYPE)) }
                    if (selectAccount) setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
                }
                .build()
        } catch (_: Exception) {
            return GoogleAuth.Failed("request")
        }
        return when (val r = client.authorize(request).awaitResult()) {
            is TaskResult.Ok -> toAuth(r.value)
            is TaskResult.Error -> fromException(r.error)
        }
    }

    override suspend fun clearToken(token: String) {
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).awaitResult() }
    }

    override suspend fun revoke(account: String?) {
        if (account == null) return
        runCatching {
            client.revokeAccess(
                RevokeAccessRequest.builder()
                    .setAccount(Account(account, GOOGLE_ACCOUNT_TYPE))
                    .setScopes(YOUTUBE_SCOPES.map(::Scope))
                    .build(),
            ).awaitResult()
        }
    }

    companion object {
        /**
         * `youtube`：liveBroadcasts／liveStreams 的建立、綁定、改標題（敏感 scope，正式上線要過 Google 驗證）。
         * `userinfo.email`：只為了記住選的是哪個 Google 帳號，之後靜默取 token 時指定它（GIS 的回應不帶帳號）。
         */
        val YOUTUBE_SCOPES = listOf(
            "https://www.googleapis.com/auth/youtube",
            "https://www.googleapis.com/auth/userinfo.email",
        )
        private const val GOOGLE_ACCOUNT_TYPE = "com.google"

        /** [LiveAuthActivity] 收到同意畫面的結果後呼叫。 */
        internal fun fromResultIntent(context: Context, data: Intent?): GoogleAuth = try {
            toAuth(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
        } catch (e: Exception) {
            fromException(e)
        }

        private fun toAuth(result: AuthorizationResult): GoogleAuth {
            if (result.hasResolution()) {
                val pi: PendingIntent = result.pendingIntent ?: return GoogleAuth.Failed("no_pending_intent")
                return GoogleAuth.NeedsUser(pi)
            }
            val token = result.accessToken?.takeIf { it.isNotBlank() } ?: return GoogleAuth.Failed("no_token")
            return GoogleAuth.Granted(token)
        }

        private fun fromException(e: Throwable): GoogleAuth = when {
            e is ApiException && e.statusCode == CommonStatusCodes.CANCELED -> GoogleAuth.Cancelled
            // 只帶狀態碼：例外訊息可能含帳號
            e is ApiException -> GoogleAuth.Failed("gms_${e.statusCode}")
            else -> GoogleAuth.Failed("gms")
        }
    }
}

private sealed interface TaskResult<T> {
    class Ok<T>(val value: T) : TaskResult<T>
    class Error<T>(val error: Throwable) : TaskResult<T>
}

/** 不引 kotlinx-coroutines-play-services（brief：不加新依賴），自己接 Task 的完成回呼。 */
private suspend fun <T> Task<T>.awaitResult(): TaskResult<T> = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (!cont.isActive) return@addOnCompleteListener
        val result: TaskResult<T> = when {
            task.isSuccessful -> TaskResult.Ok(task.result)
            else -> TaskResult.Error(task.exception ?: IllegalStateException("cancelled"))
        }
        cont.resume(result)
    }
}

/**
 * 連接器與 [LiveAuthActivity] 之間的交接點：連接器放一個待開的同意畫面，Activity 拿去開、再把結果交回來。
 *
 * 同一時間只會有一個登入在進行（畫面一次只開一個平台的登入步驟），新的登入會把舊的當成取消。
 */
@Singleton
class GoogleConsentRelay @Inject constructor() {

    private var launch: Any? = null
    private var result: CompletableDeferred<GoogleAuth>? = null

    /** 開始一次登入。[pending] 為 null 表示不用使用者操作（已經授權過），[immediate] 就是結果。 */
    @Synchronized
    internal fun start(pending: Any?, immediate: GoogleAuth?): CompletableDeferred<GoogleAuth> {
        result?.complete(GoogleAuth.Cancelled)
        val deferred = CompletableDeferred<GoogleAuth>()
        if (immediate != null) deferred.complete(immediate)
        launch = pending
        result = deferred
        return deferred
    }

    @Synchronized
    internal fun current(): CompletableDeferred<GoogleAuth>? = result

    /** Activity 拿走要開的 PendingIntent；只給一次，旋轉螢幕重建時不會再開第二個。 */
    @Synchronized
    internal fun takeLaunch(): Any? = launch.also { launch = null }

    @Synchronized
    internal fun deliver(outcome: GoogleAuth) {
        result?.complete(outcome)
    }

    @Synchronized
    internal fun clear(deferred: CompletableDeferred<GoogleAuth>) {
        if (result === deferred) {
            result = null
            launch = null
        }
    }
}
