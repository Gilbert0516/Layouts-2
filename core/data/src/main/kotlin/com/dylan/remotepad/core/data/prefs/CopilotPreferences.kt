package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 副駕駛的偏好（docs/23/06 §3.6）。
 *
 * 這裡只存字串與開關，不認識服務商 enum（core-data 不依賴 core-copilot）；
 * API key 的密文由 core-copilot 的 `CopilotKeyStore` 經 SecretStore 加密後，以 base64 存進
 * [setKeyCipher]，這裡不碰明文。
 */
interface CopilotPreferences {
    val settings: Flow<CopilotSettings>

    suspend fun setEnabled(enabled: Boolean)
    suspend fun setProvider(providerId: String)
    suspend fun setModel(providerId: String, model: String)
    suspend fun setBaseUrl(url: String)
    suspend fun setLongPress(enabled: Boolean)
    suspend fun setTts(enabled: Boolean)
    suspend fun setVoiceBindings(json: String)
    suspend fun setPrivacyAcknowledged()

    /** 存一家的 key 密文；兩個欄位都是 base64。傳 null 代表清除。 */
    suspend fun setKeyCipher(providerId: String, cipherBase64: String?, ivBase64: String?)
    suspend fun keyCipher(providerId: String): Pair<String, String>?
    suspend fun model(providerId: String): String?

    /** 記一次提問；[month] 格式 `yyyy-MM`，換月歸零。 */
    suspend fun recordAsk(month: String, costMicros: Long)

    /** 攻略搜尋深度（docs/23/08 §3.7）：`low`／`medium`／`high`，由 core-copilot 的 GuideDepth 解讀。 */
    suspend fun setGuideDepth(id: String)

    /** 攻略來源語言要不要另外用英文搜一次。 */
    suspend fun setGuideEnglish(enabled: Boolean)

    /** 記一份攻略（首次研究或追問各算一次）；換月邏輯同 [recordAsk]，另加本次的實際搜尋數。 */
    suspend fun recordGuide(month: String, costMicros: Long, searches: Int)

    companion object {
        const val DEFAULT_LONG_PRESS: Boolean = true
        const val DEFAULT_TTS: Boolean = true
        const val DEFAULT_GUIDE_DEPTH: String = "medium"
        const val DEFAULT_GUIDE_ENGLISH: Boolean = true
    }
}

data class CopilotSettings(
    val enabled: Boolean,
    val providerId: String?,
    val baseUrl: String,
    val longPress: Boolean,
    val tts: Boolean,
    val voiceBindingsJson: String,
    val privacyAcknowledged: Boolean,
    /** 已存 key 密文的服務商 id（不解密，只看欄位在不在）。 */
    val keyProviders: Set<String>,
    val usageMonth: String,
    val usageCount: Int,
    val usageCostMicros: Long,
    /** 攻略搜尋深度 id；預設 [CopilotPreferences.DEFAULT_GUIDE_DEPTH]。 */
    val guideDepth: String = CopilotPreferences.DEFAULT_GUIDE_DEPTH,
    /** 攻略除了 app 語系，也用英文搜一次。 */
    val guideEnglish: Boolean = CopilotPreferences.DEFAULT_GUIDE_ENGLISH,
    /** 本月攻略搜尋次數（與 [usageMonth] 同月）。 */
    val usageSearches: Int = 0,
)

private const val KEY_CIPHER_PREFIX = "copilot_key_cipher_"

@Singleton
class CopilotPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : CopilotPreferences {

    override val settings: Flow<CopilotSettings> = store.data.map { p ->
        CopilotSettings(
            enabled = p[PreferenceKeys.COPILOT_ENABLED] ?: false,
            providerId = p[PreferenceKeys.COPILOT_PROVIDER],
            baseUrl = p[PreferenceKeys.COPILOT_BASE_URL].orEmpty(),
            longPress = p[PreferenceKeys.COPILOT_LONG_PRESS] ?: CopilotPreferences.DEFAULT_LONG_PRESS,
            tts = p[PreferenceKeys.COPILOT_TTS] ?: CopilotPreferences.DEFAULT_TTS,
            voiceBindingsJson = p[PreferenceKeys.COPILOT_VOICE_BINDINGS].orEmpty(),
            privacyAcknowledged = p[PreferenceKeys.COPILOT_PRIVACY_ACK] ?: false,
            keyProviders = p.asMap().keys
                .map { it.name }
                .filter { it.startsWith(KEY_CIPHER_PREFIX) }
                .map { it.removePrefix(KEY_CIPHER_PREFIX) }
                .toSet(),
            usageMonth = p[PreferenceKeys.COPILOT_USAGE_MONTH].orEmpty(),
            usageCount = p[PreferenceKeys.COPILOT_USAGE_COUNT] ?: 0,
            usageCostMicros = p[PreferenceKeys.COPILOT_USAGE_COST_MICROS] ?: 0L,
            guideDepth = p[PreferenceKeys.COPILOT_GUIDE_DEPTH] ?: CopilotPreferences.DEFAULT_GUIDE_DEPTH,
            guideEnglish = p[PreferenceKeys.COPILOT_GUIDE_ENGLISH] ?: CopilotPreferences.DEFAULT_GUIDE_ENGLISH,
            usageSearches = p[PreferenceKeys.COPILOT_USAGE_SEARCHES] ?: 0,
        )
    }

    override suspend fun setEnabled(enabled: Boolean) {
        store.edit { it[PreferenceKeys.COPILOT_ENABLED] = enabled }
    }

    override suspend fun setProvider(providerId: String) {
        store.edit { it[PreferenceKeys.COPILOT_PROVIDER] = providerId }
    }

    override suspend fun setModel(providerId: String, model: String) {
        store.edit {
            if (model.isBlank()) it.remove(PreferenceKeys.copilotModel(providerId))
            else it[PreferenceKeys.copilotModel(providerId)] = model
        }
    }

    override suspend fun setBaseUrl(url: String) {
        store.edit { it[PreferenceKeys.COPILOT_BASE_URL] = url }
    }

    override suspend fun setLongPress(enabled: Boolean) {
        store.edit { it[PreferenceKeys.COPILOT_LONG_PRESS] = enabled }
    }

    override suspend fun setTts(enabled: Boolean) {
        store.edit { it[PreferenceKeys.COPILOT_TTS] = enabled }
    }

    override suspend fun setVoiceBindings(json: String) {
        store.edit { it[PreferenceKeys.COPILOT_VOICE_BINDINGS] = json }
    }

    override suspend fun setPrivacyAcknowledged() {
        store.edit { it[PreferenceKeys.COPILOT_PRIVACY_ACK] = true }
    }

    override suspend fun setKeyCipher(providerId: String, cipherBase64: String?, ivBase64: String?) {
        store.edit {
            if (cipherBase64 == null || ivBase64 == null) {
                it.remove(PreferenceKeys.copilotKeyCipher(providerId))
                it.remove(PreferenceKeys.copilotKeyIv(providerId))
            } else {
                it[PreferenceKeys.copilotKeyCipher(providerId)] = cipherBase64
                it[PreferenceKeys.copilotKeyIv(providerId)] = ivBase64
            }
        }
    }

    override suspend fun keyCipher(providerId: String): Pair<String, String>? {
        val p = store.data.first()
        val cipher = p[PreferenceKeys.copilotKeyCipher(providerId)] ?: return null
        val iv = p[PreferenceKeys.copilotKeyIv(providerId)] ?: return null
        return cipher to iv
    }

    override suspend fun model(providerId: String): String? =
        store.data.first()[PreferenceKeys.copilotModel(providerId)]

    override suspend fun recordAsk(month: String, costMicros: Long) {
        store.edit {
            val sameMonth = it[PreferenceKeys.COPILOT_USAGE_MONTH] == month
            it[PreferenceKeys.COPILOT_USAGE_MONTH] = month
            it[PreferenceKeys.COPILOT_USAGE_COUNT] = (if (sameMonth) it[PreferenceKeys.COPILOT_USAGE_COUNT] ?: 0 else 0) + 1
            it[PreferenceKeys.COPILOT_USAGE_COST_MICROS] =
                (if (sameMonth) it[PreferenceKeys.COPILOT_USAGE_COST_MICROS] ?: 0L else 0L) + costMicros
            // 換月時搜尋數也要一起歸零，不然上個月的搜尋數會掛在這個月的次數旁邊
            if (!sameMonth) it[PreferenceKeys.COPILOT_USAGE_SEARCHES] = 0
        }
    }

    override suspend fun setGuideDepth(id: String) {
        store.edit { it[PreferenceKeys.COPILOT_GUIDE_DEPTH] = id }
    }

    override suspend fun setGuideEnglish(enabled: Boolean) {
        store.edit { it[PreferenceKeys.COPILOT_GUIDE_ENGLISH] = enabled }
    }

    override suspend fun recordGuide(month: String, costMicros: Long, searches: Int) {
        store.edit {
            val sameMonth = it[PreferenceKeys.COPILOT_USAGE_MONTH] == month
            it[PreferenceKeys.COPILOT_USAGE_MONTH] = month
            it[PreferenceKeys.COPILOT_USAGE_COUNT] = (if (sameMonth) it[PreferenceKeys.COPILOT_USAGE_COUNT] ?: 0 else 0) + 1
            it[PreferenceKeys.COPILOT_USAGE_COST_MICROS] =
                (if (sameMonth) it[PreferenceKeys.COPILOT_USAGE_COST_MICROS] ?: 0L else 0L) + costMicros
            it[PreferenceKeys.COPILOT_USAGE_SEARCHES] =
                (if (sameMonth) it[PreferenceKeys.COPILOT_USAGE_SEARCHES] ?: 0 else 0) + searches.coerceAtLeast(0)
        }
    }
}
