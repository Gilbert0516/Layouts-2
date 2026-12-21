package com.dylan.remotepad.core.live.platform.auth

import android.content.Context
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.R
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.BroadcastInfo
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformCredentials
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * YouTube 一鍵開播（docs/28 §6.2）。
 *
 * 授權走 Google Identity Services（[GmsGoogleAuthorizer] 的說明有為什麼不用 PKCE＋自訂 scheme）。
 * 沒有 refresh token：每次要 token 就靜默再授權一次（GMS 有本機快取，過期才真的連線）。
 *
 * 開播：找或建一條可重用的 liveStream（標題 [YouTubeApi.STREAM_TITLE]）、找或建一個 liveBroadcast
 * （自動開始、自動結束）並綁上去，回傳 stream 的 ingest 位址與 streamName 當金鑰。兩個 id 記在帳號上，
 * 下次開播先用 id 查（各 1 單位配額），broadcast 播完（complete）才建新的。
 *
 * 分類：YouTube 的 API 沒有「遊戲」這種分類可以設（Studio 裡的遊戲標記不開放），
 * [searchCategories] 回空清單、[updateBroadcast] 只改標題。
 * 聊天室這一版不做（docs/28 §6.2：要另外申請配額），[credentials] 先照樣給 token。
 */
@Singleton
class YouTubeConnector internal constructor(
    private val clientIdSource: () -> String,
    private val authorizer: GoogleAuthorizer,
    private val relay: GoogleConsentRelay,
    private val api: YouTubeApi,
    private val store: AuthAccountStore,
    private val consentUri: String,
    private val defaultTitle: (channelName: String) -> String,
    private val clock: () -> Long,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : PlatformConnector {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        remoteConfig: AppRemoteConfig,
        relay: GoogleConsentRelay,
        store: AuthAccountStore,
        http: AuthHttp,
    ) : this(
        clientIdSource = { remoteConfig.clientId(RemoteConfigKeys.LIVE_YOUTUBE_CLIENT_ID) },
        authorizer = GmsGoogleAuthorizer(context),
        relay = relay,
        api = YouTubeApi(http),
        store = store,
        consentUri = LiveAuthActivity.consentUri(context.packageName),
        defaultTitle = { name -> context.getString(R.string.live_auth_youtube_default_title, name) },
        clock = System::currentTimeMillis,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        io = Dispatchers.IO,
    )

    override val platformId: String = PLATFORM_ID

    /**
     * GIS 其實不需要在程式碼裡給 client id（GMS 用套件名＋簽章對 Cloud Console 的 Android client），
     * 這個值是遠端總開關：Cloud Console 建好 client、驗證過了再在後台填上，填之前畫面不出現 YouTube 一鍵登入。
     */
    override val available: Boolean
        get() = clientIdSource().isNotEmpty() && authorizer.isAvailable()

    override val accounts: StateFlow<List<PlatformAccount>> = store.accounts
        .map { list -> list.filter { it.account.platformId == PLATFORM_ID }.map { it.account } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val locks = AccountLocks()

    private class CachedToken(val token: String, val atMs: Long)

    private val tokens = ConcurrentHashMap<String, CachedToken>()
    private val viewers = TtlCache<Int>(VIEWER_TTL_MS, clock)
    private val broadcasts = TtlCache<YouTubeApi.Broadcast>(INFO_TTL_MS, clock)

    // ---- 登入 ----

    override suspend fun beginLogin(): LoginChallenge? = withContext(io) {
        val clientId = clientIdSource().ifEmpty { return@withContext null }
        if (!authorizer.isAvailable()) return@withContext null
        // 一定讓使用者選帳號：同一支手機登第二個頻道、或上次選錯帳號時才換得了
        when (val auth = authorizer.authorize(account = null, selectAccount = true)) {
            is GoogleAuth.NeedsUser -> relay.start(pending = auth.launch, immediate = null)
            is GoogleAuth.Granted -> relay.start(pending = null, immediate = auth)
            GoogleAuth.Cancelled, is GoogleAuth.Failed -> return@withContext null
        }
        pendingClientId = clientId
        LoginChallenge.Browser(consentUri)
    }

    @Volatile
    private var pendingClientId: String? = null

    override suspend fun awaitLogin(): LoginResult = withContext(io) {
        val deferred = relay.current() ?: return@withContext LoginResult.Failed("no_pending_login")
        val clientId = pendingClientId ?: clientIdSource()
        try {
            when (val auth = deferred.await()) {
                is GoogleAuth.Granted -> completeLogin(clientId, auth.accessToken)
                GoogleAuth.Cancelled -> LoginResult.Cancelled
                is GoogleAuth.Failed -> LoginResult.Failed(auth.reason)
                // 同意完了 GMS 又要求一次操作（很少見）：當成失敗讓使用者重按
                is GoogleAuth.NeedsUser -> LoginResult.Failed("needs_user_again")
            }
        } finally {
            relay.clear(deferred)
            pendingClientId = null
        }
    }

    private suspend fun completeLogin(clientId: String, token: String): LoginResult {
        // email 拿不到不擋登入：之後靜默授權就用 GMS 的預設帳號
        val email = api.userInfoEmail(token)

        val channelReply = api.myChannel(token) ?: return LoginResult.Failed("network")
        if (!channelReply.ok) return LoginResult.Failed("channels_http_${channelReply.code}")
        val channel = YouTubeApi.parseChannel(channelReply.body)
            ?: return LoginResult.NotEligible(DETAIL_NO_CHANNEL)

        val probe = api.probeBroadcasts(token) ?: return LoginResult.Failed("network")
        if (!probe.ok) {
            notEligibleDetail(YouTubeApi.errorReason(probe.body))?.let { return LoginResult.NotEligible(it) }
            return LoginResult.Failed("broadcasts_http_${probe.code}")
        }

        val id = AuthAccountStore.accountIdFor(PLATFORM_ID, channel.id)
        val account = PlatformAccount(id = id, platformId = PLATFORM_ID, displayName = channel.title, avatarUrl = channel.avatarUrl)
        val previous = store.find(id)
        // 重新登入同一個頻道：保留 stream／broadcast id 與標題，不重建
        val stored = (previous ?: StoredAccount(account = account, remoteUserId = channel.id))
            .copy(account = account, remoteUserId = channel.id)
        if (!store.upsert(stored, AccountSecrets(clientId = clientId, googleAccount = email))) {
            return LoginResult.Failed("keystore")
        }
        tokens[id] = CachedToken(token, clock())
        return LoginResult.Success(account)
    }

    /** 使用者照平常開網址的方式打開 [consentUri] 時，回跳就在 [LiveAuthActivity] 裡處理完了，這裡只認領。 */
    override fun onRedirect(uri: String): Boolean = uri.startsWith(consentUri.substringBefore("/consent"))

    override suspend fun logout(accountId: String) {
        withContext(io) {
            locks.of(accountId).withLock {
                val secrets = store.secrets(accountId)
                tokens.remove(accountId)?.let { authorizer.clearToken(it.token) }
                // GIS 的撤銷會撤掉這個 Google 帳號對本 app 的全部授權：同一個 Google 帳號底下還有別的頻道登著
                // （品牌帳號）就只在本機登出，不撤銷，免得把另一個頻道一起登出
                val google = secrets?.googleAccount
                if (google != null) {
                    val shared = store.list()
                        .filter { it.account.id != accountId && it.account.platformId == PLATFORM_ID }
                        .any { other -> store.secrets(other.account.id)?.googleAccount == google }
                    if (!shared) authorizer.revoke(google)
                }
                store.remove(accountId)
                viewers.invalidate(accountId)
                broadcasts.invalidate(accountId)
            }
        }
    }

    // ---- 開播 ----

    override suspend fun resolveEndpoint(accountId: String): StreamEndpoint? = withContext(io) {
        // 同一個帳號的建立與綁定要排隊：同播或重試時同時進來，會建出兩個 broadcast
        locks.of(accountId).withLock {
            val account = store.find(accountId)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withLock null
            val stream = ensureStream(account) ?: return@withLock null
            val key = stream.streamName ?: return@withLock null
            val url = stream.ingestUrl ?: return@withLock null
            ensureBroadcast(store.find(accountId) ?: account, stream.id) ?: return@withLock null
            StreamEndpoint(url, key)
        }
    }

    private suspend fun ensureStream(account: StoredAccount): YouTubeApi.LiveStream? {
        account.streamId?.let { known ->
            val reply = authed(account) { api.streamById(it, known) } ?: return null
            if (reply.ok) {
                YouTubeApi.parseStreams(reply.body).firstOrNull()?.takeIf { it.usable() }?.let { return it }
            } else if (notEligibleDetail(YouTubeApi.errorReason(reply.body)) != null) {
                return null
            }
        }
        // 記的 id 不見了（使用者在 Studio 刪掉、或第一次開播）：先找我們以前建的那條，沒有才新建
        val listReply = authed(account) { api.myStreams(it) } ?: return null
        if (!listReply.ok) return null
        val found = YouTubeApi.parseStreams(listReply.body)
            .firstOrNull { it.title == YouTubeApi.STREAM_TITLE && it.reusable && it.usable() }
        val stream = found ?: run {
            val insert = authed(account) { api.insertStream(it) } ?: return null
            if (!insert.ok) return null
            insert.body.let(AuthJson::parseObject)?.let(YouTubeApi::parseStream)?.takeIf { it.usable() } ?: return null
        }
        if (stream.id != account.streamId) store.update(account.account.id) { it.copy(streamId = stream.id) }
        return stream
    }

    private fun YouTubeApi.LiveStream.usable(): Boolean =
        ingestionType == "rtmp" && streamName != null && ingestUrl != null

    private suspend fun ensureBroadcast(account: StoredAccount, streamId: String): YouTubeApi.Broadcast? {
        account.broadcastId?.let { known ->
            val reply = authed(account) { api.broadcastById(it, known) } ?: return null
            if (reply.ok) {
                val existing = YouTubeApi.parseBroadcasts(reply.body).firstOrNull()?.takeIf { it.reusable }
                if (existing != null) {
                    if (existing.boundStreamId == streamId) return existing.also { broadcasts.put(account.account.id, it) }
                    // 直播中不能改綁（liveBroadcastBindingNotAllowed）；只有還沒開始的才重綁
                    if (existing.lifeCycleStatus in BINDABLE_STATES) {
                        val bound = authed(account) { api.bind(it, existing.id, streamId) } ?: return null
                        if (bound.ok) return existing.also { broadcasts.put(account.account.id, it) }
                    }
                }
            }
        }
        val title = account.title ?: defaultTitle(account.account.displayName)
        val insert = authed(account) { api.insertBroadcast(it, title, PRIVACY_DEFAULT, clock()) } ?: return null
        if (!insert.ok) return null
        val created = AuthJson.parseObject(insert.body)?.let(YouTubeApi::parseBroadcast) ?: return null
        val bound = authed(account) { api.bind(it, created.id, streamId) } ?: return null
        if (!bound.ok) return null
        store.update(account.account.id) { it.copy(broadcastId = created.id) }
        broadcasts.put(account.account.id, created)
        viewers.invalidate(account.account.id)
        return created
    }

    // ---- 標題與觀看人數 ----

    override suspend fun broadcastInfo(accountId: String): BroadcastInfo? = withContext(io) {
        val account = store.find(accountId)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withContext null
        val live = currentBroadcast(account)
        BroadcastInfo(title = live?.title ?: account.title, category = null)
    }

    override suspend fun updateBroadcast(accountId: String, title: String?, categoryId: String?): Boolean = withContext(io) {
        val newTitle = title?.trim()?.takeIf { it.isNotEmpty() }?.take(YouTubeApi.TITLE_MAX)
            // 分類在 YouTube 做不到；只帶分類時當作成功，畫面不用為了 YouTube 特判
            ?: return@withContext true
        val account = store.find(accountId)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withContext false
        // 先記下來：還沒有 broadcast 時，下一次開播建 broadcast 就用這個標題
        store.update(accountId) { it.copy(title = newTitle) }
        val live = currentBroadcast(account, fresh = true) ?: return@withContext true
        val reply = authed(account) { api.updateTitle(it, live, newTitle) } ?: return@withContext false
        broadcasts.invalidate(accountId)
        reply.ok
    }

    override suspend fun searchCategories(accountId: String, query: String): List<BroadcastCategory> = emptyList()

    override suspend fun viewerCount(accountId: String): Int? = withContext(io) {
        viewers.get(accountId)?.let { return@withContext it.value }
        val account = store.find(accountId)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withContext null
        val videoId = account.broadcastId ?: return@withContext null
        val reply = authed(account) { api.liveDetails(it, videoId) } ?: return@withContext null
        if (!reply.ok) return@withContext null
        YouTubeApi.parseConcurrentViewers(reply.body).also { viewers.put(accountId, it) }
    }

    override suspend fun credentials(accountId: String): PlatformCredentials? = withContext(io) {
        val account = store.find(accountId)?.takeIf { it.account.platformId == PLATFORM_ID } ?: return@withContext null
        val secrets = store.secrets(accountId) ?: return@withContext null
        val token = token(account, stale = null) ?: return@withContext null
        PlatformCredentials(
            clientId = secrets.clientId,
            accessToken = token,
            channelId = account.remoteUserId,
            channelLogin = null,
        )
    }

    /** 目前還能用的 broadcast（沒有或已經播完回 null）。快取 [INFO_TTL_MS]，[fresh] 時強制重查。 */
    private suspend fun currentBroadcast(account: StoredAccount, fresh: Boolean = false): YouTubeApi.Broadcast? {
        val id = account.broadcastId ?: return null
        if (!fresh) broadcasts.get(account.account.id)?.let { hit -> return hit.value?.takeIf { it.id == id && it.reusable } }
        val reply = authed(account) { api.broadcastById(it, id) } ?: return null
        if (!reply.ok) return null
        val b = YouTubeApi.parseBroadcasts(reply.body).firstOrNull()
        broadcasts.put(account.account.id, b)
        return b?.takeIf { it.reusable }
    }

    // ---- token ----

    /** 帶 token 呼叫一次；401 時清掉 GMS 快取、重新靜默授權再試一次。 */
    private suspend fun authed(account: StoredAccount, call: suspend (String) -> HttpReply?): HttpReply? {
        val first = token(account, stale = null) ?: return null
        val reply = call(first) ?: return null
        if (reply.code != 401) return reply
        val second = token(account, stale = first) ?: return null
        return call(second)
    }

    private suspend fun token(account: StoredAccount, stale: String?): String? {
        val id = account.account.id
        val cached = tokens[id]
        if (cached != null && cached.token != stale && clock() - cached.atMs < TOKEN_TTL_MS) return cached.token
        if (stale != null) {
            tokens.remove(id)
            authorizer.clearToken(stale)
        }
        val secrets = store.secrets(id) ?: return null
        return when (val auth = authorizer.authorize(account = secrets.googleAccount, selectAccount = false)) {
            is GoogleAuth.Granted -> auth.accessToken.also { tokens[id] = CachedToken(it, clock()) }
            // 授權被使用者撤銷、帳號從手機移除：背景裡沒辦法跳畫面，回 null，畫面會請他重新登入
            is GoogleAuth.NeedsUser, GoogleAuth.Cancelled, is GoogleAuth.Failed -> null
        }
    }

    companion object {
        const val PLATFORM_ID = "youtube"

        /** 對應 `strings_live_auth.xml`。 */
        const val DETAIL_NOT_ENABLED = "live_auth_youtube_not_enabled"
        const val DETAIL_BLOCKED = "live_auth_youtube_blocked"
        const val DETAIL_NO_CHANNEL = "live_auth_youtube_no_channel"

        /**
         * 新建 broadcast 的隱私狀態。一鍵開播的預期是「開了別人就看得到」，跟 Twitch 一致用 public；
         * 契約沒有地方讓使用者選，要改成可選時在這裡接設定。
         */
        const val PRIVACY_DEFAULT = "public"

        /** 還沒開始的狀態才能改綁 stream。 */
        private val BINDABLE_STATES = setOf("created", "ready")

        /** GIS 的 access token 一小時，提早 10 分鐘換，避免直播中途剛好過期。 */
        internal const val TOKEN_TTL_MS = 50 * 60_000L
        internal const val VIEWER_TTL_MS = 60_000L
        internal const val INFO_TTL_MS = 60_000L

        /** YouTube 回的錯誤 reason → NotEligible 的說明 key；不是資格問題回 null。 */
        internal fun notEligibleDetail(reason: String?): String? = when (reason) {
            "liveStreamingNotEnabled", "insufficientLivePermissions" -> DETAIL_NOT_ENABLED
            "livePermissionBlocked" -> DETAIL_BLOCKED
            else -> null
        }
    }
}
