package com.dylan.remotepad.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.common.corekit.billing.ProManager
import com.dylan.remotepad.core.copilot.gate.CopilotGate
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.prefs.PrivacyPreferences
import com.dylan.remotepad.core.data.prefs.PsnManualProxy
import com.dylan.remotepad.core.data.prefs.PsnProxyMode
import com.dylan.remotepad.core.data.prefs.StreamPreferences
import com.dylan.remotepad.core.data.prefs.StreamSettings
import com.dylan.remotepad.core.data.prefs.UiPreferences
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.net.route.LocalProxyDetector
import com.dylan.remotepad.core.net.route.PsnReachProbe
import com.dylan.remotepad.core.net.route.PsnReachResult
import com.dylan.remotepad.core.session.SignalProxy
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.pro.ProAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 「Video quality」列要顯示的生效值。
 *
 * @param capped 偏好被免費層上限夾住；true 時那一列要補一行說明（三-1）。只有畫質收費且未購買時
 *   才可能為 true（17 D10），現在畫質免費，恆 false。
 */
data class EffectiveQuality(val height: Int, val fps: Int, val capped: Boolean)

/** PSN 連線代理對話框裡「偵測本機代理」的狀態。 */
sealed interface ProxyDetectState {
    data object Idle : ProxyDetectState
    data object Running : ProxyDetectState
    /**
     * @param applied 對話框已經把這個結果填進欄位。結果只填一次：狀態活在 ViewModel 裡、
     *   旋轉後對話框重建還會看到它，不標記的話使用者手改過的欄位會又被蓋回偵測值
     */
    data class Found(val proxy: SignalProxy, val applied: Boolean = false) : ProxyDetectState
    data object NotFound : ProxyDetectState
}

/** PSN 連線代理對話框裡「測試連線」的狀態。 */
sealed interface ProxyTestState {
    data object Idle : ProxyTestState
    data object Running : ProxyTestState
    data class Done(val result: PsnReachResult) : ProxyTestState
}

/**
 * 設定頁、外觀頁與隱私頁共用：主題、統計開關、串流設定摘要與 Pro 狀態。
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uiPreferences: UiPreferences,
    private val privacyPreferences: PrivacyPreferences,
    private val networkPreferences: NetworkPreferences,
    private val streamPreferences: StreamPreferences,
    private val proAccess: ProAccess,
    private val analytics: AppAnalytics,
    private val remoteConfig: AppRemoteConfig,
    private val localProxyDetector: LocalProxyDetector,
    private val psnReachProbe: PsnReachProbe,
    editionProvider: EditionProvider,
    copilotGate: CopilotGate,
) : ViewModel() {

    /**
     * 付費下載期（17 D9）：Pro 入口區塊與 debug 模擬身分列都不渲染。
     *
     * 畫面一律讀這個值——判定集中在注入的 [EditionProvider]，進頁時取一次。
     */
    val paidEdition: Boolean = editionProvider.edition == AppEdition.PAID

    /**
     * 設定頁（含 TV 設定頁）的 Pro 販售區要不要渲染：免費身分而且現在真的有東西在賣（17 D10）。
     *
     * 既有功能全部免費；[ProAccess.sellsAnything] 只看直播那一組，`live_watermark_paid` 預設開，所以免費版預設會出現
     * （至少在賣關浮水印）。付費版本來就不渲染；TV 設定頁另外寫死不渲染（TV 沒有直播）。
     * debug 模擬身分列不看這個值，仍只看 [paidEdition]。
     */
    val proOffered: Boolean = !paidEdition && proAccess.sellsAnything

    /**
     * Pro 入口副標講哪一版（docs/28 §9.7）：true 是新用戶，列 Pro 的直播功能；false 是早期用戶，
     * 進階功能本來就免費，只講關浮水印。整次啟動不變，進頁取一次。
     */
    val liveAdvancedOffered: Boolean = proAccess.sellsLiveAdvanced

    /** AI 副駕駛分區要不要出現（docs/23/06 §3.10 `copilot_enabled`）；和 [paidEdition] 一樣進頁時取一次。 */
    val copilotRemoteEnabled: Boolean = copilotGate.remoteEnabled

    /**
     * 目前主題；null＝偏好還沒讀到。初值不用 [UiTheme.Default]：沒選過主題的人預設哪套
     * 要看安裝來源，固定初值會讓外觀頁先框住 HUD、設定列先寫 HUD，下一幀才跳成 Sunset。
     */
    val theme: StateFlow<UiTheme?> = uiPreferences.theme
        .map(UiTheme::fromKey)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    val analyticsEnabled: StateFlow<Boolean> = privacyPreferences.analyticsEnabled
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            PrivacyPreferences.DEFAULT_ANALYTICS_ENABLED,
        )

    /**
     * 網路區「埠猜測」那一列的開關（07 §3.6、§16 決策 4）。
     *
     * 為什麼要有這顆：`stream_remote_fail_nat_symmetric` 的失敗文案直接叫使用者「到設定裡
     * 打開埠猜測」，但在 R3 之前設定頁根本沒有這一列，只有 DataStore 的 key（10 §4 R3）。
     * 文案指到不存在的開關比沒有文案更糟。
     *
     * 預設關（07 §16 決策 4）：埠猜測會一次開很多 socket，對絕大多數人沒有好處；
     * 遠端連線頁在探測到隨機埠分配時會自己打開一次，這一列是給「探測不準、想手動硬開」的人。
     */
    val portGuessing: StateFlow<Boolean> = networkPreferences.portGuessing
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            NetworkPreferences.DEFAULT_PORT_GUESSING,
        )

    /** 網路區「在家自動改走區網」：主機在同一個區網時，遠端連線改走本地串流（預設開）。 */
    val remotePreferLocal: StateFlow<Boolean> = networkPreferences.remotePreferLocal
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            NetworkPreferences.DEFAULT_REMOTE_PREFER_LOCAL,
        )

    /**
     * debug 包限定的「本地區網直連（跳過 VPN）」開關。
     *
     * 打開時 `LocalLanBypassCoordinator` 會把原生 UDP 綁回 Wi-Fi／乙太網路；關掉回到目前的路由。
     * release 包不渲染這一列，值也預設關。
     */
    val debugLocalLanBypass: StateFlow<Boolean> = networkPreferences.debugLocalLanBypass
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            NetworkPreferences.DEFAULT_DEBUG_LOCAL_LAN_BYPASS,
        )

    /**
     * 行動數據下自動降到 720p／30fps（19 A1）。
     *
     * 讀寫的是 [NetworkPreferences.cellularAuto720p]，跟建立串流會話讀的是同一個值；
     * 以前這一列寫的是 StreamPreferences 裡另一個沒人讀的 key，切了等於沒切。
     */
    val cellularAuto720p: StateFlow<Boolean> = networkPreferences.cellularAuto720p
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            NetworkPreferences.DEFAULT_CELLULAR_AUTO_720P,
        )

    /**
     * 網路區「PSN 連線代理」（大陸等連不上 PSN 的地區用）。
     *
     * 只影響 PSN 信令（登入、token、打洞前的 session 管理與推播）；串流的 UDP 一律直連，
     * 那條路由 core-net 的 `RemoteRouteResolver` 另外處理。下一次遠端連線或登入才生效。
     */
    val psnProxyMode: StateFlow<PsnProxyMode> = networkPreferences.psnProxyMode
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            NetworkPreferences.DEFAULT_PSN_PROXY_MODE,
        )

    /** 手動代理的三個欄位；模式不是手動時也保留上一次填的值，切回手動直接帶出來。 */
    val psnManualProxy: StateFlow<PsnManualProxy> = networkPreferences.psnManualProxy
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), PsnManualProxy())

    private val _proxyDetect = MutableStateFlow<ProxyDetectState>(ProxyDetectState.Idle)
    val proxyDetect: StateFlow<ProxyDetectState> = _proxyDetect.asStateFlow()

    private val _proxyTest = MutableStateFlow<ProxyTestState>(ProxyTestState.Idle)
    val proxyTest: StateFlow<ProxyTestState> = _proxyTest.asStateFlow()

    private var detectJob: Job? = null
    private var testJob: Job? = null

    /** 存檔。手動模式的欄位不合格時不存（對話框那邊已經擋過，這裡是最後一道）。 */
    fun savePsnProxy(mode: PsnProxyMode, manual: PsnManualProxy) {
        if (mode == PsnProxyMode.MANUAL && !manual.isValid) return
        viewModelScope.launch {
            // 不是手動模式也照存欄位：使用者填到一半改選自動，下次切回手動不必重打
            if (manual.isValid) networkPreferences.setPsnManualProxy(manual)
            networkPreferences.setPsnProxyMode(mode)
        }
    }

    /** 掃本機常見代理埠；找到的結果由對話框填進欄位。 */
    fun detectLocalProxy() {
        if (_proxyDetect.value == ProxyDetectState.Running) return
        _proxyDetect.value = ProxyDetectState.Running
        // LAZY 先登記再啟動：viewModelScope 是 Main.immediate，直接 launch 的話主體會在
        // detectJob 賦值之前就開始跑，下面「是不是自己」的比對就不可靠
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val found = try {
                localProxyDetector.detect()
            } catch (e: CancellationException) {
                // 對話框關掉時被取消：不能吞掉往下寫 NotFound，否則下次打開會看到上一次的殘留結果
                throw e
            } catch (e: Exception) {
                null
            }
            // 再確認一次自己還是目前那個工作：取消與重新開始之間，舊工作可能剛好跑完而沒遇到取消點
            if (detectJob !== coroutineContext[Job]) return@launch
            _proxyDetect.value = found?.let { ProxyDetectState.Found(it) } ?: ProxyDetectState.NotFound
        }
        detectJob = job
        job.start()
    }

    /** 對話框把偵測結果填進欄位之後呼叫；之後同一個結果不再自動填。 */
    fun markDetectedProxyApplied() {
        val current = _proxyDetect.value
        if (current is ProxyDetectState.Found && !current.applied) {
            _proxyDetect.value = current.copy(applied = true)
        }
    }

    /** 用對話框裡目前填的代理測一次 PSN 可達性（不存檔）。 */
    fun testPsnProxy(proxy: SignalProxy) {
        testJob?.cancel()
        _proxyTest.value = ProxyTestState.Running
        // 與偵測同一套：被新的一次測試或關閉對話框取代後，舊結果不能再寫回來
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = psnReachProbe.probe(proxy)
            if (testJob !== coroutineContext[Job]) return@launch
            _proxyTest.value = ProxyTestState.Done(result)
        }
        testJob = job
        job.start()
    }

    /**
     * 對話框裡的類型、主機或埠改了：上一次的測試結果講的是舊值，留著會讓人以為新值也測過。
     * 還在跑的那一次一併取消。
     */
    fun clearPsnProxyTest() {
        if (_proxyTest.value == ProxyTestState.Idle && testJob == null) return
        testJob?.cancel()
        testJob = null
        _proxyTest.value = ProxyTestState.Idle
    }

    /** 對話框關掉時呼叫：還在跑的偵測與測試一併取消，下次打開是乾淨的。 */
    fun resetPsnProxyDialog() {
        detectJob?.cancel()
        testJob?.cancel()
        detectJob = null
        testJob = null
        _proxyDetect.value = ProxyDetectState.Idle
        _proxyTest.value = ProxyTestState.Idle
    }

    /** 設定頁「Video quality」列的摘要與「Scaling」列讀這個。 */
    val streamSettings: StateFlow<StreamSettings> = streamPreferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), StreamSettings.DEFAULT)

    /** 購買狀態（Billing 買過，或付費下載期裝進來）。只給 Pro 區分「已解鎖／升級」兩種寫法用，不拿來判定功能。 */
    val isPro: StateFlow<Boolean> = proAccess.isPro

    /**
     * 子母畫面是否被鎖：收費而且沒買（17 D10）。現在 PiP 免費，恆 false。
     * 初值用目前值，進頁第一幀不閃 PRO 標籤。
     */
    val pipLocked: StateFlow<Boolean> = proAccess.isPro
        .map { pro -> proAccess.gates.requiresPro(ProFeature.PIP) && !pro }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), proAccess.locked(ProFeature.PIP))

    /**
     * 「離開 app 時縮成小窗」（01 §4.3 PiP；曾是 Pro 權益，17 D10 起免費）。
     *
     * 偏好本身誰都讀得到；PiP 收費且未購買時設定頁不讓切換，串流頁生效時同樣會再看一次解鎖狀態。
     */
    val pipOnLeave: StateFlow<Boolean> = streamPreferences.pipOnLeave
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), StreamPreferences.DEFAULT_PIP_ON_LEAVE)

    fun setPipOnLeave(enabled: Boolean) {
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "pip_on_leave:$enabled")
        viewModelScope.launch { streamPreferences.setPipOnLeave(enabled) }
    }

    /**
     * 「Video quality」列要顯示的**生效值**（實機回饋 三-1）。
     *
     * 以前直接顯示持久化偏好：用過 Pro（或 debug 模擬過 Pro）之後即使失去 Pro，這一列
     * 仍寫 1080p / 60fps，而建立會話時跑的是免費檔，兩邊對不上。上限來源與建立會話時
     * 同一份（Remote Config 的 `free_stream_max_profile`），所以後台放寬免費上限時
     * 這一列也會跟著動。畫質不收費（17 D10，現在）時沒有上限可夾，顯示的就是偏好本身。
     */
    val effectiveQuality: StateFlow<EffectiveQuality> =
        combine(streamSettings, isPro) { settings, pro ->
            effectiveQuality(settings, locked = proAccess.gates.requiresPro(ProFeature.QUALITY) && !pro)
        }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                EffectiveQuality(StreamSettings.DEFAULT.resolution.height, StreamSettings.DEFAULT.fps.value, false),
            )

    private fun effectiveQuality(settings: StreamSettings, locked: Boolean): EffectiveQuality {
        if (!locked) return EffectiveQuality(settings.resolution.height, settings.fps.value, capped = false)
        // 與畫質頁共用同一份解析（三-1）：兩邊各寫一次 parse 是上一輪留下的雙來源
        val cap = remoteConfig.freeTierCap()
        val height = minOf(settings.resolution.height, cap.resolution.height)
        val fps = minOf(settings.fps.value, cap.maxFps)
        // 只有「偏好被夾住」才提示，避免免費使用者每次進設定頁都看到一行無關的說明
        return EffectiveQuality(height, fps, capped = height < settings.resolution.height || fps < settings.fps.value)
    }

    /** 進頁面與從付費牆回來時重讀購買狀態。 */
    fun refreshProState() = proAccess.refresh()

    /** 設定頁的 Pro 入口（04 §5.5 第四個付費點）。入口型來源只看購買；入口本身只在 [proOffered] 時渲染。 */
    fun openPaywall(onPaywall: (source: String) -> Unit) {
        proAccess.gate(ProAccess.SOURCE_SETTINGS, onPaywall)
    }

    fun setTheme(theme: UiTheme) {
        viewModelScope.launch { uiPreferences.setTheme(theme.key) }
    }

    fun setAnalyticsEnabled(enabled: Boolean) {
        viewModelScope.launch { privacyPreferences.setAnalyticsEnabled(enabled) }
    }

    /** 埠猜測開關（07 §3.6、§16 決策 4）；下一次遠端連線才生效，不影響進行中的會話。 */
    fun setPortGuessing(enabled: Boolean) {
        viewModelScope.launch { networkPreferences.setPortGuessing(enabled) }
    }

    /** 自動改路開關；下一次按遠端連線才生效。 */
    fun setRemotePreferLocal(enabled: Boolean) {
        viewModelScope.launch { networkPreferences.setRemotePreferLocal(enabled) }
    }

    /** debug 本地區網直連；下一次探索／喚醒／本地連線才生效，進行中的會話不受影響。 */
    fun setDebugLocalLanBypass(enabled: Boolean) {
        viewModelScope.launch { networkPreferences.setDebugLocalLanBypass(enabled) }
    }

    /** 比例三選一：等比 → 拉伸 → 裁切 → 等比（01 §4.3）。 */
    fun cycleScaling() {
        val values = VideoScaling.entries
        val next = values[(values.indexOf(streamSettings.value.scaling) + 1) % values.size]
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "scaling:${next.storageKey}")
        viewModelScope.launch { streamPreferences.setScaling(next) }
    }

    /** 行動數據降 720p 開關（19 A1）；下一次建立會話才生效。埋點參數沿用舊的 mobile_data。 */
    fun setCellularAuto720p(enabled: Boolean) {
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "mobile_data:$enabled")
        viewModelScope.launch { networkPreferences.setCellularAuto720p(enabled) }
    }

    // ---- debug 模擬身份（corekit README §3.3）：release 包看不到這一列，也不會呼叫到 ----

    private val _debugIdentity = MutableStateFlow(ProManager.getDebugIdentity(context))

    /** 目前的模擬身份，取值同 `ProManager.IDENTITY_*`。 */
    val debugIdentity: StateFlow<Int> = _debugIdentity.asStateFlow()

    /** 直接指定模擬身份（設定的 debug 清單用）。 */
    fun setDebugIdentity(identity: Int) {
        // setDebugIdentity 內部已經 notifyProState，Application 的 proStateListener 會鏡像到快取
        ProManager.setDebugIdentity(context, identity)
        _debugIdentity.value = identity
        proAccess.refresh()
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
