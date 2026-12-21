package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 串流畫質與畫面設定（01 §4.3）。
 *
 * 預設值就是免費檔：720p30、H.264、位元率自動、等比。
 * 免費層的上限由 core-session 在建立會話時強制，這裡只是使用者選擇（02 §9）。
 */
data class StreamSettings(
    val resolution: StreamResolution,
    val fps: StreamFps,
    val codec: StreamCodec,
    val bitrate: BitrateMode,
    val scaling: VideoScaling,
    val fsrEnabled: Boolean,
    val fsrSharpness: Float,
    val performanceOverlayEnabled: Boolean,
    val decoder: DecoderSelection,
) {
    companion object {
        val DEFAULT: StreamSettings = StreamSettings(
            resolution = StreamResolution.P720,
            fps = StreamFps.FPS30,
            codec = StreamCodec.H264,
            bitrate = BitrateMode.Auto,
            scaling = VideoScaling.FIT,
            fsrEnabled = false,
            fsrSharpness = DEFAULT_FSR_SHARPNESS,
            performanceOverlayEnabled = false,
            decoder = DecoderSelection.Auto,
        )

        /** 銳化可調範圍 0 到 2（02 §4）。 */
        const val MIN_FSR_SHARPNESS: Float = 0f
        const val MAX_FSR_SHARPNESS: Float = 2f
        const val DEFAULT_FSR_SHARPNESS: Float = 0.8f
    }
}

interface StreamPreferences {
    /** 一次取得全部設定；建立會話時用這個，避免逐項 collect。 */
    val settings: Flow<StreamSettings>

    val resolution: Flow<StreamResolution>
    val fps: Flow<StreamFps>
    val codec: Flow<StreamCodec>
    val bitrate: Flow<BitrateMode>
    val scaling: Flow<VideoScaling>

    val fsrEnabled: Flow<Boolean>
    val fsrSharpness: Flow<Float>
    val performanceOverlayEnabled: Flow<Boolean>

    /** 效能疊層樣式；不屬於會話參數，所以不放進 [StreamSettings]。 */
    val performanceOverlayStyle: Flow<PerformanceOverlayStyle>
    val decoder: Flow<DecoderSelection>

    /** 精簡串流模式：只顯示畫面，不畫虛擬手柄（01 §4.3）。 */
    val minimalMode: Flow<Boolean>

    /**
     * 離開 app 時縮成小窗繼續串流（01 §4.3 PiP，Pro 權益）。
     *
     * 預設開：買了 Pro 的人不用再找這個開關。免費使用者這個值不生效，串流頁看 Pro 狀態決定。
     */
    val pipOnLeave: Flow<Boolean>

    /** 串流版面：自動／疊加／分割（01 §4.7）。 */
    val layoutMode: Flow<StreamLayoutMode>

    /**
     * 外接顯示的首次提示卡是不是已經看過（13 §5.1）。
     *
     * 那張卡片第一行講的是「把電視切到遊戲模式」——電視自己的影像處理是整條鏈路上最大的
     * 一項延遲（普通模式 60 到 120ms，遊戲模式 10 到 30ms），而使用者一鍵就能解決。
     * 講一次就夠，之後每次接線都跳出來只會變成噪音。
     */
    val externalHintSeen: Flow<Boolean>

    suspend fun setResolution(value: StreamResolution)
    suspend fun setFps(value: StreamFps)
    suspend fun setCodec(value: StreamCodec)
    suspend fun setBitrate(value: BitrateMode)
    suspend fun setScaling(value: VideoScaling)
    suspend fun setFsrEnabled(enabled: Boolean)
    suspend fun setFsrSharpness(value: Float)
    suspend fun setPerformanceOverlayEnabled(enabled: Boolean)
    suspend fun setPerformanceOverlayStyle(value: PerformanceOverlayStyle)
    suspend fun setDecoder(value: DecoderSelection)
    suspend fun setMinimalMode(enabled: Boolean)
    suspend fun setPipOnLeave(enabled: Boolean)
    suspend fun setLayoutMode(value: StreamLayoutMode)

    suspend fun setExternalHintSeen(value: Boolean)

    /** 退回免費檔的預設值；降級時用。 */
    suspend fun resetToFreeProfile()

    companion object {
        const val DEFAULT_PIP_ON_LEAVE: Boolean = true
    }
}

@Singleton
class StreamPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : StreamPreferences {

    override val settings: Flow<StreamSettings> = store.data.map { it.toSettings() }.distinctUntilChanged()

    override val resolution: Flow<StreamResolution> = settings.map { it.resolution }.distinctUntilChanged()
    override val fps: Flow<StreamFps> = settings.map { it.fps }.distinctUntilChanged()
    override val codec: Flow<StreamCodec> = settings.map { it.codec }.distinctUntilChanged()
    override val bitrate: Flow<BitrateMode> = settings.map { it.bitrate }.distinctUntilChanged()
    override val scaling: Flow<VideoScaling> = settings.map { it.scaling }.distinctUntilChanged()
    override val fsrEnabled: Flow<Boolean> = settings.map { it.fsrEnabled }.distinctUntilChanged()
    override val fsrSharpness: Flow<Float> = settings.map { it.fsrSharpness }.distinctUntilChanged()
    override val performanceOverlayEnabled: Flow<Boolean> =
        settings.map { it.performanceOverlayEnabled }.distinctUntilChanged()
    override val performanceOverlayStyle: Flow<PerformanceOverlayStyle> = store.data.map {
        PreferenceCodec.decode(
            it[PreferenceKeys.STREAM_PERF_OVERLAY_STYLE],
            PerformanceOverlayStyle.entries.toTypedArray(),
            PerformanceOverlayStyle.COMPACT,
        )
    }.distinctUntilChanged()
    override val decoder: Flow<DecoderSelection> = settings.map { it.decoder }.distinctUntilChanged()

    override val minimalMode: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.STREAM_MINIMAL_MODE] ?: false
    }.distinctUntilChanged()

    override val pipOnLeave: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.STREAM_PIP_ON_LEAVE] ?: StreamPreferences.DEFAULT_PIP_ON_LEAVE
    }.distinctUntilChanged()

    override val externalHintSeen: Flow<Boolean> = store.data
        .map { it[PreferenceKeys.STREAM_EXTERNAL_HINT_SEEN] ?: false }
        .distinctUntilChanged()

    override val layoutMode: Flow<StreamLayoutMode> = store.data.map {
        PreferenceCodec.decode(
            it[PreferenceKeys.STREAM_LAYOUT_MODE],
            StreamLayoutMode.entries.toTypedArray(),
            StreamLayoutMode.AUTO,
        )
    }.distinctUntilChanged()

    override suspend fun setResolution(value: StreamResolution) {
        store.edit { it[PreferenceKeys.STREAM_RESOLUTION] = PreferenceCodec.encode(value) }
    }

    override suspend fun setFps(value: StreamFps) {
        store.edit { it[PreferenceKeys.STREAM_FPS] = PreferenceCodec.encode(value) }
    }

    override suspend fun setCodec(value: StreamCodec) {
        store.edit { it[PreferenceKeys.STREAM_CODEC] = PreferenceCodec.encode(value) }
    }

    override suspend fun setBitrate(value: BitrateMode) {
        store.edit { it[PreferenceKeys.STREAM_BITRATE] = PreferenceCodec.encodeBitrate(value) }
    }

    override suspend fun setScaling(value: VideoScaling) {
        store.edit { it[PreferenceKeys.STREAM_SCALING] = PreferenceCodec.encode(value) }
    }

    override suspend fun setFsrEnabled(enabled: Boolean) {
        store.edit { it[PreferenceKeys.STREAM_FSR_ENABLED] = enabled }
    }

    override suspend fun setFsrSharpness(value: Float) {
        val clamped = value.coerceIn(StreamSettings.MIN_FSR_SHARPNESS, StreamSettings.MAX_FSR_SHARPNESS)
        store.edit { it[PreferenceKeys.STREAM_FSR_SHARPNESS] = clamped }
    }

    override suspend fun setPerformanceOverlayEnabled(enabled: Boolean) {
        store.edit { it[PreferenceKeys.STREAM_PERF_OVERLAY] = enabled }
    }

    override suspend fun setPerformanceOverlayStyle(value: PerformanceOverlayStyle) {
        store.edit { it[PreferenceKeys.STREAM_PERF_OVERLAY_STYLE] = PreferenceCodec.encode(value) }
    }

    override suspend fun setDecoder(value: DecoderSelection) {
        store.edit { it[PreferenceKeys.STREAM_DECODER] = PreferenceCodec.encodeDecoder(value) }
    }

    override suspend fun setMinimalMode(enabled: Boolean) {
        store.edit { it[PreferenceKeys.STREAM_MINIMAL_MODE] = enabled }
    }

    override suspend fun setPipOnLeave(enabled: Boolean) {
        store.edit { it[PreferenceKeys.STREAM_PIP_ON_LEAVE] = enabled }
    }

    override suspend fun setLayoutMode(value: StreamLayoutMode) {
        store.edit { it[PreferenceKeys.STREAM_LAYOUT_MODE] = PreferenceCodec.encode(value) }
    }

    override suspend fun setExternalHintSeen(value: Boolean) {
        store.edit { it[PreferenceKeys.STREAM_EXTERNAL_HINT_SEEN] = value }
    }

    override suspend fun resetToFreeProfile() {
        val default = StreamSettings.DEFAULT
        store.edit {
            it[PreferenceKeys.STREAM_RESOLUTION] = PreferenceCodec.encode(default.resolution)
            it[PreferenceKeys.STREAM_FPS] = PreferenceCodec.encode(default.fps)
            it[PreferenceKeys.STREAM_CODEC] = PreferenceCodec.encode(default.codec)
            it[PreferenceKeys.STREAM_BITRATE] = PreferenceCodec.encodeBitrate(default.bitrate)
            it[PreferenceKeys.STREAM_FSR_ENABLED] = default.fsrEnabled
            it[PreferenceKeys.STREAM_PERF_OVERLAY] = default.performanceOverlayEnabled
        }
    }
}

private fun Preferences.toSettings(): StreamSettings {
    val default = StreamSettings.DEFAULT
    return StreamSettings(
        resolution = PreferenceCodec.decode(
            this[PreferenceKeys.STREAM_RESOLUTION],
            StreamResolution.entries.toTypedArray(),
            default.resolution,
        ),
        fps = PreferenceCodec.decode(
            this[PreferenceKeys.STREAM_FPS],
            StreamFps.entries.toTypedArray(),
            default.fps,
        ),
        codec = PreferenceCodec.decode(
            this[PreferenceKeys.STREAM_CODEC],
            StreamCodec.entries.toTypedArray(),
            default.codec,
        ),
        bitrate = PreferenceCodec.decodeBitrate(this[PreferenceKeys.STREAM_BITRATE]),
        scaling = PreferenceCodec.decode(
            this[PreferenceKeys.STREAM_SCALING],
            VideoScaling.entries.toTypedArray(),
            default.scaling,
        ),
        fsrEnabled = this[PreferenceKeys.STREAM_FSR_ENABLED] ?: default.fsrEnabled,
        fsrSharpness = (this[PreferenceKeys.STREAM_FSR_SHARPNESS] ?: default.fsrSharpness)
            .coerceIn(StreamSettings.MIN_FSR_SHARPNESS, StreamSettings.MAX_FSR_SHARPNESS),
        performanceOverlayEnabled = this[PreferenceKeys.STREAM_PERF_OVERLAY]
            ?: default.performanceOverlayEnabled,
        decoder = PreferenceCodec.decodeDecoder(this[PreferenceKeys.STREAM_DECODER]),
    )
}
