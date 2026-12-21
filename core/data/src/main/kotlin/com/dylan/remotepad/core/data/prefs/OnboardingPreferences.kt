package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** 首次設定精靈與快速連線（01 §4.1、01 §4.6）。 */
interface OnboardingPreferences {
    val completed: Flow<Boolean>

    /** 上次使用的模式，首頁大按鈕據此決定進哪裡。 */
    val lastMode: Flow<AppMode>

    /** 上次連線的主機 id；沒有時為 null。 */
    val lastHostId: Flow<String?>

    suspend fun setCompleted(completed: Boolean)
    suspend fun setLastMode(mode: AppMode)
    suspend fun setLastHostId(hostId: String?)

    companion object {
        val DEFAULT_LAST_MODE: AppMode = AppMode.CONTROLLER
    }
}

@Singleton
class OnboardingPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : OnboardingPreferences {

    override val completed: Flow<Boolean> =
        store.data.map { it[PreferenceKeys.ONBOARDING_COMPLETED] ?: false }.distinctUntilChanged()

    override val lastMode: Flow<AppMode> = store.data.map {
        PreferenceCodec.decode(
            it[PreferenceKeys.ONBOARDING_LAST_MODE],
            AppMode.entries.toTypedArray(),
            OnboardingPreferences.DEFAULT_LAST_MODE,
        )
    }.distinctUntilChanged()

    override val lastHostId: Flow<String?> = store.data.map {
        it[PreferenceKeys.ONBOARDING_LAST_HOST_ID]?.takeIf { value -> value.isNotBlank() }
    }.distinctUntilChanged()

    override suspend fun setCompleted(completed: Boolean) {
        store.edit { it[PreferenceKeys.ONBOARDING_COMPLETED] = completed }
    }

    override suspend fun setLastMode(mode: AppMode) {
        store.edit { it[PreferenceKeys.ONBOARDING_LAST_MODE] = PreferenceCodec.encode(mode) }
    }

    override suspend fun setLastHostId(hostId: String?) {
        store.edit {
            if (hostId.isNullOrBlank()) {
                it.remove(PreferenceKeys.ONBOARDING_LAST_HOST_ID)
            } else {
                it[PreferenceKeys.ONBOARDING_LAST_HOST_ID] = hostId
            }
        }
    }
}
