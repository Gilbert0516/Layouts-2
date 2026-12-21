package com.dylan.remotepad.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import android.content.Context
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.BitrateMode
import com.dylan.remotepad.core.data.prefs.DecoderSelection
import com.dylan.remotepad.core.data.prefs.StreamCodec
import com.dylan.remotepad.core.media.DecoderCatalog
import com.dylan.remotepad.core.media.DecoderInfo
import com.dylan.remotepad.core.media.DeviceVideoCapability
import com.dylan.remotepad.core.session.FreeTierCap
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.session.VideoCapability
import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamPreferences
import com.dylan.remotepad.core.data.prefs.StreamResolution
import com.dylan.remotepad.core.data.prefs.StreamSettings
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.pro.ProAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Remote Config 的免費層上限（04 §4.6 `free_stream_max_profile`）。
 *
 * 抽成擴充函式讓畫質頁與設定頁讀同一份（實機回饋 三-1）：以前 [QualityRules] 硬編 720p30、
 * 設定頁摘要卻讀 Remote Config，後台一放寬免費上限，畫質頁的 PRO 標籤與 gate 就跟建立會話時
 * 真正生效的上限對不上。解析失敗一律回 [FreeTierCap.Default]，遠端值壞掉不會把門打開。
 */
fun AppRemoteConfig.freeTierCap(): FreeTierCap = runCatching {
    FreeTierCap.parse(
        string(RemoteConfigKeys.FREE_STREAM_MAX_PROFILE, RemoteConfigKeys.FREE_STREAM_MAX_PROFILE_DEFAULT),
    )
}.getOrDefault(FreeTierCap.Default)

/**
 * 免費層與 Pro 檔位的判定（01 §3）。純函式，方便直接驗。
 *
 * `isProOnly` 只回答「這個檔位屬不屬於 Pro 檔」，不回答「現在擋不擋」：畫質收不收費由
 * [com.dylan.remotepad.core.session.ProGates] 決定（17 D10），收費且未購買才擋，現在畫質免費。
 *
 * 上限不寫死在這裡：一律由呼叫端傳 [FreeTierCap] 進來（同一份 Remote Config 解析，見
 * [freeTierCap]），畫質頁的 PRO 標籤、gate、設定頁摘要與 `StreamPolicy.enforce()` 四處同源。
 * UI 只是第一道門，真正的硬約束在 core-session 建立會話時做（02 §9、04 §5.5）。
 */
object QualityRules {

    /** 手調位元率的預設起始值：落在 2 到 50 Mbps 之間的中段。 */
    const val DEFAULT_MANUAL_KBPS: Int = 10_000

    fun isProOnly(value: StreamResolution, cap: FreeTierCap): Boolean = value.height > cap.resolution.height

    fun isProOnly(value: StreamFps, cap: FreeTierCap): Boolean = value.value > cap.maxFps

    fun isProOnly(value: BitrateMode): Boolean = value is BitrateMode.Manual

    /** HEVC 與 HDR 都是 Pro 檔位（01 §3）；只有 H.264 免費。 */
    fun isProOnly(value: StreamCodec): Boolean = value != StreamCodec.H264

    /**
     * 這個編碼檔位在這台裝置上為什麼不能用（02 §4）；能用時回 null。
     *
     * H.264 一定可以；HEVC 要裝置有解碼器、而且遠端配置沒把它關掉；
     * HDR10 還要解碼器吃 Main10、螢幕支援 HDR10——螢幕不支援時送 HDR 出去只會得到一片死白。
     * 原因分開回，畫質頁才能講清楚是「這台裝置不行」還是「螢幕不行」。
     */
    fun unavailableReason(
        value: StreamCodec,
        capability: VideoCapability,
        hevcEnabled: Boolean,
    ): CodecUnavailableReason? = when {
        value == StreamCodec.H264 -> null
        !hevcEnabled -> CodecUnavailableReason.REMOTE_DISABLED
        !capability.canPlayHevc -> CodecUnavailableReason.DEVICE
        value == StreamCodec.HEVC -> null
        !capability.hevcMain10 -> CodecUnavailableReason.DEVICE
        !capability.displayHdr10 -> CodecUnavailableReason.SCREEN
        else -> null
    }

    fun isAvailable(value: StreamCodec, capability: VideoCapability, hevcEnabled: Boolean): Boolean =
        unavailableReason(value, capability, hevcEnabled) == null

    fun clampManualKbps(kbps: Int): Int = kbps.coerceIn(BitrateMode.MIN_KBPS, BitrateMode.MAX_KBPS)
}

/** 編碼檔位不能用的原因，對應畫質頁選項底下的說明。 */
enum class CodecUnavailableReason {
    /** Remote Config 把 HEVC 關掉了（02 §15）。 */
    REMOTE_DISABLED,

    /** 沒有 HEVC 解碼器，或 HDR 檔位的解碼器不吃 Main10。 */
    DEVICE,

    /** 解碼沒問題，但螢幕不支援 HDR10。 */
    SCREEN,
}

/** 因為未解鎖而被擋下的選擇；購買成功後直接套用一次（01 §4.10）。 */
internal sealed interface PendingProChoice {
    data class Resolution(val value: StreamResolution) : PendingProChoice
    data class Fps(val value: StreamFps) : PendingProChoice
    data class Bitrate(val kbps: Int) : PendingProChoice

    /** 解碼器選擇（自動／硬體／指定名稱）。 */
    data class Decoder(val selection: DecoderSelection) : PendingProChoice

    /** 編碼檔位（HEVC／HDR）。 */
    data class Codec(val value: StreamCodec) : PendingProChoice
}

/**
 * 畫質頁（01 §4.3）。讀寫 [StreamPreferences]，Pro 檔位先過 [ProAccess.gate]。
 *
 * 17 D10 起畫質與 FSR 收費且未購買才擋，現在都免費：[qualityLocked]／[fsrLocked] 恆 false、gate 一律放行。
 */
@HiltViewModel
class QualityViewModel @Inject constructor(
    private val streamPreferences: StreamPreferences,
    private val proAccess: ProAccess,
    private val analytics: AppAnalytics,
    private val remoteConfig: AppRemoteConfig,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    /**
     * 這台裝置的解碼能力。探測一次就快取：列舉解碼器與讀 Display 都不便宜，
     * 而且在同一支手機上不會變。
     */
    val capability: VideoCapability by lazy { DeviceVideoCapability.detect(context) }

    /** HEVC 的遠端開關（02 §15：出問題時可以遠端關掉，不必等發版）。 */
    val hevcEnabled: Boolean
        get() = remoteConfig.boolean(RemoteConfigKeys.FEATURE_STREAM_HEVC_ENABLED, true)

    /**
     * 免費層上限（三-1）。畫面上的 PRO 標籤與這裡的 gate 都讀它，與設定頁摘要同一份來源。
     *
     * 每次取值都重讀 Remote Config：值在同一次啟動裡幾乎不會變，但重讀的成本只是一次
     * 記憶體查表，不值得為它多一條 Flow。
     */
    val freeTierCap: FreeTierCap
        get() = remoteConfig.freeTierCap()

    val settings: StateFlow<StreamSettings> = streamPreferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), StreamSettings.DEFAULT)

    /** 畫質 Pro 檔位是否被鎖（收費且未購買，17 D10）；畫面上的 PRO 標籤與免費層上限提示看這個。 */
    val qualityLocked: StateFlow<Boolean> = lockedFlow(ProFeature.QUALITY)

    /** FSR 是否被鎖（收費且未購買，17 D10）。 */
    val fsrLocked: StateFlow<Boolean> = lockedFlow(ProFeature.FSR)

    /** 剛剛被付費牆擋下的選擇；解鎖後套用一次就清掉，不會重複寫入。 */
    private var pendingProChoice: PendingProChoice? = null

    init {
        viewModelScope.launch {
            proAccess.isPro.collect {
                // pending 只會是畫質檔位（FSR 被擋不記）；購買狀態一變、畫質解鎖了就套用
                if (proAccess.locked(ProFeature.QUALITY)) return@collect
                val pending = pendingProChoice ?: return@collect
                pendingProChoice = null
                apply(pending)
            }
        }
    }

    /** 進頁面與從付費牆回來時重讀 Pro 狀態（01 §4.10：購買後回原位置直接套用）。 */
    fun refreshProState() = proAccess.refresh()

    fun selectResolution(value: StreamResolution, onPaywall: (source: String) -> Unit) {
        if (QualityRules.isProOnly(value, freeTierCap) && !gate(onPaywall)) {
            pendingProChoice = PendingProChoice.Resolution(value)
            return
        }
        write(RESOLUTION, value.storageKey) { streamPreferences.setResolution(value) }
    }

    fun selectFps(value: StreamFps, onPaywall: (source: String) -> Unit) {
        if (QualityRules.isProOnly(value, freeTierCap) && !gate(onPaywall)) {
            pendingProChoice = PendingProChoice.Fps(value)
            return
        }
        write(FPS, value.storageKey) { streamPreferences.setFps(value) }
    }

    /**
     * 選編碼。HEVC 與 HDR 都是 Pro 檔位（01 §3），所以先擋裝置能力、再過付費牆（收費且未購買才擋，17 D10 起免費）。
     *
     * 能力那一道不分免費或 Pro：裝置播不出來的東西，有買也不該讓他選——選了只會得到
     * 一個連線後才發現的失敗。
     */
    fun selectCodec(value: StreamCodec, onPaywall: (source: String) -> Unit) {
        if (!QualityRules.isAvailable(value, capability, hevcEnabled)) return
        if (QualityRules.isProOnly(value) && !gate(onPaywall)) {
            pendingProChoice = PendingProChoice.Codec(value)
            return
        }
        write(CODEC, value.storageKey) { streamPreferences.setCodec(value) }
    }

    /** 畫面比例：免費功能，直接寫入設定。 */
    fun selectScaling(value: VideoScaling) {
        viewModelScope.launch { streamPreferences.setScaling(value) }
    }

    /**
     * 這台裝置上支援 [codec] 的解碼器（02 §4）。
     *
     * 清單來自系統而不是寫死：同一顆晶片在不同韌體上會多出或少掉解碼器，寫死的清單
     * 遲早會出現「選了一個不存在的名字」。UI 用 `remember(codec)` 快取，不必每次重畫都問。
     */
    fun decoderOptions(codec: StreamCodec): List<DecoderInfo> = DecoderCatalog.available(codec.mimeType)

    /**
     * 選解碼器：自動／只挑硬體／指定某一個（01 §4.3；屬畫質 Pro 檔，17 D10 起免費，收費且未購買才擋）。
     *
     * 被付費牆擋下時把選擇記著，解鎖後自動套用一次——與解析度、幀率同一套規則。
     */
    fun selectDecoder(selection: DecoderSelection, onPaywall: (source: String) -> Unit) {
        if (!gate(onPaywall)) {
            pendingProChoice = PendingProChoice.Decoder(selection)
            return
        }
        apply(PendingProChoice.Decoder(selection))
    }

    fun selectAutoBitrate() {
        pendingProChoice = null
        write(BITRATE, "auto") { streamPreferences.setBitrate(BitrateMode.Auto) }
    }

    /**
     * FSR 開關（01 §4.3；曾是 Pro，17 D10 起免費，收費且未購買才擋）。
     *
     * 這是設定層的開關，不是串流中的即時切換：GL 路徑是另一條管線，建起來之後才改
     * 只會下一場生效。所以這裡只寫設定，串流頁讀到的時候才決定走不走 GL。
     */
    fun selectFsr(enabled: Boolean, onPaywall: (source: String) -> Unit) {
        if (enabled && !proAccess.gate(ProFeature.FSR, onPaywall)) return
        write("fsr", enabled.toString()) { streamPreferences.setFsrEnabled(enabled) }
    }

    /** 銳化強度，0 最銳、2 最鈍（02 §4）。滑桿放開時才寫入。 */
    fun commitFsrSharpness(value: Float) {
        // 與畫面上滑桿的顯示條件（fsrLocked）同源
        if (proAccess.locked(ProFeature.FSR)) return
        viewModelScope.launch { streamPreferences.setFsrSharpness(value) }
    }

    /**
     * 切到手調位元率。[kbps] 為 null 時沿用目前值或預設起始值。
     */
    fun selectManualBitrate(kbps: Int? = null, onPaywall: (source: String) -> Unit) {
        val target = QualityRules.clampManualKbps(kbps ?: currentManualKbps())
        if (!gate(onPaywall)) {
            pendingProChoice = PendingProChoice.Bitrate(target)
            return
        }
        write(BITRATE, target.toString()) { streamPreferences.setBitrate(BitrateMode.Manual(target)) }
    }

    /** 滑桿放開時才寫入，避免拖曳期間狂寫 DataStore。 */
    fun commitManualBitrate(kbps: Int) {
        if (proAccess.locked(ProFeature.QUALITY)) return
        val target = QualityRules.clampManualKbps(kbps)
        write(BITRATE, target.toString()) { streamPreferences.setBitrate(BitrateMode.Manual(target)) }
    }

    private fun currentManualKbps(): Int =
        (settings.value.bitrate as? BitrateMode.Manual)?.kbps ?: QualityRules.DEFAULT_MANUAL_KBPS

    /** 畫質 Pro 檔位的付費點：畫質不收費時直接放行、不報 paywall_trigger（17 D10）。 */
    private fun gate(onPaywall: (source: String) -> Unit): Boolean =
        proAccess.gate(ProFeature.QUALITY, onPaywall)

    /** 由購買狀態推出「這個功能被不被鎖」；初值用目前值，進頁第一幀不閃 PRO 標籤。 */
    private fun lockedFlow(feature: ProFeature): StateFlow<Boolean> = proAccess.isPro
        .map { pro -> proAccess.gates.requiresPro(feature) && !pro }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), proAccess.locked(feature))

    private fun apply(choice: PendingProChoice) {
        when (choice) {
            is PendingProChoice.Resolution ->
                write(RESOLUTION, choice.value.storageKey) { streamPreferences.setResolution(choice.value) }
            is PendingProChoice.Fps ->
                write(FPS, choice.value.storageKey) { streamPreferences.setFps(choice.value) }
            is PendingProChoice.Bitrate ->
                write(BITRATE, choice.kbps.toString()) {
                    streamPreferences.setBitrate(BitrateMode.Manual(choice.kbps))
                }
            is PendingProChoice.Codec ->
                write(CODEC, choice.value.storageKey) { streamPreferences.setCodec(choice.value) }
            is PendingProChoice.Decoder -> {
                val value = when (val selection = choice.selection) {
                    DecoderSelection.Auto -> "auto"
                    DecoderSelection.Hardware -> "hardware"
                    is DecoderSelection.Named -> "named"
                }
                // 指定名稱時把名字一起上報：想知道是不是某個解碼器特別常被選到或特別常出問題，
                // 沒有名字就只是一堆 "named"
                val detail = (choice.selection as? DecoderSelection.Named)?.name?.let { "$value:$it" } ?: value
                write(DECODER, detail) { streamPreferences.setDecoder(choice.selection) }
            }
        }
    }

    /** 事件值只有檔位代號，不含帳號、IP 或主機名稱（02 §8）。 */
    private fun write(field: String, value: String, block: suspend () -> Unit) {
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "$field:$value")
        viewModelScope.launch { block() }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val RESOLUTION = "resolution"
        const val FPS = "fps"
        const val CODEC = "codec"
        const val BITRATE = "bitrate"
        const val DECODER = "decoder"
    }
}
