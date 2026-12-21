package com.dylan.remotepad.core.live.output.di

import com.dylan.remotepad.core.live.output.LiveRecorderFactory
import com.dylan.remotepad.core.live.output.ReplayBufferFactory
import com.dylan.remotepad.core.live.output.RtmpPublisherFactory
import com.dylan.remotepad.core.live.output.mp4.Mp4RecorderFactory
import com.dylan.remotepad.core.live.output.mp4.ReplayBufferFactoryImpl
import com.dylan.remotepad.core.live.output.rtmp.RtmpPublisherFactoryImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** 輸出這一段的三個工廠（docs/28 §7.6）。工廠本身沒有狀態，每場直播由引擎各建新的實例。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LiveOutputModule {

    @Binds
    @Singleton
    abstract fun bindRtmpPublisherFactory(impl: RtmpPublisherFactoryImpl): RtmpPublisherFactory

    @Binds
    @Singleton
    abstract fun bindLiveRecorderFactory(impl: Mp4RecorderFactory): LiveRecorderFactory

    @Binds
    @Singleton
    abstract fun bindReplayBufferFactory(impl: ReplayBufferFactoryImpl): ReplayBufferFactory
}
