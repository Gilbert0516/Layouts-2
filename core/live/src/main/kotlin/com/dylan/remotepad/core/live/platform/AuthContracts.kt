package com.dylan.remotepad.core.live.platform

import com.dylan.remotepad.core.live.output.StreamEndpoint
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * 一鍵登入開播的契約（docs/28 §6.2）。
 *
 * 程式碼是公開的，藏不住 client secret，所以只接不需要 secret 的授權流程：
 * Twitch 的 Device Code Flow、YouTube 的安裝型應用（PKCE＋自訂 scheme 回跳）。
 * client id 從 Remote Config 來；沒設定時該平台的連接器 [PlatformConnector.available] 為 false，
 * 畫面退回貼金鑰的做法。
 */

/** 使用者綁定的一個平台帳號。token 不在這裡，在連接器背後的保管庫（Keystore 加密）。 */
@Serializable
data class PlatformAccount(
    /** 本機產生的穩定代號，`LiveDestination.accountId` 指到這裡。 */
    val id: String,
    val platformId: String,
    /** 頻道名，顯示用。不進 log、不進埋點。 */
    val displayName: String,
    val avatarUrl: String? = null,
)

/** 登入要使用者做的事。 */
sealed interface LoginChallenge {

    /**
     * 裝置碼（Twitch）：請使用者開 [verificationUri] 輸入 [userCode]，或直接開 [verificationUriComplete]。
     * 畫面顯示碼與「打開」按鈕，同時呼叫 [PlatformConnector.awaitLogin] 等結果。
     */
    data class DeviceCode(
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String?,
        val expiresInSec: Int,
    ) : LoginChallenge

    /** 瀏覽器授權（YouTube）：用 Custom Tabs 開 [authorizeUrl]，授權完由 app 的回跳 Activity 交回結果。 */
    data class Browser(val authorizeUrl: String) : LoginChallenge
}

sealed interface LoginResult {
    data class Success(val account: PlatformAccount) : LoginResult

    /** 使用者取消或裝置碼過期。 */
    data object Cancelled : LoginResult

    /** 帳號沒有直播資格（YouTube 還沒啟用直播、Twitch 沒開兩步驟驗證拿不到金鑰等）。 */
    data class NotEligible(val detailKey: String?) : LoginResult

    data class Failed(val reason: String) : LoginResult
}

/** 直播分類（遊戲）。 */
data class BroadcastCategory(val id: String, val name: String, val imageUrl: String? = null)

/** 平台上的直播資訊。 */
data class BroadcastInfo(val title: String?, val category: BroadcastCategory?)

/**
 * 一個一鍵平台的連接器。所有 suspend 方法自己切到 IO，可以從主執行緒呼叫。
 * 網路錯誤一律回傳結果或 null，不往外丟例外。
 */
interface PlatformConnector {

    /** 對應 `PlatformEntry.id`（`twitch`、`youtube`）。 */
    val platformId: String

    /** client id 設定了沒有；false 時畫面不顯示這個平台的登入入口。 */
    val available: Boolean

    /** 這個平台已登入的帳號。 */
    val accounts: StateFlow<List<PlatformAccount>>

    /** 開始登入，回傳要使用者做的事；起不來回 null。 */
    suspend fun beginLogin(): LoginChallenge?

    /** 等登入完成（裝置碼輪詢，或等瀏覽器回跳）。協程被取消就是使用者取消。 */
    suspend fun awaitLogin(): LoginResult

    /** 瀏覽器回跳的網址交給這裡（由 app 的回跳 Activity 呼叫）。不是這個平台的回跳回 false。 */
    fun onRedirect(uri: String): Boolean

    suspend fun logout(accountId: String)

    /**
     * 取推流位址與金鑰（每次開播前呼叫，token 過期會自己更新）。
     * 拿不到（被撤銷授權、沒有直播資格）回 null。
     */
    suspend fun resolveEndpoint(accountId: String): StreamEndpoint?

    suspend fun broadcastInfo(accountId: String): BroadcastInfo?

    /** 改標題與分類；null 的欄位不動。 */
    suspend fun updateBroadcast(accountId: String, title: String?, categoryId: String?): Boolean

    suspend fun searchCategories(accountId: String, query: String): List<BroadcastCategory>

    /** 目前觀看人數；沒在直播或平台不提供回 null。 */
    suspend fun viewerCount(accountId: String): Int?

    /** 給聊天室用的存取憑證；拿不到回 null。 */
    suspend fun credentials(accountId: String): PlatformCredentials?
}

/** 聊天室連線要用的東西。不可以進 log。 */
class PlatformCredentials(
    val clientId: String,
    val accessToken: String,
    /** 平台上的使用者或頻道 id。 */
    val channelId: String,
    val channelLogin: String?,
) {
    override fun toString(): String = "PlatformCredentials(***)"
}

/** 所有連接器的入口。 */
interface PlatformConnectors {
    val all: List<PlatformConnector>
    fun forPlatform(platformId: String): PlatformConnector?

    /** 哪個連接器擁有這個帳號。 */
    fun forAccount(accountId: String): PlatformConnector?

    /** 把瀏覽器回跳的網址分給對的連接器。 */
    fun dispatchRedirect(uri: String): Boolean
}
