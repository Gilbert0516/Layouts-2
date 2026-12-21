package com.dylan.remotepad.core.live.video

import android.graphics.Bitmap
import android.view.Surface
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import java.nio.ByteBuffer

/**
 * 視訊這一段的契約（docs/28 §7.2、§7.3）：合成器把圖層畫到各個輸出，編碼器把其中一個輸出壓成 H.264。
 */

/** 遊戲畫面在自己那一塊區域裡怎麼放。 */
enum class GameFit {
    /** 等比放進去，留邊。 */
    FIT,

    /** 等比放大到蓋滿，超出的裁掉。 */
    FILL,
}

/** 一個輸出這一刻該畫什麼。不可變；要改就整份換（[LiveCompositor.setScene]）。 */
data class SceneSnapshot(
    /** 由下往上畫。 */
    val layers: List<SceneLayer>,
    /** 沒被任何圖層蓋到的地方的顏色（ARGB）。 */
    val backgroundColor: Int = 0xFF000000.toInt(),
)

sealed interface SceneLayer {
    val rect: NormRect
    val alpha: Float
}

/**
 * 遊戲畫面。
 *
 * @param blurredBackdrop 直式版面用：先把遊戲畫面放大模糊鋪滿整張畫布當底，再把清楚的那張放在 [rect]
 */
data class GameLayer(
    override val rect: NormRect,
    val fit: GameFit = GameFit.FIT,
    val blurredBackdrop: Boolean = false,
    override val alpha: Float = 1f,
) : SceneLayer

/** 鏡頭小窗。鏡頭畫面一律等比放大蓋滿 [rect]。沒有鏡頭輸入時這一層不畫。 */
data class CameraLayer(
    override val rect: NormRect,
    val shape: CameraShape,
    val mirror: Boolean,
    /** 邊框粗細佔畫布短邊的比例，0 不畫。 */
    val borderWidth: Float = 0f,
    val borderColor: Int = 0xFFFFFFFF.toInt(),
    override val alpha: Float = 1f,
) : SceneLayer

/**
 * 點陣圖圖層：場景卡片、浮水印、圖片與文字、聊天室、alert 都是先在 CPU 畫成 Bitmap 再交進來。
 *
 * 合成器只在 ([id], [version]) 變了才重新上傳紋理（docs/28 §8.1 第 3 點），所以內容沒變就沿用
 * 同一個 version。Bitmap 交進來之後呼叫端不可以再改它或 recycle 它，直到同 id 換了新版本或圖層移除。
 */
data class BitmapLayer(
    val id: String,
    val version: Long,
    val bitmap: Bitmap,
    override val rect: NormRect,
    override val alpha: Float = 1f,
) : SceneLayer

/** 螢幕那一路畫什麼。 */
enum class DisplayMode {
    /** 邊玩邊播：只畫遊戲畫面，拉滿整個 Surface（比例由 SurfaceView 的尺寸負責），不含任何疊層。 */
    GAME_ONLY,

    /** 純淨模式的預覽：畫指定輸出的合成結果，等比置中，低幀率就好。 */
    PROGRAM,
}

/**
 * GL 合成器（docs/28 §7.2）。
 *
 * 一條專用 GL 執行緒、一個 EGL context。輸入是遊戲畫面與鏡頭兩張外部紋理加若干點陣圖；
 * 輸出是螢幕與 0 到 2 個編碼器的 input surface。
 *
 * 兩條出幀規則（都是硬要求）：
 * 1. **螢幕優先**：遊戲的新畫格一到就先畫螢幕並 swap，不等編碼器；螢幕那一路不排進 vsync
 *    （swap interval 0，跟現有的 `GlVideoRenderer` 一致）。
 * 2. **編碼器固定節拍**：每個輸出按自己的 fps 定時取「最新的一張」來畫，並用
 *    `eglPresentationTimeANDROID` 標上時間（`System.nanoTime()`）。主機掉幀、畫面被封鎖、
 *    切場景時照樣出幀。畫不完就跳過這一拍，不排隊。
 *
 * 所有方法可在任何執行緒呼叫，內部自己切到 GL 執行緒。
 */
interface LiveCompositor {

    /** 給遊戲解碼器綁的 Surface。整個合成器的生命週期內不變。 */
    val gameInputSurface: Surface

    /** 解碼器實際輸出的尺寸；決定遊戲圖層的比例。 */
    fun setGameVideoSize(width: Int, height: Int)

    /**
     * 開一個鏡頭輸入並回傳給 CameraX 用的 Surface。重複呼叫回傳同一個。
     *
     * 合成器已釋放、GL 出錯或等 GL 執行緒逾時時回 null，**不丟例外**；呼叫端當成開鏡頭失敗。
     *
     * @param rotationDegrees 鏡頭畫面要順時針轉幾度才是正的（0／90／180／270）
     */
    fun openCameraInput(width: Int, height: Int, rotationDegrees: Int): Surface?

    fun closeCameraInput()

    /**
     * 換螢幕 Surface 或顯示模式。null 表示現在沒有螢幕可畫，編碼器那幾路照常。
     *
     * **[surface] 為 null 時必須同步**：返回前舊螢幕的 EGL window surface 已經銷毀（在 GL 執行緒上做、
     * 呼叫端等它做完，要有逾時保護）。呼叫端接著會把別的生產者接到同一個 Surface。
     */
    fun setDisplay(surface: Surface?, mode: DisplayMode, programOutputId: String? = null)

    /**
     * 新增一個編碼器輸出。
     *
     * @param surface 編碼器的 input surface
     * @param onFrameDropped 這一拍來不及畫被跳過時呼叫（統計掉幀用），在 GL 執行緒上
     */
    fun addOutput(id: String, surface: Surface, size: CanvasSize, fps: Int, onFrameDropped: (() -> Unit)? = null)

    /** 改某個輸出的幀率（發熱降級用），不重建。 */
    fun setOutputFps(id: String, fps: Int)

    fun removeOutput(id: String)

    /** 換某個輸出的場景。下一拍生效。 */
    fun setScene(outputId: String, scene: SceneSnapshot)

    /**
     * 整個合成器出了自己復原不了的錯（EGL context 掉了、遊戲輸入的 SurfaceTexture 壞了之類）。
     * 在 GL 執行緒上呼叫。單一輸出壞掉走 [onOutputError]。
     */
    var onError: ((String) -> Unit)?

    /**
     * 單一輸出壞了（它的 EGL window surface 建不起來、swap 回 BAD_SURFACE、尺寸不合法）：那一路已經
     * 停掉並從合成器移除，其他輸出與螢幕照常。在 GL 執行緒上呼叫，但跟 [onError] 一樣是另外 post
     * 出去的，回呼裡可以直接 [removeOutput] 或 [release]。
     *
     * 為 null 時退回 [onError]（還沒接這條的呼叫端行為不變）。預設實作不存值、永遠回 null：
     * 沒實作這條的合成器所有錯都走 [onError]。
     */
    var onOutputError: ((outputId: String, message: String) -> Unit)?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") value) {}

    /** 釋放全部 GL 與 EGL 資源。呼叫前解碼器必須先從 [gameInputSurface] 解除。 */
    fun release()
}

/** 建不起來（EGL 設定失敗、shader 編不過）就回 null，引擎回報 PIPELINE_UNAVAILABLE。 */
interface LiveCompositorFactory {
    fun create(): LiveCompositor?
}

data class VideoEncodeSpec(
    val size: CanvasSize,
    val fps: Int,
    val bitrateKbps: Int,
    /** 關鍵影格間隔（秒）。各平台都要 2 秒。 */
    val keyFrameIntervalSec: Int = 2,
)

/** 編碼器的輸出。兩個回呼都在編碼器自己的執行緒上。 */
interface VideoEncoderCallback {

    /** 拿到參數集（開始時一次；有些編碼器改碼率後會再給一次）。 */
    fun onConfig(config: VideoTrackConfig)

    /**
     * 一個存取單元，Annex-B（含起始碼），不含參數集。
     *
     * @param data 只在這次呼叫期間有效，要留就自己拷
     * @param ptsUs 微秒，`System.nanoTime() / 1000` 的時間軸，跟音訊同一把尺
     */
    fun onSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean)

    fun onError(message: String)
}

/**
 * H.264 硬體編碼器（docs/28 §7.3）：Surface 輸入、CBR、不用 B 幀。
 *
 * profile 依系統版本選：API 29 以上依序試 High、Main、不指定；API 26 到 28 沒辦法關 B 幀，
 * 只用 Baseline（Main／High 在這幾版會自己開 B 幀，而下游假設 PTS 等於 DTS）。profile 一律配 level，
 * 舊式編碼器讀到 profile 卻沒有 level 會設定失敗。
 */
interface LiveVideoEncoder {

    /** 交給 [LiveCompositor.addOutput] 的 Surface。[start] 之前就拿得到。 */
    val inputSurface: Surface

    val spec: VideoEncodeSpec

    fun start()

    /** 即時改碼率（自適應碼率用），不重建。 */
    fun setBitrateKbps(kbps: Int)

    /** 下一張出關鍵影格（推流重連後、錄影開始時）。 */
    fun requestKeyFrame()

    fun stop()
}

/** 這台裝置建不起指定規格的編碼器就回 null。 */
interface LiveVideoEncoderFactory {
    fun create(spec: VideoEncodeSpec, callback: VideoEncoderCallback): LiveVideoEncoder?

    /** 這台裝置能不能同時開兩路這種規格的編碼（雙格式用，docs/28 §8.1 第 5 點）。 */
    fun supportsConcurrent(first: VideoEncodeSpec, second: VideoEncodeSpec): Boolean
}
