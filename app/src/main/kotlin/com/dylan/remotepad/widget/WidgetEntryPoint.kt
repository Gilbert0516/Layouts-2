package com.dylan.remotepad.widget

import android.content.Context
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.session.HostDiscovery
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 小工具拿依賴的入口。
 *
 * GlanceAppWidget 與 ActionCallback 都由框架反射建立，不能用建構子注入；
 * 金鑰解密也在 [HostRepository] 裡，小工具不直接碰 SecretStore。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun hostRepository(): HostRepository

    /** 「連線」那一顆的落點要先探一輪區網才算得出來（16 §6.2）。 */
    fun hostDiscovery(): HostDiscovery

    /** 遠端連線的帳號前置條件；規則與 app 內共用（`RemoteAccountPicker`）。 */
    fun accountRepository(): AccountRepository

    /** 遠端連線的遠端開關；關掉時小工具也不該把人往遠端帶（10 §2 P1-11）。 */
    fun remoteConfig(): AppRemoteConfig
}

internal fun widgetEntryPoint(context: Context): WidgetEntryPoint =
    EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
