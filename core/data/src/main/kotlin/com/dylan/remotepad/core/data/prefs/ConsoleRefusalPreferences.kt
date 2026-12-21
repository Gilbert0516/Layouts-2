package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * 主機明確拒絕連線的紀錄，給連線醫生的「主機遠端遊玩」那一項用（二-12 回歸）。
 *
 * 為什麼要記：主機上的遠端遊玩開關，只有兩個地方看得到——PSN 主機清單（要帳號 token，
 * 而且上游只支援 PS5），以及本地連線時主機回的拒絕碼。後者只在連線那一刻出現，
 * 使用者從失敗彈窗點進醫生時已經過去了，不記下來醫生就只能說「無法確認」。
 *
 * 只記時間不記「成功」：成功連線已經有 `hosts.last_connected_at`，比兩個時間就知道
 * 拒絕之後有沒有再連上過，不必在每次連上時回頭清這裡。
 */
interface ConsoleRefusalPreferences {

    /** 這台主機最近一次因為遠端遊玩沒開而拒絕連線的時間；沒有過為 null。 */
    suspend fun remotePlayRefusedAt(hostId: String): Long?

    suspend fun recordRemotePlayRefused(hostId: String, at: Long = System.currentTimeMillis())
}

@Singleton
class ConsoleRefusalPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : ConsoleRefusalPreferences {

    override suspend fun remotePlayRefusedAt(hostId: String): Long? =
        store.data.first()[PreferenceKeys.remotePlayRefusedAt(hostId)]

    override suspend fun recordRemotePlayRefused(hostId: String, at: Long) {
        if (hostId.isBlank()) return
        store.edit { it[PreferenceKeys.remotePlayRefusedAt(hostId)] = at }
    }
}
