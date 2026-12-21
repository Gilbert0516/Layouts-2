package com.dylan.remotepad.core.live.video.di

import com.dylan.remotepad.core.live.video.GlLiveCompositorFactory
import com.dylan.remotepad.core.live.video.LiveCompositorFactory
import com.dylan.remotepad.core.live.video.LiveVideoEncoderFactory
import com.dylan.remotepad.core.live.video.MediaCodecLiveVideoEncoderFactory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 視訊這一段（docs/28 §7.2、§7.3）：合成器與 H.264 編碼器的工廠。工廠本身無狀態，每場直播各建一份實體。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LiveVideoModule {

    @Binds
    abstract fun bindCompositorFactory(impl: GlLiveCompositorFactory): LiveCompositorFactory

    @Binds
    abstract fun bindVideoEncoderFactory(impl: MediaCodecLiveVideoEncoderFactory): LiveVideoEncoderFactory
}
