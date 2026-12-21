package com.dylan.remotepad.core.live.api

import kotlinx.serialization.Serializable

/**
 * 直播助手的共用型別（docs/28）。
 *
 * 這個套件是整個功能的契約：引擎（engine）、畫面（feature-live）、串流頁的接線（feature-stream）
 * 都只認這裡的型別。改這裡等於改所有人的介面，要改先回寫 docs/28 §15.2。
 */

/** 輸出畫布的方向（docs/28 §5.1）。 */
@Serializable
enum class LiveOrientation { LANDSCAPE, PORTRAIT }

/** 畫布像素尺寸。 */
@Serializable
data class CanvasSize(val width: Int, val height: Int)

/**
 * 編碼檔位（docs/28 §7.3）。碼率是預設值，實際值再受平台目錄的上限與自適應碼率調整。
 *
 * @param shortSide 畫布短邊（橫式的高、直式的寬）
 */
@Serializable
enum class LiveQuality(val shortSide: Int, val fps: Int, val defaultBitrateKbps: Int) {
    Q720P30(720, 30, 3000),
    Q720P60(720, 60, 4500),
    Q1080P30(1080, 30, 4500),
    Q1080P60(1080, 60, 6000),
    ;

    fun canvas(orientation: LiveOrientation): CanvasSize {
        val longSide = shortSide * 16 / 9
        return when (orientation) {
            LiveOrientation.LANDSCAPE -> CanvasSize(longSide, shortSide)
            LiveOrientation.PORTRAIT -> CanvasSize(shortSide, longSide)
        }
    }

    companion object {
        /**
         * 新安裝第一次開播的預設檔位（[LiveSettings.quality] 的初值），使用者可以自己往上調。
         * 畫質不收費（docs/28 §9.2，2026-11-16 起），這裡不是任何人的上限。
         */
        val DEFAULT: LiveQuality = Q720P30
    }
}

/** 畫布上的一塊區域，四個值都是 0 到 1 的相對座標，原點在左上。 */
@Serializable
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    companion object {
        val FULL = NormRect(0f, 0f, 1f, 1f)
    }
}

@Serializable
enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/** 場景（docs/28 §5.1）：直播中是合成畫面，其餘三張是整張卡片。 */
@Serializable
enum class SceneKind { STARTING, LIVE, BRB, ENDED }

@Serializable
enum class CameraShape { RECT, ROUNDED, CIRCLE }

/** 鏡頭小窗的設定。[rectLandscape]／[rectPortrait] 各自記一份位置（docs/28 §7.5）。 */
@Serializable
data class CameraSettings(
    val enabled: Boolean = false,
    val front: Boolean = true,
    val mirror: Boolean = true,
    val shape: CameraShape = CameraShape.ROUNDED,
    val border: Boolean = true,
    val rectLandscape: NormRect = NormRect(0.74f, 0.66f, 0.98f, 0.96f),
    val rectPortrait: NormRect = NormRect(0.05f, 0.40f, 0.95f, 0.72f),
)

/** 混音設定（docs/28 §5.2）。增益 0 到 2，1 是原音量。 */
@Serializable
data class AudioMixSettings(
    val gameGain: Float = 1f,
    val micGain: Float = 1f,
    /** 麥克風要不要進直播。跟「送主機語音」是兩個獨立開關，後者仍由串流頁管。 */
    val micToLive: Boolean = false,
    val micMuted: Boolean = false,
    val gameMuted: Boolean = false,
    val noiseSuppression: Boolean = true,
)

/** 聊天室疊加進直播畫面的設定（docs/28 §5.1）。 */
@Serializable
data class ChatOverlaySettings(
    val enabled: Boolean = false,
    val opacity: Float = 0.6f,
    val rectLandscape: NormRect = NormRect(0.02f, 0.55f, 0.30f, 0.95f),
    val rectPortrait: NormRect = NormRect(0.05f, 0.74f, 0.95f, 0.97f),
)

/** 使用者自己放的圖片或文字圖層（docs/28 §5.1）。圖片存在 app 私有目錄，[imagePath] 是絕對路徑。 */
@Serializable
data class CustomLayer(
    val id: String,
    val text: String? = null,
    val imagePath: String? = null,
    val rectLandscape: NormRect,
    val rectPortrait: NormRect,
    val visible: Boolean = true,
)

/** 場景卡片上的字（docs/28 §5.1）。null 用內建的預設文案。 */
@Serializable
data class SceneCardSettings(
    val startingText: String? = null,
    val brbText: String? = null,
    val endedText: String? = null,
    val backgroundPath: String? = null,
)

/**
 * 直播設定，整份存本機（docs/28 §4.3「之後每次一鍵開播」靠的就是這份）。
 *
 * 這是「使用者想要的」；實際生效的值還要過權益與裝置能力，見 [LiveController.effective]。
 */
@Serializable
data class LiveSettings(
    val quality: LiveQuality = LiveQuality.DEFAULT,
    /** true 時開播前依測速與裝置能力自動選檔，[quality] 當上限。 */
    val autoQuality: Boolean = true,
    /** 手調碼率；null 用檔位預設值。 */
    val manualBitrateKbps: Int? = null,
    val orientation: LiveOrientation = LiveOrientation.LANDSCAPE,
    /** 版面模板代號，見 `engine.scene.LiveLayouts`；選單內容由 `LayoutCatalog` 給。 */
    val layoutId: String = "full",
    val camera: CameraSettings = CameraSettings(),
    val audio: AudioMixSettings = AudioMixSettings(),
    val chatOverlay: ChatOverlaySettings = ChatOverlaySettings(),
    val alertsEnabled: Boolean = false,
    val customLayers: List<CustomLayer> = emptyList(),
    val sceneCards: SceneCardSettings = SceneCardSettings(),
    /** 浮水印的角落。預設右上：鏡頭小窗預設在右下，兩者錯開。 */
    val watermarkCorner: Corner = Corner.TOP_RIGHT,
    /** 使用者想不想要浮水印；關浮水印在收費又沒買時，不管這個值一律顯示。 */
    val watermarkEnabled: Boolean = true,
    /** 直播同時錄一份到本機。 */
    val recordWhileLive: Boolean = false,
    /** 保留最近 30 秒供精彩回放（Pro）。 */
    val replayBuffer: Boolean = false,
    /** 上次用的目的地，首頁一鍵開播用。 */
    val lastDestinationIds: List<String> = emptyList(),
    /** 純淨模式：手機只當直播機（docs/28 §4.5）。 */
    val captureMode: Boolean = false,
    /** 雙格式的第二張畫布（Pro）：另一個方向推到 [dualDestinationId]。null 表示不開。 */
    val dualDestinationId: String? = null,
)

/** 一次開播要推去哪、錄不錄。 */
data class LivePlan(
    /** 主畫布的目的地，0 到 2 個（兩個是同播，Pro）。空清單配 [record] 就是只錄影。 */
    val destinationIds: List<String>,
    val record: Boolean,
    val title: String? = null,
    val category: String? = null,
)

/** 單一路推流的狀態。 */
enum class PublishPhase { IDLE, CONNECTING, PUBLISHING, RECONNECTING, FAILED, CLOSED }

/**
 * 推流失敗的原因（docs/28 §4.6「把推流錯誤翻成人話」）。
 *
 * 畫面依這個列舉挑文案與動作按鈕，所以新增一種就要補一條字串。
 */
enum class PublishError {
    /** 位址格式不對（不是 rtmp:// 或 rtmps://）。 */
    BAD_URL,
    DNS,
    CONNECT_TIMEOUT,
    TLS,
    /** RTMP 握手或 connect 被拒，多半是位址錯。 */
    HANDSHAKE,
    /** publish 被拒：金鑰錯、過期，或帳號沒有直播資格。 */
    REJECTED,
    /** 推流中斷線。 */
    NETWORK_LOST,
    /** 平台主動關閉（直播被結束、違規、同一把金鑰在別處開播）。 */
    CLOSED_BY_SERVER,

    /** 目的地沒有存金鑰，或存了解不開（Keystore 金鑰被系統清掉、換機還原）。根本沒有連線。 */
    MISSING_KEY,
    UNKNOWN,
}

data class OutputStatus(
    val destinationId: String,
    val platformId: String,
    val phase: PublishPhase,
    val error: PublishError? = null,
    val reconnectAttempt: Int = 0,
)

/** 沒辦法開播或被迫結束的原因。 */
enum class LiveError {
    /** 這台裝置建不起合成器或編碼器。 */
    PIPELINE_UNAVAILABLE,
    /** 所有推流都失敗而且沒在錄影。 */
    ALL_OUTPUTS_FAILED,
    /** 找不到目的地或金鑰。 */
    DESTINATION_MISSING,
    /** 主機斷線太久沒有回來（docs/28 §7.6）。 */
    HOST_GONE,

    /** 還沒有主機會話（沒在串流）就要開播。跟 [HOST_GONE] 分開：這是「先連主機」，不是「主機斷了」。 */
    NO_HOST,
    /** App 離開前景而且不在子母畫面。 */
    BACKGROUNDED,
    STORAGE_FULL,
    UNKNOWN,
}

/** 直播結束後的總結（docs/28 §4.4）。 */
data class LiveSummary(
    val durationMs: Long,
    val averageBitrateKbps: Int,
    /** 編碼端丟掉的幀佔比，0 到 1。 */
    val droppedFrameRatio: Float,
    val peakViewers: Int?,
    val degradeSteps: Int,
    val recordingPath: String?,
    val endedBy: LiveError?,
    /** 這一場用了試用額度（docs/28 §9.2），總結頁要說明。 */
    val usedTrial: Boolean = false,
    /** 錄影登記到 MediaStore 後的 content URI，總結頁「打開」與「分享」用；沒錄影或登記失敗為 null。 */
    val recordingContentUri: String? = null,
    /** 這一場只錄影、沒有推流到任何平台（總結頁換一套說法）。 */
    val recordOnly: Boolean = false,
    /**
     * 結束當下還壞著的推流（`phase == FAILED`，帶 [OutputStatus.error]）。整場因為 [LiveError.ALL_OUTPUTS_FAILED]
     * 結束時就是全部；總結頁用它講是哪個平台、為什麼，並給重貼金鑰的入口（docs/33 §4.6）。
     */
    val failedOutputs: List<OutputStatus> = emptyList(),
)

sealed interface LiveState {
    data object Idle : LiveState

    /** 已經選好要播什麼，等遊戲畫面到了就開始（從首頁精靈進來時會經過這裡）。 */
    data class Armed(val plan: LivePlan) : LiveState

    data object Preparing : LiveState

    /**
     * 正在推流或錄影。
     *
     * @param startedAtElapsedMs `SystemClock.elapsedRealtime()`，畫面自己算時長
     * @param hostConnected 主機那一路還在不在；false 時畫面已自動切到 [SceneKind.BRB]
     */
    data class Active(
        val startedAtElapsedMs: Long,
        val outputs: List<OutputStatus>,
        val recording: Boolean,
        val scene: SceneKind,
        val privacyCover: Boolean,
        val hostConnected: Boolean,
    ) : LiveState

    data object Ending : LiveState

    data class Ended(val summary: LiveSummary) : LiveState

    data class Failed(val error: LiveError) : LiveState
}

/** 系統熱狀態的粗分級（docs/28 §8.2）。 */
enum class ThermalLevel { NORMAL, WARM, HOT, CRITICAL }

/** 降級階梯目前踩在哪一階（docs/28 §8.2），畫面用它挑一句說明。 */
enum class DegradeStep {
    NONE,
    BITRATE_REDUCED,
    FPS_HALVED,
    RESOLUTION_REDUCED,
    CAMERA_SLOWED,
    CAMERA_OFF,
    SECOND_CANVAS_OFF,
    OVERHEATED,
}

/** 降級的起因。 */
enum class DegradeCause { NONE, NETWORK, THERMAL, ENCODER }

/** 每秒更新一次的即時數字（docs/28 §4.4 的狀態分頁與膠囊）。 */
data class LiveStats(
    val bitrateKbps: Int = 0,
    val targetBitrateKbps: Int = 0,
    val encodedFps: Float = 0f,
    val targetFps: Int = 0,
    val droppedFrames: Long = 0,
    /** 發送佇列裡還沒送出去的資料有多長（毫秒），上行不夠時會升高。 */
    val queuedMs: Int = 0,
    val effectiveQuality: LiveQuality = LiveQuality.Q720P30,
    val thermal: ThermalLevel = ThermalLevel.NORMAL,
    val degradeStep: DegradeStep = DegradeStep.NONE,
    val degradeCause: DegradeCause = DegradeCause.NONE,
    val viewers: Int? = null,
    /** 0 到 1 的峰值，給音量表用。 */
    val gameLevel: Float = 0f,
    val micLevel: Float = 0f,
)

/** 開播前檢查的結果（docs/28 §4.2 第三步）。 */
data class PreflightResult(
    /** 量到的上行（kbps）；量不到為 null。 */
    val uplinkKbps: Int?,
    val suggestedQuality: LiveQuality,
    val suggestedBitrateKbps: Int,
    val warnings: Set<PreflightWarning>,
)

enum class PreflightWarning { NOT_CHARGING, ON_CELLULAR, ALREADY_HOT, LOW_BATTERY, UPLINK_TOO_LOW, REMOTE_CONNECTION }
