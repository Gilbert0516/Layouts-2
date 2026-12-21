package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.BroadcastInfo
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Twitch 一鍵開播（docs/28 §6.2）：Device Code Flow 登入、`streams/key` 取金鑰、Helix 改標題分類與看人數。
 *
 * token 的規矩（2026-11-16 對照 dev.twitch.tv）：
 * - access token 約 4 小時；快到期（剩 [EXPIRY_MARGIN_MS]）或 Helix 回 401 就 refresh 一次再重試。
 * - 公開客戶端的 refresh token 一次性、30 天到期：每次 refresh 都換新的存回去；refresh 回 400／401
 *   就是真的失效，帳號當作登出（刪掉），畫面回到登入。網路錯誤不算，下次再試。
 * - Twitch 要求維持登入的 app 每小時打一次 `oauth2/validate`，在用 token 前順手做。
 *
 * 拿不到金鑰（`streams/key` 回 403：沒開兩步驟驗證、帳號被限制）在登入時就回 [LoginResult.NotEligible]，
 * 不留帳號，使用者照說明處理完再登入一次。
 */
@Singleton
class TwitchConnector internal constructor(
    private val clientIdSource: () -> String,
    private val api: TwitchApi,
    private val store: AuthAccountStore,
    private val ingestUrl: () -> String,
    private val clock: () -> Long,
    sleep: suspend (Long) -> Unit,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : PlatformConnector {

    @Inject
    constructor(
        remoteConfig: AppRemoteConfig,
        catalog: PlatformCatalog,
        store: AuthAccountStore,
        http: AuthHttp,
    ) : this(
        clientIdSource = { remoteConfig.clientId(RemoteConfigKeys.LIVE_TWITCH_CLIENT_ID) },
        api = TwitchApi(http),
        store = store,
        // 位址照目錄（遠端改得到）；目錄被消毒清掉時退回內建值，一鍵平台不能讓使用者自己填位址
        ingestUrl = { catalog.byId(PLATFORM_ID)?.ingestUrl?.takeIf { it.isNotBlank() } ?: DEFAULT_INGEST },
        clock = System::currentTimeMillis,
        sleep = { delay(it) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        io = Dispatchers.IO,
    )

    override val platformId: String = PLATFORM_ID

    override val available: Boolean
        get() = clientIdSource().isNotEmpty()

    override val accounts: StateFlow<List<PlatformAccount>> = store.accounts
        .map { list -> list.filter { it.account.platformId == PLATFORM_ID }.map { it.account } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val poller = DeviceCodePoller(clock, sleep)
    private val locks = AccountLocks()
    private val validatedAt = ConcurrentHashMap<String, Long>()
    private val viewers = TtlCache<Int>(VIEWER_TTL_MS, clock)

    private class PendingLogin(val clientId: String, val start: TwitchApi.DeviceStart, val expiresAtMs: Long)

    @Volatile
    private var pending: PendingLogin? = null

    override suspend fun beginLogin(): LoginChallenge? = withContext(io) {
        val clientId = clientIdSource().ifEmpty { return@withContext null }
        val start = api.startDevice(clientId, TwitchApi.SCOPES) ?: return@withContext null
        pending = PendingLogin(clientId, start, clock() + start.expiresInSec * 1000L)
        val (plain, complete) = splitVerificationUri(start.verificationUri)
        LoginChallenge.DeviceCode(
            userCode = start.userCode,
            verificationUri = plain,
            verificationUriComplete = complete,
            expiresInSec = start.expiresInSec,
        )
    }

    override suspend fun awaitLogin(): LoginResult = withContext(io) {
        val p = pending ?: return@withContext LoginResult.Failed("no_pending_login")
        try {
            val outcome = poller.run(p.start.intervalSec, p.expiresAtMs) {
                api.pollDevice(p.clientId, p.start.deviceCode, TwitchApi.SCOPES)
            }
            when (outcome) {
                is DeviceOutcome.Authorized -> completeLogin(p.clientId, outcome.tokens)
                DeviceOutcome.Expired, DeviceOutcome.Denied -> LoginResult.Cancelled
                is DeviceOutcome.Failed -> LoginResult.Failed(outcome.reason)
            }
        } finally {
            // 裝置碼只能換一次 token；不管成功、失敗或被取消，下一次登入都要重新要碼
            if (pending === p) pending = null
        }
    }

    private suspend fun completeLogin(clientId: String, tokens: OAuthTokens): LoginResult {
        val auth = TwitchApi.HelixAuth(clientId, tokens.accessToken)
        val userReply = api.getUser(auth) ?: return LoginResult.Failed("network")
        if (!userReply.ok) return LoginResult.Failed("users_http_${userReply.code}")
        val user = TwitchApi.parseUser(userReply.body) ?: return LoginResult.Failed("users_parse")

        // 登入當下就試拿一次金鑰：403 表示這個帳號現在不能開播，與其讓人走到開播那一步才失敗，不如現在講清楚
        val keyReply = api.getStreamKey(auth, user.id)
        if (keyReply?.code == 403) {
            runCatching { api.revoke(clientId, tokens.accessToken) }
            return LoginResult.NotEligible(DETAIL_NOT_ELIGIBLE)
        }

        val id = AuthAccountStore.accountIdFor(PLATFORM_ID, user.id)
        val account = PlatformAccount(id = id, platformId = PLATFORM_ID, displayName = user.displayName, avatarUrl = user.avatarUrl)
        val previous = store.find(id)
        val stored = (previous ?: StoredAccount(account = account, remoteUserId = user.id))
            .copy(account = account, remoteUserId = user.id, login = user.login.ifEmpty { null })
        val secrets = AccountSecrets(
            clientId = clientId,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
            expiresAtMs = expiresAt(tokens),
            scopes = tokens.scopes,
        )
        if (!store.upsert(stored, secrets)) return LoginResult.Failed("keystore")
        validatedAt[id] = clock()
        viewers.invalidate(id)
        return LoginResult.Success(account)
    }

    override fun onRedirect(uri: String): Boolean = false

    override suspend fun logout(accountId: String) {
        withContext(io) {
            locks.of(accountId).withLock {
                val secrets = store.secrets(accountId)
                val token = secrets?.accessToken
                // 撤銷是盡力而為：網路不通也照樣在本機登出
                if (secrets != null && token != null) runCatching { api.revoke(secrets.clientId, token) }
                store.remove(accountId)
                validatedAt.remove(accountId)
                viewers.invalidate(accountId)
            }
        }
    }

    override suspend fun resolveEndpoint(accountId: String): StreamEndpoint? = withContext(io) {
        val (_, reply) = authed(accountId) { api.getStreamKey(it.auth, it.account.remoteUserId) } ?: return@withContext null
        if (!reply.ok) return@withContext null
        val key = TwitchApi.parseStreamKey(reply.body) ?: return@withContext null
        StreamEndpoint(ingestUrl(), key)
    }

    override suspend fun broadcastInfo(accountId: String): BroadcastInfo? = withContext(io) {
        val (_, reply) = authed(accountId) { api.getChannel(it.auth, it.account.remoteUserId) } ?: return@withContext null
        if (!reply.ok) return@withContext null
        val channel = TwitchApi.parseChannel(reply.body) ?: return@withContext null
        BroadcastInfo(
            title = channel.title,
            category = channel.gameId?.let { BroadcastCategory(id = it, name = channel.gameName ?: it) },
        )
    }

    override suspend fun updateBroadcast(accountId: String, title: String?, categoryId: String?): Boolean = withContext(io) {
        // 空白標題 Helix 會回 400，當成「不改」；分類傳空字串是「清掉分類」，Helix 接受 "" 或 "0"
        val newTitle = title?.trim()?.takeIf { it.isNotEmpty() }?.take(TITLE_MAX)
        if (newTitle == null && categoryId == null) return@withContext true
        val (_, reply) = authed(accountId) {
            api.patchChannel(it.auth, it.account.remoteUserId, newTitle, categoryId?.trim())
        } ?: return@withContext false
        reply.ok
    }

    override suspend fun searchCategories(accountId: String, query: String): List<BroadcastCategory> = withContext(io) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val (_, reply) = authed(accountId) { api.searchCategories(it.auth, q, SEARCH_LIMIT) } ?: return@withContext emptyList()
        if (!reply.ok) return@withContext emptyList()
        TwitchApi.parseCategories(reply.body)
    }

    override suspend fun viewerCount(accountId: String): Int? = withContext(io) {
        viewers.get(accountId)?.let { return@withContext it.value }
        val (_, reply) = authed(accountId) { api.getStreams(it.auth, it.account.remoteUserId) } ?: return@withContext null
        if (!reply.ok) return@withContext null
        TwitchApi.parseViewerCount(reply.body).also { viewers.put(accountId, it) }
    }

    override suspend fun credentials(accountId: String): PlatformCredentials? = withContext(io) {
        val s = session(accountId) ?: return@withContext null
        PlatformCredentials(
            clientId = s.auth.clientId,
            accessToken = s.auth.accessToken,
            channelId = s.account.remoteUserId,
            channelLogin = s.account.login,
        )
    }

    // ---- token ----

    private class Session(val account: StoredAccount, val auth: TwitchApi.HelixAuth)

    /**
     * 帶 token 呼叫一次；401 時 refresh 再試一次（只試一次，第二次還 401 就把回應交回去）。
     * 回 null 表示沒登入、token 失效且 refresh 不了，或網路錯誤。
     */
    private suspend fun authed(id: String, call: suspend (Session) -> HttpReply?): Pair<Session, HttpReply>? {
        val first = session(id) ?: return null
        val reply = call(first) ?: return null
        if (reply.code != 401) return first to reply
        val second = session(id, staleToken = first.auth.accessToken) ?: return null
        val again = call(second) ?: return null
        return second to again
    }

    /**
     * 取可用的 token。[staleToken] 不為 null 表示呼叫端剛拿它吃了 401：如果它還是目前存的那把就 refresh；
     * 已經不是（別的協程剛 refresh 過）就直接用新的，不重複 refresh。
     */
    private suspend fun session(id: String, staleToken: String? = null): Session? = locks.of(id).withLock {
        val account = store.find(id)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withLock null
        var secrets = store.secrets(id) ?: return@withLock null
        val token = secrets.accessToken
        val now = clock()
        val expired = secrets.expiresAtMs > 0 && now >= secrets.expiresAtMs - EXPIRY_MARGIN_MS
        if (token == null || expired || (staleToken != null && token == staleToken)) {
            secrets = refreshLocked(id, secrets) ?: return@withLock null
        } else if (now - (validatedAt[id] ?: 0L) >= VALIDATE_EVERY_MS) {
            when (api.validate(token)) {
                200 -> validatedAt[id] = now
                401 -> secrets = refreshLocked(id, secrets) ?: return@withLock null
                // 網路錯誤或其他狀態：照用，真的失效時 Helix 會回 401 再走 refresh
                else -> Unit
            }
        }
        val access = secrets.accessToken ?: return@withLock null
        Session(account, TwitchApi.HelixAuth(secrets.clientId, access))
    }

    /** 呼叫端要拿著這個帳號的鎖。 */
    private suspend fun refreshLocked(id: String, secrets: AccountSecrets): AccountSecrets? {
        val refreshToken = secrets.refreshToken
        if (refreshToken == null) {
            store.remove(id)
            return null
        }
        return when (val r = api.refresh(secrets.clientId, refreshToken)) {
            is TwitchApi.Refresh.Ok -> {
                val updated = secrets.copy(
                    accessToken = r.tokens.accessToken,
                    // 新的 refresh token 可能不同，一定要存新的（舊的已經作廢）
                    refreshToken = r.tokens.refreshToken ?: refreshToken,
                    expiresAtMs = expiresAt(r.tokens),
                    scopes = r.tokens.scopes.ifEmpty { secrets.scopes },
                )
                store.writeSecrets(id, updated)
                validatedAt[id] = clock()
                updated
            }
            TwitchApi.Refresh.Invalid -> {
                store.remove(id)
                validatedAt.remove(id)
                null
            }
            TwitchApi.Refresh.Transient -> null
        }
    }

    private fun expiresAt(tokens: OAuthTokens): Long =
        if (tokens.expiresInSec > 0) clock() + tokens.expiresInSec * 1000L else 0L

    companion object {
        const val PLATFORM_ID = "twitch"

        /** 跟內建目錄 `live_platforms.json` 的 twitch 那筆一致（2026-11-16 核實）。 */
        const val DEFAULT_INGEST = "rtmps://ingest.global-contribute.live-video.net/app"

        /** 對應 `strings_live_auth.xml`。 */
        const val DETAIL_NOT_ELIGIBLE = "live_auth_twitch_not_eligible"

        internal const val EXPIRY_MARGIN_MS = 5 * 60_000L
        internal const val VALIDATE_EVERY_MS = 60 * 60_000L
        internal const val VIEWER_TTL_MS = 15_000L
        private const val SEARCH_LIMIT = 20
        private const val TITLE_MAX = 140

        /**
         * Twitch 回的 `verification_uri` 已經帶著裝置碼（`https://www.twitch.tv/activate?public=true&device-code=XXXX`），
         * 等於 RFC 8628 的 verification_uri_complete。畫面要顯示的「手動輸入」網址是拿掉 query 的那段。
         */
        internal fun splitVerificationUri(uri: String): Pair<String, String?> {
            val q = uri.indexOf('?')
            if (q < 0) return uri to null
            val plain = uri.substring(0, q)
            return if ("device-code=" in uri.substring(q)) plain to uri else uri to null
        }
    }
}
