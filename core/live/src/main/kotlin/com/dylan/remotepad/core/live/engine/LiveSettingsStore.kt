package com.dylan.remotepad.core.live.engine

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dylan.remotepad.core.live.api.LiveSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [LiveSettings] 的本機存放（docs/28 §4.3「之後每次一鍵開播」）。
 *
 * 介面刻意不用 suspend：引擎在自己的執行緒上叫 [save] 就走，存檔順序由實作保證；
 * [load] 只在引擎起來時叫一次。
 */
interface LiveSettingsStore {

    /** 讀出存檔；沒存過或解不開回 null。[onLoaded] 可能在任何執行緒上呼叫。 */
    fun load(onLoaded: (LiveSettings?) -> Unit)

    fun save(settings: LiveSettings)
}

/** 設定的 JSON 格式。純函式，方便測試舊版存檔能不能讀。 */
internal object LiveSettingsCodec {

    private val json = Json {
        // 舊版存檔少欄位、新版多欄位都要讀得起來：少的用預設值，多的忽略
        ignoreUnknownKeys = true
        // 列舉值被改名或刪掉（例如某個檔位不做了）時退回該欄位的預設值，而不是整份設定作廢
        coerceInputValues = true
        encodeDefaults = true
    }

    fun encode(settings: LiveSettings): String = json.encodeToString(LiveSettings.serializer(), settings)

    fun decode(raw: String?): LiveSettings? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(LiveSettings.serializer(), raw)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * DataStore 版本。用自己的檔案，不跟 core-data 的設定 DataStore 共用：同一個檔案只能有一個
 * DataStore 實例，而那一個是 core-data 的，這裡另開一份 `live_settings`。
 */
@Singleton
internal class DataStoreLiveSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
) : LiveSettingsStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val store = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { context.preferencesDataStoreFile(FILE_NAME) },
    )

    /**
     * 待寫的最新一份。StateFlow 本身就會合併：連續改十次只寫最後一份，而且單一收集者保證
     * 寫入順序，不會出現舊值後寫蓋掉新值。
     */
    private val pending = MutableStateFlow<LiveSettings?>(null)

    init {
        scope.launch {
            pending.filterNotNull().collect { settings ->
                try {
                    store.edit { it[KEY] = LiveSettingsCodec.encode(settings) }
                } catch (_: Exception) {
                    // 寫不進去（空間滿）就算了：設定在記憶體裡照常生效，下次改動再試
                }
            }
        }
    }

    override fun load(onLoaded: (LiveSettings?) -> Unit) {
        scope.launch {
            val raw = try {
                store.data.first()[KEY]
            } catch (_: Exception) {
                null
            }
            onLoaded(LiveSettingsCodec.decode(raw))
        }
    }

    override fun save(settings: LiveSettings) {
        pending.value = settings
    }

    private companion object {
        const val FILE_NAME = "live_settings"
        val KEY = stringPreferencesKey("settings_json")
    }
}
