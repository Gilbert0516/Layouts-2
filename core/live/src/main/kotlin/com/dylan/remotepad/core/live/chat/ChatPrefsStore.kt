package com.dylan.remotepad.core.live.chat

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.dylan.remotepad.core.live.chat.di.LiveChatPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天室的本機設定（docs/28 §10）：使用條款同意了沒、朗讀開關、本機封鎖名單。
 *
 * 獨立的 DataStore 檔 `live_chat_prefs`（同一個檔案只能有一個 DataStore 實例，core-data 那份不能共用）。
 * 在 `files/datastore/` 底下，跟推流金鑰一樣不進雲端備份。封鎖名單存的是「平台:作者 id」，
 * 不存名字也不存訊息內容。
 *
 * 讀檔是非同步的：剛啟動的頭幾十毫秒三個值都是預設（沒同意、不朗讀、沒封鎖），之後才變成存檔的值。
 * 開播一定在那之後，所以聊天室不會因此誤連。
 */
@Singleton
internal class ChatPrefsStore @Inject constructor(
    @LiveChatPrefs private val dataStore: DataStore<Preferences>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _termsAccepted = MutableStateFlow(false)
    val termsAccepted: StateFlow<Boolean> = _termsAccepted

    private val _readAloud = MutableStateFlow(false)
    val readAloud: StateFlow<Boolean> = _readAloud

    private val _blocked = MutableStateFlow<Set<String>>(emptySet())
    val blocked: StateFlow<Set<String>> = _blocked

    private val writes = Channel<(MutablePreferences) -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (block in writes) {
                try {
                    dataStore.edit { block(it) }
                } catch (_: Exception) {
                    // 寫不進去（空間滿）：記憶體裡的值照常生效，下次改動再寫
                }
            }
        }
        scope.launch {
            dataStore.data
                .catch { /* 讀不到就維持預設值 */ }
                .collect { prefs ->
                    _termsAccepted.value = prefs[KEY_TERMS] ?: false
                    _readAloud.value = prefs[KEY_READ_ALOUD] ?: false
                    _blocked.value = prefs[KEY_BLOCKED] ?: emptySet()
                }
        }
    }

    fun acceptTerms() {
        _termsAccepted.value = true
        write { it[KEY_TERMS] = true }
    }

    fun setReadAloud(on: Boolean) {
        _readAloud.value = on
        write { it[KEY_READ_ALOUD] = on }
    }

    /** [key] 是 `ChatBuffer.blockKey`。名單有上限，滿了丟最早加的（Set 的順序是插入順序）。 */
    fun block(key: String) {
        if (key in _blocked.value) return
        _blocked.value = trimmed(_blocked.value + key)
        write { prefs ->
            val current = prefs[KEY_BLOCKED] ?: emptySet()
            prefs[KEY_BLOCKED] = trimmed(current + key)
        }
    }

    private fun trimmed(set: Set<String>): Set<String> =
        if (set.size <= MAX_BLOCKED) set else set.toList().takeLast(MAX_BLOCKED).toCollection(LinkedHashSet())

    /** 寫入排成單一佇列：連按兩下朗讀開關時，最後寫進檔案的一定是最後那個值。 */
    private fun write(block: (MutablePreferences) -> Unit) {
        writes.trySend(block)
    }

    companion object {
        /** DataStore 檔名；跟備份排除規則的口徑一樣，在 `files/datastore/` 底下。 */
        const val DATA_STORE_NAME = "live_chat_prefs"
        private const val MAX_BLOCKED = 2_000

        private val KEY_TERMS = booleanPreferencesKey("terms_accepted")
        private val KEY_READ_ALOUD = booleanPreferencesKey("read_aloud")
        private val KEY_BLOCKED = stringSetPreferencesKey("blocked_authors")
    }
}
