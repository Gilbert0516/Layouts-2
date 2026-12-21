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
 * 隱私偏好（01 §4.8、04 §5.4）。
 *
 * 這裡只存「統計是否開啟」這個布林；事件上報本身在 corekit，本模組不碰。
 */
interface PrivacyPreferences {
    val analyticsEnabled: Flow<Boolean>

    suspend fun setAnalyticsEnabled(enabled: Boolean)

    companion object {
        const val DEFAULT_ANALYTICS_ENABLED: Boolean = true
    }
}

@Singleton
class PrivacyPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : PrivacyPreferences {

    override val analyticsEnabled: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.PRIVACY_ANALYTICS_ENABLED] ?: PrivacyPreferences.DEFAULT_ANALYTICS_ENABLED
    }.distinctUntilChanged()

    override suspend fun setAnalyticsEnabled(enabled: Boolean) {
        store.edit { it[PreferenceKeys.PRIVACY_ANALYTICS_ENABLED] = enabled }
    }
}
