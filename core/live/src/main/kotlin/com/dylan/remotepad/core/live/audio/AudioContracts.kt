package com.dylan.remotepad.core.live.audio

import com.dylan.remotepad.core.live.output.AudioTrackConfig
import java.nio.ByteBuffer

/**
 * 音訊這一段的契約（docs/28 §7.4）：遊戲聲的 PCM 分路加麥克風，混成一軌 AAC。
 */

/**
 * 一路可以輪詢的 PCM16（little-endian、聲道交錯）。
 *
 * 遊戲聲的實作包住 core-session 的原生分路；讀取端是混音執行緒。
 */
interface PcmSource {
    /**
     * 目前的格式。**會變**：主機的音訊格式還沒到之前兩個值都是 0（這時 [read] 回 0），
     * 主機中途也可能換格式，讀取端每次讀之前重看一次。
     */
    val sampleRate: Int
    val channels: Int

    /**
     * 不阻塞。把目前有的資料寫進 [dst]（從 position 寫到 limit 為止），回傳寫了幾個位元組；
     * 沒資料回 0。回傳值一定是 `2 * channels` 的倍數。[dst] 的 position 會往後推寫入的位元組數。
     */
    fun read(dst: ByteBuffer): Int

    /** 不再讀了。分路關掉後原生熱路徑不再多寫一份。 */
    fun close()
}

/** 0 到 1 的峰值。 */
data class AudioLevels(val game: Float = 0f, val mic: Float = 0f)

/** AAC 輸出。回呼在混音執行緒上。 */
interface AudioEncoderCallback {

    fun onConfig(config: AudioTrackConfig)

    /**
     * 一個 AAC 幀（raw，不含 ADTS）。
     *
     * @param data 只在這次呼叫期間有效
     * @param ptsUs 微秒，`System.nanoTime() / 1000` 的時間軸，跟視訊同一把尺
     */
    fun onSample(data: ByteBuffer, ptsUs: Long)

    fun onError(message: String)
}

/**
 * 混音加 AAC 編碼（docs/28 §7.4）。輸出固定 48 kHz 立體聲 AAC-LC。
 *
 * 由牆上時間驅動而不是由遊戲聲驅動：主機那一路斷了、沒開麥克風，照樣按節拍出靜音幀，
 * 直播的音軌不能有洞。PTS 以第一幀的 `nanoTime` 當錨點、之後按累計取樣數推算；
 * 來源的資料量與牆上時間漂開時，在來源那一側補零或丟取樣，輸出時間軸不動。
 */
interface LiveAudioPipeline {

    /** 換遊戲聲來源；null 表示沒有（輸出靜音）。舊來源由呼叫端自己關。 */
    fun setGameSource(source: PcmSource?)

    /**
     * 麥克風幀：48 kHz 單聲道 PCM16。在擷取執行緒上呼叫，返回前要拷走。
     * 一段時間沒有新幀就當麥克風停了，混音補零。
     */
    fun pushMicFrame(frame: ShortArray)

    /** 增益 0 到 2；設 0 等於靜音。可在任何執行緒設，下一幀生效並做短暫漸變避免爆音。 */
    fun setGains(game: Float, mic: Float)

    /** 最近一段的峰值，給音量表用。 */
    fun levels(): AudioLevels

    fun start(callback: AudioEncoderCallback)

    fun stop()
}

interface LiveAudioPipelineFactory {
    fun create(bitrateKbps: Int = 160): LiveAudioPipeline
}
