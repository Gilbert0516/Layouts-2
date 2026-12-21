package com.dylan.remotepad.core.live.platform.auth

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * YouTube Data API v3 的直播呼叫（2026-11-16 對照 developers.google.com/youtube/v3/live）。
 *
 * 配額（determine_quota_cost，2026-11 版）：liveBroadcasts 與 liveStreams 的 list／insert／update／bind
 * 現在都是 1 單位，videos.list 1、videos.update 50；整個專案每天 10,000 單位，所有使用者共用。
 * 所以 [YouTubeConnector] 會快取 stream 與 broadcast 的 id、觀看人數 60 秒才問一次，也不用 videos.update。
 *
 * 只組請求與解析，token 由呼叫端給。解析函式是純函式，JVM 單測直接餵 JSON。
 */
internal class YouTubeApi(
    private val http: AuthHttp,
    private val apiBase: HttpUrl = API_BASE.toHttpUrl(),
    private val userInfoUrl: HttpUrl = USERINFO_URL.toHttpUrl(),
) {

    class LiveStream(
        val id: String,
        val title: String?,
        val reusable: Boolean,
        val ingestionType: String?,
        val streamName: String?,
        val rtmpUrl: String?,
        val rtmpsUrl: String?,
    ) {
        /** 優先 RTMPS（金鑰在路上不是明文）；沒有才用 RTMP。 */
        val ingestUrl: String? get() = rtmpsUrl?.takeIf { it.isNotBlank() } ?: rtmpUrl?.takeIf { it.isNotBlank() }

        override fun toString(): String = "LiveStream(id=$id, ***)"
    }

    class Broadcast(
        val id: String,
        val title: String?,
        val lifeCycleStatus: String?,
        val boundStreamId: String?,
        /** update 時要原樣帶回去的 snippet 欄位（不帶就會被清掉）。 */
        val snippet: JsonObject?,
    ) {
        /** 還能往裡面推流的狀態；complete／revoked 之後要建新的。 */
        val reusable: Boolean get() = lifeCycleStatus in REUSABLE_STATES
    }

    class Channel(val id: String, val title: String, val avatarUrl: String?)

    // ---- 帳號 ----

    suspend fun userInfoEmail(token: String): String? {
        val reply = http.send(Request.Builder().url(userInfoUrl).bearer(token).get().build()) ?: return null
        if (!reply.ok) return null
        return AuthJson.parseObject(reply.body)?.str("email")?.takeIf { it.contains('@') }
    }

    suspend fun myChannel(token: String): HttpReply? =
        get(token, "channels") {
            addQueryParameter("part", "snippet")
            addQueryParameter("mine", "true")
        }

    // ---- liveStreams ----

    suspend fun streamById(token: String, id: String): HttpReply? =
        get(token, "liveStreams") {
            addQueryParameter("part", STREAM_PARTS)
            addQueryParameter("id", id)
        }

    suspend fun myStreams(token: String): HttpReply? =
        get(token, "liveStreams") {
            addQueryParameter("part", STREAM_PARTS)
            addQueryParameter("mine", "true")
            addQueryParameter("maxResults", "50")
        }

    suspend fun insertStream(token: String): HttpReply? =
        post(token, "liveStreams", { addQueryParameter("part", STREAM_PARTS) }, streamInsertBody())

    // ---- liveBroadcasts ----

    /** 登入時用來判斷「這個帳號能不能直播」：沒啟用直播的帳號會回 403 liveStreamingNotEnabled。 */
    suspend fun probeBroadcasts(token: String): HttpReply? =
        get(token, "liveBroadcasts") {
            addQueryParameter("part", "id")
            addQueryParameter("mine", "true")
            addQueryParameter("broadcastType", "all")
            addQueryParameter("maxResults", "1")
        }

    suspend fun broadcastById(token: String, id: String): HttpReply? =
        get(token, "liveBroadcasts") {
            addQueryParameter("part", BROADCAST_PARTS)
            addQueryParameter("id", id)
        }

    suspend fun insertBroadcast(token: String, title: String, privacy: String, nowMs: Long): HttpReply? =
        post(token, "liveBroadcasts", { addQueryParameter("part", BROADCAST_PARTS) }, broadcastInsertBody(title, privacy, nowMs))

    suspend fun bind(token: String, broadcastId: String, streamId: String): HttpReply? =
        post(
            token,
            "liveBroadcasts/bind",
            {
                addQueryParameter("id", broadcastId)
                addQueryParameter("part", "id,contentDetails")
                addQueryParameter("streamId", streamId)
            },
            null,
        )

    /** 只改 snippet（`part=snippet`）：contentDetails、status 不在 part 裡就不會被動到。 */
    suspend fun updateTitle(token: String, broadcast: Broadcast, title: String): HttpReply? {
        val body = titleUpdateBody(broadcast, title) ?: return null
        return http.send(
            Request.Builder()
                .url(apiBase.newBuilder().addPathSegment("liveBroadcasts").addQueryParameter("part", "snippet").build())
                .bearer(token)
                .put(AuthJson.body(body))
                .build(),
        )
    }

    suspend fun liveDetails(token: String, videoId: String): HttpReply? =
        get(token, "videos") {
            addQueryParameter("part", "liveStreamingDetails")
            addQueryParameter("id", videoId)
        }

    private suspend fun get(token: String, path: String, query: HttpUrl.Builder.() -> Unit): HttpReply? =
        http.send(Request.Builder().url(apiBase.newBuilder().addPathSegments(path).apply(query).build()).bearer(token).get().build())

    private suspend fun post(token: String, path: String, query: HttpUrl.Builder.() -> Unit, body: JsonObject?): HttpReply? =
        http.send(
            Request.Builder()
                .url(apiBase.newBuilder().addPathSegments(path).apply(query).build())
                .bearer(token)
                .post(AuthJson.body(body ?: JsonObject(emptyMap())))
                .build(),
        )

    private fun Request.Builder.bearer(token: String) = header("Authorization", "Bearer $token")

    companion object {
        const val API_BASE = "https://www.googleapis.com/youtube/v3/"
        const val USERINFO_URL = "https://www.googleapis.com/oauth2/v3/userinfo"

        private const val STREAM_PARTS = "id,snippet,cdn,contentDetails,status"
        private const val BROADCAST_PARTS = "id,snippet,status,contentDetails"

        /** 我們建的那一條可重用 stream 的名字；使用者在 YouTube Studio 的串流金鑰清單會看到它。 */
        const val STREAM_TITLE = "Relaypad"

        val REUSABLE_STATES = setOf("created", "ready", "testStarting", "testing", "liveStarting", "live")

        /**
         * 可重用、RTMP、解析度與幀率都 variable（兩個都要是 variable 才合法）：碼率與畫質由 app 這邊決定，
         * 降級階梯換檔時不用改 YouTube 這邊的設定（docs/28 §8.2）。
         */
        fun streamInsertBody(): JsonObject = buildJsonObject {
            putJsonObject("snippet") { put("title", STREAM_TITLE) }
            putJsonObject("cdn") {
                put("ingestionType", "rtmp")
                put("resolution", "variable")
                put("frameRate", "variable")
            }
            putJsonObject("contentDetails") { put("isReusable", true) }
        }

        /**
         * 推流一到就自動開播、停了就自動結束（brief：一鍵開播不要使用者再進 Studio 按「開始直播」）。
         * monitorStream 關掉：開著時 broadcast 會停在 testing 等人手動切 live。
         * 「為兒童打造」不在這裡宣告，沿用頻道的預設（那是使用者對 COPPA 的聲明，app 不能替他填）。
         * scheduledStartTime 必填且要「接近現在」，給現在時刻即可（開播時間以實際推流為準）。
         */
        fun broadcastInsertBody(title: String, privacy: String, nowMs: Long): JsonObject = buildJsonObject {
            putJsonObject("snippet") {
                put("title", title.take(TITLE_MAX))
                put("scheduledStartTime", rfc3339(nowMs))
            }
            putJsonObject("status") { put("privacyStatus", privacy) }
            putJsonObject("contentDetails") {
                put("enableAutoStart", true)
                put("enableAutoStop", true)
                put("enableDvr", true)
                putJsonObject("monitorStream") {
                    put("enableMonitorStream", false)
                    put("broadcastStreamDelayMs", 0)
                }
            }
        }

        /**
         * `liveBroadcasts.update` 會把沒帶的可變欄位清掉，所以 snippet 要把描述、預定時間、分類原樣帶回去，
         * 只換標題。scheduledStartTime 是必填，舊資料裡沒有就沒辦法改（回 null）。
         */
        fun titleUpdateBody(broadcast: Broadcast, title: String): JsonObject? {
            val old = broadcast.snippet ?: return null
            val start = old.str("scheduledStartTime") ?: return null
            return buildJsonObject {
                put("id", broadcast.id)
                putJsonObject("snippet") {
                    put("title", title.take(TITLE_MAX))
                    put("scheduledStartTime", start)
                    old.str("description")?.let { put("description", it) }
                    old.str("scheduledEndTime")?.let { put("scheduledEndTime", it) }
                    old.str("categoryId")?.let { put("categoryId", it) }
                }
            }
        }

        fun rfc3339(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

        /** Google API 錯誤的 reason：`{"error":{"code":403,"errors":[{"reason":"liveStreamingNotEnabled"}]}}`。 */
        fun errorReason(body: String): String? {
            val error = AuthJson.parseObject(body)?.obj("error") ?: return null
            return error.arr("errors")?.objects()?.firstNotNullOfOrNull { it.str("reason") }
                ?: error.arr("details")?.objects()?.firstNotNullOfOrNull { it.str("reason") }
                ?: error.str("status")
        }

        fun parseChannel(body: String): Channel? {
            val item = AuthJson.parseObject(body)?.arr("items")?.objects()?.firstOrNull() ?: return null
            val id = item.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val snippet = item.obj("snippet")
            val thumbs = snippet?.obj("thumbnails")
            val avatar = listOf("medium", "default", "high").firstNotNullOfOrNull { thumbs?.obj(it)?.str("url") }
            return Channel(
                id = id,
                title = snippet?.str("title")?.takeIf { it.isNotBlank() } ?: "YouTube",
                avatarUrl = avatar?.takeIf { it.startsWith("https://") },
            )
        }

        fun parseStreams(body: String): List<LiveStream> =
            AuthJson.parseObject(body)?.arr("items")?.objects().orEmpty().mapNotNull(::parseStream)

        fun parseStream(item: JsonObject): LiveStream? {
            val id = item.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val cdn = item.obj("cdn")
            val info = cdn?.obj("ingestionInfo")
            return LiveStream(
                id = id,
                title = item.obj("snippet")?.str("title"),
                reusable = item.obj("contentDetails")?.bool("isReusable") == true,
                ingestionType = cdn?.str("ingestionType"),
                streamName = info?.str("streamName")?.takeIf { it.isNotBlank() },
                rtmpUrl = info?.str("ingestionAddress")?.takeIf { it.startsWith("rtmp://") },
                rtmpsUrl = info?.str("rtmpsIngestionAddress")?.takeIf { it.startsWith("rtmps://") },
            )
        }

        fun parseBroadcasts(body: String): List<Broadcast> =
            AuthJson.parseObject(body)?.arr("items")?.objects().orEmpty().mapNotNull(::parseBroadcast)

        fun parseBroadcast(item: JsonObject): Broadcast? {
            val id = item.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val snippet = item.obj("snippet")
            return Broadcast(
                id = id,
                title = snippet?.str("title"),
                lifeCycleStatus = item.obj("status")?.str("lifeCycleStatus"),
                boundStreamId = item.obj("contentDetails")?.str("boundStreamId")?.takeIf { it.isNotBlank() },
                snippet = snippet,
            )
        }

        /** `liveStreamingDetails.concurrentViewers` 是字串型的整數，只在直播中出現。 */
        fun parseConcurrentViewers(body: String): Int? =
            AuthJson.parseObject(body)?.arr("items")?.objects()?.firstOrNull()
                ?.obj("liveStreamingDetails")?.long("concurrentViewers")
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt()

        const val TITLE_MAX = 100
    }
}
