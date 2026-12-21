package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pro 狀態與遠端配置的本地鏡像（02 §9、04 §4.6）。
 *
 * 權威來源是 corekit：Pro 狀態看 ProManager、上限值看 RemoteConfigHelper。
 * 這裡只是離線啟動時的快取，讓 core-session 在還沒連上網時也能做硬約束。
 * 由 app 層在 corekit 初始化完成後寫入，本模組不主動更新。
 */
interface ProCachePreferences {
    val isProCached: Flow<Boolean>

    /** 免費層畫質上限，對應遠端配置 `free_stream_max_profile`。 */
    val freeStreamMaxProfile: Flow<String>

    suspend fun setProCached(isPro: Boolean)
    suspend fun setFreeStreamMaxProfile(profile: String)

    companion object {
        const val DEFAULT_IS_PRO_CACHED: Boolean = false
        const val DEFAULT_FREE_STREAM_MAX_PROFILE: String = "720p30"
    }
}

@Singleton
class ProCachePreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : ProCachePreferences {

    override val isProCached: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.PRO_CACHED] ?: ProCachePreferences.DEFAULT_IS_PRO_CACHED
    }.distinctUntilChanged()

    override val freeStreamMaxProfile: Flow<String> = store.data.map {
        it[PreferenceKeys.FREE_STREAM_MAX_PROFILE]?.takeIf { value -> value.isNotBlank() }
            ?: ProCachePreferences.DEFAULT_FREE_STREAM_MAX_PROFILE
    }.distinctUntilChanged()

    override suspend fun setProCached(isPro: Boolean) {
        store.edit { it[PreferenceKeys.PRO_CACHED] = isPro }
    }

    override suspend fun setFreeStreamMaxProfile(profile: String) {
        store.edit { it[PreferenceKeys.FREE_STREAM_MAX_PROFILE] = profile }
    }
}
