package com.dylan.remotepad.feature.stream.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.util.Log
import android.view.Surface
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.prefs.ConsoleRefusalPreferences
import com.dylan.remotepad.core.data.prefs.DecoderSelection
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.prefs.BitrateMode
import com.dylan.remotepad.core.data.prefs.InputPreferences
import com.dylan.remotepad.core.data.prefs.OnboardingPreferences
import com.dylan.remotepad.core.data.prefs.PadVisibility
import com.dylan.remotepad.core.data.prefs.PerformanceOverlayStyle
import com.dylan.remotepad.core.data.prefs.ReviewPreferences
import com.dylan.remotepad.core.data.prefs.StreamCodec
import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamPreferences
import com.dylan.remotepad.core.data.prefs.StreamResolution
import com.dylan.remotepad.core.data.prefs.StreamSettings
import com.dylan.remotepad.core.data.prefs.StreamLayoutMode
import com.dylan.remotepad.core.data.prefs.StreamPadPreset
import com.dylan.remotepad.feature.stream.layout.LayoutRect
import com.dylan.remotepad.feature.stream.layout.StreamLayoutInput
import com.dylan.remotepad.feature.stream.layout.StreamLayoutKind
import com.dylan.remotepad.feature.stream.layout.StreamLayoutPlanner
import com.dylan.remotepad.feature.stream.layout.StreamPadLayoutResolver
import com.dylan.remotepad.feature.stream.layout.StreamWindow
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.data.repo.HostLoadResult
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import com.dylan.remotepad.core.data.repo.PadLayout as StoredPadLayout
import com.dylan.remotepad.core.data.repo.StoredHost
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry
import com.dylan.remotepad.core.input.gamepad.GamepadInfo
import com.dylan.remotepad.core.input.gamepad.GamepadMappingStore
import com.dylan.remotepad.core.input.gamepad.GamepadRumble
import com.dylan.remotepad.core.input.gamepad.GamepadTranslator
import com.dylan.remotepad.core.input.gamepad.mergeWith
import com.dylan.remotepad.core.input.aux.AuxInputRegistry
import com.dylan.remotepad.core.copilot.frame.FrameSourceRegistry
import com.dylan.remotepad.core.ui.hook.StreamOverlayHost
import com.dylan.remotepad.core.input.haptics.PadHaptics
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadLayoutSeeder
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.toPadLayout
import com.dylan.remotepad.core.input.touch.InputMerger
import com.dylan.remotepad.core.input.touch.PadEngineOutput
import com.dylan.remotepad.core.input.touch.PadLayoutSwitch
import com.dylan.remotepad.core.input.touch.VirtualPadEngine
import com.dylan.remotepad.core.media.MediaCodecVideoDecoder
import com.dylan.remotepad.core.media.MicrophoneCapture
import com.dylan.remotepad.core.media.gl.GlVideoRenderer
import com.dylan.remotepad.core.session.ConnectInfo
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.FreeTierCap
import com.dylan.remotepad.core.session.HostBusyRetry
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.session.ProGates
import com.dylan.remotepad.core.session.ProStateProvider
import com.dylan.remotepad.core.session.QuitReason
import com.dylan.remotepad.core.session.QuitReasonCategory
import com.dylan.remotepad.core.session.QuitReasonText
import com.dylan.remotepad.core.session.RemoteDiagnostics
import com.dylan.remotepad.core.session.RemoteRoute
import com.dylan.remotepad.core.session.RemoteSession
import com.dylan.remotepad.core.session.RemoteUdpBypass
import com.dylan.remotepad.core.session.SessionEvent
import com.dylan.remotepad.core.input.dualsense.DualSenseReport
import com.dylan.remotepad.core.input.dualsense.DualSenseUsb
import com.dylan.remotepad.core.input.dualsense.DualSenseUsbState
import com.dylan.remotepad.core.media.DecoderPolicy
import com.dylan.remotepad.core.media.DeviceVideoCapability
import com.dylan.remotepad.core.media.DecoderPreference
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.session.CodecFallback
import com.dylan.remotepad.core.session.CodecPolicy
import com.dylan.remotepad.core.session.ExternalDisplayPolicy
import com.dylan.remotepad.core.session.FormFactor
import com.dylan.remotepad.core.session.HolepunchSessionHolder
import com.dylan.remotepad.core.session.HostWakeup
import com.dylan.remotepad.core.session.ProRequiredException
import com.dylan.remotepad.core.session.WakeRetryPolicy
import com.dylan.remotepad.core.session.PaywallSource
import com.dylan.remotepad.core.session.SessionMode
import com.dylan.remotepad.core.session.VideoCapability
import com.dylan.remotepad.core.session.SessionState
import com.dylan.remotepad.core.session.StreamPolicy
import com.dylan.remotepad.core.session.VideoCodec
import com.dylan.remotepad.core.session.VideoFps
import com.dylan.remotepad.core.session.VideoProfile
import com.dylan.remotepad.core.session.VideoResolution
import com.dylan.remotepad.core.ui.input.GamepadEventSink
import com.dylan.remotepad.core.ui.pad.PadPointerEvent
import com.dylan.remotepad.feature.stream.StreamRoutes
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveUiSignals
import androidx.core.content.ContextCompat
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 串流結束或中斷的原因，UI 依此挑文案。 */
enum class StreamEndReason {
    /** 使用者自己結束，不彈對話框。 */
    USER_STOPPED,
    IN_USE,
    SHUTDOWN,
    VERSION_MISMATCH,
    UNREACHABLE,
    DISCONNECTED,
    UNKNOWN,

    /**
     * 配對成功，但主機拒絕了這一次連線（回饋 二-12）。
     *
     * 以前沒有這一條，`PSN_REGIST_FAILED` 落到 [UNKNOWN]，畫面只說「會話結束，原因不明」，
     * 而這正是回饋原句描述的場景。
     */
    REGIST_FAILED,

    /** 主機上的「啟用遠端遊玩」關著（主機回 0x80108b12）。以前落在 [UNKNOWN]。 */
    REMOTE_PLAY_OFF,

    /**
     * 遠端（PSN 打洞）的資料通道已經打通，但主機在串流建立途中就不收了（還沒看到第一個畫面）。
     *
     * 網路路徑是通的，所以不能沿用 [UNREACHABLE]（「資料通道沒打通、檢查 VPN」）或 [SHUTDOWN]
     * （「主機關機了」）的說法，那會把人帶去查網路或去開主機。由 [remoteEndReason] 從原本的原因改寫而來。
     */
    STREAM_SETUP_FAILED,
    HOST_NOT_FOUND,
    HOST_NEEDS_REPAIR,
    HOST_NO_ADDRESS,
}

/** 串流頁的連線階段。 */
sealed interface StreamPhase {
    data object Loading : StreamPhase
    data object Connecting : StreamPhase
    data object Streaming : StreamPhase

    /**
     * 畫面凍結、遮罩顯示中（01 §5.5）。
     *
     * [waking] 為 true 代表這一輪是「主機待機、送了喚醒封包在等它醒」（只有 TV 會走，見
     * [StreamSessionViewModel] 的 onQuit），這時 [max] 沒有意義，UI 要改說正在喚醒。
     */
    data class Reconnecting(
        val attempt: Int,
        val max: Int,
        val reason: StreamEndReason,
        val waking: Boolean = false,
    ) : StreamPhase

    /** TV：還沒接上實體手柄，會話先不建（docs/11 批次 9）。接上後自動往下走。 */
    data object WaitingForGamepad : StreamPhase

    /**
     * TV：這台裝置的串流要先購買（01 §3、06 §9；只在 TV 串流收費時出現，17 D10 起現在免費）。會話層已經拒絕建立，這不是連線失敗，
     * 不重試、不開連線醫生；Pro 狀態改變後由畫面呼叫 [StreamSessionViewModel.retryIfProUnlocked]。
     */
    data object ProRequired : StreamPhase

    /**
     * 會話結束；[canOpenDoctor] 為 true 時多給一顆「連線醫生」。
     *
     * [message] 是原生層給的文字。只有在原生連分類都給不出來（[QuitReason.NONE]）時才帶，
     * 因為那種情況下任何罐頭文案都是猜的，原生那句反而準（回饋 二-12）。
     *
     * [remote] 是這一場走 PSN 打洞：結束頁的「連不上」不能再叫人確認同一個 Wi-Fi，並多給「分享診斷記錄」。
     * [vpnHint] 是遠端會話以「原因不明」結束、這一輪連線開著 VPN、而且 UDP 沒能繞過 VPN
     * （沒有實體網路可綁，或綁定全部失敗）：補一句 VPN 繞過名單的提示。繞過已經生效時不提示。
     */
    data class Ended(
        val reason: StreamEndReason,
        val canOpenDoctor: Boolean = false,
        val message: String? = null,
        val remote: Boolean = false,
        val vpnHint: Boolean = false,
    ) : StreamPhase
}

/** 目前生效的畫質，已經過 [StreamPolicy.enforce]。 */
data class StreamQuality(val height: Int, val fps: Int, val codec: String)

/**
 * 畫面可以送到哪兩個地方（13 §4.3）。
 *
 * 兩邊的 Surface 各自來去：手機那個在串流頁的組合期間一直在（外接接管時它不再承載畫面，
 * 但 View 還在），電視那個跟著 `Presentation` 生滅。[StreamSessionViewModel] 同時記著兩邊，
 * 由 `rebindSurface` 決定這一刻綁哪一個——**外接優先**。
 */
enum class SurfaceTarget {
    /** 這台裝置自己的螢幕。 */
    PHONE,

    /** 外接螢幕上的 `Presentation`。 */
    EXTERNAL,
}

/** 外接顯示這一刻的狀態（13 §4.4）。 */
enum class ExternalDisplayState {
    /** 沒有偵測到可用的外接螢幕。 */
    NONE,

    /**
     * 偵測到了，但外接顯示收費且未購買，我們沒有接管（17 D10 起現在免費，不會出現）。
     *
     * 這不是「被擋住」：系統鏡像照常把整個手機畫面送到電視上，使用者看得到畫面，
     * 只是虛擬手柄也一起過去了，沒有「手機畫手柄、電視畫純遊戲」的分離。
     */
    LOCKED,

    /** 已接管：電視只顯示遊戲畫面，手機整面是手柄。 */
    ACTIVE,
}

/** 一次性提示。 */
enum class StreamNotice {
    SCREENSHOT_SAVED,
    SCREENSHOT_FAILED,
    KEY_FRAME_REQUESTED,

    /** 要了 HEVC 但這台裝置不支援（或遠端配置關掉了），已經降成 H.264。 */
    HEVC_UNAVAILABLE,

    /** 要了 HDR10 但解碼器或螢幕不夠，已經降成 SDR 的 HEVC。 */
    HDR_UNAVAILABLE,

    /** 要了 HEVC 或 HDR 但主機是 PS4（只送 H.264），已經降成 H.264。 */
    CODEC_PS4_H264,

    /** 要了 FSR 但這台裝置走不了 GL 路徑（沒有 GLES 3.1 或 EGL 初始化失敗），已經退回直出。 */
    FSR_UNAVAILABLE,

    /** 麥克風權限被拒（一-4）。 */
    MIC_DENIED,

    /** 有權限但開不起來（被其他 app 佔住、或主機不收）。 */
    MIC_FAILED,

    /** 還沒連上主機就按了 MIC 鍵。 */
    MIC_NOT_CONNECTED,
}

data class StreamUiState(
    val hostId: String = "",
    val hostName: String = "",
    /** 主機世代決定畫面手柄的鍵名（PS5 是 CREATE、PS4 是 SHARE，一-2）。 */
    val isPs5: Boolean = true,
    val phase: StreamPhase = StreamPhase.Loading,
    val quality: StreamQuality? = null,
    val aspectRatio: Float = DEFAULT_ASPECT_RATIO,
    val scaling: VideoScaling = VideoScaling.FIT,
    /** 首幀已經出現，可以收起「連線中」。 */
    val firstFrame: Boolean = false,
    val panelOpen: Boolean = false,
    val layout: PadLayout? = null,
    val padVisible: Boolean = true,
    /** 虛擬手柄顯示三態：自動／永遠顯示／永遠隱藏（01 §4.2）。 */
    val padVisibility: PadVisibility = PadVisibility.AUTO,
    val padAlpha: Float = DEFAULT_PAD_ALPHA,
    /** 按鍵背後的遮罩濃度；0 代表不畫（四-6）。 */
    val padScrim: Float = InputPreferences.DEFAULT_PAD_SCRIM,
    val gamepads: List<GamepadInfo> = emptyList(),
    /**
     * 要不要顯示「接上手把了，虛擬手柄要一起顯示嗎」的提示（一-1）。
     *
     * 與控制器頁同一套、讀寫同一個偏好：第一輪只修了控制器頁，串流頁的使用者
     * 接上手柄之後畫面上的手柄直接消失，看不出還有 ALWAYS 這個選項。
     */
    val padCoexistHint: Boolean = false,
    /** 麥克風通道是否已開（需要錄音權限與已連線）。 */
    val micActive: Boolean = false,
    val micMuted: Boolean = true,
    val loginPinRequested: Boolean = false,
    val loginPinIncorrect: Boolean = false,
    val notice: StreamNotice? = null,
    /**
     * 主機正在顯示不能串流的內容（27 A3）：畫面上常駐一條提示，主機回報恢復就收掉。
     *
     * 跟著 [RemoteSession.cantDisplay] 走，不是一次性的 [notice]：連線階段（`RP-Prohibit`）就可能是 true，
     * 而且要一直掛到主機說可以了為止。換一場會話（重連、就地套用畫質）與會話結束都歸零。
     */
    val cantDisplay: Boolean = false,
    /** 效能疊層開關（01 §4.3；曾是 Pro，17 D10 起免費）。 */
    val performanceOverlay: Boolean = false,
    /** 效能疊層樣式：精簡一行／詳細。 */
    val performanceOverlayStyle: PerformanceOverlayStyle = PerformanceOverlayStyle.COMPACT,
    /** 最近一張可以分享的截圖（快取副本）；沒有時為 null。 */
    val pendingShot: java.io.File? = null,
    /** 精簡串流模式：只顯示畫面，不畫虛擬手柄（01 §4.3）。 */
    val minimalMode: Boolean = false,
    /** USB 上的 DualSense 狀態（02 §6）。 */
    val dualSense: DualSenseUsbState = DualSenseUsbState.Absent,
    /** 離開 app 時縮成小窗（01 §4.3）：PiP 已解鎖（不收費或已購買，17 D10）且偏好開啟才為 true。 */
    val pipEnabled: Boolean = false,
    /** 快捷面板選的版面（01 §4.7）。 */
    val layoutMode: StreamLayoutMode = StreamLayoutMode.AUTO,
    /**
     * 串流頁這一刻用的手柄佈局檔位（15 §2.5、19 B2a）。
     *
     * 是「生效值」不是「偏好值」：sw360dp 以下的機器被硬退回 [StreamPadPreset.STANDARD]，
     * 選了自訂但那份佈局被刪掉時退回 [StreamPadPreset.COMPACT]。快捷面板要照這個值打勾，
     * 否則使用者會看到選了精簡但畫面上是標準。
     */
    val padPreset: StreamPadPreset = StreamPadPreset.COMPACT,
    /** 生效檔位是自訂時用的是哪一份；其他檔位為 null（19 B2a）。 */
    val customLayoutId: String? = null,
    /** 使用者自己的橫向佈局（不含內建、解不開的已略過），快捷面板的「自訂」列出這些。 */
    val customLayouts: List<StreamCustomLayout> = emptyList(),
    /** 依視窗與摺疊狀態實際採用的版面。 */
    val layoutKind: StreamLayoutKind = StreamLayoutKind.OVERLAY,
    /** 分割時畫面在視窗裡的位置（像素）；null 代表照舊填滿整個畫面。 */
    val videoRect: LayoutRect? = null,
    /** 這個視窗能不能分割（大螢幕或摺疊機）；手機上快捷面板不顯示版面那一組。 */
    val splitAvailable: Boolean = false,
    /** 外接顯示狀態（13 §4.4）。 */
    val externalDisplay: ExternalDisplayState = ExternalDisplayState.NONE,
    /**
     * 第一次把畫面送上外接螢幕時的提示卡（13 §5.1）。
     *
     * 第一行講電視的遊戲模式——那是整條鏈路上最大的一項延遲，而且使用者一鍵就能解決。
     * 一生只出現一次，看過就不再打擾。
     */
    val externalHint: Boolean = false,
    /** 設定裡選的解析度與幀率：快捷面板直接改這兩個，不再跳到設定頁。 */
    val qualityResolution: StreamResolution = StreamResolution.P720,
    val qualityFps: StreamFps = StreamFps.FPS30,
    /** 免費層鎖住的檔位，面板上掛 PRO；已解鎖時為空。 */
    val lockedResolutions: Set<StreamResolution> = emptySet(),
    val lockedFps: Set<StreamFps> = emptySet(),
    /** 選的檔位與這一場實際在跑的不同：面板給「重新連線套用」。遠端會話恆為 false。 */
    val qualityPending: Boolean = false,
    /** 這一場能不能就地重連套用新畫質；遠端（打洞）會話不行，只能下次連線生效。 */
    val qualityApplicable: Boolean = true,
    /**
     * 主機上正在跑的遊戲（docs/23/06 §3.5），給 AI 副駕駛的提示詞用。
     *
     * 取自最近一次本地探索落盤的名稱；遠端（PSN 打洞）會話沒有探索結果，恆為 null。
     */
    val runningGame: String? = null,
) {
    val reconnecting: StreamPhase.Reconnecting? get() = phase as? StreamPhase.Reconnecting
    val ended: StreamPhase.Ended? get() = phase as? StreamPhase.Ended
    val connecting: Boolean get() = phase is StreamPhase.Loading || phase is StreamPhase.Connecting

    /** 畫面已經在外接螢幕上：手機這一面只剩手柄。 */
    val externalActive: Boolean get() = externalDisplay == ExternalDisplayState.ACTIVE
}

/** 快捷面板「自訂」底下的一列：使用者自己的橫向佈局（19 B2a）。 */
data class StreamCustomLayout(val id: String, val name: String)

/**
 * 觸發重新排版的那幾個值（01 §4.7、13）。
 *
 * [externalActive] 一定要在這裡面：外接可能在佈局還沒載入時就偵測到，那一刻的 `replan()`
 * 會因為 `landscapeBase` 還是 null 而提前返回，之後沒有任何東西會再叫它一次。
 */
private data class LayoutKey(
    val aspectRatio: Float,
    val padShown: Boolean,
    val mode: StreamLayoutMode,
    val externalActive: Boolean,
)

/** 疊層透明度可調範圍（01 §5.3）。 */
const val MIN_PAD_ALPHA: Float = 0.3f
const val MAX_PAD_ALPHA: Float = 1.0f
private const val DEFAULT_PAD_ALPHA: Float = 0.7f
private const val DEFAULT_ASPECT_RATIO: Float = 16f / 9f

/**
 * 串流頁的狀態持有者（01 §4.3、§5.3、§5.5；02 §4、§7、§9）。
 *
 * 免費層畫質是硬約束：profile 一律經 [StreamPolicy.enforce]，UI 顯示的是夾過的值。
 * 哪些功能收費問 [ProGates]（17 D10）：收費且未購買才擋，現在既有功能全部免費，enforce 原樣回傳。
 * 斷線重連交給 [ReconnectPolicy]，重連期間不動 Surface，畫面保留最後一幀。
 */
@HiltViewModel
class StreamSessionViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val hostRepository: HostRepository,
    private val layoutRepository: PadLayoutRepository,
    private val layoutSeeder: PadLayoutSeeder,
    private val streamPreferences: StreamPreferences,
    private val inputPreferences: InputPreferences,
    private val proState: ProStateProvider,
    /** 功能目錄（17 D10）：畫質、FSR、PiP、效能疊層、TV、外接顯示收不收費都問它，不再直接看 isPro。 */
    private val gates: ProGates,
    private val remoteConfig: AppRemoteConfig,
    private val analytics: AppAnalytics,
    private val onboarding: OnboardingPreferences,
    private val haptics: PadHaptics,
    private val gamepadRegistry: GamepadDeviceRegistry,
    private val gamepadMappings: GamepadMappingStore,
    private val gamepadRumble: GamepadRumble,
    private val holepunchHolder: HolepunchSessionHolder,
    private val networkPreferences: NetworkPreferences,
    private val reviewPreferences: ReviewPreferences,
    private val refusals: ConsoleRefusalPreferences,
    /** 輔助輸入（語音脈衝、內部演示工具）：OR 進上行狀態，使用者一動手就停（docs/23/06 §3.8、§4.2）。 */
    private val aux: AuxInputRegistry,
    /** 疊層掛鉤取幀用（docs/23/06 §4.1）；畫面來源由串流頁自己登錄。 */
    private val frameSources: FrameSourceRegistry,
    /** 直播引擎（docs/28 §7.1）：串流頁只碰它的 `host` 那一半，接線收在 [LiveBridge]。 */
    private val liveController: LiveController,
    /** QuickPanel 的「Go live」只發開面板的訊號，面板本身在 feature-live（docs/28 §4.1）。 */
    private val liveUiSignals: LiveUiSignals,
    @param:ApplicationContext private val context: Context,
) : ViewModel(), GamepadEventSink {

    private val hostId: String = savedState[StreamRoutes.ARG_HOST] ?: ""

    /**
     * 這一趟是不是從遠端連線頁進來的（07 §3.2）。
     *
     * true 代表已經有一個打通 CTRL 通道的 holepunch session 在 [HolepunchSessionHolder] 裡，
     * 而且**主機位址不重要**——chiaki-lib 會在打 DATA 洞之後用 PSN 選定的位址覆蓋它。
     */
    private val remote: Boolean = savedState[StreamRoutes.ARG_REMOTE] ?: false

    private val _uiState = MutableStateFlow(StreamUiState(hostId = hostId))
    val uiState: StateFlow<StreamUiState> = _uiState.asStateFlow()

    private val _padOutput = MutableStateFlow(PadEngineOutput())

    /** 虛擬手柄引擎輸出，供畫布繪製。 */
    val padOutput: StateFlow<PadEngineOutput> = _padOutput.asStateFlow()

    private val _stats = MutableStateFlow<StreamStats?>(null)

    /**
     * 每秒更新一次的實測數字（四-4）。
     *
     * 刻意**不放進** [uiState]：它以前是 `StreamUiState` 的一個欄位，每秒一次的
     * `_uiState.update` 會讓整頁（含影片層與手柄畫布）跟著重組。現在疊層與 HUD 第二行
     * 各自收這一條，一秒一次的變動只波及那兩塊。
     */
    val stats: StateFlow<StreamStats?> = _stats.asStateFlow()

    /**
     * HUD 這一刻看不看得到（四-4）。
     *
     * 輪詢的成本（JNI 讀統計、量渲染耗時）以前只有 Pro 的效能疊層在付；HUD 第二行改成顯示
     * 實測值之後免費使用者也要這些數字，但只在 HUD 看得到時要——所以由畫面回報可見性，
     * 兩邊都關著時輪詢整個掛起。
     */
    private val hudVisible = MutableStateFlow(true)

    private val merger = InputMerger()
    private val reconnectPolicy = ReconnectPolicy()

    private var engine: VirtualPadEngine? = null
    private var host: StoredHost? = null
    private var session: RemoteSession? = null
    private var decoder: MediaCodecVideoDecoder? = null

    /** 這一刻真正綁在解碼器（或 GL renderer）輸出上的那個 Surface。 */
    private var surface: Surface? = null

    /**
     * 手機自己螢幕上的 Surface（13 §4.3）。
     *
     * 外接接管期間它**刻意留著**：串流頁上的 `StreamSurface` 不離開組合，只是被狀態面板
     * 整個蓋住。這樣拔線時 `rebindSurface` 馬上就有一個現成的目標可以切回去，不必等
     * Compose 重組出一個新的 SurfaceView——那個等待期間解碼器會被關掉，畫面要黑好幾百毫秒。
     */
    private var phoneSurface: Surface? = null

    /** 外接螢幕上的 Surface；跟著 `StreamPresentation` 生滅。 */
    private var externalSurface: Surface? = null

    private var sessionJob: Job? = null
    private var uploadJob: Job? = null
    private var statsJob: Job? = null
    private var overlayJob: Job? = null
    private var videoSizeJob: Job? = null
    private var retryJob: Job? = null

    private var freeTierCap: FreeTierCap = FreeTierCap.Default

    /** 最近一次讀到的畫質設定；面板改檔位時用來判斷要不要給「重新連線套用」。 */
    private var latestSettings: StreamSettings? = null

    /** 面板上被付費牆擋下、等買完回到頁面時套用的選擇（19 D1）；null 代表沒有。 */
    private var pendingPro: PendingProChoice? = null

    /**
     * 主機回「忙碌」時的寬限重試：切模式進來、換畫質重連時，上一場還沒在主機端釋放完，
     * 等幾秒就好，不該直接跳「主機忙碌中」。
     */
    private val busyRetry = HostBusyRetry()

    /**
     * USB 上的 DualSense（02 §6）。
     *
     * [dualSenseReport] 是**累積**的：主機可能先送震動、再送扳機、再送燈號，而裝置只認
     * 「這一份報告裡 enable bit 有開的欄位」。桌面版（SDL）也是這樣做的——每次送完整的狀態，
     * 不是只送變動的那一格。
     */
    private var dualSense: DualSenseUsb? = null
    private val dualSenseReport = DualSenseReport()
    private var decoderSelection: DecoderSelection = DecoderSelection.Auto

    /** FSR 的 GL 路徑（02 §4）。沒開啟或建不起來時是 null，畫面走 SurfaceView 直出。 */
    private var renderer: GlVideoRenderer? = null

    /** 這一場是否走 FSR。中途不會改：GL 管線一旦建起來，換設定只會下一場生效。 */
    private var fsrEnabled = false
    private var fsrSharpness: Float = StreamSettings.DEFAULT_FSR_SHARPNESS

    /** 設定裡的 FSR 開關（未套收費判斷）；TV 在付費牆買完回來時要用它重算 [fsrEnabled]。 */
    private var fsrWanted = false

    /**
     * 裝置形態（docs/11 批次 9）。手機恆為 [FormFactor.PHONE]，以下所有 TV 分支都不會走到，
     * 手機的行為與這一批之前完全相同。
     */
    private val formFactor: FormFactor = FormFactor.of(context)

    /**
     * 這個形態要不要偵測外接螢幕（13）。
     *
     * TV 自己就接在電視上，再去找「外接螢幕」只會把主畫面認成外接（`ExternalDisplayPolicy`）。
     * 宣告位置要在 `init` 之前：Kotlin 的屬性初始化照宣告順序跑，放在後面 init 會讀到未初始化的值。
     */
    val externalDisplaySupported: Boolean = ExternalDisplayPolicy.supports(formFactor)

    /** 目前解碼器是照哪一份 profile 建的；Pro 狀態變了、夾值跟著變時要換解碼器。 */
    private var decoderProfile: VideoProfile? = null

    /** TV 的「等 Pro、等手柄、再連線」流程；同一時間只跑一條。 */
    private var startJob: Job? = null

    /**
     * TV 首次連線遇到主機待機時的喚醒重試（01 §5.2，與控制器頁同一套節奏）。
     *
     * 只在這一頁還沒連上過時才用：串流中途斷線是另一回事，交給 [reconnectPolicy]。
     */
    private val wakePolicy = WakeRetryPolicy()
    private var wakeAttempts = 0
    private var wakeStartedAt = 0L
    private var hasConnected = false

    /**
     * 這一場遠端會話的資料通道打通了沒（原生 `CHIAKI_EVENT_HOLEPUNCH` 的 finished）。
     *
     * 打通之後才失敗，代表網路路徑是通的、是主機在串流建立途中不收了；這時結束頁不能再說
     * 「資料通道沒打通、檢查 VPN」，那會把人帶去查網路（見 [remoteEndReason]）。本地會話恆為 false。
     */
    private var dataChannelOpened = false

    /** renderer 的回呼從 render 執行緒來，UI 與解碼器都只碰主執行緒。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 主機送來的觸覺強度（0..3）；DualSense 的扳機效果會用同一組等級。 */
    private var dualSenseIntensity: Int = 0
    private var requestedProfile: VideoProfile = VideoProfile.preset(VideoResolution.RES_720P, VideoFps.FPS_30)
    private var closing = false
    private var attempts = 0
    private var firstQuitAt = 0L

    /**
     * 遠端會話的路由 lease（打洞那一輪套上的 UDP 綁定與 PSN 信令代理），跟著 `PendingHolepunch` 交接過來。
     *
     * 串流期間 takion 還會開新的 UDP socket，要一直綁著實體網路，所以撐到會話結束才放：
     * [endWith]（遠端不重連，結束就是結束）、[connect] 的失敗路徑、[close]（含 onCleared）。
     * release 冪等，多放一次無妨。本地會話恆為 null（[RemoteSession.start] 會自己清掉綁定）。
     */
    private var remoteLease: RemoteUdpBypass.Lease? = null

    /** 這一趟遠端連線用的路由；給結束歸因（VPN 提示）與埋點。本地會話為 null。 */
    private var remoteRoute: RemoteRoute? = null

    /** 第一次連上（[SessionState.Connected]）的時間，算串流時長用；沒連上過為 0。 */
    private var streamStartedAt = 0L

    /** 這一次會話（進頁到離頁）的結束是不是已經記過；重連中途的斷線不算結束。 */
    private var streamEndReported = false

    /** 目前被虛擬手柄控件吃住的 pointer；沒被吃的要讓長按手勢收得到。 */
    private val boundPointers = HashSet<Int>()
    private val translators = HashMap<Int, GamepadTranslator>()
    private var activeGamepadId: Int? = null
    private var lastEngineState: ControllerState = ControllerState.Idle
    private var padVisibility: PadVisibility = PadVisibility.AUTO

    /** 畫面量到的視窗（01 §4.7）；量到之前是 null，手柄照舊用橫向佈局疊在畫面上。 */
    private var window: StreamWindow? = null

    /** 使用者在控制器頁與編輯器看到的那兩套基準佈局；分割時從它們換算，不改存檔。 */
    private var landscapeBase: PadLayout? = null
    private var portraitBase: PadLayout = BuiltInLayouts.streamCompactPortrait()

    /** Layout tujuan dari tombol "pindah layout"; null = pakai pilihan biasa. Hanya di memori, tidak disimpan. */
    private var switchOverrideId: String? = null
    private var switchHoldActive = false
    private var switchHoldBase: String? = null

    /** 資料庫裡兩個方向的佈局清單；檔位一換就從這裡重挑，不必再查一次 DB。 */
    private var storedLandscape: List<StoredPadLayout> = emptyList()
    private var storedPortrait: List<StoredPadLayout> = emptyList()

    /** 使用者選過的檔位；null 代表從沒選過，這時串流頁套精簡（15 §2.5）。 */
    private var padPreset: StreamPadPreset? = null

    /** 檔位為自訂時存的佈局 id（19 B2a）；可能指向已刪掉的佈局，由 [StreamPadLayoutResolver] 判斷。 */
    private var customLayoutId: String? = null

    /** 檔位與自訂 id 兩個偏好讀回來了沒；讀回來之前不挑佈局，免得先畫精簡再跳成使用者選的那份。 */
    private var padPrefsLoaded = false

    /** 橫向佈局清單第一次從資料庫讀回來了沒；自訂檔位要等它，否則開場會先退回精簡閃一下。 */
    private var landscapeLoaded = false

    /** 使用者自己的橫向佈局，已解碼；key 是 layoutId，順序照資料庫排序。 */
    private var customLandscape: Map<String, PadLayout> = emptyMap()

    /**
     * 面板上改檔位時寫偏好的那一趟（19 B2a）。
     *
     * 自訂要寫兩個 key（id 與檔位），DataStore 會在兩次寫入之間吐出「新 id + 舊檔位」的中間值；
     * 照單全收的話畫面會先退回舊檔位再跳回自訂。寫入期間以本地值為準，不吃偏好回來的值。
     */
    private var padPrefWrite: Job? = null

    /** 虛擬手柄上的 MIC 鍵要送出去的上行音訊（一-4，與控制器頁同一套）。 */
    private val microphone = MicrophoneCapture()

    /** 這一刻有沒有偵測到可用的外接螢幕（13）；接管與否還要看 [ExternalDisplayPolicy.canTakeOver]。 */
    private var externalPresent = false

    /** 首次提示卡是不是已經看過；讀不到偏好時當成看過，寧可少打擾一次也不要每次都跳。 */
    private var externalHintSeen = true

    // ---- 直播（docs/28 §7.2、§7.4、§7.8）----

    private val live = LiveBridge(liveController)

    /**
     * 解碼器這一刻綁著的合成器輸入（[rebindForLive]）。null 代表沒在直播，所有輸出路徑照舊。
     * 跟 `videoTap.value` 分開記：要知道「上一刻綁的是哪一個」才分得出進直播、出直播、只換螢幕。
     */
    private var liveBoundTap: com.dylan.remotepad.core.live.api.LiveVideoTap? = null

    /**
     * 剛從合成器退回、等它放掉螢幕 Surface 的那一小段（[LIVE_TAP_SETTLE_MS]）。
     * 一個 Surface 同時只能有一個生產者：合成器的 EGL window surface 還在時解碼器或 FSR 接上去會失敗。
     */
    private var liveSettling = false

    /** 直播開始時這一場還是 HDR（docs/28 §7.2 第 7 點）：不自動重連，只提示。 */
    private val _liveHdrHint = MutableStateFlow(false)
    val liveHdrHint: StateFlow<Boolean> = _liveHdrHint.asStateFlow()

    /** 純淨模式（docs/28 §4.5）：串流頁換導播台版面、收虛擬手把。 */
    val liveCaptureMode: StateFlow<Boolean> get() = live.captureMode

    /** 正在推流或錄影：QuickPanel 那一格的紅點、返回確認多一句。 */
    val liveActive: StateFlow<Boolean> = liveController.state
        .map { it is LiveState.Active }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, liveController.state.value is LiveState.Active)

    /** 合成畫布的寬高比，純淨模式的預覽框照這個比例（docs/28 §4.5）。 */
    val liveCanvasAspect: StateFlow<Float> = liveController.effective
        .map { settings -> settings.quality.canvas(settings.orientation).let { it.width.toFloat() / it.height } }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            liveController.effective.value.let { s ->
                s.quality.canvas(s.orientation).let { it.width.toFloat() / it.height }
            },
        )

    /** 疊層掛鉤請串流頁代開付費牆（[StreamOverlayHost.openPaywall]）；畫面在組合期間掛上。 */
    private var paywallOpener: ((String) -> Unit)? = null

    /**
     * 麥克風的兩個使用者共用一個 [MicrophoneCapture]（docs/28 §7.4 第 2 點）：主機語音（[StreamUiState.micActive]，
     * 既有的靜音照舊）與直播（`wantsMicrophone`）。每一幀照各自的開關分出去，陣列是重用的，兩邊都在回呼裡用完。
     *
     * 沒開直播時跟以前那兩個 lambda 一字不差，只多一次 `wantsMicrophone.value` 的讀取。
     * 宣告要在下面的 init 之前：引擎一開始就要麥克風時，init 裡的收集會同步呼叫 [syncLiveMicrophone]。
     */
    private val micFrameSink: (ShortArray) -> Unit = { frame ->
        if (!_uiState.value.micMuted) session?.sendMicrophoneFrame(frame)
        live.pushMicFrame(frame)
    }

    init {
        // 引擎換了合成器輸入（開播、收播）就重綁一次。起始的 null 不算變化：沒開直播時不多跑一次 rebind
        viewModelScope.launch {
            live.videoTap.collect { tap -> if (tap != null || liveBoundTap != null) rebindSurface() }
        }
        // 有畫面才算主機會話建立：第一幀出來 attach，重連、結束、換畫質重連時 firstFrame 會先歸零 → detach
        viewModelScope.launch {
            _uiState
                .map { it.firstFrame && it.phase is StreamPhase.Streaming }
                .distinctUntilChanged()
                .collect { showing ->
                    val current = session
                    if (showing && current != null && !closing) {
                        live.attach(current, remote, host?.isPs5 ?: _uiState.value.isPs5, decoder?.videoSize?.value)
                    } else {
                        live.detach()
                    }
                }
        }
        viewModelScope.launch {
            _uiState.map { it.cantDisplay }.distinctUntilChanged().collect(live::onCantDisplay)
        }
        viewModelScope.launch { live.wantsMicrophone.collect { syncLiveMicrophone() } }
        // 直播面板拿到 RECORD_AUDIO 了（LiveUiSignals.micPermissionTick）：wantsMicrophone 可能早就是 true、
        // 不會再變，沒人叫的話這場直播整場沒有麥克風。沒開直播時 wantsMicrophone 是 false，這裡不做事
        viewModelScope.launch {
            liveUiSignals.micPermissionTick.collect { if (live.wantsMicrophone.value) syncLiveMicrophone() }
        }
        viewModelScope.launch { live.wantsLocalAudioMuted.collect { live.syncLocalMute(session) } }
        // 一場直播收完就關遊戲聲分路，下一場再開（LiveBridge.onLiveState）。沒開過直播時什麼都不做
        viewModelScope.launch { liveController.state.collect(live::onLiveState) }
        viewModelScope.launch {
            liveActive.collect { active ->
                // 開播那一刻這場還是 HDR：顏色會偏淡。不自動重連（會斷一下畫面），講清楚怎麼修就好
                _liveHdrHint.value = active && session?.videoProfile?.codec == VideoCodec.H265_HDR
            }
        }
    }

    init {
        // 版面跟著「影片比例、手柄畫不畫、選的版面」重算（01 §4.7）。這三個值散在很多地方更新，
        // 集中在這裡看一次，比在每個 update 旁邊記得呼叫可靠
        viewModelScope.launch {
            _uiState
                .map {
                    LayoutKey(
                        aspectRatio = it.aspectRatio,
                        padShown = it.padVisible && !it.minimalMode,
                        mode = it.layoutMode,
                        externalActive = it.externalActive,
                    )
                }
                .distinctUntilChanged()
                .collect { replan() }
        }
        // 輔助輸入一變就重送一次合併狀態：語音脈衝的按下與放開都不會剛好碰上手指或手柄的事件
        viewModelScope.launch { aux.state.collect { pushMerged() } }
        if (externalDisplaySupported) {
            viewModelScope.launch {
                externalHintSeen = runCatching { streamPreferences.externalHintSeen.first() }.getOrDefault(true)
            }
        }
        viewModelScope.launch {
            val loaded = loadHost() ?: return@launch
            host = loaded
            _uiState.update { it.copy(hostName = loaded.nickname, isPs5 = loaded.isPs5) }

            val settings = runCatching { streamPreferences.settings.first() }.getOrDefault(StreamSettings.DEFAULT)
            freeTierCap = runCatching {
                FreeTierCap.parse(
                    remoteConfig.string(
                        RemoteConfigKeys.FREE_STREAM_MAX_PROFILE,
                        RemoteConfigKeys.FREE_STREAM_MAX_PROFILE_DEFAULT,
                    ),
                )
            }.getOrDefault(FreeTierCap.Default)
            requestedProfile = settings.toVideoProfile()
            decoderSelection = settings.decoder
            // FSR 收費且未購買時（17 D10 起現在免費）：設定裡留著 true 但 Pro 掉了（退款、換帳號）不能再走 GL 路徑。
            fsrWanted = settings.fsrEnabled
            fsrEnabled = settings.fsrEnabled && gates.unlocked(ProFeature.FSR, proState)
            fsrSharpness = settings.fsrSharpness
            if (shouldDowngradeOnCellular()) {
                // 07 §9.3、19 A1：開關開著（預設開）且現在走行動數據就降到 720p。本地串流也套用——
                // 行動數據上連得到主機代表走的是 VPN，流量一樣算在數據方案上；Wi-Fi 上的本地串流
                // 在 shouldDowngradeOnCellular 裡就被傳輸型態擋掉，不受影響。
                // 這一條要在建立會話之前生效，之後才改只會換一次 profile 並重啟解碼器。
                // 編碼沿用使用者的選擇：HEVC 在同一位元率下畫質更好，降解析度不該順手把它丟掉
                requestedProfile = VideoProfile.preset(
                    VideoResolution.RES_720P,
                    VideoFps.FPS_30,
                    requestedProfile.codec,
                )
            }
            // 對照裝置能力決定真正要用的編碼（02 §4）。降級要在建立會話之前決定：
            // 會話一旦建立，主機就照著那個編碼送，事後改只能重連。
            val codecNotice = applyCodecCapability()
            forceSdrForLive()
            val effective = StreamPolicy.enforce(requestedProfile, proState, freeTierCap, gates)
            _uiState.update {
                it.copy(
                    scaling = settings.scaling,
                    quality = effective.toQuality(),
                    aspectRatio = effective.aspectRatio(),
                )
            }
            codecNotice?.let { notice -> _uiState.update { it.copy(notice = notice) } }
            startDecoder(effective)

            onboarding.setLastMode(AppMode.STREAM)
            onboarding.setLastHostId(loaded.hostId)

            layoutSeeder.seedOrRefresh()
            // 版面偏好先訂：第一次排版就用使用者選的，不會先疊加再跳成分割
            observeWindowPreferences()
            observeLayouts()
            // 偏好要先訂：DataStore 第一次讀回來之前 padVisibility 是 AUTO 的預設值，
            // 先跑 observeGamepads() 的話已接手柄的使用者會看到手柄閃一下才消失（一-1）
            observePadPreferences()
            observeGamepads()
            observePerformanceOverlay()
            observeMinimalMode()
            observeQualityPreferences()
            refreshDualSense()
            if (formFactor == FormFactor.TV) startWhenReady() else connect()
        }
    }

    /**
     * TV 的開場順序（docs/11 批次 9）：先看能不能串流（TV 串流收費且未購買才擋，17 D10 起現在免費），
     * 再等實體手柄，最後才建會話。
     *
     * 付費判斷排在手柄之前：沒買的人不需要先去找手柄才看得到「要購買」。這裡的判斷只是讓畫面
     * 早一步切到說明頁；真正的硬約束在 [RemoteSession] 建構時（06 §9），[connect] 會接住它丟的例外。
     */
    private suspend fun startWhenReady() {
        if (closing) return
        if (!StreamPolicy.canStartStream(formFactor, proState, gates)) {
            _uiState.update { it.copy(phase = StreamPhase.ProRequired) }
            return
        }
        // 遙控器的來源帶方向鍵位元，一般列舉會把它當成手柄，所以這裡用較嚴的判斷
        val hasController: (List<GamepadInfo>) -> Boolean = { devices ->
            devices.any { GamepadDeviceRegistry.isFullController(it.deviceId) }
        }
        if (!hasController(gamepadRegistry.current())) {
            _uiState.update { it.copy(phase = StreamPhase.WaitingForGamepad) }
            gamepadRegistry.devices.first { hasController(it) }
        }
        if (closing) return
        _uiState.update { it.copy(phase = StreamPhase.Loading) }
        connect()
    }

    /**
     * TV：從付費牆回來、或畫面定時問一次時呼叫。只有停在 [StreamPhase.ProRequired] 且真的解鎖了才動作。
     *
     * 畫質收費且未購買時（17 D10 起免費）啟動的解碼器是照免費檔夾過的 profile 建的，買完之後會話會拿到完整畫質，
     * 所以要先換一個照新 profile 建的解碼器，否則主機送 HEVC 過來、解碼器還在等 H.264。
     */
    fun retryIfProUnlocked() {
        if (closing || _uiState.value.phase !is StreamPhase.ProRequired) return
        if (!StreamPolicy.canStartStream(formFactor, proState, gates)) return
        if (startJob?.isActive == true) return
        startJob = viewModelScope.launch {
            val effective = StreamPolicy.enforce(requestedProfile, proState, freeTierCap, gates)
            if (effective != decoderProfile) {
                decoder?.detach()
                decoder?.release()
                startDecoder(effective)
                decoderOutput(renderer?.inputSurface)?.let { decoder?.attach(it) }
            }
            // FSR 只能在 Surface 還沒綁上時切換（見 fsrEnabled 的說明）；付費牆那一頁蓋過來時
            // 串流畫面已經離開組合、Surface 已經銷毀，所以回來這一刻通常來得及
            if (surface == null && renderer == null) fsrEnabled = fsrWanted && gates.unlocked(ProFeature.FSR, proState)
            _uiState.update { it.copy(quality = effective.toQuality(), aspectRatio = effective.aspectRatio()) }
            startWhenReady()
        }
    }

    /**
     * 放開所有實體手柄按鍵（TV 快捷面板打開時）。
     *
     * 面板一打開，焦點就從手柄攔截的 View 移走，之後的放開事件不會再進來；按著組合鍵叫出面板的話，
     * 主機會一直以為那幾顆鍵還按著。換一組全新的轉換器等於全部放開，映射照舊。
     */
    fun releaseGamepadInputs() {
        translators.replaceAll { _, translator -> GamepadTranslator(translator.mapping) }
        pushMerged()
    }

    /**
     * 把使用者的編碼選擇對照這台裝置的能力（02 §4），並回傳要提示什麼。
     *
     * 降級方向一定是「一定播得出來」：HDR → HEVC → H.264。這一步只改 [requestedProfile]，
     * 不動使用者的設定——他換到支援的裝置或 PS5 時，原來的選擇還在。
     *
     * 主機世代也在這裡看：PS4 只送 H.264，設定是全域的、不綁主機，所以同一份 HEVC 設定
     * 連 PS5 照用、連 PS4 就在這裡降。沒載到主機時當作 PS5，交給裝置能力判定。
     */
    private fun applyCodecCapability(): StreamNotice? {
        val capability = runCatching { DeviceVideoCapability.detect(context) }
            .getOrDefault(VideoCapability.Unknown)
        val hevcEnabled = remoteConfig.boolean(RemoteConfigKeys.FEATURE_STREAM_HEVC_ENABLED, true)
        val isPs5 = host?.isPs5 ?: true
        val decision = CodecPolicy.resolve(requestedProfile.codec, capability, hevcEnabled, isPs5)
        if (!decision.downgraded) return null
        requestedProfile = requestedProfile.copy(codec = decision.codec)
        analytics.log(
            AnalyticsEvents.QUALITY_CHANGE,
            "codec_fallback:${decision.fallback.name.lowercase()}",
        )
        return when (decision.fallback) {
            CodecFallback.HEVC_UNAVAILABLE -> StreamNotice.HEVC_UNAVAILABLE
            CodecFallback.HDR_UNAVAILABLE -> StreamNotice.HDR_UNAVAILABLE
            CodecFallback.CONSOLE_UNSUPPORTED -> StreamNotice.CODEC_PS4_H264
            CodecFallback.NONE -> null
        }
    }

    /**
     * 直播要開或正在播時這次連線不用 HDR（docs/28 §7.2 第 7 點）：合成器不做 tone map，
     * HDR10 的畫面進編碼器會偏淡。跟 [applyCodecCapability] 一樣只改 [requestedProfile]，
     * 使用者的設定不動；沒開直播時什麼都不做。
     */
    private fun forceSdrForLive() {
        if (requestedProfile.codec != VideoCodec.H265_HDR || !live.forcesSdr()) return
        requestedProfile = requestedProfile.copy(codec = VideoCodec.H265)
        Log.i(TAG, "live: HDR downgraded to HEVC for this connection")
    }

    /**
     * 解碼器挑選策略（02 §4）：使用者的偏好 + Remote Config 的黑白名單。
     *
     * 黑白名單走遠端配置的理由是它會過期：某個解碼器在新韌體上修好了、或某顆晶片的新機型
     * 需要多加一條，都不該等發版。白名單是「推翻黑名單」的逃生口。
     */
    private fun decoderPolicy(): DecoderPolicy {
        val blocklist = DecoderPolicy.parseList(
            remoteConfig.string(RemoteConfigKeys.DECODER_BLOCKLIST, ""),
        )
        val allowlist = DecoderPolicy.parseList(
            remoteConfig.string(RemoteConfigKeys.DECODER_ALLOWLIST, ""),
        )
        return when (val selection = decoderSelection) {
            DecoderSelection.Auto -> DecoderPolicy(DecoderPreference.AUTO, null, blocklist, allowlist)
            DecoderSelection.Hardware -> DecoderPolicy(DecoderPreference.HARDWARE, null, blocklist, allowlist)
            is DecoderSelection.Named -> DecoderPolicy(
                preference = DecoderPreference.NAMED,
                named = selection.name,
                blocklist = blocklist,
                allowlist = allowlist,
            )
        }
    }

    /**
     * 行動數據下要不要自動降到 720p（07 §9.3）。
     *
     * 判準是「當下的傳輸型態」而不是「有沒有問過」：同一個使用者的手機可能今天在 Wi-Fi、
     * 明天在行動數據，記住答案會用錯情境。
     *
     * 本地與遠端都走這裡（19 A1）。開著 VPN 時 active network 是 VPN 那一條，Android 9 起系統會把
     * 底層網路的傳輸型態一併掛上去，所以行動數據上的 VPN 仍然判得出 CELLULAR；Wi-Fi 上的 VPN 判成 WIFI、不降。
     */
    private suspend fun shouldDowngradeOnCellular(): Boolean {
        if (!networkPreferences.cellularAuto720p.first()) return false
        val status = runCatching { NetworkStatus.current(context) }.getOrNull() ?: return false
        return status.transport == NetworkTransport.CELLULAR
    }

    private suspend fun loadHost(): StoredHost? {
        val result = runCatching { hostRepository.load(hostId) }.getOrNull()
        val failure = when (result) {
            is HostLoadResult.Loaded ->
                // 遠端模式不需要本地位址：打洞走的是 PSN 交換來的候選位址
                if (!remote && result.host.lastAddress.isNullOrBlank()) StreamEndReason.HOST_NO_ADDRESS else null

            is HostLoadResult.NeedsRepair -> StreamEndReason.HOST_NEEDS_REPAIR
            HostLoadResult.NotFound, null -> StreamEndReason.HOST_NOT_FOUND
        }
        if (failure != null) {
            // 遠端模式走不下去了，holder 裡那個打通的會話就沒人會來取。不主動收掉的話
            // PSN 那邊要等到逾時才釋放，使用者下一次連線會撞到殘留會話（10 §1.2）。
            // 用 clearAsync 是因為這裡馬上 return，起在 viewModelScope 上的 fini 會被連帶取消。
            // holder 的 clear 也會放掉跟著會話的路由 lease
            if (remote) holepunchHolder.clearAsync()
            _uiState.update { it.copy(phase = StreamPhase.Ended(failure, remote = remote)) }
            reportStreamEnd(failure.name.lowercase())
            return null
        }
        return (result as HostLoadResult.Loaded).host
    }

    // ---- 影像 ----

    /**
     * 本次會話是否已報過 `stream_first_frame`（17 D6）。
     *
     * 不能只看 `uiState.firstFrame`：斷線重連（[scheduleRetry]、[scheduleWakeRetry]）與切畫質
     * 都會把它重設成 false，重連出畫面時就會再報一次，同一個人的一趟串流被算成好幾次轉換。
     * 這個旗標的生命週期是整個 ViewModel，也就是一次會話，進頁到離頁只報一次。
     */
    private var firstFrameReported = false

    /**
     * 第一幀真的畫到 Surface（17 D6、§4.4）。
     *
     * 這是廣告投放要優化的轉換事件：[AnalyticsEvents.STREAM_SESSION_START] 在會話物件建成時
     * 就報，PSN 登入成功但畫面沒出來也算，拿它優化等於把預算投給連不上的人。值與
     * `stream_session_start` 用同一個判定（[remote]），兩個事件才拼得成漏斗。
     */
    private fun reportFirstFrame() {
        if (firstFrameReported) return
        firstFrameReported = true
        runCatching {
            analytics.log(
                AnalyticsEvents.STREAM_FIRST_FRAME,
                if (remote) ANALYTICS_REMOTE else ANALYTICS_STREAM,
            )
        }
    }

    private fun startDecoder(profile: VideoProfile) {
        val created = MediaCodecVideoDecoder(profile, decoderPolicy())
        // 原生影像執行緒上呼叫；session 換掉時讀到 null 或舊的都無害（withPtr 會擋掉已關閉的會話）
        created.onKeyFrameNeeded = { session?.requestIdr() }
        decoder = created
        decoderProfile = profile
        // 已經走 GL 路徑時要綁 renderer 的輸入，不能綁螢幕：螢幕那個 Surface 已經被 EGL 佔住。
        // 手機只在 init 建一次解碼器，那時還沒有 renderer，這一行等於照舊綁 surface
        // 直播中換解碼器（換畫質重連）時綁合成器輸入，見 decoderOutput
        decoderOutput(renderer?.inputSurface ?: surface)?.let { created.attach(it) }
        statsJob?.cancel()
        statsJob = viewModelScope.launch {
            created.stats.collect { stats ->
                if (stats.framesDecoded > 0 && !_uiState.value.firstFrame) {
                    _uiState.update { it.copy(firstFrame = true) }
                    // 好評引導（01 §4.9）的串流時長從畫面真的出現才開始算
                    reviewPreferences.onStreamFrameVisible()
                    reportFirstFrame()
                }
            }
        }
        // 畫面比例以解碼器實際輸出為準：請求的 profile 只是我們想要的，
        // 主機給什麼尺寸、編碼器怎麼對齊都要等輸出格式出來才知道（01 §4.3）。
        videoSizeJob?.cancel()
        videoSizeJob = viewModelScope.launch {
            created.videoSize.collect { size ->
                if (size != null) {
                    _uiState.update { it.copy(aspectRatio = size.aspectRatio) }
                    // EASU 的放大倍率由解碼尺寸決定，所以尺寸一到就要告訴 renderer。
                    renderer?.setInputSize(size.width, size.height)
                    // 合成器的遊戲圖層比例也看這個；還沒 attach 時 LiveBridge 不送，attach 時補
                    live.onGameVideoSize(size)
                }
            }
        }
    }

    /**
     * Surface 可用（含尺寸變更後重新可用）。
     *
     * @param target 這個 Surface 來自哪一面螢幕（13 §4.3）。
     */
    fun onSurfaceAvailable(available: Surface, target: SurfaceTarget = SurfaceTarget.PHONE) {
        when (target) {
            SurfaceTarget.PHONE -> phoneSurface = available
            SurfaceTarget.EXTERNAL -> externalSurface = available
        }
        rebindSurface()
    }

    /**
     * Surface 即將銷毀，回呼返回前必須停止使用。
     *
     * 對外接來說這是冪等的：`ExternalDisplayEffect` 在 dismiss 之後會再呼叫一次，因為
     * display 已經失效時 `surfaceDestroyed` 不一定跑得到。
     */
    fun onSurfaceDestroyed(target: SurfaceTarget = SurfaceTarget.PHONE) {
        when (target) {
            SurfaceTarget.PHONE -> phoneSurface = null
            SurfaceTarget.EXTERNAL -> externalSurface = null
        }
        rebindSurface()
    }

    /**
     * 決定這一刻把畫面送到哪一面螢幕，**外接優先**（13 §4.3）。
     *
     * 兩邊都沒有才真的收掉解碼器：外接接管時手機那個 Surface 還在（見 [phoneSurface]），
     * 拔線時反過來，所以正常的來回切換完全不必重建解碼器，只是換一次輸出目標。
     */
    private fun rebindSurface() {
        val available = externalSurface ?: phoneSurface
        // 直播接手時是第三條路（docs/28 §7.2），下面的直出／FSR 一行都不跑；沒開直播時這裡直接回 false
        if (rebindForLive(available)) return
        if (available == null) {
            surface = null
            decoder?.detach()
            val active = renderer
            renderer = null
            active?.release()
            return
        }
        // Surface 銷毀後重建（退到背景再回來、部分機型進出子母畫面）時解碼器會重建：補參數集、
        // 擋 P 幀、要關鍵影格都由解碼器自己做（MediaCodecVideoDecoder.onKeyFrameNeeded），這裡不用管。
        surface = available
        applyFrameRate(available)
        if (!fsrEnabled) {
            decoder?.attach(available)
            return
        }
        renderer?.let { existing ->
            // 尺寸變更只換 EGL window surface：`inputSurface` 換掉的話解碼器要重綁，畫面會閃。
            // 換螢幕走的是同一條路，GL 管線不必重建。
            existing.setOutputSurface(available)
            return
        }
        val size = decoder?.videoSize?.value
        val created = GlVideoRenderer.create(
            outputSurface = available,
            sharpness = fsrSharpness,
            inputWidth = size?.width ?: 0,
            inputHeight = size?.height ?: 0,
        )
        if (created == null) {
            // 這台裝置走不了 GL 路徑。退回直出而不是留著黑畫面，並告訴使用者為什麼。
            Log.w(TAG, "FSR requested but GL renderer could not start; falling back to direct output")
            fsrEnabled = false
            _uiState.update { it.copy(notice = StreamNotice.FSR_UNAVAILABLE) }
            decoder?.attach(available)
            return
        }
        renderer = created
        created.onError = { message -> mainHandler.post { onRendererError(message) } }
        created.onRenderTimeNanos = { nanos -> decoder?.reportRenderTimeNanos(nanos) }
        decoder?.attach(created.inputSurface)
    }

    /**
     * 直播的輸出路徑（docs/28 §7.2）：解碼器接合成器的輸入，螢幕交給合成器畫。
     *
     * 回 true 代表這一次由直播處理完了，[rebindSurface] 不要再走直出或 FSR。沒開直播（`videoTap`
     * 一直是 null、也沒在收尾）時第一個判斷就回 false，原本的路徑一行不差。
     *
     * 順序是重點，一個 Surface 同時只能有一個生產者：
     * - 進直播：解碼器先改綁合成器輸入，FSR 的 renderer 再釋放（同步，會放掉螢幕上的 EGL surface），
     *   最後才把螢幕交給合成器。FSR 的偏好不動，只是這段期間不生效。
     * - 出直播：引擎先把 `videoTap` 設成 null、稍後才釋放合成器，所以解碼器要**立刻**離開合成器輸入；
     *   但合成器放掉螢幕是在它自己的 GL 執行緒上做的，馬上把解碼器接回螢幕可能撞上還沒拆的 EGL surface。
     *   先 detach、等 [LIVE_TAP_SETTLE_MS] 再照原路重綁（解碼器重建後自己補參數集、要關鍵影格）。
     */
    private fun rebindForLive(available: Surface?): Boolean {
        val tap = live.videoTap.value
        val bound = liveBoundTap
        if (closing) {
            // 頁面在收尾：螢幕馬上要消失，別讓合成器留著它
            bound?.setDisplaySurface(null)
            liveBoundTap = null
            return false
        }
        if (tap == null) {
            if (bound == null) {
                if (!liveSettling) return false
                // 等合成器放手的這段時間只記住目標，結束時統一重綁
                surface = available
                return true
            }
            liveBoundTap = null
            decoder?.detach()
            bound.setDisplaySurface(null)
            surface = available
            liveSettling = true
            mainHandler.postDelayed({
                liveSettling = false
                if (!closing) rebindSurface()
            }, LIVE_TAP_SETTLE_MS)
            return true
        }
        if (bound !== tap) {
            val activeRenderer = renderer
            renderer = null
            if (activeRenderer != null) {
                activeRenderer.onError = null
                activeRenderer.onRenderTimeNanos = null
            }
            decoder?.attach(tap.inputSurface)
            activeRenderer?.release()
            // 引擎換了一個合成器（理論上不會）：舊的先放掉螢幕
            bound?.setDisplaySurface(null)
            liveBoundTap = tap
        } else {
            // 直播中換螢幕（拔外接螢幕、Surface 重建）：舊的要先**同步**放掉再交新的。setDisplaySurface 傳非 null
            // 是非同步的，直接換的話合成器可能在 surfaceDestroyed 返回之後還往舊 Surface 畫
            val previous = surface
            if (previous != null && available != null && previous !== available) tap.setDisplaySurface(null)
        }
        surface = available
        available?.let(::applyFrameRate)
        tap.setDisplaySurface(available)
        return true
    }

    /**
     * 會話重連、換解碼器時解碼器該綁哪裡：直播中是合成器輸入，收播的那一小段先不綁，
     * 其餘就是呼叫端原本算的那個 [normal]（沒開直播時原樣回傳）。
     */
    private fun decoderOutput(normal: Surface?): Surface? = when {
        liveBoundTap != null -> liveBoundTap?.inputSurface
        liveSettling -> null
        else -> normal
    }

    /**
     * GL 路徑壞掉時退回直出（02 §4）。
     *
     * 這條路徑只在使用者自己開了 FSR 時才會走到，所以退回直出對他是「功能沒生效」而不是
     * 「畫面不見了」——寧可少一個 Pro 功能，不要留黑畫面。
     */
    private fun onRendererError(message: String) {
        if (renderer == null) return
        Log.w(TAG, "GL renderer failed: $message")
        val failed = renderer
        renderer = null
        fsrEnabled = false
        failed?.onError = null
        failed?.onRenderTimeNanos = null
        decoder?.detach()
        failed?.release()
        surface?.let { available -> decoder?.attach(available) }
        _uiState.update { it.copy(notice = StreamNotice.FSR_UNAVAILABLE) }
    }

    // ---- 外接顯示（13）----

    /**
     * 偵測結果變了：接上、拔掉，或換了一個螢幕。
     *
     * 由 `rememberExternalDisplay` 回報，有線 HDMI 與系統的無線投影走同一條路——我們不分辨
     * 兩者，差異只在提示文案（13 §2.4）。
     */
    fun onExternalDisplayChanged(present: Boolean) {
        if (!externalDisplaySupported) return
        externalPresent = present
        recomputeExternalDisplay()
    }

    /**
     * 重算一次接管與否。
     *
     * Pro 狀態沒有事件流（同 [retryIfProUnlocked] 的處境），所以從付費牆回到前景時要主動問，
     * 否則買完了畫面還留在手機上，使用者只能拔線重插。
     */
    fun refreshExternalDisplay() {
        if (!externalDisplaySupported) return
        recomputeExternalDisplay()
    }

    /**
     * `Presentation` 放不上去（display 在這一刻剛好被拔掉、或系統拒絕）。
     *
     * 退回 [ExternalDisplayState.NONE] 而不是停在 ACTIVE：畫面已經留在手機上了，狀態要說實話，
     * 否則手機這一面會顯示「畫面在電視上」卻什麼都沒有。
     */
    fun onExternalTakeOverFailed() {
        if (_uiState.value.externalDisplay == ExternalDisplayState.NONE) return
        analytics.log(AnalyticsEvents.EXTERNAL_DISPLAY, "failed")
        _uiState.update { it.copy(externalDisplay = ExternalDisplayState.NONE, externalHint = false) }
    }

    /** 外接顯示收費且未購買時提示條上的解鎖入口（17 D10 起現在免費，到不了）。 */
    fun openExternalDisplayPaywall(open: (String) -> Unit) {
        analytics.log(AnalyticsEvents.PAYWALL_TRIGGER, PaywallSource.EXTERNAL_DISPLAY)
        open(PaywallSource.EXTERNAL_DISPLAY)
    }

    /** 首次提示卡看過了，一生只出現一次。 */
    fun dismissExternalHint() {
        if (!_uiState.value.externalHint) return
        externalHintSeen = true
        _uiState.update { it.copy(externalHint = false) }
        viewModelScope.launch { runCatching { streamPreferences.setExternalHintSeen(true) } }
    }

    private fun recomputeExternalDisplay() {
        val previous = _uiState.value.externalDisplay
        val next = when {
            !externalPresent -> ExternalDisplayState.NONE
            !ExternalDisplayPolicy.canTakeOver(proState, gates) -> ExternalDisplayState.LOCKED
            else -> ExternalDisplayState.ACTIVE
        }
        if (next == previous) return
        when (next) {
            // 被鎖時也要上報：detected 與 take_over 的比值就是這個付費點的轉化分母與分子（17 D10 起免費，恆 take_over）
            ExternalDisplayState.LOCKED -> analytics.log(AnalyticsEvents.EXTERNAL_DISPLAY, "detected")
            ExternalDisplayState.ACTIVE -> analytics.log(AnalyticsEvents.EXTERNAL_DISPLAY, "take_over")
            ExternalDisplayState.NONE ->
                if (previous == ExternalDisplayState.ACTIVE) {
                    analytics.log(AnalyticsEvents.EXTERNAL_DISPLAY, "released")
                }
        }
        val hint = next == ExternalDisplayState.ACTIVE && !externalHintSeen
        // 版面（PAD_ONLY）不在這裡重算：externalActive 是 [LayoutKey] 的一部分，
        // init 裡那條 flow 會在狀態落盤後自己叫 replan，順序也才不會卡在佈局還沒載入的時候
        _uiState.update { it.copy(externalDisplay = next, externalHint = hint) }
    }

    // ---- 會話 ----

    private fun connect() {
        val target = host ?: return
        val address = target.lastAddress.orEmpty()
        if (closing) return

        // 遠端模式：把打好的會話接過來。取走之後所有權就轉移了（見 HolepunchSession 的檔頭）。
        val pending = if (remote) {
            val taken = holepunchHolder.take()
            if (taken == null) {
                // 行程被重建、或使用者直接跳進來：沒有可用的打洞會話，只能請他重走一次
                _uiState.update {
                    it.copy(
                        phase = StreamPhase.Ended(StreamEndReason.UNREACHABLE, canOpenDoctor = true, remote = true),
                    )
                }
                reportStreamEnd(CAUSE_NO_SESSION)
                return
            }
            // lease 的所有權跟著會話一起轉過來；路由取 lease 套上的那一份，測試替身沒有 lease 時退回診斷快照
            remoteLease = taken.bypassLease
            remoteRoute = taken.bypassLease?.route ?: RemoteDiagnostics.latest?.route
            taken
        } else {
            null
        }

        val info = ConnectInfo(
            host = address,
            isPs5 = target.isPs5,
            // 有 USB DualSense 才跟主機要扳機與觸覺事件（02 §6）
            enableDualSense = dualSense != null,
            registKey = target.registKey,
            morning = target.rpKey,
            videoProfile = requestedProfile,
            mode = SessionMode.STREAM,
            // 遠端路徑一定要帶 Account ID（10 §1.1）：帶了 holepunch session 的時候，
            // chiaki-lib 根本不看上面那組 registKey／morning，而是拿 psn_account_id 對主機
            // 重做一次 PSN regist（session.c:224-226、461-480，pin = 0）。傳不進去就是全零，
            // 主機回 INVALID_PSN_ID，症狀是連線走到最後才 PSN_REGIST_FAILED。
            psnAccountId = pending?.psnAccountId,
            holepunchPtr = pending?.session?.detach() ?: 0L,
        )
        // 免費層上限由會話自己夾（02 §9 硬約束在建立會話這一層）。
        // 變數名不要叫 remote：那個名字是「這一趟是不是走 PSN」的屬性，會被這裡遮蔽。
        // TV 串流收費且未購買時會話層直接拒絕（06 §9；17 D10 起現在免費，不會發生）。
        // 這不是連線失敗：不重試、不給連線醫生，改停在說明頁等使用者去付費牆。TV 首版沒有遠端路徑，上面不會有被 detach 走的打洞會話
        val created = try {
            RemoteSession(
                info,
                videoSink = decoder,
                proState = proState,
                freeTierCap = freeTierCap,
                formFactor = formFactor,
                gates = gates,
            )
        } catch (e: ProRequiredException) {
            Log.i(TAG, "stream session refused: ${e.message}")
            // TV 首版沒有遠端路徑，這裡實際上拿不到 lease；保險起見照樣放掉，免得 UDP 一直綁著
            releaseRemoteRoute()
            _uiState.update { it.copy(phase = StreamPhase.ProRequired) }
            return
        }
        session = created
        runCatching {
            analytics.log(
                AnalyticsEvents.STREAM_SESSION_START,
                if (remote) ANALYTICS_REMOTE else ANALYTICS_STREAM,
            )
        }
        _uiState.update {
            it.copy(
                // 喚醒重試期間同樣保留遮罩，不要每一輪都閃回「連線中」（手機的 wakeAttempts 恆為 0）
                phase = if (attempts == 0 && wakeAttempts == 0) StreamPhase.Connecting else it.phase,
                quality = created.videoProfile.toQuality(),
                aspectRatio = created.videoProfile.aspectRatio(),
                loginPinRequested = false,
                // 上一場的「不能串流」不帶到這一場；新會話的 cantDisplay 從 false 開始，收到再亮
                cantDisplay = false,
                // VM 只拿得到落盤的主機資料，沒有當次的探索結果；落盤的名稱就是最近一次探索回報的
                runningGame = if (remote) null else target.lastRunningAppName?.takeIf { it.isNotBlank() },
            )
        }
        // Surface 可能比會話先到，那時的影格率還是預設 profile 的；會話定案後再報一次
        surface?.let(::applyFrameRate)
        refreshQualityState()
        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            launch { created.state.collect(::onSessionState) }
            launch { created.events.collect(::onSessionEvent) }
            // 讀會話層的狀態而不是 CantDisplay 事件：RP-Prohibit 比 Connected 還早，事件流沒有 replay（27 A3）
            launch {
                created.cantDisplay.collect { cant ->
                    if (cant != _uiState.value.cantDisplay) Log.i(TAG, "console cant_display=$cant")
                    _uiState.update { it.copy(cantDisplay = cant) }
                }
            }
        }
        startStatsPolling(created)
        runCatching { created.start() }.onFailure {
            _uiState.update { s ->
                s.copy(phase = StreamPhase.Ended(StreamEndReason.UNREACHABLE, canOpenDoctor = true, remote = remote))
            }
            reportStreamEnd(CAUSE_START_FAILED)
            if (remote) releaseRemoteRoute()
        }
        // 純淨模式的本地靜音要跟到重連後的新會話（原生那一側從不靜音開始）；沒開直播時合併值是 false，不呼叫
        live.syncLocalMute(created, newSession = true)
        startUpload(created)
    }

    /**
     * 實測數字的輪詢（02 §4、四-4）。
     *
     * 每秒一次是刻意的：原生的封包計數**讀完就重置**，所以「每秒問一次」等於「每秒的遺失數」。
     * 累計值在畫面上只會慢慢增加，看不出現在很糟。
     *
     * 兩個消費者：Pro 的效能疊層，以及 HUD 第二行的「實際 fps · 實際解析度」（免費也看得到）。
     * 兩邊都關著時整個掛起、一次都不跑——量測渲染耗時要在每個影格往主執行緒丟一個 frame
     * callback，60fps 就是每秒 60 次跨執行緒往返，不該讓沒在看的人付這個成本。
     * 渲染耗時只有疊層要，所以 `measureRenderTime` 仍然只跟疊層走。
     */
    private fun startStatsPolling(remote: RemoteSession) {
        overlayJob?.cancel()
        // 換一場連線就把上一場的數字丟掉，免得重連後第一秒顯示的是舊會話的 fps
        _stats.value = null
        overlayJob = viewModelScope.launch {
            while (isActive) {
                val overlayOn = _uiState.value.performanceOverlay
                if (!overlayOn && !hudVisible.value) {
                    decoder?.measureRenderTime = false
                    // 空轉也是成本：掛在這裡等其中一邊打開，而不是每秒醒來看一次
                    combine(hudVisible, _uiState) { hud, ui -> hud || ui.performanceOverlay }
                        .first { it }
                    continue
                }
                val videoDecoder = decoder
                // GL 路徑自己量得到真正的 render time（見 GlVideoRenderer），
                // 所以只有直出時才需要用 vsync 代理，否則兩邊會加到同一個統計裡。
                videoDecoder?.measureRenderTime = overlayOn && renderer == null
                if (videoDecoder != null) {
                    val size = videoDecoder.videoSize.value
                    _stats.value = StreamStats.of(
                        width = size?.width ?: remote.videoProfile.width,
                        height = size?.height ?: remote.videoProfile.height,
                        codec = if (remote.videoProfile.codec.isH265) CODEC_HEVC else CODEC_H264,
                        decoder = videoDecoder.stats.value,
                        session = remote.readStats(),
                        fallbackFps = remote.videoProfile.maxFps,
                    )
                }
                delay(STATS_TICK_MS)
            }
        }
    }

    /** 畫面回報 HUD 的可見性（四-4）：HUD 讓位（快捷面板、重連遮罩）且疊層關著時停止輪詢。 */
    fun setHudVisible(visible: Boolean) {
        hudVisible.value = visible
    }

    private fun onSessionState(state: SessionState) {
        if (state is SessionState.Connected) {
            // 時長從第一次連上算起；本地會話中途重連不歸零
            if (streamStartedAt == 0L) streamStartedAt = SystemClock.elapsedRealtime()
            busyRetry.reset()
            attempts = 0
            firstQuitAt = 0L
            hasConnected = true
            wakeAttempts = 0
            wakeStartedAt = 0L
            _uiState.update { it.copy(phase = StreamPhase.Streaming) }
            host?.let { h ->
                viewModelScope.launch { hostRepository.markConnected(h.hostId, address = h.lastAddress) }
            }
        }
    }

    private fun onSessionEvent(event: SessionEvent) {
        when (event) {
            is SessionEvent.Rumble -> {
                // DualSense 接在 USB 上時走它自己的震動馬達：主機送的是「要給這支手柄」的強度，
                // 再交給手機震動就重複了（02 §6）
                val sentToDualSense = dualSense?.let { usb ->
                    dualSenseReport.rumble(event.left, event.right)
                    usb.send(dualSenseReport)
                } ?: false
                if (!sentToDualSense) {
                    val handled = activeGamepadId?.let { gamepadRumble.rumble(it, event.left, event.right) } ?: false
                    if (!handled) haptics.rumble(event.left, event.right)
                }
            }

            is SessionEvent.TriggerEffects -> {
                val usb = dualSense
                if (usb != null) {
                    dualSenseReport.triggerEffects(
                        typeLeft = event.typeLeft,
                        left = event.left,
                        typeRight = event.typeRight,
                        right = event.right,
                        intensity = dualSenseIntensity,
                    )
                    usb.send(dualSenseReport)
                }
            }

            is SessionEvent.LedColor -> {
                val usb = dualSense
                if (usb != null) {
                    dualSenseReport.led(event.red, event.green, event.blue)
                    usb.send(dualSenseReport)
                }
            }

            is SessionEvent.Intensity -> dualSenseIntensity = event.haptic

            is SessionEvent.LoginPinRequest ->
                _uiState.update { it.copy(loginPinRequested = true, loginPinIncorrect = event.pinIncorrect) }

            is SessionEvent.HolepunchProgress -> if (event.finished) dataChannelOpened = true
            is SessionEvent.Quit -> onQuit(event)
            else -> Unit
        }
    }

    /**
     * 探測 USB 上的 DualSense（02 §6）。
     *
     * 三種結果要分開，因為使用者的下一步不一樣：沒接就是沒接；沒授權要跳系統對話框；
     * 打不開（`claimInterface` 失敗）代表系統的 HID 驅動佔住了介面，那是無解的，
     * 只能告訴使用者改用藍牙。
     */
    fun refreshDualSense() {
        val device = DualSenseUsb.find(context)
        if (device == null) {
            closeDualSense()
            _uiState.update { it.copy(dualSense = DualSenseUsbState.Absent) }
            return
        }
        if (!DualSenseUsb.hasPermission(context, device)) {
            closeDualSense()
            _uiState.update { it.copy(dualSense = DualSenseUsbState.PermissionRequired) }
            return
        }
        val opened = dualSense ?: DualSenseUsb.open(context, device)
        if (opened == null) {
            _uiState.update { it.copy(dualSense = DualSenseUsbState.InterfaceBusy) }
            return
        }
        dualSense = opened
        _uiState.update { it.copy(dualSense = DualSenseUsbState.Ready) }
    }

    /**
     * 系統權限對話框的結果。
     *
     * 授權成功要**重連**才生效：`enable_dualsense` 是建立會話時送給主機的，
     * 主機要收到那個旗標才會開始下發扳機與觸覺事件。這裡只更新狀態，由 UI 提示使用者。
     */
    fun onDualSensePermissionResult(granted: Boolean) {
        if (!granted) {
            _uiState.update { it.copy(dualSense = DualSenseUsbState.Absent) }
            return
        }
        refreshDualSense()
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "dualsense_usb:granted")
    }

    private fun closeDualSense() {
        dualSense?.close()
        dualSense = null
    }

    private fun onQuit(event: SessionEvent.Quit) {
        stopUpload()
        stopMicrophone()
        recordRefusal(event.reason)
        // 會話層在報 Quit 前已經歸零，這裡再收一次：結束頁與重連遮罩上不該還掛著「不能串流」
        _uiState.update { it.copy(cantDisplay = false) }
        if (closing) return
        val now = SystemClock.uptimeMillis()
        val elapsed = if (firstQuitAt == 0L) 0L else now - firstQuitAt
        // 原生連分類都給不出來時才用它那句話：其餘情況我們的文案比「Unknown error」有用（二-12）
        val nativeMessage = event.message
            ?.takeIf { it.isNotBlank() && event.reason == QuitReason.NONE }
        // 遠端會話不走這條：打洞在建立時就用掉了，重連必定失敗（見下面 remote 的說明）
        if (!remote) {
            busyRetry.decide(event.reason, now)?.let { delayMs ->
                scheduleBusyRetry(delayMs)
                return
            }
        }
        // 遠端模式不重連（10 §1.2 契約表）：打通的會話在建立 ConnectInfo 時就被 detach 走了，
        // holder 也空了，再 connect() 一次必定拿不到指標、直接判 UNREACHABLE——白白讓使用者
        // 看三輪重連動畫。要重來就得重打一次洞，那條路在遠端連線頁，所以這裡直接結束並開放跳醫生。
        // 也因為不重連，路由 lease 不會被沿用到下一輪：endWith 就把它放掉（重打洞會重新 acquire）。
        if (remote) {
            endWith(event.reason.toEndReason(), canOpenDoctor = true, message = nativeMessage, quit = event.reason)
            return
        }
        if (formFactor == FormFactor.TV && !hasConnected && handleWake(event, now, nativeMessage)) return
        when (val decision = reconnectPolicy.decide(event.reason, attempts, elapsed)) {
            is ReconnectPolicy.Decision.Retry -> {
                if (firstQuitAt == 0L) firstQuitAt = now
                scheduleRetry(decision.delayMs, decision.attempt, event.reason)
            }

            ReconnectPolicy.Decision.GiveUp ->
                endWith(event.reason.toEndReason(), canOpenDoctor = true, message = nativeMessage, quit = event.reason)

            // 不重試不代表沒救：`PSN_REGIST_FAILED`、連線被拒這些正是最需要連線醫生的場景，
            // 以前這裡給 false，使用者看完一句話就只能回首頁（回饋 二-12）
            ReconnectPolicy.Decision.NoRetry ->
                endWith(
                    event.reason.toEndReason(),
                    canOpenDoctor = event.reason != QuitReason.STOPPED,
                    message = nativeMessage,
                    quit = event.reason,
                )
        }
    }

    /** 主機因遠端遊玩沒開而拒絕時記一筆，連線醫生的「主機遠端遊玩」那一項要讀（二-12 回歸）。 */
    private fun recordRefusal(reason: QuitReason) {
        if (reason != QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED || hostId.isBlank()) return
        viewModelScope.launch { runCatching { refusals.recordRemotePlayRefused(hostId) } }
    }

    /**
     * 主機回忙碌時安靜重試（[HostBusyRetry]）。
     *
     * 階段不動：剛進頁面就停在「連線中」，換畫質也是；不顯示重連次數，因為這不是斷線。
     */
    private fun scheduleBusyRetry(delayMs: Long) {
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            delay(delayMs)
            if (closing) return@launch
            // 關會話時解碼器也被停掉了，重連前重新綁一次
            decoderOutput(renderer?.inputSurface ?: surface)?.let { decoder?.attach(it) }
            connect()
        }
    }

    /** 重連時不碰 Surface，畫面停在最後一幀；解碼器沿用同一個，只是重新綁 Surface。 */
    private fun scheduleRetry(delayMs: Long, attempt: Int, reason: QuitReason) {
        attempts = attempt
        // 重連期間沒有畫面，好評引導的時長暫停；重連出畫面後接著累計、不歸零
        reviewPreferences.onStreamFrameLost()
        _uiState.update {
            it.copy(
                phase = StreamPhase.Reconnecting(attempt, reconnectPolicy.maxAttempts, reason.toEndReason()),
                firstFrame = false,
            )
        }
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            delay(delayMs)
            if (closing) return@launch
            // 會話關閉時解碼器也被停掉了，重連前重新綁一次 Surface
            decoderOutput(surface)?.let { decoder?.attach(it) }
            connect()
        }
    }

    /**
     * TV 首次連線失敗時的喚醒重試（01 §5.2，與控制器頁同一套 [WakeRetryPolicy]）。
     *
     * TV 使用者多半是拿起手柄就從首頁點主機，主機常常還在待機；手機串流頁沒有這一段，
     * 是因為手機的串流入口前面已經有主機狀態可看，而 TV 首版刻意把流程壓成一步。
     *
     * @return 這一次結束是否已經處理掉（排了喚醒重試，或喚醒用完了直接結束）。
     *   回 false 代表原因跟待機無關，交回一般的重連判斷。
     */
    private fun handleWake(event: SessionEvent.Quit, now: Long, nativeMessage: String?): Boolean {
        val elapsed = if (wakeStartedAt == 0L) 0L else now - wakeStartedAt
        return when (val decision = wakePolicy.decide(event.reason, wakeAttempts, elapsed)) {
            is WakeRetryPolicy.Decision.WakeAndRetry -> {
                wakeStartedAt = now
                scheduleWakeRetry(decision.delayMs, sendWake = true, reason = event.reason)
                true
            }

            is WakeRetryPolicy.Decision.Retry -> {
                scheduleWakeRetry(decision.delayMs, sendWake = false, reason = event.reason)
                true
            }

            WakeRetryPolicy.Decision.GiveUp -> {
                // 一次都還沒喚醒過：這個原因本來就不是待機，照一般流程
                if (wakeAttempts == 0) return false
                // 喚醒等滿了還連不上，再跑三輪重連只是讓使用者多等；直接結束並給連線醫生
                endWith(event.reason.toEndReason(), canOpenDoctor = true, message = nativeMessage, quit = event.reason)
                true
            }
        }
    }

    private fun scheduleWakeRetry(delayMs: Long, sendWake: Boolean, reason: QuitReason) {
        wakeAttempts += 1
        _uiState.update {
            it.copy(
                phase = StreamPhase.Reconnecting(
                    attempt = wakeAttempts,
                    max = 0,
                    reason = reason.toEndReason(),
                    waking = true,
                ),
                firstFrame = false,
            )
        }
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            val old = session
            session = null
            runCatching { old?.close() }
            if (sendWake) {
                val target = host
                val address = target?.lastAddress
                if (target != null && !address.isNullOrBlank()) {
                    HostWakeup.wake(address, target.registKey, target.isPs5)
                        .onFailure { Log.w(TAG, "wake packet not sent: ${it.message}") }
                }
            }
            delay(delayMs)
            if (closing) return@launch
            decoderOutput(renderer?.inputSurface ?: surface)?.let { decoder?.attach(it) }
            connect()
        }
    }

    /**
     * TV 上讓顯示器切到與串流一致的更新率（API 30+，02 §10）。
     *
     * 只報會話定案後的影格率：Surface 常常比會話先到，那時的 profile 還是預設值，
     * 先報一次 30 再報一次 60 會讓電視切兩次 HDMI 模式、黑畫面兩次。
     * 手機不呼叫：手機螢幕多半是可變更新率，系統自己會處理，這一批不改手機行為。
     */
    /**
     * 把輸出影格率告訴系統，避免 frame pacing 抖動。
     *
     * 只在畫面真的送到電視上時才做：TV 形態，或手機接管了外接螢幕（13 §4.5）。手機自己的
     * 螢幕不設，那會干擾系統本來的更新率決策。
     */
    private fun applyFrameRate(target: Surface) {
        val toTv = formFactor == FormFactor.TV || target === externalSurface
        if (!toTv || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val fps = session?.videoProfile?.maxFps ?: return
        if (fps <= 0 || !target.isValid) return
        runCatching { target.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
            .onFailure { Log.w(TAG, "setFrameRate($fps) failed", it) }
    }

    /**
     * 會話結束、停在結束頁。[quit] 是原生給的結束原因，埋點與診斷記錄用它的名稱；
     * 遠端會話在這裡就放掉路由 lease（遠端不重連，見 onQuit）。
     */
    private fun endWith(
        reason: StreamEndReason,
        canOpenDoctor: Boolean,
        message: String? = null,
        quit: QuitReason? = null,
    ) {
        // 停在結束頁的時間不算串流時長；真正結算在 close()
        reviewPreferences.onStreamFrameLost()
        // 遠端會話以「原因不明」收場而這一輪開著 VPN：最常見的真兇是 UDP 進了隧道，補一句提示。
        // 但 UDP 已經綁回實體網路（繞過生效）時，叫人去加繞過名單是錯的方向，只會白忙；
        // 所以只在沒拿到實體網路、或拿到了但每個 socket 都綁失敗（VPN 不允許繞過）時才提示。
        // 統計要在下面 releaseRemoteRoute 之前讀（放掉之後雖然不歸零，但這樣讀起來不必多想）
        val route = remoteRoute
        val bypassIneffective = route != null &&
            (route.bypassNetworkHandle == null || RemoteUdpBypass.stats().allFailed)
        val vpnHint = remote && route?.vpnActive == true && bypassIneffective &&
            quit != null && quit in VAGUE_QUIT_REASONS
        // 遠端資料通道已經打通、卻在串流建立途中結束：改講「主機沒把串流開起來」，不再說連不上或主機關機。
        // 換了說法就不帶原生那句（只有原因不明時才有，而這裡我們比它清楚）
        val shown = if (remote) remoteEndReason(reason, dataChannelOpened, hasConnected) else reason
        val shownMessage = if (shown == reason) message else null
        _uiState.update {
            it.copy(
                phase = StreamPhase.Ended(shown, canOpenDoctor, shownMessage, remote = remote, vpnHint = vpnHint),
                panelOpen = false,
            )
        }
        reportStreamEnd(quit?.name?.lowercase() ?: reason.name.lowercase())
        if (remote) releaseRemoteRoute()
    }

    /**
     * 記下這一次會話怎麼結束：遠端會話寫進 [RemoteDiagnostics]（分享診斷記錄時帶得到），
     * 本地與遠端都記一筆 [AnalyticsEvents.STREAM_END]。一次會話只記一次（結束頁之後的 close 不再記）。
     *
     * [cause] 只能是穩定的英文代號（QuitReason 名稱小寫等），不能放原生附帶的文字。
     */
    private fun reportStreamEnd(cause: String) {
        if (streamEndReported) return
        streamEndReported = true
        val durationMs = if (streamStartedAt == 0L) 0L else SystemClock.elapsedRealtime() - streamStartedAt
        if (remote) runCatching { RemoteDiagnostics.recordStreamEnd(cause, durationMs) }
        // 還沒取到打洞會話就結束（載入主機失敗）時沒有 remoteRoute，退回這一輪的診斷快照
        val route = remoteRoute ?: if (remote) RemoteDiagnostics.latest?.route else null
        runCatching {
            analytics.log(AnalyticsEvents.STREAM_END, StreamEndAnalytics.value(remote, cause, route, durationMs))
        }
    }

    /** 放掉遠端會話的路由 lease；冪等。 */
    private fun releaseRemoteRoute() {
        val lease = remoteLease ?: return
        remoteLease = null
        runCatching { lease.release() }
    }

    private fun startUpload(remote: RemoteSession) {
        merger.reset()
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            while (isActive) {
                val now = SystemClock.uptimeMillis()
                engine?.tick(now)
                merger.flush(now)?.let {
                    remote.setControllerState(it)
                    aux.reportOutgoing(it, now)
                }
                delay(UPLOAD_TICK_MS)
            }
        }
    }

    private fun stopUpload() {
        uploadJob?.cancel()
        uploadJob = null
    }

    // ---- 虛擬手柄 ----

    private fun observeLayouts() {
        viewModelScope.launch {
            layoutRepository.observeLayouts(LayoutOrientation.LANDSCAPE).collect { stored ->
                storedLandscape = stored
                // 自訂清單只收使用者自己的佈局（19 B2a）：內建的在面板上已經有精簡／標準兩顆。
                // 解不開的 JSON 直接略過，不列出一個選了也套不上的項目
                val decoded = LinkedHashMap<String, PadLayout>()
                val items = ArrayList<StreamCustomLayout>()
                for (row in stored) {
                    if (row.isBuiltIn) continue
                    val layout = row.toPadLayout() ?: continue
                    decoded[row.layoutId] = layout
                    items += StreamCustomLayout(row.layoutId, row.name)
                }
                customLandscape = decoded
                landscapeLoaded = true
                _uiState.update { it.copy(customLayouts = items) }
                // 正在用的自訂佈局被刪掉時，這裡會解不開、當場退回精簡
                refreshBaseLayouts()
            }
        }
        // 直向佈局只給上下分割的手柄區用（01 §4.7），挑法與橫向同一套
        viewModelScope.launch {
            layoutRepository.observeLayouts(LayoutOrientation.PORTRAIT).collect { stored ->
                storedPortrait = stored
                refreshBaseLayouts()
            }
        }
        // 檔位與自訂 id 是偏好，佈局是資料庫，兩邊都會變，所以合在同一個 refresh 裡重算
        viewModelScope.launch {
            combine(inputPreferences.streamPadPreset, inputPreferences.streamCustomLayoutId) { preset, id ->
                preset to id
            }
                .distinctUntilChanged()
                .collect { (preset, id) ->
                    padPrefsLoaded = true
                    if (padPrefWrite?.isActive == true) return@collect
                    padPreset = preset
                    customLayoutId = id
                    refreshBaseLayouts()
                }
        }
    }

    /**
     * 依檔位挑出兩個方向的基準佈局，並把生效檔位寫回畫面狀態（15 §2.5、19 B2a）。
     *
     * 挑哪一份由 [StreamPadLayoutResolver] 決定。內建佈局以資料庫那一列優先於程式碼：
     * 使用者可能在編輯器裡改過內建的 Compact（改動會 fork 成使用者佈局，但內建列本身也可能被
     * 種子改版重寫過）。兩者都拿不到時退回程式碼，與控制器頁的行為一致——以前退到
     * 「第一個讀得出來的佈局」，會拿到編輯器另存的舊副本，兩頁鍵位不一樣（實機回饋）。
     */
    private fun refreshBaseLayouts() {
        if (!padPrefsLoaded) return
        if (padPreset == StreamPadPreset.CUSTOM && !landscapeLoaded) return
        val selection = StreamPadLayoutResolver.resolve(
            preset = padPreset,
            customLayoutId = customLayoutId,
            availableCustomIds = customLandscape.keys,
            compactTooSmall = window?.compactTooSmall == true,
        )
        _uiState.update { it.copy(padPreset = selection.preset, customLayoutId = selection.customLayoutId) }
        landscapeBase = selection.customLayoutId?.let(customLandscape::get)
            ?: storedLandscape.firstOrNull { it.layoutId == selection.landscapeId }?.toPadLayout()
            ?: BuiltInLayouts.byId(selection.landscapeId)
            ?: BuiltInLayouts.standardLandscape()
        portraitBase = storedPortrait.firstOrNull { it.layoutId == selection.portraitId }?.toPadLayout()
            ?: BuiltInLayouts.byId(selection.portraitId)
            ?: BuiltInLayouts.standardPortrait()
        applySwitchOverride()
        replan()
    }

    /** Terapkan layout tujuan tombol "pindah layout" di atas pilihan biasa. */
    private fun applySwitchOverride() {
        val id = switchOverrideId ?: return
        val target = storedLandscape.firstOrNull { it.layoutId == id }?.toPadLayout()
            ?: storedPortrait.firstOrNull { it.layoutId == id }?.toPadLayout()
            ?: BuiltInLayouts.byId(id)
            ?: return
        if (target.orientation == PadOrientation.PORTRAIT) portraitBase = target else landscapeBase = target
    }

    /** Permintaan pindah layout dari tombol di layar (lihat PadControlParams.switchLayoutId). */
    private fun onLayoutSwitch(event: PadLayoutSwitch) {
        val target = event.targetId
        if (target == null) {
            // Tombol "pindah saat ditahan" dilepas: kembali ke layout sebelumnya
            if (!switchHoldActive) return
            switchHoldActive = false
            switchOverrideId = switchHoldBase
            switchHoldBase = null
        } else {
            if (event.hold) {
                if (!switchHoldActive) {
                    switchHoldActive = true
                    switchHoldBase = switchOverrideId
                }
            } else {
                switchHoldActive = false
                switchHoldBase = null
            }
            switchOverrideId = target
        }
        refreshBaseLayouts()
    }

    /** Pilihan layout lewat panel cepat menggantikan perpindahan dari tombol. */
    private fun clearSwitchOverride() {
        switchOverrideId = null
        switchHoldActive = false
        switchHoldBase = null
    }

    /** 快捷面板的「精簡／標準」快切（15 §2.5）；選了就算表過態，之後不再套預設。 */
    fun setPadPreset(value: StreamPadPreset) {
        padPreset = value
        clearSwitchOverride()
        refreshBaseLayouts()
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "pad_preset:${value.storageKey}")
        writePadPreferences { inputPreferences.setStreamPadPreset(value) }
    }

    /**
     * 快捷面板「自訂」底下挑了一份使用者佈局（19 B2a）。
     *
     * 手柄透明度與遮罩沿用串流頁既有的設定，不跟著佈局走。
     */
    fun selectCustomLayout(layoutId: String) {
        padPreset = StreamPadPreset.CUSTOM
        customLayoutId = layoutId
        clearSwitchOverride()
        refreshBaseLayouts()
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "pad_preset:${StreamPadPreset.CUSTOM.storageKey}")
        writePadPreferences {
            // 先寫 id 再寫檔位：中途被殺掉時留下的是「舊檔位 + 新 id」，仍然解得開
            inputPreferences.setStreamCustomLayoutId(layoutId)
            inputPreferences.setStreamPadPreset(StreamPadPreset.CUSTOM)
        }
    }

    /** 連點時排隊寫，不取消前一趟：取消會留下寫了一半的兩個 key。 */
    private fun writePadPreferences(write: suspend () -> Unit) {
        val previous = padPrefWrite
        padPrefWrite = viewModelScope.launch {
            previous?.join()
            runCatching { write() }
        }
    }

    /** 串流頁回報視窗尺寸、邊襯、轉軸與 PiP 狀態（01 §4.7）。 */
    fun onWindowChanged(value: StreamWindow) {
        if (value == window) return
        val wasTooSmall = window?.compactTooSmall
        window = value
        // 小螢幕的判定會翻轉生效檔位（15 §2.5），那時要重挑基準佈局而不是只重排版面
        if (wasTooSmall != value.compactTooSmall) {
            refreshBaseLayouts()
            return
        }
        replan()
    }

    /**
     * 依目前視窗決定版面，並把換算後的佈局交給引擎。
     *
     * 佈局一定經過這裡再進引擎：畫布畫的與引擎命中判定用的是同一份，
     * 分割時不會出現看到的鍵與按得到的位置對不上。
     */
    private fun replan() {
        val landscape = landscapeBase ?: return
        val current = window
        if (current == null || current.width <= 0f || current.height <= 0f) {
            if (engine == null || _uiState.value.layout != landscape) applyLayout(landscape)
            return
        }
        val state = _uiState.value
        val plan = StreamLayoutPlanner.plan(
            StreamLayoutInput(
                window = current,
                mode = state.layoutMode,
                // 實體手柄接上而虛擬手柄讓開、精簡模式、PiP：沒有手柄要避，直接全畫面
                padShown = state.padVisible && !state.minimalMode && !current.inPip,
                videoAspect = state.aspectRatio,
                landscape = landscape,
                portrait = portraitBase,
                externalActive = state.externalActive,
            ),
        )
        // 同一份佈局不重設：setLayout 會清掉按住中的綁定，視窗每次微調都重設的話按鍵會斷
        if (engine == null || state.layout != plan.pad) applyLayout(plan.pad)
        _uiState.update {
            it.copy(
                layoutKind = plan.kind,
                videoRect = plan.video,
                splitAvailable = current.largeScreen || current.hinge != null,
            )
        }
    }

    private fun applyLayout(layout: PadLayout) {
        val isPs5 = host?.isPs5 ?: true
        val current = engine
        if (current == null) {
            engine = VirtualPadEngine(layout, isPs5).also { created ->
                viewModelScope.launch { created.output.collect(::onEngineOutput) }
                viewModelScope.launch { created.layoutSwitches.collect(::onLayoutSwitch) }
            }
        } else {
            current.switchLayout(layout)
        }
        _uiState.update { it.copy(layout = layout) }
    }

    private fun onEngineOutput(output: PadEngineOutput) {
        _padOutput.value = output
        // 安全閘（docs/23/06 §4.2）：只在畫面手柄「有變化且不是放開」時算使用者動手。
        // 引擎每個 tick 都可能吐輸出，體感（motion）也會一直變，所以比的是去掉 motion 的狀態
        val human = output.state.copy(motion = null)
        if (human != ControllerState.Idle && human != lastEngineState.copy(motion = null)) aux.onHumanInput()
        lastEngineState = output.state
        pushMerged()
    }

    private fun pushMerged() {
        val remote = session ?: return
        var merged = lastEngineState
        for (translator in translators.values) merged = merged.mergeWith(translator.state.value)
        merged = merged.mergeWith(aux.state.value)
        val now = SystemClock.uptimeMillis()
        merger.offer(merged, now)?.let {
            remote.setControllerState(it)
            aux.reportOutgoing(it, now)
        }
    }

    fun onCanvasSize(width: Float, height: Float) {
        engine?.setCanvasSize(width, height)
    }

    /**
     * 畫布 pointer 事件。
     *
     * @return 是否被手柄控件吃掉；沒被吃掉的事件要留給畫面的長按手勢（01 §5.3）。
     */
    fun onPointer(event: PadPointerEvent): Boolean {
        val e = engine ?: return false
        return when (event) {
            is PadPointerEvent.Down -> {
                val hit = e.onPointerDown(event.id, event.x, event.y, event.timeMs)
                if (hit) boundPointers.add(event.id)
                hit
            }

            is PadPointerEvent.Move -> {
                if (event.id !in boundPointers) return false
                e.onPointerMove(event.id, event.x, event.y, event.timeMs)
                true
            }

            is PadPointerEvent.Up -> {
                if (!boundPointers.remove(event.id)) return false
                e.onPointerUp(event.id, event.timeMs)
                true
            }

            is PadPointerEvent.Cancel -> {
                if (!boundPointers.remove(event.id)) return false
                e.onPointerCancel(event.id, event.timeMs)
                true
            }
        }
    }

    // ---- 實體手柄 ----

    private fun observeGamepads() {
        viewModelScope.launch {
            gamepadRegistry.devices.collect { devices ->
                val ids = devices.map { it.deviceId }.toSet()
                translators.keys.retainAll(ids)
                for (device in devices) {
                    if (translators.containsKey(device.deviceId)) continue
                    translators[device.deviceId] = GamepadTranslator(gamepadMappings.mappingFor(device))
                }
                if (activeGamepadId !in ids) activeGamepadId = ids.firstOrNull()
                _uiState.update {
                    it.copy(
                        gamepads = devices,
                        // 三態偏好說了算：AUTO 才是「接上手柄就讓開」（01 §4.2）
                        padVisible = padVisibility.visibleWith(devices.isNotEmpty()),
                    )
                }
                refreshPadCoexistHint()
                pushMerged()
            }
        }
    }

    override fun onGamepadKey(deviceId: Int, keyCode: Int, down: Boolean): Boolean {
        val translator = translators[deviceId] ?: return false
        val handled = translator.onKey(keyCode, down)
        if (handled) {
            activeGamepadId = deviceId
            aux.onHumanInput()
            pushMerged()
        }
        return handled
    }

    override fun onGamepadMotion(deviceId: Int, event: MotionEvent): Boolean {
        val translator = translators[deviceId] ?: return false
        translator.onAxes(GamepadDeviceRegistry.axesOf(event, translator.mapping.axes.keys))
        activeGamepadId = deviceId
        // 搖桿回中（狀態歸零）不算動手；推著才算，免得靜置的搖桿雜訊一直把輔助來源停掉
        if (translator.state.value != ControllerState.Idle) aux.onHumanInput()
        pushMerged()
        return true
    }

    // ---- 快捷面板 ----

    fun setPanelOpen(open: Boolean) = _uiState.update { it.copy(panelOpen = open) }

    /** 快捷面板的版面三選一（01 §4.7，免費），立即生效並寫回設定。 */
    fun setLayoutMode(mode: StreamLayoutMode) {
        _uiState.update { it.copy(layoutMode = mode) }
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "layout_mode:${mode.storageKey}")
        viewModelScope.launch { runCatching { streamPreferences.setLayoutMode(mode) } }
    }

    /**
     * 版面與子母畫面的偏好。
     *
     * PiP 曾是 Pro 權益（01 §3），17 D10 起免費：偏好預設開；收費且未購買時一律不生效，離開 app 時
     * 維持原本的行為，也不因此彈付費牆。解鎖狀態只在偏好變動時讀一次，串流途中才買到 Pro 的人下一場生效。
     */
    private fun observeWindowPreferences() {
        viewModelScope.launch {
            streamPreferences.layoutMode.collect { mode -> _uiState.update { it.copy(layoutMode = mode) } }
        }
        viewModelScope.launch {
            streamPreferences.pipOnLeave.collect { enabled ->
                _uiState.update { it.copy(pipEnabled = enabled && gates.unlocked(ProFeature.PIP, proState)) }
            }
        }
    }

    /** 切換畫面比例，立即生效並寫回設定。 */
    fun setScaling(scaling: VideoScaling) {
        _uiState.update { it.copy(scaling = scaling) }
        viewModelScope.launch { runCatching { streamPreferences.setScaling(scaling) } }
    }

    /** 虛擬手柄三態；選 [PadVisibility.ALWAYS] 就能和實體手柄同時用。 */
    fun setPadVisibility(value: PadVisibility) {
        viewModelScope.launch { runCatching { inputPreferences.setPadVisibility(value) } }
    }

    fun setPadAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(MIN_PAD_ALPHA, MAX_PAD_ALPHA)
        _uiState.update { it.copy(padAlpha = clamped) }
        viewModelScope.launch { runCatching { inputPreferences.setPadAlpha(clamped) } }
    }

    /**
     * 按鍵背後的遮罩（四-6）。
     *
     * 手柄透明度調到上限也只是讓鍵更實，在亮色遊戲畫面上仍然分不出邊界；
     * 回饋要的是墊在按鍵與畫面之間、濃度可調的暗底。
     */
    fun setPadScrim(value: Float) {
        val clamped = value.coerceIn(InputPreferences.MIN_PAD_SCRIM, InputPreferences.MAX_PAD_SCRIM)
        _uiState.update { it.copy(padScrim = clamped) }
        viewModelScope.launch { runCatching { inputPreferences.setPadScrim(clamped) } }
    }

    /**
     * 效能疊層的開關（曾是 Pro，17 D10 起免費）。開了才去量渲染耗時。
     *
     * 關掉時不再清空 [stats]：同一份數字現在也餵 HUD 第二行（四-4），清掉會讓 HUD 退回顯示
     * 設定值。輪詢本身的啟停見 [startStatsPolling]。
     */
    private fun observePerformanceOverlay() {
        viewModelScope.launch {
            streamPreferences.performanceOverlayEnabled.collect { enabled ->
                _uiState.update { it.copy(performanceOverlay = enabled) }
            }
        }
        viewModelScope.launch {
            streamPreferences.performanceOverlayStyle.collect { style ->
                _uiState.update { it.copy(performanceOverlayStyle = style) }
            }
        }
    }

    /** 精簡串流模式的開關（免費，01 §4.3；2026-09-17 由 Pro 改為免費）。 */
    private fun observeMinimalMode() {
        viewModelScope.launch {
            streamPreferences.minimalMode.collect { enabled ->
                _uiState.update { it.copy(minimalMode = enabled) }
            }
        }
    }

    /**
     * 切換精簡串流模式（免費，01 §4.3）。
     *
     * 這是給「外接手柄」的使用者的：虛擬手柄對他們是多餘的遮蔽。與 [PadVisibility] 的差別是
     * 它是**無條件隱藏**，而 PadVisibility.AUTO 在沒有實體手柄時還是會畫出來。
     * 2026-09-17 改為免費：它只是少畫一層手柄，不是畫質或連線範圍，放在 Pro 裡說不通。
     */
    fun setMinimalMode(enabled: Boolean) {
        viewModelScope.launch {
            streamPreferences.setMinimalMode(enabled)
            analytics.log(AnalyticsEvents.QUALITY_CHANGE, "minimal_mode:${if (enabled) "on" else "off"}")
        }
    }

    /**
     * 切換效能疊層（01 §4.3；曾是 Pro，17 D10 起免費）。
     *
     * 付費牆的判斷用 core-session 的 [ProGates] 與 [ProStateProvider]：feature 模組看不到 app 的
     * `ProAccess`（04 §2.2 規則 4），但串流頁是這個功能的宿主，不能把判斷推給呼叫端。
     * 收費且未購買時呼叫 [onPaywall] 並維持原狀；現在不收費，一律直接切換。
     */
    fun setPerformanceOverlay(enabled: Boolean, onPaywall: (source: String) -> Unit) {
        if (enabled && gates.locked(ProFeature.PERFORMANCE_OVERLAY, proState)) {
            // 記下來，買完回到頁面時自動開（19 D1）；疊層不牽涉會話參數，不必重連
            pendingPro = (pendingPro ?: PendingProChoice()).copy(performanceOverlay = true)
            onPaywall(PaywallSource.QUALITY)
            return
        }
        if (!enabled) pendingPro = pendingPro?.copy(performanceOverlay = false)
        viewModelScope.launch {
            streamPreferences.setPerformanceOverlayEnabled(enabled)
            analytics.log(AnalyticsEvents.QUALITY_CHANGE, "perf_overlay:${if (enabled) "on" else "off"}")
        }
    }

    /** 效能疊層樣式。開疊層時已經過了收費判斷，這裡不再擋。 */
    fun setPerformanceOverlayStyle(style: PerformanceOverlayStyle) {
        _uiState.update { it.copy(performanceOverlayStyle = style) }
        viewModelScope.launch { runCatching { streamPreferences.setPerformanceOverlayStyle(style) } }
    }

    // ---- 畫質（快捷面板直接改） ----

    /*
     * 以前面板上的畫質只有一列「到設定改畫質」，點下去整個離開串流頁（實機回饋）。
     * 解析度與幀率是串流中最常想調的兩個，改成面板內直接選；編碼、位元率、解碼器
     * 這些進階項仍留在設定頁。檔位寫進同一份 StreamPreferences，與設定頁讀寫同源。
     */

    private fun observeQualityPreferences() {
        _uiState.update { it.copy(qualityApplicable = !remote) }
        viewModelScope.launch {
            streamPreferences.settings.collect { settings ->
                latestSettings = settings
                refreshQualityState()
            }
        }
    }

    /**
     * 從付費牆回來時重算 PRO 標籤與待套用狀態（Pro 狀態不是 Flow，只能在回到頁面時問一次）。
     * 畫質收費且未購買才有鎖住的檔位（17 D10），現在畫質免費，兩個集合恆空。
     */
    fun refreshQualityState() {
        val settings = latestSettings ?: return
        val pro = gates.unlocked(ProFeature.QUALITY, proState)
        val cap = freeTierCap
        _uiState.update {
            it.copy(
                qualityResolution = settings.resolution,
                qualityFps = settings.fps,
                lockedResolutions = if (pro) {
                    emptySet()
                } else {
                    StreamResolution.entries.filterTo(HashSet()) { value -> value.height > cap.resolution.height }
                },
                lockedFps = if (pro) {
                    emptySet()
                } else {
                    StreamFps.entries.filterTo(HashSet()) { value -> value.value > cap.maxFps }
                },
                qualityPending = !remote && qualityDiffers(settings),
            )
        }
    }

    /** 只比使用者在面板上改得到的兩項：解析度與幀率。編碼的能力降級不算「待套用」。 */
    private fun qualityDiffers(settings: StreamSettings): Boolean {
        val running = session?.videoProfile ?: decoderProfile ?: return false
        val wanted = StreamPolicy.enforce(settings.toVideoProfile(), proState, freeTierCap, gates)
        return wanted.height != running.height || wanted.maxFps != running.maxFps
    }

    fun selectResolution(value: StreamResolution, onPaywall: (source: String) -> Unit) {
        if (value.height > freeTierCap.resolution.height && gates.locked(ProFeature.QUALITY, proState)) {
            // 被擋的選擇記下來，買完回到頁面時自動寫入並套用（19 D1）
            pendingPro = (pendingPro ?: PendingProChoice()).copy(resolution = value)
            analytics.log(AnalyticsEvents.PAYWALL_TRIGGER, PaywallSource.QUALITY)
            onPaywall(PaywallSource.QUALITY)
            return
        }
        // 之後又選了免費檔位：以最後一次選的為準，別讓舊的 Pro 選擇回來蓋掉
        pendingPro = pendingPro?.copy(resolution = null)
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "resolution:${value.storageKey}")
        viewModelScope.launch { runCatching { streamPreferences.setResolution(value) } }
    }

    fun selectFps(value: StreamFps, onPaywall: (source: String) -> Unit) {
        if (value.value > freeTierCap.maxFps && gates.locked(ProFeature.QUALITY, proState)) {
            pendingPro = (pendingPro ?: PendingProChoice()).copy(fps = value)
            analytics.log(AnalyticsEvents.PAYWALL_TRIGGER, PaywallSource.QUALITY)
            onPaywall(PaywallSource.QUALITY)
            return
        }
        pendingPro = pendingPro?.copy(fps = null)
        analytics.log(AnalyticsEvents.QUALITY_CHANGE, "fps:${value.storageKey}")
        viewModelScope.launch { runCatching { streamPreferences.setFps(value) } }
    }

    /**
     * 回到串流頁時結算被付費牆擋下的選擇（19 D1）。畫面在 ON_RESUME 呼叫。
     *
     * Pro 狀態沒有事件流，只能在回到頁面這一刻問：付費牆購買成功後會自己退回，
     * 所以這一刻已經是 Pro；沒買就丟掉。畫質不收費時（17 D10）本來就不會記下 pending。
     * 畫質先寫偏好、等讀回來確認和正在跑的不同，再走 [applyQualityNow] 的就地重連——
     * 與使用者自己按「重新連線套用」同一條路。
     */
    fun resolvePendingProChoice() {
        val outcome = PendingProResolver.resolve(
            pendingPro,
            unlocked = gates.unlocked(ProFeature.QUALITY, proState),
            canApplyInPlace = !remote,
        )
        if (outcome == PendingProOutcome.None) return
        pendingPro = null
        if (outcome !is PendingProOutcome.Apply) return
        viewModelScope.launch {
            outcome.resolution?.let { value ->
                analytics.log(AnalyticsEvents.QUALITY_CHANGE, "resolution:${value.storageKey}")
                runCatching { streamPreferences.setResolution(value) }
            }
            outcome.fps?.let { value ->
                analytics.log(AnalyticsEvents.QUALITY_CHANGE, "fps:${value.storageKey}")
                runCatching { streamPreferences.setFps(value) }
            }
            if (outcome.enablePerformanceOverlay) {
                analytics.log(AnalyticsEvents.QUALITY_CHANGE, "perf_overlay:on")
                runCatching { streamPreferences.setPerformanceOverlayEnabled(true) }
            }
            if (!outcome.applyQualityNow) return@launch
            // 偏好的 collect 會晚一拍才更新 latestSettings；這裡直接讀一次，applyQualityNow 才拿得到新值
            latestSettings = runCatching { streamPreferences.settings.first() }.getOrNull() ?: return@launch
            refreshQualityState()
            // 會話已結束、重連中時 applyQualityNow 自己會擋，面板照舊顯示「重新連線套用」
            if (_uiState.value.qualityPending) applyQualityNow()
        }
    }

    /**
     * 照新的畫質設定重新連線（只限本地會話）。
     *
     * 會話的 profile 在建立時就定了，主機照那份送；解碼器也是照 profile 建的。所以換檔位
     * 只能整個重來：關掉舊會話、照新 profile 換一個解碼器、再 connect()。
     * 遠端會話的打洞指標在建立時就被取走了，重連必定失敗，那邊只能下次連線生效。
     */
    fun applyQualityNow() {
        if (remote || closing) return
        val settings = latestSettings ?: return
        if (_uiState.value.phase !is StreamPhase.Streaming && _uiState.value.phase !is StreamPhase.Connecting) return
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            // 先停收事件再關：舊會話關閉時送出的 Quit 不能被當成斷線、跑去排重連
            sessionJob?.cancel()
            stopUpload()
            stopMicrophone()
            val old = session
            session = null
            runCatching { old?.close() }
            if (closing) return@launch
            busyRetry.reset()

            decoderSelection = settings.decoder
            requestedProfile = settings.toVideoProfile()
            val codecNotice = applyCodecCapability()
            forceSdrForLive()
            val effective = StreamPolicy.enforce(requestedProfile, proState, freeTierCap, gates)
            decoder?.detach()
            decoder?.release()
            startDecoder(effective)

            attempts = 0
            firstQuitAt = 0L
            reviewPreferences.onStreamFrameLost()
            analytics.log(AnalyticsEvents.QUALITY_CHANGE, "apply_now:${effective.height}p${effective.maxFps}")
            _uiState.update {
                it.copy(
                    phase = StreamPhase.Connecting,
                    firstFrame = false,
                    panelOpen = false,
                    quality = effective.toQuality(),
                    aspectRatio = effective.aspectRatio(),
                    notice = codecNotice ?: it.notice,
                )
            }
            // 主機收到斷線後要一小段時間才放出名額，馬上連幾乎必定被回「忙碌」
            delay(QUALITY_SWITCH_SETTLE_MS)
            if (closing) return@launch
            connect()
        }
    }

    private fun observePadPreferences() {
        viewModelScope.launch {
            inputPreferences.padVisibility.collect { value ->
                padVisibility = value
                _uiState.update {
                    it.copy(
                        padVisibility = value,
                        padVisible = value.visibleWith(it.gamepads.isNotEmpty()),
                    )
                }
            }
        }
        viewModelScope.launch {
            inputPreferences.padAlpha.collect { value -> _uiState.update { it.copy(padAlpha = value) } }
        }
        viewModelScope.launch {
            inputPreferences.padScrim.collect { value -> _uiState.update { it.copy(padScrim = value) } }
        }
        viewModelScope.launch {
            inputPreferences.padCoexistHintSeen.collect { seen ->
                hintSeen = seen
                refreshPadCoexistHint()
            }
        }
    }

    private var hintSeen: Boolean = false

    /** 提示只在「接上手把 + AUTO + 還沒問過」時出現（一-1，與控制器頁同一組條件）。 */
    private fun refreshPadCoexistHint() {
        _uiState.update {
            it.copy(
                padCoexistHint = it.gamepads.isNotEmpty() &&
                    it.padVisibility == PadVisibility.AUTO &&
                    !hintSeen,
            )
        }
    }

    /** 提示上的「同時顯示」：切成 ALWAYS 並記住已經問過，之後不再打擾（一-1）。 */
    fun acceptPadCoexist() {
        viewModelScope.launch { runCatching { inputPreferences.setPadVisibility(PadVisibility.ALWAYS) } }
        dismissPadCoexistHint()
    }

    fun dismissPadCoexistHint() {
        viewModelScope.launch { runCatching { inputPreferences.setPadCoexistHintSeen(true) } }
    }

    /** 畫面壞掉時要求主機重送關鍵影格。 */
    fun requestKeyFrame() {
        session?.requestIdr()
        _uiState.update { it.copy(notice = StreamNotice.KEY_FRAME_REQUESTED) }
    }

    /** 回主機主畫面（AI 語音指令「回首頁」，docs/23/06 §3.8）：走會話的 goHome，不送 PS 鍵脈衝。 */
    fun goHome() {
        session?.goHome()
    }

    fun onScreenshotResult(shareable: java.io.File?) = _uiState.update {
        it.copy(
            notice = if (shareable != null) StreamNotice.SCREENSHOT_SAVED else StreamNotice.SCREENSHOT_FAILED,
            // 只有成功時才有東西可以分享（01 §4.3：截圖可以附進反饋郵件）
            pendingShot = shareable,
        )
    }

    /** 分享完或使用者關掉提示後清掉，免得下次彈出一個指向已刪檔案的按鈕。 */
    fun clearPendingShot() = _uiState.update { it.copy(pendingShot = null) }

    fun dismissNotice() = _uiState.update { it.copy(notice = null) }

    // ---- 麥克風（一-4）----

    /*
     * 串流頁以前完全沒有接麥克風：虛擬手柄上那顆 MIC 鍵（觸控板上方）只把按壓狀態放進引擎
     * 輸出，沒有任何消費者，按下去等於裝飾品（實機回饋 一-4）。第一輪只補了控制器頁。
     * 這裡照搬控制器頁的三隻方法，權限流程留在畫面層（ViewModel 沒有生命週期可以配對）。
     */

    /** 開啟麥克風通道。呼叫端已取得 RECORD_AUDIO 權限；要在畫面出來之後才開得起來。 */
    fun enableMicrophone() {
        val remote = session ?: return
        if (_uiState.value.phase !is StreamPhase.Streaming) {
            _uiState.update { it.copy(notice = StreamNotice.MIC_NOT_CONNECTED) }
            return
        }
        if (!remote.startMicrophone(channels = 1)) {
            _uiState.update { it.copy(notice = StreamNotice.MIC_FAILED) }
            return
        }
        // 直播已經在收音時沿用同一個擷取（start 對執行中的擷取直接回 true），只是多開主機那條通道
        val started = microphone.start(channels = 1, onFrame = micFrameSink)
        if (!started) {
            remote.stopMicrophone()
            _uiState.update { it.copy(notice = StreamNotice.MIC_FAILED) }
            return
        }
        remote.setMicrophoneMuted(false)
        _uiState.update { it.copy(micActive = true, micMuted = false) }
    }

    /** 已開通道時切換靜音；未開時回 false，讓 UI 先去要權限再呼叫 [enableMicrophone]。 */
    fun toggleMicMuted(): Boolean {
        val state = _uiState.value
        if (!state.micActive) return false
        val muted = !state.micMuted
        session?.setMicrophoneMuted(muted)
        _uiState.update { it.copy(micMuted = muted) }
        return true
    }

    fun onMicrophoneDenied() = _uiState.update { it.copy(notice = StreamNotice.MIC_DENIED) }

    private fun stopMicrophone() {
        // 直播還要麥克風時（例如斷線後的「馬上回來」還在講話）擷取留著，只關主機那條通道。
        // 沒開直播時 keepForLive 恆為 false，以下每一行都跟以前一樣
        val keepForLive = live.wantsMicrophone.value && !closing
        // 語音辨識借走麥克風的旗標：直播還要的話留著，辨識完由 resumeMicrophoneAfterVoice 接回直播那一路
        if (!keepForLive) voiceMicPaused = false
        if (!_uiState.value.micActive && !microphone.isRunning) return
        // 只有直播在用：主機那邊本來就沒開通道，不必動
        if (!_uiState.value.micActive && keepForLive) return
        if (!keepForLive) microphone.stop()
        session?.stopMicrophone()
        _uiState.update { it.copy(micActive = false, micMuted = true) }
    }

    /**
     * 依直播要不要麥克風開關擷取（主機語音那一邊照舊由 [enableMicrophone]／[stopMicrophone] 管）。
     *
     * 直播要但沒有 RECORD_AUDIO 時什麼都不做、不提示：權限由直播面板自己要。拿到之後 `wantsMicrophone`
     * 不一定會再變，所以另有兩處補叫：面板的權限回呼（`LiveUiSignals.micPermissionTick`）與回到前景
     * （[onHostForegrounded]，從系統設定開了權限回來）。語音辨識借走麥克風期間（[voiceMicPaused]）也不搶。
     */
    private fun syncLiveMicrophone() {
        val wanted = live.wantsMicrophone.value && !closing && !voiceMicPaused
        if (wanted) {
            if (microphone.isRunning) return
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return
            if (!microphone.start(channels = 1, onFrame = micFrameSink)) Log.w(TAG, "live: microphone capture failed")
        } else if (microphone.isRunning && !_uiState.value.micActive) {
            // 只有直播在用的擷取才收；主機語音開著時那是它的
            microphone.stop()
        }
    }

    /** [pauseMicrophoneForVoice] 暫停了本機收音、等著 [resumeMicrophoneAfterVoice] 恢復。 */
    private var voiceMicPaused = false

    /**
     * AI 語音辨識要用麥克風（docs/23/06 §3.7）：`AudioRecord` 與 `SpeechRecognizer` 不能同時開。
     *
     * 只停本機收音，**不送** `stopMicrophone()`：主機端的麥克風通道與靜音狀態都不動，
     * 辨識完 [resumeMicrophoneAfterVoice] 接回去，主機那邊只會聽到一小段靜默。沒開麥克風時什麼都不做。
     */
    fun pauseMicrophoneForVoice() {
        // 只有直播在收音時也要讓出來：AudioRecord 與 SpeechRecognizer 一樣不能同時開
        if (!microphone.isRunning || (!_uiState.value.micActive && !live.wantsMicrophone.value)) return
        microphone.stop()
        voiceMicPaused = true
    }

    /** 接回 [pauseMicrophoneForVoice] 停掉的收音；原本就沒開、或期間通道已經關掉時不做事。 */
    fun resumeMicrophoneAfterVoice() {
        if (!voiceMicPaused) return
        voiceMicPaused = false
        if (!_uiState.value.micActive || session == null) {
            // 主機語音沒開：只剩直播可能要接回去（沒開直播時什麼都不做）
            syncLiveMicrophone()
            return
        }
        val started = microphone.start(channels = 1, onFrame = micFrameSink)
        if (!started) {
            // 收音被別人佔住（辨識服務還沒放手）：照 enableMicrophone 失敗的收法關掉通道，別留一個沒聲音的開著
            stopMicrophone()
            _uiState.update { it.copy(notice = StreamNotice.MIC_FAILED) }
        }
    }

    // ---- 登入 PIN ----

    fun submitLoginPin(pin: String) {
        session?.setLoginPin(pin)
        _uiState.update { it.copy(loginPinRequested = false) }
    }

    fun dismissLoginPin() = _uiState.update { it.copy(loginPinRequested = false) }

    // ---- 結束 ----

    /** 結束會話並釋放解碼器，之後不可再用。 */
    fun close() {
        closeDualSense()
        if (closing) return
        closing = true
        // 好評引導：這一次會話的串流時長結算，達標就記下（未達標不留累計）
        reviewPreferences.onStreamSessionEnded()
        // 還沒停在結束頁就離開（按住退出、返回確認、切手柄模式、onCleared）：算使用者自己結束。
        // 從沒連上過（付費牆、等手柄、載入中、連線中途返回）不算「看了一下就停」，另記 abandoned，
        // 免得 stopped|d<1m 被這些根本沒開始的會話灌水
        reportStreamEnd(if (streamStartedAt == 0L) CAUSE_ABANDONED else QuitReason.STOPPED.name.lowercase())
        aux.onBackground()
        stopMicrophone()
        // 直播：使用者離開串流頁就結束直播、Armed 就取消（docs/28 §7.8 第一版：直播跟著頁面走）。
        // 只有人還在頁面上、會話意外斷了才走 detach 的「馬上回來」倒數（init 裡 firstFrame 的那條）。
        // close() 只從離開頁面的路徑來（返回確認、結束鍵、關小窗、切手把模式、開連線醫生、onCleared），冪等
        live.leave()
        retryJob?.cancel()
        statsJob?.cancel()
        videoSizeJob?.cancel()
        stopUpload()
        sessionJob?.cancel()
        val remote = session
        session = null
        val videoDecoder = decoder
        decoder = null
        liveBoundTap?.let { tap ->
            // 下面的解碼器釋放要等原生會話關完（可能好幾百毫秒），引擎在那之前就可能釋放合成器：
            // 先讓解碼器離開合成器輸入，螢幕也還給系統。沒開直播時不會進來
            liveBoundTap = null
            videoDecoder?.detach()
            tap.setDisplaySurface(null)
        }
        surface = null
        phoneSurface = null
        externalSurface = null
        val activeRenderer = renderer
        renderer = null
        // 路由 lease 在原生會話關掉之後才放：關閉途中 takion 的 socket 仍綁在實體網路上比較乾淨
        val lease = remoteLease
        remoteLease = null
        haptics.stop()
        // 不能掛在 viewModelScope：close() 也會從 onCleared 進來，那一刻 viewModelScope 已經被取消
        // （ViewModel.clear 先關 closeable 再呼叫 onCleared），launch 出去的收尾一行都不會跑，
        // 原生會話與解碼器就漏掉了。串流頁不再在離開組合時關會話（19 D1），被移出堆疊時
        // 全靠 onCleared 收尾，這條一定要跑完
        teardownScope.launch {
            runCatching { remote?.close() }
            runCatching { lease?.release() }
            // renderer 要先關：它的 inputSurface 是解碼器的輸出目標。
            activeRenderer?.release()
            videoDecoder?.release()
        }
    }

    /**
     * 串流頁離開組合、但會話不關的時候（19 D1：跳付費牆）。
     *
     * 手指或實體手柄按著的鍵在畫面離開後收不到放開事件，上送迴圈會一直把「按著」送給主機，
     * 所以這裡全部放掉。HUD 輪詢跟著停，回到頁面時畫面會重新回報可見性。
     */
    fun onScreenLeft() {
        if (closing) return
        boundPointers.clear()
        engine?.reset(SystemClock.uptimeMillis())
        releaseGamepadInputs()
        hudVisible.value = false
        aux.onBackground()
    }

    // ---- 疊層掛鉤（docs/23/06 §4.1）----

    /**
     * 交給疊層掛鉤的東西。只有掛鉤集合非空（內部建置）時串流頁才會讀它，公開建置裡從不建立。
     * 刻意不給 [RemoteSession]：掛鉤只能經 [AuxInputRegistry] 送輸入。
     */
    val overlayHost: StreamOverlayHost by lazy { OverlayHost() }

    private inner class OverlayHost : StreamOverlayHost {
        override val aux: AuxInputRegistry get() = this@StreamSessionViewModel.aux

        override val sessionActive: StateFlow<Boolean> = _uiState
            .map { it.phase is StreamPhase.Streaming }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, _uiState.value.phase is StreamPhase.Streaming)

        override val runningGame: StateFlow<String?> = _uiState
            .map { it.runningGame }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, _uiState.value.runningGame)

        override val isPs5: Boolean get() = _uiState.value.isPs5

        override suspend fun captureFrame(maxWidth: Int, maxHeight: Int): android.graphics.Bitmap? =
            frameSources.captureBitmap(maxWidth, maxHeight)

        // 埋點由呼叫端（直播面板）自己記 live_paywall（docs/28 §7.10），這裡只代開，不重複記
        override fun openPaywall(source: String) {
            paywallOpener?.invoke(source)
        }
    }

    // ---- 直播（docs/28）：畫面那一側用的 ----

    /** 畫面把自己的 `onOpenPaywall` 交進來，離開組合時交 null。 */
    fun setPaywallOpener(opener: ((String) -> Unit)?) {
        paywallOpener = opener
    }

    /** QuickPanel 的「Go live」：開直播面板（feature-live 的疊層）並收起快捷面板。 */
    fun openLivePanel() {
        liveUiSignals.openPanel()
        setPanelOpen(false)
    }

    fun dismissLiveHdrHint() {
        _liveHdrHint.value = false
    }

    /** Activity `ON_STOP` 而且不在子母畫面（docs/28 §7.8 第一版：直播跟著頁面走）。 */
    fun onHostBackgrounded() {
        // App di-pause: lepas semua input layar supaya kamera tidak nyangkut berputar
        boundPointers.clear()
        engine?.reset(SystemClock.uptimeMillis())
        live.onHostBackgrounded()
    }

    fun onHostForegrounded() {
        live.onHostForegrounded()
        // 從系統設定開了麥克風權限回來：直播要麥克風就補開一次（沒開直播時 wantsMicrophone 是 false，不做事）
        if (live.wantsMicrophone.value) syncLiveMicrophone()
    }

    override fun onCleared() {
        close()
        super.onCleared()
    }

    private companion object {
        const val TAG = "RemotePadStream"

        const val UPLOAD_TICK_MS = 4L

        /** 切畫質：關掉舊會話後先等這麼久再連。 */
        const val QUALITY_SWITCH_SETTLE_MS = 2_000L

        /**
         * 收播時等合成器放掉螢幕 Surface 的時間（[rebindForLive]）。`setDisplaySurface(null)` 在合成器的
         * GL 執行緒上做，沒有完成回呼；一般一兩幀內就拆完，留寬一點換不撞 EGL surface。
         */
        const val LIVE_TAP_SETTLE_MS = 150L

        const val ANALYTICS_STREAM = "stream"

        /** 遠端（PSN 打洞）建立的會話；07 §9 的漏斗靠這個值把兩種來源分開。 */
        const val ANALYTICS_REMOTE = "remote"

        /** 沒有可用的打洞會話（行程重建或直接跳進串流頁）。 */
        const val CAUSE_NO_SESSION = "no_session"

        /** 會話物件建好了，但 start() 就丟例外。 */
        const val CAUSE_START_FAILED = "start_failed"

        /**
         * 從沒連上（[SessionState.Connected] 沒出現過）就離開：付費牆、等手柄、載入中、連線中途按返回。
         * 與 `stopped` 分開，`stopped` 才能只代表「串流過、使用者自己結束」，短會話指標不被污染。
         */
        const val CAUSE_ABANDONED = "abandoned"

        /**
         * 「原因不明」的幾種結束：遠端會話遇到這些、開著 VPN 而且 UDP 繞過沒生效時，結束頁補一句 VPN 提示。
         * NONE（原生沒給原因）也算；它的結束頁內文若已經是遠端版「連不上」（本身就講 VPN），畫面會略過提示。
         */
        val VAGUE_QUIT_REASONS = setOf(
            QuitReason.NONE,
            QuitReason.CTRL_UNKNOWN,
            QuitReason.SESSION_REQUEST_UNKNOWN,
            QuitReason.STREAM_CONNECTION_UNKNOWN,
        )

        /** 疊層數字的更新間隔；與原生封包計數的重置節奏一致（見 statsJob）。 */
        const val STATS_TICK_MS = 1_000L

        const val CODEC_HEVC = "HEVC"
        const val CODEC_H264 = "H.264"
    }
}

/**
 * 會話收尾用的行程級 scope（19 D1）。
 *
 * 與 [HolepunchSessionHolder] 的 scope 同一個理由：收尾要活得比 ViewModel 久。
 * 用 Main.immediate 是沿用原本掛在 viewModelScope 上的執行緒安排——原生的 stop／join／free 由
 * `RemoteSession.close` 自己切到 IO，解碼器與 renderer 的釋放回到主執行緒做。
 */
private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** 使用者選的畫質檔位 → 會話的 profile；免費層的夾值由 [StreamPolicy] 負責。 */
internal fun StreamSettings.toVideoProfile(): VideoProfile {
    val resolution = when (resolution) {
        StreamResolution.P360 -> VideoResolution.RES_360P
        StreamResolution.P540 -> VideoResolution.RES_540P
        StreamResolution.P720 -> VideoResolution.RES_720P
        StreamResolution.P1080 -> VideoResolution.RES_1080P
    }
    val frames = when (fps) {
        StreamFps.FPS30 -> VideoFps.FPS_30
        StreamFps.FPS60 -> VideoFps.FPS_60
    }
    val videoCodec = when (codec) {
        StreamCodec.H264 -> VideoCodec.H264
        StreamCodec.HEVC -> VideoCodec.H265
        StreamCodec.HEVC_HDR -> VideoCodec.H265_HDR
    }
    val profile = VideoProfile.preset(resolution, frames, videoCodec)
    return when (val mode = bitrate) {
        BitrateMode.Auto -> profile
        is BitrateMode.Manual -> profile.copy(bitrateKbps = mode.kbps)
    }
}

internal fun VideoProfile.toQuality(): StreamQuality = StreamQuality(
    height = height,
    fps = maxFps,
    codec = when (codec) {
        VideoCodec.H264 -> "H.264"
        VideoCodec.H265, VideoCodec.H265_HDR -> "HEVC"
    },
)

internal fun VideoProfile.aspectRatio(): Float =
    if (width > 0 && height > 0) width.toFloat() / height.toFloat() else 16f / 9f

/**
 * libchiaki 的結束原因 → 這一頁的文案分類（02 §7）。
 *
 * 分類本身只有 core-session 的 [QuitReasonText] 一份（回饋 二-12：以前三個模組各寫一份
 * `when`，這一份漏了 `PSN_REGIST_FAILED`，使用者看到的是「會話結束，原因不明」）。
 */
/**
 * 遠端會話結束時，結束頁該用哪個原因。
 *
 * 資料通道已經打通（[dataChannelOpened]）而且從沒連上過（[hasConnected] 為 false）時，
 * 「連不上」「斷線」「主機關機」「原因不明」這幾種說法都不對：打洞成功證明網路路徑是通的，
 * 是主機在串流建立途中不收了，一律改成 [StreamEndReason.STREAM_SETUP_FAILED]。
 * 主機明確給了原因的（被佔用、要更新、註冊失敗、遠端遊玩關著）照原樣，那些說法是準的；
 * 已經串流過一陣子才斷的也照原樣，那時「斷線」「主機關機」可能是真的。
 */
internal fun remoteEndReason(
    reason: StreamEndReason,
    dataChannelOpened: Boolean,
    hasConnected: Boolean,
): StreamEndReason {
    if (!dataChannelOpened || hasConnected) return reason
    return when (reason) {
        StreamEndReason.UNREACHABLE,
        StreamEndReason.DISCONNECTED,
        StreamEndReason.SHUTDOWN,
        StreamEndReason.UNKNOWN,
        -> StreamEndReason.STREAM_SETUP_FAILED
        else -> reason
    }
}

internal fun QuitReason.toEndReason(): StreamEndReason = when (QuitReasonText.categorize(this)) {
    QuitReasonCategory.STOPPED -> StreamEndReason.USER_STOPPED
    QuitReasonCategory.IN_USE -> StreamEndReason.IN_USE
    QuitReasonCategory.SHUTDOWN -> StreamEndReason.SHUTDOWN
    QuitReasonCategory.VERSION_MISMATCH -> StreamEndReason.VERSION_MISMATCH
    QuitReasonCategory.REGIST_FAILED -> StreamEndReason.REGIST_FAILED
    QuitReasonCategory.REMOTE_PLAY_OFF -> StreamEndReason.REMOTE_PLAY_OFF
    QuitReasonCategory.NONE,
    QuitReasonCategory.UNREACHABLE,
    QuitReasonCategory.CONNECTION_REFUSED,
    -> StreamEndReason.UNREACHABLE

    QuitReasonCategory.DISCONNECTED,
    QuitReasonCategory.STREAM_INTERRUPTED,
    -> StreamEndReason.DISCONNECTED

    QuitReasonCategory.CRASH, QuitReasonCategory.UNKNOWN -> StreamEndReason.UNKNOWN
}
