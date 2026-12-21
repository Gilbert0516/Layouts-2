package com.dylan.remotepad.core.copilot.config

import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import com.dylan.remotepad.core.copilot.key.CopilotKeyStore
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把偏好、key 與 Remote Config 併成一份可用的 [ProviderConfig]（docs/23/06 §3.3）。
 * 任何一環缺（沒選服務商、沒 key、OpenAI 相容沒填 base URL 或模型名）就回 null。
 */
@Singleton
class ProviderConfigResolver @Inject constructor(
    private val prefs: CopilotPreferences,
    private val keyStore: CopilotKeyStore,
    private val remoteConfig: AppRemoteConfig,
) {

    suspend fun current(): ProviderConfig? {
        val settings = prefs.settings.first()
        val provider = CopilotProvider.fromId(settings.providerId) ?: return null
        return resolve(provider, settings.baseUrl)
    }

    /** 設定頁測試連線時用：服務商與 base URL 可能還沒存。 */
    suspend fun resolve(provider: CopilotProvider, baseUrlOverride: String? = null, apiKeyOverride: String? = null): ProviderConfig? {
        val key = apiKeyOverride?.trim()?.takeIf { it.isNotEmpty() } ?: keyStore.load(provider) ?: return null
        val model = model(provider).takeIf { it.isNotBlank() } ?: return null
        val baseUrl = (provider.fixedBaseUrl ?: baseUrlOverride?.trim().orEmpty()).takeIf { it.isNotBlank() } ?: return null
        return ProviderConfig(provider, key, model, if (baseUrl.endsWith('/')) baseUrl else "$baseUrl/")
    }

    /** 使用者改過的模型名優先，否則用 Remote Config 的預設。 */
    suspend fun model(provider: CopilotProvider): String =
        prefs.model(provider.id)?.takeIf { it.isNotBlank() } ?: defaultModel(provider)

    fun defaultModel(provider: CopilotProvider): String {
        val json = remoteConfig.string(RemoteConfigKeys.COPILOT_MODELS, RemoteConfigKeys.COPILOT_MODELS_DEFAULT)
        return parseObject(json)?.get(provider.id)?.jsonPrimitive?.content
            ?: parseObject(RemoteConfigKeys.COPILOT_MODELS_DEFAULT)?.get(provider.id)?.jsonPrimitive?.content
            ?: ""
    }

    /** 每次提問的估價（美元微單位）；沒列的模型算 0。 */
    fun priceMicros(model: String): Long {
        val json = remoteConfig.string(RemoteConfigKeys.COPILOT_PRICES, RemoteConfigKeys.COPILOT_PRICES_DEFAULT)
        return parseObject(json)?.get(model)?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
    }

    /** 每份攻略的估價（美元微單位，依服務商 id，docs/23/08 §3.7）；沒列的服務商算 0。 */
    fun guidePriceMicros(provider: CopilotProvider): Long {
        val json = remoteConfig.string(RemoteConfigKeys.COPILOT_GUIDE_PRICES, RemoteConfigKeys.COPILOT_GUIDE_PRICES_DEFAULT)
        return parseObject(json)?.get(provider.id)?.jsonPrimitive?.content?.toLongOrNull()
            ?: parseObject(RemoteConfigKeys.COPILOT_GUIDE_PRICES_DEFAULT)?.get(provider.id)?.jsonPrimitive?.content?.toLongOrNull()
            ?: 0L
    }

    private fun parseObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }
}
