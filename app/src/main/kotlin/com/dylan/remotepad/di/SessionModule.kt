package com.dylan.remotepad.di

import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.PairingClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * core-session 沒有 Hilt 註解（04 §2.2 規則 3，它只認 JNI 與 Flow），在殼層用 @Provides 接上。
 */
@Module
@InstallIn(SingletonComponent::class)
object SessionModule {

    @Provides
    @Singleton
    fun provideHostDiscovery(): HostDiscovery = HostDiscovery()

    @Provides
    @Singleton
    fun providePairingClient(): PairingClient = PairingClient()
}
