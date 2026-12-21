package com.dylan.remotepad.feature.stream.hook

import com.dylan.remotepad.core.ui.hook.StreamOverlayHook
import com.dylan.remotepad.core.ui.hook.StreamStageHook
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/**
 * 宣告疊層掛鉤集合（docs/23/06 §4.1）。沒有任何模組 `@IntoSet` 時就是空集合，
 * 串流頁照常注入；lab 模組存在時它自己把掛鉤加進來。
 */
@Module
@InstallIn(SingletonComponent::class)
interface StreamHooksModule {
    @Multibinds
    fun streamOverlayHooks(): Set<StreamOverlayHook>

    /** 純淨模式的導播台（docs/28 §4.5）；feature-live 以 `@IntoSet` 提供，沒有時純淨模式退回一般版面。 */
    @Multibinds
    fun streamStageHooks(): Set<StreamStageHook>
}
