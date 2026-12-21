package com.dylan.remotepad.core.live.audio.di

import com.dylan.remotepad.core.live.audio.LiveAudioPipelineFactory
import com.dylan.remotepad.core.live.audio.LiveAudioPipelineFactoryImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 直播的音訊那一段（docs/28 §7.4）。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LiveAudioModule {

    @Binds
    abstract fun bindLiveAudioPipelineFactory(impl: LiveAudioPipelineFactoryImpl): LiveAudioPipelineFactory
}
