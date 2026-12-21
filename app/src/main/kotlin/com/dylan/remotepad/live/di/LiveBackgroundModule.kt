package com.dylan.remotepad.live.di

import com.dylan.remotepad.core.live.background.LiveBackgroundControl
import com.dylan.remotepad.live.LiveBackgroundCoordinator
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 熄屏與背景直播（docs/28 L9）：畫面只認 [LiveBackgroundControl]，實作是 app 的協調器。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LiveBackgroundModule {

    @Binds
    abstract fun bindControl(impl: LiveBackgroundCoordinator): LiveBackgroundControl
}
