package com.dylan.remotepad.core.live.output

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

/**
 * 輸出這一段的契約（docs/28 §7.6）：編碼好的影音送去 RTMP、MP4 錄影、回放緩衝。
 */

/**
 * H.264 的參數集。[sps]／[pps] 是裸 NAL，不含起始碼。
 *
 * @param bitrateKbps 編碼端開播時的目標碼率；publisher 寫進 onMetaData 的 `videodatarate`，0 表示不寫。
 *   自適應碼率中途改碼率不會重發設定，所以這是「標稱值」，不是即時值。
 */
class VideoTrackConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val sps: ByteArray,
    val pps: ByteArray,
    val bitrateKbps: Int = 0,
)

/**
 * AAC-LC 的設定。[audioSpecificConfig] 就是 MediaCodec 給的 csd-0。
 *
 * @param bitrateKbps 編碼端的目標碼率；publisher 寫進 onMetaData 的 `audiodatarate`，0 表示不寫。
 */
class AudioTrackConfig(
    val sampleRate: Int,
    val channels: Int,
    val audioSpecificConfig: ByteArray,
    val bitrateKbps: Int = 0,
)

/**
 * 編碼後資料的去處。引擎把同一份資料依序餵給每一個 sink。
 *
 * 約定：
 * - 四個方法可能來自不同執行緒（視訊與音訊各一條），實作自己處理同步；都不可以長時間阻塞。
 * - `data` 只在呼叫期間有效，要排隊就自己拷。
 * - 視訊是 Annex-B（含起始碼、不含參數集），要 AVCC 的自己轉。
 * - `ptsUs` 是 `System.nanoTime() / 1000` 的時間軸，影音同一把尺；sink 自己減掉第一筆當零點。
 * - 設定可能在樣本之後才到另一軌的（音訊先好、視訊後好），sink 要等兩軌設定都到、
 *   並且從一張關鍵影格開始才真的寫出去。
 */
interface MediaSink {
    fun onVideoConfig(config: VideoTrackConfig)
    fun onAudioConfig(config: AudioTrackConfig)
    fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean)
    fun onAudioSample(data: ByteBuffer, ptsUs: Long)
}

/** 推流的目的地。[url] 是 `rtmp://` 或 `rtmps://` 的 ingest 位址（不含金鑰），[streamKey] 另給。 */
class StreamEndpoint(val url: String, val streamKey: String) {
    // 金鑰等於頻道的開播權，不能跑進 log（docs/28 §5.5）
    override fun toString(): String = "StreamEndpoint(url=$url, streamKey=***)"
}

data class PublishStatus(
    val phase: PublishPhase = PublishPhase.IDLE,
    val error: PublishError? = null,
)

data class PublishStats(
    /** 最近一秒實際送出的碼率。 */
    val sentKbps: Int = 0,
    /** 發送佇列裡最舊與最新樣本的時間差（毫秒）：上行跟不上時會一直長。 */
    val queuedMs: Int = 0,
    /** 佇列滿了被丟掉的視訊幀數（累計）。 */
    val droppedFrames: Long = 0,
    val sentBytes: Long = 0,
)

/**
 * 一條 RTMP／RTMPS 推流連線（docs/28 §7.6、§15.2：自己寫的純 Kotlin 實作）。
 *
 * 一個實例只連一次：[connect] → PUBLISHING → [close] 或失敗。重連由引擎建新的實例，
 * 並在新連線就緒後向編碼器要一張關鍵影格。
 *
 * 發送在自己的執行緒上，[MediaSink] 的四個方法只是把資料拷進佇列。佇列太深（預設超過 3 秒）
 * 時丟掉最舊的一組到下一張關鍵影格為止，並累計到 [PublishStats.droppedFrames]。
 */
interface RtmpPublisher : MediaSink {
    val status: StateFlow<PublishStatus>
    val stats: StateFlow<PublishStats>

    /**
     * 發送佇列把視訊丟到下一張關鍵影格之前、需要編碼器馬上補一張時呼叫（在送資料進來的那條執行緒上，
     * 多半是編碼器的回呼執行緒）。引擎接到 `LiveVideoEncoder.requestKeyFrame()`；沒接最多等一個 GOP（2 秒）。
     * 回呼裡不可以阻塞。
     */
    var onKeyFrameWanted: (() -> Unit)?

    /** 非同步開始連線與握手。 */
    fun connect(endpoint: StreamEndpoint)

    /** 送出 FCUnpublish／deleteStream 後關閉。冪等。 */
    fun close()
}

interface RtmpPublisherFactory {
    fun create(): RtmpPublisher
}

/**
 * 錄影結果（錄影與精彩回放共用）。檔案只有一份：API 29 起直接寫在 MediaStore 的 `Movies/Relaypad`
 * （[contentUri] 有值），API 26 到 28、或 MediaStore 建不了項目時寫在 app 專屬的 Movies 目錄（只有 [path]）。
 * [path] 與 [contentUri] 至少有一個不是 null。
 */
data class RecordingResult(
    /**
     * 檔案的絕對路徑。寫在 app 目錄時一定有；寫進 MediaStore 時是它回報的實際路徑，拿不到就是 null，
     * 這時只能用 [contentUri]。只拿來顯示「存在哪裡」，打開與分享一律用 [contentUri]。
     */
    val path: String?,
    /** MediaStore 的 content URI，分享與「打開」用；寫在 app 目錄時為 null。 */
    val contentUri: String?,
    val durationMs: Long,
    val sizeBytes: Long,
)

/**
 * MP4 錄影（docs/28 §7.6）。用 `MediaMuxer`，API 29 起開錄時就直接寫進 MediaStore（pending 項目、結束時才公開），
 * 26 到 28 寫 app 專屬的 Movies 目錄；不複製，只有一份（見 [RecordingResult]）。
 */
interface LiveRecorder : MediaSink {

    /** 開始寫檔。[baseName] 不含副檔名。回傳 false 表示開不了檔（空間不足等）。 */
    fun start(baseName: String): Boolean

    /**
     * 收尾並回傳結果；影音任一軌沒有樣本（很短的錄影）或收尾失敗時回 null 並刪掉檔案（MediaStore 項目一起刪）。
     * 會做檔案 I/O（寫 moov、更新 MediaStore），通常在一秒內，但不要在主執行緒上叫。
     */
    fun stop(): RecordingResult?

    /**
     * 錄影已停止寫入，之後要呼叫 [stop] 收尾（已錄的部分還能用）。空間不夠、寫入例外時參數是給 log 看的說明；
     * API 30 以下 MediaMuxer 的 4GB 上限快到時是常數 [ERROR_SIZE_LIMIT]，呼叫端可以據此另開一個檔續錄。
     */
    var onError: ((String) -> Unit)?

    companion object {
        /**
         * [onError] 的原因：舊系統（API 30 以下）的檔案大小上限到了，已停止寫入，不是空間不足也不是寫壞。
         * [stop] 會正常收尾這個檔；呼叫端要的話可以另建一個實例 [start] 新檔接著錄。
         */
        const val ERROR_SIZE_LIMIT = "size_limit"
    }
}

interface LiveRecorderFactory {
    fun create(): LiveRecorder
}

/**
 * 精彩回放的環形緩衝（docs/28 §7.6）：已編碼資料留最近一段在記憶體，[save] 時從最近的
 * 關鍵影格起寫成 MP4。
 */
interface ReplayBuffer : MediaSink {

    /** 存成檔案；資料不夠（還沒有關鍵影格）回 null。可在任何執行緒呼叫，會阻塞到寫完。 */
    fun save(baseName: String): RecordingResult?

    fun clear()
}

interface ReplayBufferFactory {
    fun create(seconds: Int = 30): ReplayBuffer
}
