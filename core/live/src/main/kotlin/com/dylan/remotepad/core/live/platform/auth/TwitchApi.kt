package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.live.platform.BroadcastCategory
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * Twitch 的 OAuth 與 Helix 呼叫（2026-11-16 對照 dev.twitch.tv 文件）。
 *
 * - 授權：Device Code Grant Flow，公開客戶端不送 client_secret
 *   （`POST id.twitch.tv/oauth2/device` → 輪詢 `POST oauth2/token`；refresh 一樣不送 secret）。
 * - Helix 每個呼叫都要 `Authorization: Bearer` 加 `Client-Id`，而且 Client-Id 必須是發 token 的那個。
 *
 * 這裡只組請求、解析回應，不管 token 從哪來、什麼時候 refresh（那是 [TwitchConnector] 的事）。
 * 解析函式都是純函式，JVM 單測直接餵 JSON 字串。
 */
internal class TwitchApi(
    private val http: AuthHttp,
    private val idBase: HttpUrl = ID_BASE.toHttpUrl(),
    private val helixBase: HttpUrl = HELIX_BASE.toHttpUrl(),
) {

    class DeviceStart(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val intervalSec: Int,
        val expiresInSec: Int,
    ) {
        override fun toString(): String = "DeviceStart(***)"
    }

    class User(val id: String, val login: String, val displayName: String, val avatarUrl: String?)

    class Channel(val title: String?, val gameId: String?, val gameName: String?)

    // ---- OAuth ----

    suspend fun startDevice(clientId: String, scopes: List<String>): DeviceStart? {
        val reply = http.send(
            Request.Builder()
                .url(idBase.newBuilder().addPathSegments("oauth2/device").build())
                .post(AuthJson.form("client_id" to clientId, "scopes" to scopes.joinToString(" ")))
                .build(),
        ) ?: return null
        if (!reply.ok) return null
        return parseDeviceStart(reply.body)
    }

    suspend fun pollDevice(clientId: String, deviceCode: String, scopes: List<String>): DevicePoll {
        val joined = scopes.joinToString(" ")
        val reply = http.send(
            Request.Builder()
                .url(idBase.newBuilder().addPathSegments("oauth2/token").build())
                .post(
                    AuthJson.form(
                        "client_id" to clientId,
                        // 文件的參數表寫 scopes、範例寫 scope，兩個都送；多的那個伺服器會忽略
                        "scopes" to joined,
                        "scope" to joined,
                        "device_code" to deviceCode,
                        "grant_type" to DEVICE_GRANT,
                    ),
                )
                .build(),
        ) ?: return DevicePoll.Transient
        return classifyDevicePoll(reply.code, reply.body)
    }

    /** refresh 結果：成功、refresh token 已失效（要重新登入）、暫時性失敗。 */
    sealed interface Refresh {
        class Ok(val tokens: OAuthTokens) : Refresh
        data object Invalid : Refresh
        data object Transient : Refresh
    }

    suspend fun refresh(clientId: String, refreshToken: String): Refresh {
        val reply = http.send(
            Request.Builder()
                .url(idBase.newBuilder().addPathSegments("oauth2/token").build())
                .post(
                    AuthJson.form(
                        "client_id" to clientId,
                        "grant_type" to "refresh_token",
                        "refresh_token" to refreshToken,
                    ),
                )
                .build(),
        ) ?: return Refresh.Transient
        return when {
            reply.ok -> parseTokens(reply.body)?.let { Refresh.Ok(it) } ?: Refresh.Transient
            // 400 Invalid refresh token（用過或過期，公開客戶端 30 天）、401 授權被撤銷：只能重新登入
            reply.code == 400 || reply.code == 401 -> Refresh.Invalid
            else -> Refresh.Transient
        }
    }

    /** `GET oauth2/validate`：Twitch 要求維持登入的 app 每小時驗一次。回 HTTP 狀態碼，網路錯誤回 null。 */
    suspend fun validate(accessToken: String): Int? = http.send(
        Request.Builder()
            .url(idBase.newBuilder().addPathSegments("oauth2/validate").build())
            .header("Authorization", "OAuth $accessToken")
            .get()
            .build(),
    )?.code

    suspend fun revoke(clientId: String, accessToken: String) {
        http.send(
            Request.Builder()
                .url(idBase.newBuilder().addPathSegments("oauth2/revoke").build())
                .post(AuthJson.form("client_id" to clientId, "token" to accessToken))
                .build(),
        )
    }

    // ---- Helix ----

    suspend fun getUser(auth: HelixAuth): HttpReply? = helixGet(auth, "users")

    /** `GET streams/key`（`channel:read:stream_key`）。403 是「帳號還不能開播」。 */
    suspend fun getStreamKey(auth: HelixAuth, broadcasterId: String): HttpReply? =
        helixGet(auth, "streams/key") { addQueryParameter("broadcaster_id", broadcasterId) }

    suspend fun getChannel(auth: HelixAuth, broadcasterId: String): HttpReply? =
        helixGet(auth, "channels") { addQueryParameter("broadcaster_id", broadcasterId) }

    /** `PATCH channels`（`channel:manage:broadcast`），成功是 204。 */
    suspend fun patchChannel(auth: HelixAuth, broadcasterId: String, title: String?, gameId: String?): HttpReply? =
        http.send(
            helixRequest(auth, "channels") { addQueryParameter("broadcaster_id", broadcasterId) }
                .patch(AuthJson.body(patchBody(title, gameId)))
                .build(),
        )

    suspend fun searchCategories(auth: HelixAuth, query: String, first: Int): HttpReply? =
        helixGet(auth, "search/categories") {
            addQueryParameter("query", query)
            addQueryParameter("first", first.coerceIn(1, 100).toString())
        }

    suspend fun getStreams(auth: HelixAuth, userId: String): HttpReply? =
        helixGet(auth, "streams") {
            addQueryParameter("user_id", userId)
            addQueryParameter("type", "live")
        }

    private suspend fun helixGet(
        auth: HelixAuth,
        path: String,
        query: HttpUrl.Builder.() -> Unit = {},
    ): HttpReply? = http.send(helixRequest(auth, path, query).get().build())

    private fun helixRequest(auth: HelixAuth, path: String, query: HttpUrl.Builder.() -> Unit = {}): Request.Builder =
        Request.Builder()
            .url(helixBase.newBuilder().addPathSegments(path).apply(query).build())
            .header("Authorization", "Bearer ${auth.accessToken}")
            .header("Client-Id", auth.clientId)

    /** Helix 請求要的兩樣東西。 */
    class HelixAuth(val clientId: String, val accessToken: String) {
        override fun toString(): String = "HelixAuth(***)"
    }

    companion object {
        const val ID_BASE = "https://id.twitch.tv/"
        const val HELIX_BASE = "https://api.twitch.tv/helix/"
        const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

        /**
         * 一次要齊開播與聊天室要的權限（聊天那一批用同一把 token，docs/28 L7）：
         * - `channel:read:stream_key`：取串流金鑰
         * - `channel:manage:broadcast`：改標題與分類
         * - `user:read:chat`、`user:write:chat`：EventSub 收聊天（含 chat notification 裡的訂閱與 raid）、Helix 發言
         * - `moderator:manage:chat_messages`、`moderator:manage:banned_users`：刪訊息、禁言與封鎖
         * - `moderator:read:followers`：EventSub channel.follow v2
         * - `channel:read:subscriptions`：EventSub channel.subscribe／subscription.gift／subscription.message
         * - `bits:read`：EventSub channel.cheer
         * channel.raid 不需要權限。聊天走 EventSub，不走 IRC，所以不要 `chat:read`、`chat:edit`：
         * 授權頁列的權限越少越好。
         */
        val SCOPES: List<String> = listOf(
            "channel:read:stream_key",
            "channel:manage:broadcast",
            "user:read:chat",
            "user:write:chat",
            "moderator:manage:chat_messages",
            "moderator:manage:banned_users",
            "moderator:read:followers",
            "channel:read:subscriptions",
            "bits:read",
        )

        fun parseDeviceStart(body: String): DeviceStart? {
            val o = AuthJson.parseObject(body) ?: return null
            val deviceCode = o.str("device_code")?.takeIf { it.isNotBlank() } ?: return null
            val userCode = o.str("user_code")?.takeIf { it.isNotBlank() } ?: return null
            val uri = o.str("verification_uri")?.takeIf { it.startsWith("https://") } ?: return null
            return DeviceStart(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUri = uri,
                intervalSec = o.int("interval") ?: 5,
                expiresInSec = o.int("expires_in") ?: 1800,
            )
        }

        fun parseTokens(body: String): OAuthTokens? {
            val o = AuthJson.parseObject(body) ?: return null
            val access = o.str("access_token")?.takeIf { it.isNotBlank() } ?: return null
            return OAuthTokens(
                accessToken = access,
                refreshToken = o.str("refresh_token")?.takeIf { it.isNotBlank() },
                expiresInSec = o.long("expires_in") ?: 0L,
                scopes = o["scope"].stringList(),
            )
        }

        /**
         * token 端點在裝置碼流程裡的回應分類。Twitch 的錯誤 body 是 `{"status":400,"message":"authorization_pending"}`，
         * 標準 RFC 8628 是 `{"error":"authorization_pending"}`，兩種都認。
         */
        fun classifyDevicePoll(code: Int, body: String): DevicePoll {
            if (code in 200..299) {
                return parseTokens(body)?.let { DevicePoll.Done(it) } ?: DevicePoll.Transient
            }
            if (code == 429) return DevicePoll.SlowDown
            if (code >= 500) return DevicePoll.Transient
            val o = AuthJson.parseObject(body)
            val message = listOfNotNull(o?.str("message"), o?.str("error")).joinToString(" ").lowercase()
            return when {
                "authorization_pending" in message -> DevicePoll.Pending
                "slow_down" in message -> DevicePoll.SlowDown
                "access_denied" in message || "denied" in message -> DevicePoll.Denied
                "expired" in message || "invalid device code" in message -> DevicePoll.Expired
                else -> DevicePoll.Fatal(message.ifBlank { "http_$code" }.take(80))
            }
        }

        fun parseUser(body: String): User? {
            val d = AuthJson.parseObject(body)?.arr("data")?.objects()?.firstOrNull() ?: return null
            val id = d.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val login = d.str("login").orEmpty()
            return User(
                id = id,
                login = login,
                displayName = d.str("display_name")?.takeIf { it.isNotBlank() } ?: login,
                avatarUrl = d.str("profile_image_url")?.takeIf { it.startsWith("https://") },
            )
        }

        fun parseStreamKey(body: String): String? =
            AuthJson.parseObject(body)?.arr("data")?.objects()?.firstOrNull()
                ?.str("stream_key")?.takeIf { it.isNotBlank() }

        fun parseChannel(body: String): Channel? {
            val d = AuthJson.parseObject(body)?.arr("data")?.objects()?.firstOrNull() ?: return null
            return Channel(
                title = d.str("title"),
                gameId = d.str("game_id")?.takeIf { it.isNotBlank() && it != "0" },
                gameName = d.str("game_name")?.takeIf { it.isNotBlank() },
            )
        }

        fun parseCategories(body: String): List<BroadcastCategory> =
            AuthJson.parseObject(body)?.arr("data")?.objects().orEmpty().mapNotNull { c ->
                val id = c.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = c.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BroadcastCategory(id = id, name = name, imageUrl = c.str("box_art_url")?.let(::boxArt))
            }

        /** Get Streams 的 viewer_count；沒在直播時 data 是空陣列。 */
        fun parseViewerCount(body: String): Int? =
            AuthJson.parseObject(body)?.arr("data")?.objects()?.firstOrNull()?.int("viewer_count")

        /**
         * box art 有兩種寫法：Get Games 回帶 `{width}x{height}` 的模板，搜尋回的是固定 52x72 的小圖。
         * 統一換成 144x192（清單一格約 48dp 寬，3x 螢幕剛好），模板跟固定尺寸都處理。
         */
        internal fun boxArt(url: String): String? {
            if (!url.startsWith("https://")) return null
            return url.replace("{width}", "144").replace("{height}", "192")
                .replace(Regex("-\\d+x\\d+(\\.\\w+)$"), "-144x192$1")
        }

        /** 錯誤 body 的 message，給 [com.dylan.remotepad.core.live.platform.LoginResult.Failed] 用。 */
        fun errorMessage(body: String): String? = AuthJson.parseObject(body)?.str("message")?.take(120)

        /** null 的欄位不送（Helix 的 PATCH 只改有帶的欄位；空字串標題會被 400 擋）。 */
        internal fun patchBody(title: String?, gameId: String?): JsonObject = buildJsonObject {
            title?.let { put("title", it) }
            gameId?.let { put("game_id", it) }
        }
    }
}
