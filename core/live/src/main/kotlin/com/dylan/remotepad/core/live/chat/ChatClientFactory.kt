package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.chat.di.LiveChatHttp
import com.dylan.remotepad.core.live.chat.net.OkHttpChatHttp
import com.dylan.remotepad.core.live.chat.net.OkHttpChatSocketFactory
import com.dylan.remotepad.core.live.chat.twitch.TwitchChatClient
import com.dylan.remotepad.core.live.chat.youtube.YouTubeChatClient
import com.dylan.remotepad.core.live.platform.PlatformConnector
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/** 依平台建聊天室 client。抽成介面讓總管的測試可以換假的。 */
internal interface ChatClientFactory {

    /** 這個平台現在有沒有聊天室可連（沒有 client、或被 Remote Config 關掉都算沒有）。 */
    fun supports(platformId: String): Boolean

    /** 每場直播建新的；回傳的 client 只用一次。不支援的平台回 null。 */
    fun create(platformId: String, accountId: String, connector: PlatformConnector): LiveChatClient?
}

@Singleton
internal class DefaultChatClientFactory @Inject constructor(
    @LiveChatHttp private val okHttp: OkHttpClient,
    private val remoteConfig: AppRemoteConfig,
    private val scheduler: ExecutorChatScheduler,
) : ChatClientFactory {

    private val http by lazy { OkHttpChatHttp(okHttp) }
    private val sockets by lazy { OkHttpChatSocketFactory(okHttp) }

    override fun supports(platformId: String): Boolean = when (platformId) {
        TWITCH -> true
        // 配額太小（docs/28 §10）：遠端打開才有
        YOUTUBE -> remoteFlag(RemoteConfigKeys.LIVE_YOUTUBE_CHAT_ENABLED, RemoteConfigKeys.LIVE_YOUTUBE_CHAT_ENABLED_DEFAULT)
        else -> false
    }

    override fun create(platformId: String, accountId: String, connector: PlatformConnector): LiveChatClient? {
        if (!supports(platformId)) return null
        return when (platformId) {
            TWITCH -> TwitchChatClient(accountId, connector, http, sockets, scheduler, ChatLog.ANDROID)
            YOUTUBE -> YouTubeChatClient(accountId, connector, http, ChatLog.ANDROID)
            else -> null
        }
    }

    private fun remoteFlag(key: String, default: Boolean): Boolean = try {
        remoteConfig.boolean(key, default)
    } catch (_: Exception) {
        default
    }

    private companion object {
        const val TWITCH = "twitch"
        const val YOUTUBE = "youtube"
    }
}
