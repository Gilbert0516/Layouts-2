package com.dylan.remotepad.core.live.platform.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一鍵平台連接器的總入口（docs/28 §6.2）。
 *
 * Kick 沒有連接器：2026-11 Kick 的 OAuth 文件裡，授權碼換 token 與 refresh 都把 client_secret 列為必填，
 * 沒有公開客戶端或裝置碼流程；程式碼是 AGPL 公開的，藏不住 secret，照 docs/28 §6.2 退回貼金鑰。
 */
@Singleton
class DefaultPlatformConnectors internal constructor(
    override val all: List<PlatformConnector>,
) : PlatformConnectors {

    @Inject
    constructor(twitch: TwitchConnector, youtube: YouTubeConnector) : this(listOf(twitch, youtube))

    override fun forPlatform(platformId: String): PlatformConnector? = all.firstOrNull { it.platformId == platformId }

    /**
     * 看各連接器已載入的帳號清單。app 剛啟動、清單還沒從 DataStore 讀進來時可能回 null；
     * 開播那條路（`KeystoreDestinationStore.endpoint`）會再用目的地的 platformId 找一次，不靠這裡。
     */
    override fun forAccount(accountId: String): PlatformConnector? =
        all.firstOrNull { c -> c.accounts.value.any { it.id == accountId } }

    override fun dispatchRedirect(uri: String): Boolean = all.any { it.onRedirect(uri) }
}

/**
 * 把 [LoginChallenge] 變成要開的 Intent，給畫面用（docs/28 §4.2「跳瀏覽器授權，回來就好」）。
 *
 * - [LoginChallenge.DeviceCode]：開帶碼的網址（Twitch 的 activate 頁），沒有就開手動輸入的網址。
 * - [LoginChallenge.Browser]：YouTube 給的是本 app 的 `<applicationId>.liveauth://` 網址，這裡直接做成
 *   指名 [LiveAuthActivity] 的顯式 Intent，不經過瀏覽器的解析，也不會被 Custom Tabs 攔走。
 *   其他 https 網址照一般 ACTION_VIEW。
 *
 * 回 null 表示網址不合法（不是 https、也不是本 app 的回跳）。從非 Activity 的 context 開要自己加 NEW_TASK。
 */
object LoginChallengeIntents {

    fun intentFor(context: Context, challenge: LoginChallenge): Intent? {
        val url = when (challenge) {
            is LoginChallenge.DeviceCode -> challenge.verificationUriComplete ?: challenge.verificationUri
            is LoginChallenge.Browser -> challenge.authorizeUrl
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        if (uri.scheme == context.packageName + LiveAuthActivity.SCHEME_SUFFIX) {
            return Intent(context, LiveAuthActivity::class.java).setData(uri)
        }
        if (uri.scheme != "https") return null
        return Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    /** 這個挑戰要不要用 Custom Tabs 開（只有真的網頁才要；本 app 的回跳網址用 [intentFor] 的顯式 Intent）。 */
    fun isWebPage(challenge: LoginChallenge): Boolean {
        val url = when (challenge) {
            is LoginChallenge.DeviceCode -> challenge.verificationUriComplete ?: challenge.verificationUri
            is LoginChallenge.Browser -> challenge.authorizeUrl
        }
        return url.startsWith("https://")
    }
}
