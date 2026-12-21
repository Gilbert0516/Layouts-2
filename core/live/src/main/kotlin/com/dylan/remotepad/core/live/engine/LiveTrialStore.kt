package com.dylan.remotepad.core.live.engine

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 直播試用「已經用掉幾場」的本機存放（docs/28 §9.2、§9.7）。
 *
 * 存的是用掉的場數而不是剩幾場：Remote Config 的 `live_trial_streams` 調整之後，
 * 剩餘場數用新的總數重算就好，不用回頭改存檔。
 *
 * 跟安裝綁定、不上伺服器：清資料重來的人多拿三場，不值得為這個架後端（docs/28 §9.7）。
 * 介面跟 [LiveSettingsStore] 一樣不用 suspend：權益判定在引擎執行緒上同步呼叫。
 */
interface LiveTrialStore {

    /** 讀出已用場數；沒存過回 0。[onLoaded] 可能在任何執行緒上呼叫。 */
    fun load(onLoaded: (Int) -> Unit)

    fun save(usedStreams: Int)
}

/**
 * DataStore 版本。另開一個檔 `live_trial`，不跟 `live_settings` 共用：
 * 設定是使用者想要的樣子，可以整份重置；用掉的試用場數不該跟著被洗掉。
 */
@Singleton
internal class DataStoreLiveTrialStore @Inject constructor(
    @ApplicationContext context: Context,
) : LiveTrialStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val store = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { context.preferencesDataStoreFile(FILE_NAME) },
    )

    /** 待寫的最新值；單一收集者保證寫入順序（同 [DataStoreLiveSettingsStore]）。 */
    private val pending = MutableStateFlow<Int?>(null)

    init {
        scope.launch {
            pending.filterNotNull().collect { used ->
                try {
                    store.edit { it[KEY] = used }
                } catch (_: Exception) {
                    // 寫不進去（空間滿）：記憶體裡照常扣，下次扣場時再寫一次
                }
            }
        }
    }

    override fun load(onLoaded: (Int) -> Unit) {
        scope.launch {
            val used = try {
                store.data.first()[KEY] ?: 0
            } catch (_: Exception) {
                0
            }
            onLoaded(used.coerceAtLeast(0))
        }
    }

    override fun save(usedStreams: Int) {
        pending.value = usedStreams
    }

    private companion object {
        const val FILE_NAME = "live_trial"
        val KEY = intPreferencesKey("used_streams")
    }
}
