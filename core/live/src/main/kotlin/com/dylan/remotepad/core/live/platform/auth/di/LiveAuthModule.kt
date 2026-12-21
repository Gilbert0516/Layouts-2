package com.dylan.remotepad.core.live.platform.auth.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.core.live.platform.auth.AuthAccountStore
import com.dylan.remotepad.core.live.platform.auth.DefaultPlatformConnectors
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

/** 一鍵平台帳號與 token 專用的 DataStore（跟目的地、一般設定都分開）。 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LiveAuthPrefs

@Module
@InstallIn(SingletonComponent::class)
abstract class LiveAuthModule {

    @Binds
    @Singleton
    abstract fun bindPlatformConnectors(impl: DefaultPlatformConnectors): PlatformConnectors

    companion object {
        @Provides
        @Singleton
        @LiveAuthPrefs
        fun provideAuthDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                // 檔案損毀時回到空的：等於全部登出，重新授權一次就好，不能讓直播入口打不開
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                produceFile = { context.preferencesDataStoreFile(AuthAccountStore.DATA_STORE_NAME) },
            )
    }
}
