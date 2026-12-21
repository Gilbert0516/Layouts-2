package com.dylan.remotepad.core.session.di

import android.content.Context
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.session.ProGates
import com.dylan.remotepad.core.session.ProStateProvider
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.core.session.corekit.CorekitAnalytics
import com.dylan.remotepad.core.session.corekit.CorekitEditionProvider
import com.dylan.remotepad.core.session.corekit.CorekitProState
import com.dylan.remotepad.core.session.corekit.CorekitRemoteConfig
import com.dylan.remotepad.core.session.corekit.firstInstallMillis
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 把 corekit 包成專案自己的介面給所有模組注入：Pro 狀態、Remote Config、統計。
 * feature 模組不直接 import corekit。
 */
@Module
@InstallIn(SingletonComponent::class)
object SessionCoreKitModule {

    /** 安裝時間在這裡讀一次快取：`PackageManager` 查詢不便宜，而 `isPro` 每次 gate 都會讀。 */
    @Provides
    @Singleton
    fun provideProStateProvider(
        @ApplicationContext context: Context,
        remoteConfig: AppRemoteConfig,
    ): ProStateProvider = CorekitProState(context, remoteConfig, firstInstallMillis(context))

    @Provides
    @Singleton
    fun provideEditionProvider(remoteConfig: AppRemoteConfig): EditionProvider = CorekitEditionProvider(remoteConfig)

    /** 功能目錄（17 D10）：單一真源是 [ProGates.Current]，ViewModel 注入這個而不是直接讀常數，測試才換得掉。 */
    @Provides
    @Singleton
    fun provideProGates(): ProGates = ProGates.Current

    @Provides
    @Singleton
    fun provideRemoteConfig(): AppRemoteConfig = CorekitRemoteConfig()

    @Provides
    @Singleton
    fun provideAnalytics(): AppAnalytics = CorekitAnalytics()
}
