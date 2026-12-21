package com.dylan.remotepad.core.live.chat.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dylan.remotepad.core.live.chat.ChatClientFactory
import com.dylan.remotepad.core.live.chat.ChatPrefsStore
import com.dylan.remotepad.core.live.chat.DefaultChatClientFactory
import com.dylan.remotepad.core.live.chat.ExecutorChatScheduler
import com.dylan.remotepad.core.live.chat.LiveChatHub
import com.dylan.remotepad.core.live.chat.LiveChatHubImpl
import com.dylan.remotepad.core.live.engine.OverlayFeed
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** 聊天室自己的 OkHttpClient（Helix、YouTube API 與 EventSub WebSocket 共用一個連線池）。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LiveChatHttp

/** 聊天室設定（條款、朗讀、封鎖名單）的 DataStore。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LiveChatPrefs

/**
 * 聊天室的接線（docs/28 L7）。總管同時是面板用的 [LiveChatHub] 與引擎用的 [OverlayFeed]
 * （引擎的 `Set<OverlayFeed>` 在 `LiveEngineModule` 用 @Multibinds 宣告，這裡貢獻一個元素）。
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class LiveChatModule {

    @Binds
    @Singleton
    abstract fun bindHub(impl: LiveChatHubImpl): LiveChatHub

    @Binds
    @IntoSet
    abstract fun bindOverlayFeed(impl: LiveChatHubImpl): OverlayFeed

    @Binds
    abstract fun bindClientFactory(impl: DefaultChatClientFactory): ChatClientFactory

    companion object {

        @Provides
        @Singleton
        fun provideScheduler(): ExecutorChatScheduler = ExecutorChatScheduler()

        @Provides
        @Singleton
        @LiveChatHttp
        fun provideHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            // EventSub 的斷線偵測靠 keepalive 訊息（EventSubSession），不靠 ping；伺服器的 ping 由 OkHttp 自動回 pong
            .build()

        @Provides
        @Singleton
        @LiveChatPrefs
        fun providePrefsDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                // 檔案壞了就回到預設：最多是要重新同意一次條款
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { context.preferencesDataStoreFile(ChatPrefsStore.DATA_STORE_NAME) },
            )
    }
}
