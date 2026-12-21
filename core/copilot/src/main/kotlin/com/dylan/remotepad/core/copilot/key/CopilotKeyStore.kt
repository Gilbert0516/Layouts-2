package com.dylan.remotepad.core.copilot.key

import android.util.Base64
import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import com.dylan.remotepad.core.data.secure.Sealed
import com.dylan.remotepad.core.data.secure.SecretField
import com.dylan.remotepad.core.data.secure.SecretStore
import com.dylan.remotepad.core.data.secure.SecretUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * API key 的加密儲存（docs/23/06 §3.6）：和 PSN token 同一套 Keystore AES-GCM，
 * 密文與 IV 以 base64 存 DataStore。備份規則早就把整個 DataStore 排除，不用再改。
 */
@Singleton
class CopilotKeyStore @Inject constructor(
    private val secretStore: SecretStore,
    private val prefs: CopilotPreferences,
) {

    suspend fun save(provider: CopilotProvider, apiKey: String) = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            prefs.setKeyCipher(provider.id, null, null)
            return@withContext
        }
        val sealed = secretStore.encrypt(trimmed.encodeToByteArray(), aad(provider))
        prefs.setKeyCipher(
            provider.id,
            Base64.encodeToString(sealed.cipher, Base64.NO_WRAP),
            Base64.encodeToString(sealed.iv, Base64.NO_WRAP),
        )
    }

    /** 解不開（金鑰換過、資料毀損）時回 null，呼叫端當成沒填。 */
    suspend fun load(provider: CopilotProvider): String? = withContext(Dispatchers.IO) {
        val (cipher, iv) = prefs.keyCipher(provider.id) ?: return@withContext null
        try {
            val sealed = Sealed(Base64.decode(cipher, Base64.NO_WRAP), Base64.decode(iv, Base64.NO_WRAP))
            secretStore.decrypt(sealed, aad(provider)).decodeToString()
        } catch (_: SecretUnavailableException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun has(provider: CopilotProvider): Boolean = prefs.keyCipher(provider.id) != null

    suspend fun clear(provider: CopilotProvider) = prefs.setKeyCipher(provider.id, null, null)

    private fun aad(provider: CopilotProvider): String = when (provider) {
        CopilotProvider.ANTHROPIC -> SecretField.COPILOT_KEY_ANTHROPIC
        CopilotProvider.GOOGLE -> SecretField.COPILOT_KEY_GOOGLE
        CopilotProvider.DEEPSEEK -> SecretField.COPILOT_KEY_DEEPSEEK
        CopilotProvider.OPENAI_COMPAT -> SecretField.COPILOT_KEY_OPENAI
    }

    companion object {
        /** 設定頁只顯示末 4 碼。 */
        fun masked(apiKey: String): String = if (apiKey.length <= 4) "••••" else "••••" + apiKey.takeLast(4)

        /**
         * 依前綴猜這把 key 是哪家的；貼錯家時測試連線的 401 文案可以直接點名。
         * 猜不出來回 null（OpenAI 相容端點的 key 五花八門）。
         *
         * DeepSeek 的 key 也是 `sk-` 開頭，和 OpenAI 系從前綴分不開，一律算 [CopilotProvider.OPENAI_COMPAT]；
         * 選 DeepSeek 時不當成貼錯家，由呼叫端處理（見 `CopilotSettingsViewModel.mismatch`）。
         */
        fun guessProvider(apiKey: String): CopilotProvider? = when {
            apiKey.startsWith("sk-ant-") -> CopilotProvider.ANTHROPIC
            apiKey.startsWith("AIza") -> CopilotProvider.GOOGLE
            apiKey.startsWith("sk-") -> CopilotProvider.OPENAI_COMPAT
            else -> null
        }
    }
}
