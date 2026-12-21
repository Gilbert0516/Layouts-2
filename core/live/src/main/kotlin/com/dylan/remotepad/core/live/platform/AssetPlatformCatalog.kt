package com.dylan.remotepad.core.live.platform

import android.content.Context
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 平台目錄（docs/28 §6.3）：APK 內建一份 `assets/live_platforms.json`，Remote Config
 * `live_platform_catalog` 有非空 JSON 且解析成功時整份覆蓋。
 *
 * 第一次讀 [entries] 才載入（目錄十幾 KB，解析一次幾毫秒，不值得在 app 啟動時做）。
 * Remote Config 沒有變更通知，值是 app 啟動後才 fetch 到的，所以開播精靈打開時要呼叫 [refresh]
 * 重讀一次；否則第一次用的人會一直看到內建版。
 */
@Singleton
class AssetPlatformCatalog internal constructor(
    private val loadBuiltin: () -> String?,
    private val remoteConfig: AppRemoteConfig,
) : PlatformCatalog {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        remoteConfig: AppRemoteConfig,
    ) : this(
        loadBuiltin = {
            try {
                context.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
            } catch (_: Exception) {
                null
            }
        },
        remoteConfig = remoteConfig,
    )

    private val builtin: List<PlatformEntry> by lazy {
        val parsed = loadBuiltin()?.let(PlatformCatalogCodec::decode)?.let(PlatformCatalogCodec::normalize)
        // assets 讀不到只會是建置出錯；給一份最小目錄，至少自訂位址還能開播
        if (parsed.isNullOrEmpty()) PlatformCatalogCodec.minimal() else parsed
    }

    private val state: MutableStateFlow<List<PlatformEntry>> by lazy { MutableStateFlow(resolveNow()) }

    override val entries: StateFlow<List<PlatformEntry>>
        get() = state

    override fun byId(id: String): PlatformEntry? = state.value.firstOrNull { it.id == id }

    /** 重讀 Remote Config。值沒變時 StateFlow 自己去重，不會讓畫面重組。 */
    override fun refresh() {
        state.value = resolveNow()
    }

    private fun resolveNow(): List<PlatformEntry> {
        val remote = try {
            remoteConfig.string(RemoteConfigKeys.LIVE_PLATFORM_CATALOG, RemoteConfigKeys.LIVE_PLATFORM_CATALOG_DEFAULT)
        } catch (_: Exception) {
            null
        }
        return PlatformCatalogCodec.resolve(builtin, remote)
    }

    companion object {
        const val ASSET_PATH = "live_platforms.json"
    }
}
