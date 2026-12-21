package com.dylan.remotepad.core.data.prefs

/** 可以序列化成單一字串的偏好值。 */
interface StorageKeyed {
    val storageKey: String
}

/** 串流解析度（01 §4.3）。 */
enum class StreamResolution(override val storageKey: String, val height: Int) : StorageKeyed {
    P360("360p", 360),
    P540("540p", 540),
    P720("720p", 720),
    P1080("1080p", 1080),
}

/** 串流幀率（01 §4.3）。 */
enum class StreamFps(override val storageKey: String, val value: Int) : StorageKeyed {
    FPS30("30", 30),
    FPS60("60", 60),
}

/** 視訊編碼（01 §4.3）。[mimeType] 給解碼器列舉用，與 core-session 的 VideoCodec 對應。 */
enum class StreamCodec(override val storageKey: String, val mimeType: String) : StorageKeyed {
    H264("h264", "video/avc"),
    HEVC("hevc", "video/hevc"),
    HEVC_HDR("hevc_hdr", "video/hevc"),
    ;

    val isHevc: Boolean get() = this != H264

    /** HDR 需要額外的能力檢查（02 §4），不是只有編碼對就行。 */
    val isHdr: Boolean get() = this == HEVC_HDR
}

/** 畫面比例（01 §4.3）。 */
enum class VideoScaling(override val storageKey: String) : StorageKeyed {
    FIT("fit"),
    STRETCH("stretch"),
    CROP("crop"),
}

/**
 * 效能疊層的樣式（Pro）。
 *
 * 詳細版八行數字佔掉手機橫屏左側一大塊（實機回饋「太大且不能調整」），所以預設是精簡的一行；
 * 要查「卡在網路還是這台裝置」的人再切回詳細。
 */
enum class PerformanceOverlayStyle(override val storageKey: String) : StorageKeyed {
    COMPACT("compact"),
    DETAILED("detailed"),
}

/**
 * 串流版面（01 §4.7）：虛擬手柄疊在畫面上，還是把畫面與手柄分開擺。
 *
 * [AUTO] 是預設：手機一律疊加（行為不變）；平板直向與摺疊機半開時分割；平板橫向仍疊加。
 * [SPLIT] 讓平板橫向也分割。實際採用哪一種由 feature-stream 依視窗尺寸與摺疊狀態決定。
 */
enum class StreamLayoutMode(override val storageKey: String) : StorageKeyed {
    AUTO("auto"),
    OVERLAY("overlay"),
    SPLIT("split"),
}

/**
 * 虛擬手柄顯示方式（01 §4.2）。
 *
 * [AUTO] 是預設：沒接實體手柄就顯示，接上就讓開；
 * [ALWAYS] 兩套同時在（實體手柄沒有的觸控板、MIC 仍然點得到）；
 * [HIDDEN] 永遠不畫。
 */
enum class PadVisibility(override val storageKey: String) : StorageKeyed {
    AUTO("auto"),
    ALWAYS("always"),
    HIDDEN("hidden"),
    ;

    /** 依目前是否接著實體手柄，決定這一刻要不要畫虛擬手柄。 */
    fun visibleWith(gamepadConnected: Boolean): Boolean = when (this) {
        AUTO -> !gamepadConnected
        ALWAYS -> true
        HIDDEN -> false
    }
}

/**
 * 串流頁用哪一套手柄佈局（15 §2.5、19 B2a）。
 *
 * 內建兩檔刻意**不存 layoutId**：存 id 的話使用者在編輯器 fork 出副本、
 * 或內建佈局改版換 id 之後，這個偏好就指向一個不存在的東西；存「哪一檔」則永遠解得開。
 * 沒有值代表「使用者從沒選過」，這時才套預設（串流頁 [COMPACT]、控制器頁照舊 Standard）。
 *
 * [CUSTOM] 是使用者自己的佈局，id 另存在 `InputPreferences.streamCustomLayoutId`。
 * 那個 id 可能已被刪掉，所以讀的一方解不開時一律退回 [COMPACT]，不改存檔。
 */
enum class StreamPadPreset(override val storageKey: String) : StorageKeyed {
    COMPACT("compact"),
    STANDARD("standard"),
    CUSTOM("custom"),
}

/** 外網連線方式（01 §4.4）。 */
enum class RemoteConnectMode(override val storageKey: String) : StorageKeyed {
    /** 透過線上服務的會話自動打洞。 */
    PSN_AUTO("psn_auto"),
    UPNP("upnp"),
    MANUAL("manual"),
}

/**
 * PSN 連線代理模式（設定 → 網路 → PSN 連線代理）。
 *
 * 只管 PSN 信令（token、session 管理、推播 WebSocket）走不走代理；遊戲串流的 UDP 一律直連，
 * 那條路由 core-net 的 `RemoteRouteResolver` 另外處理。
 *
 * [AUTO] 是預設：讀系統或 VPN 網路公布的 HTTP 代理，讀不到就直連——對沒有代理需求的人
 * 等於什麼都沒做。[MANUAL] 給「代理 App 開的是本機埠、沒有掛系統代理」的情境（Clash 的 7890 之類）。
 */
enum class PsnProxyMode(override val storageKey: String) : StorageKeyed {
    AUTO("auto"),
    OFF("off"),
    MANUAL("manual"),
}

/** 手動代理的協定。只收這兩種：本機代理 App 開出來的埠幾乎都是其中之一。 */
enum class PsnProxyType(override val storageKey: String) : StorageKeyed {
    HTTP("http"),
    SOCKS5("socks5"),
}

/** 上次使用的模式（01 §4.6 快速連線）。 */
enum class AppMode(override val storageKey: String) : StorageKeyed {
    CONTROLLER("controller"),
    STREAM("stream"),
}

/** 位元率：自動或手動指定 kbps（01 §4.3，手調範圍 2 到 50 Mbps）。 */
sealed interface BitrateMode {
    data object Auto : BitrateMode

    data class Manual(val kbps: Int) : BitrateMode

    companion object {
        const val MIN_KBPS: Int = 2_000
        const val MAX_KBPS: Int = 50_000
    }
}

/** 解碼器：自動挑選、只挑硬體、或指定名稱（01 §4.3、02 §4）。 */
sealed interface DecoderSelection {
    /** 低延遲硬體 → 任何硬體 → 軟體。 */
    data object Auto : DecoderSelection

    /** 只挑硬體；這台裝置沒有硬體解碼器時退回 [Auto]。 */
    data object Hardware : DecoderSelection

    /** 指定解碼器名稱；那個解碼器不在這台裝置上時退回 [Auto]。 */
    data class Named(val name: String) : DecoderSelection
}

/**
 * 偏好值的序列化。
 *
 * 抽成純函式是為了能在 JVM 單測直接驗往返與容錯，不必起 DataStore。
 * 讀到未知值一律回預設值，避免舊版寫入或人為改檔把 app 卡住。
 */
object PreferenceCodec {

    fun encode(value: StorageKeyed): String = value.storageKey

    /** 依 [storageKey] 還原 enum，找不到回 [default]。 */
    fun <T> decode(raw: String?, values: Array<T>, default: T): T where T : Enum<T>, T : StorageKeyed =
        values.firstOrNull { it.storageKey == raw } ?: default

    fun encodeBitrate(mode: BitrateMode): String = when (mode) {
        BitrateMode.Auto -> BITRATE_AUTO
        is BitrateMode.Manual -> "$BITRATE_MANUAL_PREFIX${mode.kbps}"
    }

    fun decodeBitrate(raw: String?): BitrateMode {
        if (raw == null || raw == BITRATE_AUTO) return BitrateMode.Auto
        if (!raw.startsWith(BITRATE_MANUAL_PREFIX)) return BitrateMode.Auto
        val kbps = raw.removePrefix(BITRATE_MANUAL_PREFIX).toIntOrNull() ?: return BitrateMode.Auto
        return BitrateMode.Manual(kbps.coerceIn(BitrateMode.MIN_KBPS, BitrateMode.MAX_KBPS))
    }

    fun encodeDecoder(selection: DecoderSelection): String = when (selection) {
        DecoderSelection.Auto -> DECODER_AUTO
        DecoderSelection.Hardware -> DECODER_HARDWARE
        is DecoderSelection.Named -> "$DECODER_NAMED_PREFIX${selection.name}"
    }

    fun decodeDecoder(raw: String?): DecoderSelection {
        if (raw == null || raw == DECODER_AUTO) return DecoderSelection.Auto
        if (raw == DECODER_HARDWARE) return DecoderSelection.Hardware
        if (!raw.startsWith(DECODER_NAMED_PREFIX)) return DecoderSelection.Auto
        val name = raw.removePrefix(DECODER_NAMED_PREFIX)
        return if (name.isBlank()) DecoderSelection.Auto else DecoderSelection.Named(name)
    }

    private const val BITRATE_AUTO = "auto"
    private const val BITRATE_MANUAL_PREFIX = "manual:"
    private const val DECODER_AUTO = "auto"
    private const val DECODER_HARDWARE = "hardware"
    private const val DECODER_NAMED_PREFIX = "name:"
}
