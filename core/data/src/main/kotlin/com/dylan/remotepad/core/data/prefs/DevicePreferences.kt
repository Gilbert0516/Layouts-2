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
 * 裝置能力軟提示講過了沒有（17 D4）。
 *
 * 判定本身沒有狀態——每次啟動都由 `DeviceTierRules.evaluate` 重算（換機、系統更新後結論可能
 * 就變了）；這裡記的是兩件「只做一次」的事：警示條關掉過沒有、`device_tier` 報過沒有。
 * 兩個旗標都只寫 true，不提供清除：一生只出現一次就是這條的全部意思。
 */
interface DevicePreferences {

    /** 首頁的裝置能力警示條已經被關掉。 */
    val warningDismissed: Flow<Boolean>

    /** `device_tier` 事件已經報過。 */
    val tierReported: Flow<Boolean>

    suspend fun setWarningDismissed()
    suspend fun setTierReported()
}

@Singleton
class DevicePreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : DevicePreferences {

    override val warningDismissed: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.DEVICE_WARNING_DISMISSED] == true
    }.distinctUntilChanged()

    override val tierReported: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.DEVICE_TIER_REPORTED] == true
    }.distinctUntilChanged()

    override suspend fun setWarningDismissed() {
        store.edit { it[PreferenceKeys.DEVICE_WARNING_DISMISSED] = true }
    }

    override suspend fun setTierReported() {
        store.edit { it[PreferenceKeys.DEVICE_TIER_REPORTED] = true }
    }
}
