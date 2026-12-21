package com.dylan.remotepad.feature.stream.hook

import com.dylan.remotepad.core.ui.hook.StreamOverlayHook
import com.dylan.remotepad.core.ui.hook.StreamStageHook
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 串流頁取疊層掛鉤集合的入口（docs/23/06 §4.1）。
 *
 * 用 EntryPoint 而不是塞進某個 ViewModel：集合是 Singleton 範圍的靜態設定，與會話狀態無關，
 * 也不該讓 [com.dylan.remotepad.feature.stream.session.StreamSessionViewModel] 認識掛鉤。
 * 公開建置裡是空集合（[StreamHooksModule] 的 `@Multibinds`）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface StreamHooksEntryPoint {
    fun streamOverlayHooks(): Set<@JvmSuppressWildcards StreamOverlayHook>

    /** 純淨模式的導播台（docs/28 §4.5），同樣是空集合起跳。 */
    fun streamStageHooks(): Set<@JvmSuppressWildcards StreamStageHook>
}
