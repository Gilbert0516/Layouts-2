package com.dylan.remotepad.core.live.engine.di

import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.engine.AndroidEngineLog
import com.dylan.remotepad.core.live.engine.AndroidLiveDeviceMonitor
import com.dylan.remotepad.core.live.engine.DataStoreLiveSettingsStore
import com.dylan.remotepad.core.live.engine.DataStoreLiveTrialStore
import com.dylan.remotepad.core.live.engine.LiveTrialStore
import com.dylan.remotepad.core.live.engine.DefaultLiveEntitlements
import com.dylan.remotepad.core.live.engine.DispatcherBlockingIo
import com.dylan.remotepad.core.live.engine.EngineLog
import com.dylan.remotepad.core.live.engine.EngineScheduler
import com.dylan.remotepad.core.live.engine.HandlerEngineScheduler
import com.dylan.remotepad.core.live.engine.LiveBlockingIo
import com.dylan.remotepad.core.live.engine.LiveDeviceMonitor
import com.dylan.remotepad.core.live.engine.LiveEngine
import com.dylan.remotepad.core.live.engine.LiveEntitlements
import com.dylan.remotepad.core.live.engine.LiveSettingsStore
import com.dylan.remotepad.core.live.engine.OverlayFeed
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import javax.inject.Singleton

/**
 * 直播引擎的接線（docs/28 §7.1）。合成器、編碼器、混音、輸出、平台、場景與鏡頭各自的 module 綁自己的實作，
 * 這裡只綁引擎本身與它要的幾個系統介面。
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class LiveEngineModule {

    @Binds
    abstract fun bindController(engine: LiveEngine): LiveController

    @Binds
    abstract fun bindEntitlements(impl: DefaultLiveEntitlements): LiveEntitlements

    /** 試用場數的存檔（docs/28 §9.2）。 */
    @Binds
    abstract fun bindTrialStore(impl: DataStoreLiveTrialStore): LiveTrialStore

    @Binds
    abstract fun bindDeviceMonitor(impl: AndroidLiveDeviceMonitor): LiveDeviceMonitor

    @Binds
    abstract fun bindSettingsStore(impl: DataStoreLiveSettingsStore): LiveSettingsStore

    /** 聊天室疊加與 alert 的來源（L7）。現在沒有人提供，宣告成空集合，引擎就當作沒有。 */
    @Multibinds
    abstract fun overlayFeeds(): Set<OverlayFeed>

    companion object {
        @Provides
        @Singleton
        fun provideScheduler(): EngineScheduler = HandlerEngineScheduler()

        @Provides
        fun provideLog(): EngineLog = AndroidEngineLog

        /** 錄影收尾的阻塞 I/O（docs/28 審查：不卡引擎執行緒）。 */
        @Provides
        @Singleton
        fun provideBlockingIo(): LiveBlockingIo = DispatcherBlockingIo()
    }
}
