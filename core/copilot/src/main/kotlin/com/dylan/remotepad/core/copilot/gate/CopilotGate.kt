package com.dylan.remotepad.core.copilot.gate

import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** 入口該不該出現、出現後該長什麼樣（docs/23/06 §3.10）。 */
enum class CopilotAvailability {
    /** Remote Config 關掉：入口、設定分區、FAQ 分區全部不出現。 */
    DISABLED_REMOTE,

    /** 使用者沒開：串流頁無入口，設定頁可開。 */
    OFF,

    /** 開了但沒 key：串流頁入口顯示「去設定」。 */
    NO_KEY,

    READY,
}

@Singleton
class CopilotGate @Inject constructor(
    private val prefs: CopilotPreferences,
    private val remoteConfig: AppRemoteConfig,
) {
    val remoteEnabled: Boolean
        get() = remoteConfig.boolean(RemoteConfigKeys.COPILOT_ENABLED, RemoteConfigKeys.COPILOT_ENABLED_DEFAULT)

    /**
     * 攻略搜尋的遠端開關（docs/23/08 §3.7），獨立於 [remoteEnabled]：出事時只關攻略、問畫面照常。
     * 跟 [availability] 一樣掛在偏好 flow 上，每次偏好變動時重讀一次 Remote Config。
     */
    val guideEnabled: Flow<Boolean> = prefs.settings
        .map { remoteConfig.boolean(RemoteConfigKeys.COPILOT_GUIDE_ENABLED, RemoteConfigKeys.COPILOT_GUIDE_ENABLED_DEFAULT) }
        .distinctUntilChanged()

    /** 有沒有 key 由偏好裡的密文欄位判斷（不解密），這條 flow 不會每次都去碰 Keystore。 */
    val availability: Flow<CopilotAvailability> = prefs.settings.map { s ->
        when {
            !remoteEnabled -> CopilotAvailability.DISABLED_REMOTE
            !s.enabled -> CopilotAvailability.OFF
            s.providerId == null || CopilotProvider.fromId(s.providerId) == null -> CopilotAvailability.NO_KEY
            s.providerId !in s.keyProviders -> CopilotAvailability.NO_KEY
            else -> CopilotAvailability.READY
        }
    }
}
