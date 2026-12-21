package com.dylan.remotepad.core.net.psn

import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * PSN 帳號相關常數（02 §3.6）。登入頁與 redirect 都是官方端點；
 * client id／secret 為官方 Windows Remote Play 客戶端所用，第三方客戶端一律沿用（02 §15 已列為風險）。
 */
object PsnConstants {
    const val CLIENT_ID: String = "ba495a24-818c-472b-b12d-ff231c1b5745"
    const val CLIENT_SECRET: String = "mvaiZkRsAsI1IBkY"
    const val REDIRECT_URL: String = "https://remoteplay.dl.playstation.net/remoteplay/redirect"
    const val TOKEN_URL: String = "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/token"
    const val SCOPE: String =
        "psn:clientapp referenceDataService:countryConfig.read " +
            "pushNotification:webSocket.desktop.connect sessionManager:remotePlaySession.system.update"

    /** Online ID 公開查詢端點（路徑 C），回傳 JSON 的 `encoded_id` 即 Account ID。 */
    const val ONLINE_ID_LOOKUP_URL: String = "https://psn.flipscreen.games/search.php?username="

    /**
     * 授權頁網址。`prompt=always` 讓每次都重新登入，避免拿到上一個帳號。
     *
     * [duid] 是**必要**參數，不是可選的：PSN 在授權當下就把它綁進 access token，
     * 而遠端連線的打洞要求 token 從一開始就帶著它（`holepunch.h:185`），事後補不了。
     * 參數順序對照 chiaki-ng 的 `scripts/holepunch/holepunch-go/psn-holepunch-token.go:41`，
     * `duid` 緊接在 `scope` 之後。
     */
    fun loginUrl(duid: String, locale: String = "en_US"): String =
        "https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize" +
            "?service_entity=urn:service-entity:psn&response_type=code" +
            "&client_id=$CLIENT_ID" +
            "&redirect_uri=$REDIRECT_URL" +
            "&scope=${SCOPE.replace(" ", "%20")}" +
            "&duid=$duid" +
            "&request_locale=$locale&ui=pr&service_logo=ps&layout_type=popup" +
            "&smcid=remoteplay&prompt=always&PlatformPrivacyWs1=minimal&"
}

/** 純函式：Account ID 與 redirect 網址的轉換，可在 JVM 單測。 */
object PsnAccount {

    /** `user_id` → 8 bytes little-endian → Base64（02 §3.2）。 */
    fun accountIdFromUserId(userId: Long): String {
        val bytes = ByteBuffer.allocate(Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(userId).array()
        return Base64.getEncoder().encodeToString(bytes)
    }

    /** 從使用者貼回的網址（或整段文字）取出 `code`；找不到回 null。 */
    fun extractCode(text: String): String? {
        val trimmed = text.trim()
        val candidate = Regex("""https?://\S+""").find(trimmed)?.value ?: trimmed
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val query = uri.rawQuery ?: return null
        return query.split('&')
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
            .firstOrNull { it.first == "code" && it.second.isNotBlank() }
            ?.second
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }

    /** 是否已經跳轉到官方 redirect 頁（WebView 攔截用）。 */
    fun isRedirectUrl(url: String): Boolean = url.startsWith(PsnConstants.REDIRECT_URL)
}

/** OAuth 換到的 token。 */
data class PsnTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtMillis: Long?,
)

/** 由 token 查到的帳號資訊。 */
data class PsnAccountInfo(
    val userId: Long,
    val onlineId: String?,
) {
    val accountId: String get() = PsnAccount.accountIdFromUserId(userId)
}

/**
 * PSN 網路操作失敗。
 *
 * @param status HTTP 狀態碼；只有 HTTP 與 EXPIRED 這兩種 kind 會帶值。
 */
class PsnException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
    val status: Int? = null,
) : Exception(message, cause) {
    enum class Kind {
        NETWORK,
        HTTP,
        PARSE,
        NOT_FOUND,

        /**
         * 授權碼過期或已被用過。
         *
         * PSN 的授權碼是一次性且短效的，回 400；這條要跟一般 HTTP 失敗分開，
         * 因為使用者的下一步完全不同：重開登入頁拿一組新碼，而不是檢查網路或回報問題。
         */
        EXPIRED,
    }
}
