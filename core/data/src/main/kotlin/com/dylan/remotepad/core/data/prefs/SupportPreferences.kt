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
 * 支援體系用的落盤資料（01 §4.9）。
 *
 * 目前只有一項：最近一次連線醫生的摘要，由 feature-doctor 在一輪檢測跑完時寫入，
 * 反饋信的環境資訊塊讀出來附在信裡（客服不必再請使用者跑一次醫生）。
 *
 * 摘要是**英文單行、機器可讀**（時間戳、結論、出問題的 CheckItem id），不是翻譯過的文案：
 * 十九種語言的報告在信箱裡長成十九種樣子沒有意義。
 */
interface SupportPreferences {

    /**
     * 最近一次連線醫生摘要，例：`2026-09-06T12:00Z warn; issues: phone_network,rtt`。
     * 從沒跑過醫生時為 null。
     */
    val lastDoctorSummary: Flow<String?>

    suspend fun setLastDoctorSummary(summary: String)
}

@Singleton
class SupportPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : SupportPreferences {

    override val lastDoctorSummary: Flow<String?> = store.data.map {
        it[PreferenceKeys.LAST_DOCTOR_SUMMARY]?.takeIf { value -> value.isNotBlank() }
    }.distinctUntilChanged()

    override suspend fun setLastDoctorSummary(summary: String) {
        store.edit { it[PreferenceKeys.LAST_DOCTOR_SUMMARY] = summary }
    }
}
