package com.dylan.remotepad.feature.live.di

import com.dylan.remotepad.core.ui.hook.StreamOverlayHook
import com.dylan.remotepad.core.ui.hook.StreamStageHook
import com.dylan.remotepad.feature.live.panel.LiveOverlayHook
import com.dylan.remotepad.feature.live.stage.LiveStageHook
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * 把直播掛進串流頁（docs/28 §4.4、§4.5）。兩個集合都由 feature-stream 的 `StreamHooksModule`
 * 以 `@Multibinds` 宣告；串流頁的 QuickPanel「Go live」只在疊層集合非空時才畫，
 * 純淨模式只畫舞台集合裡的第一個。
 */
@Module
@InstallIn(SingletonComponent::class)
interface LiveHooksModule {
    @Binds
    @IntoSet
    fun overlayHook(impl: LiveOverlayHook): StreamOverlayHook

    @Binds
    @IntoSet
    fun stageHook(impl: LiveStageHook): StreamStageHook
}
