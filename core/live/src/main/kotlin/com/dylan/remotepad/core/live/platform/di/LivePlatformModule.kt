package com.dylan.remotepad.core.live.platform.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dylan.remotepad.core.live.platform.AssetPlatformCatalog
import com.dylan.remotepad.core.live.platform.DefaultStreamInputParser
import com.dylan.remotepad.core.live.platform.DestinationProber
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.KeystoreDestinationStore
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.RtmpDestinationProber
import com.dylan.remotepad.core.live.platform.StreamInputParser
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** 推流目的地專用的 DataStore（跟 core-data 的設定檔分開，金鑰密文不和一般設定混在一起）。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LiveDestinationPrefs

@Module
@InstallIn(SingletonComponent::class)
abstract class LivePlatformModule {

    @Binds
    @Singleton
    abstract fun bindPlatformCatalog(impl: AssetPlatformCatalog): PlatformCatalog

    @Binds
    @Singleton
    abstract fun bindDestinationStore(impl: KeystoreDestinationStore): DestinationStore

    @Binds
    abstract fun bindStreamInputParser(impl: DefaultStreamInputParser): StreamInputParser

    /** 開播前連線探測（docs/33 §4.5）。沒有狀態，每次注入建一個新的。 */
    @Binds
    abstract fun bindDestinationProber(impl: RtmpDestinationProber): DestinationProber

    companion object {
        @Provides
        @Singleton
        @LiveDestinationPrefs
        fun provideDestinationDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                // 檔案損毀時回到空清單：目的地重設一次就好，不能讓直播入口打不開
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { context.preferencesDataStoreFile(KeystoreDestinationStore.DATA_STORE_NAME) },
            )
    }
}
