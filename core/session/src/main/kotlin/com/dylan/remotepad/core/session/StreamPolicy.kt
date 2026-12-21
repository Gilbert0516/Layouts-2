package com.dylan.remotepad.core.session

/**
 * Pro 狀態來源。
 *
 * M0 只有永遠 false 的 [Free]；M1 由 corekit 的 ProManager 實作這個介面注進來（04 §2.2 規則 4）。
 */
interface ProStateProvider {
    val isPro: Boolean

    companion object {
        /** 永遠未購買。 */
        val Free: ProStateProvider = object : ProStateProvider {
            override val isPro: Boolean get() = false
        }
    }
}

/**
 * 付費牆的來源代號（04 §5.5、13 §4.4）。
 *
 * 放在 core-session 而不是 app 的 `ProAccess`：feature 模組看不到 app 的 ProAccess，
 * 但串流頁要能自己判斷「這個功能是不是 Pro」並在未解鎖時要求開付費牆。代號是兩個模組
 * 之間的契約，寫在共用層才不會兩邊各寫一份字串。
 */
object PaywallSource {
    /** 畫質選單選到 Pro 檔位。 */
    const val QUALITY: String = "quality"

    /** 開啟外網連線。 */
    const val REMOTE: String = "remote"

    /** Android TV 首次串流。 */
    const val TV: String = "tv"

    /** 設定頁的 Pro 入口。 */
    const val SETTINGS: String = "settings"

    /**
     * 串流中接管外接顯示（13 §4.4）。
     *
     * 刻意不與 [TV] 共用：兩者的使用者畫像與轉化率完全不同（TV 是自己家的第二台電視，
     * 外接顯示是別人家或旅館的電視），混在一起讀不出東西。
     */
    const val EXTERNAL_DISPLAY: String = "external_display"

    // ---- 直播助手（docs/28 §9.7）：每個功能各報自己的來源，付費牆轉化要分得出是哪一項帶來的 ----
    // `live_hq`（直播畫質）2026-11-16 起不收費，代號一併拿掉；後台舊資料裡的 live_hq 是那之前的

    /** 同播第二個平台、雙格式。 */
    const val LIVE_SIMULCAST: String = "live_simulcast"

    /** 直式版面。 */
    const val LIVE_VERTICAL: String = "live_vertical"

    /** 鏡頭小窗、圖片與文字圖層、聊天室疊加、alert。 */
    const val LIVE_OVERLAYS: String = "live_overlays"

    /** 精彩回放。 */
    const val LIVE_REPLAY: String = "live_replay"

    /** 關掉浮水印。 */
    const val LIVE_WATERMARK: String = "live_watermark"

    /** 試用結束的總結頁（入口型，不對應單一功能）。 */
    const val LIVE_TRIAL_END: String = "live_trial_end"
}

/**
 * 外接顯示的付費判定（13 §4.4）。
 *
 * 與 [StreamPolicy.requiresPro] 的差別：TV 是**形態**，在建立會話時就能擋下；外接顯示是
 * 串流跑到一半才接上線，擋不在會話層。未購買時我們不建立 `Presentation`，系統鏡像照常
 * 工作——使用者仍然在電視上看得到畫面**和虛擬手柄**，只是沒有「手機畫手柄、電視畫純遊戲」
 * 的分離。免費層因此不是被擋死，而是少了一階體驗。
 *
 * 06 §9 要求付費點的硬約束落在 core-session 而不是 UI，本物件就是這個判定的單一真源；
 * 執行點在 feature-stream 的 Surface 移交處，因為外接顯示的本質是「Surface 給誰」，
 * UI 層不給就是不給，沒有像畫質那樣可以繞過 UI 直接拿到的路徑（13 §4.4 有記錄這個差異）。
 */
object ExternalDisplayPolicy {

    /**
     * 能不能接管外接螢幕。收費且未購買才 false，畫面留在手機上、外接交給系統鏡像。
     *
     * @param gates 功能目錄（17 D10）；預設 [ProGates.Current]，現在外接顯示免費，恆 true。
     */
    fun canTakeOver(proState: ProStateProvider, gates: ProGates = ProGates.Current): Boolean =
        gates.unlocked(ProFeature.EXTERNAL_DISPLAY, proState)

    /**
     * 這個形態要不要偵測外接顯示。
     *
     * TV 本身就是接在電視上的，再去找「外接螢幕」只會把自己的主畫面認成外接。
     */
    fun supports(formFactor: FormFactor): Boolean = formFactor != FormFactor.TV
}

/**
 * 免費層畫質上限，來自 Remote Config `free_stream_max_profile`（04 §4.6），格式如 `720p30`、`1080p60`。
 * 解析不了一律回 [Default]，永遠不會因為遠端值壞掉而放寬或收得比 360p 還緊。
 */
data class FreeTierCap(
    val resolution: VideoResolution,
    val maxFps: Int,
) {
    val maxBitrateKbps: Int get() = resolution.bitrateKbps

    companion object {
        val Default: FreeTierCap = FreeTierCap(VideoResolution.RES_720P, 30)

        private val pattern = Regex("""^\s*(\d{3,4})p(\d{2})\s*$""", RegexOption.IGNORE_CASE)

        fun parse(text: String?): FreeTierCap {
            val match = text?.let(pattern::find) ?: return Default
            val height = match.groupValues[1].toIntOrNull() ?: return Default
            val fps = match.groupValues[2].toIntOrNull() ?: return Default
            val resolution = VideoResolution.entries.firstOrNull { it.height == height } ?: return Default
            if (fps != 30 && fps != 60) return Default
            return FreeTierCap(resolution, fps)
        }
    }
}

/**
 * 免費層畫質硬約束。
 *
 * 依 02 §9 與 04 §2.1，限制必須落在建立會話這一層，不能只藏 UI，
 * 因此 [RemoteSession] 一律讓 profile 先過 [enforce]。
 */
object StreamPolicy {

    /** 免費層預設解析度上限。 */
    val FreeMaxResolution: VideoResolution = FreeTierCap.Default.resolution

    /** 免費層預設影格率上限。 */
    const val FREE_MAX_FPS: Int = 30

    /** 免費層編碼格式（HEVC 為 Pro，01 §3）。 */
    val FreeCodec: VideoCodec = VideoCodec.H264

    /** 免費層預設位元率上限，等於 720p 預設值。 */
    val freeMaxBitrateKbps: Int get() = FreeMaxResolution.bitrateKbps

    /**
     * 畫質收費且未購買時把 profile 夾到免費層上限；畫質免費或已購買原樣回傳。
     *
     * @param cap 免費層上限，預設 720p30；Remote Config 可放寬或收緊（04 §4.6）。
     * @param gates 功能目錄（17 D10）；預設 [ProGates.Current]，現在畫質免費，一律原樣回傳。
     */
    fun enforce(
        profile: VideoProfile,
        proState: ProStateProvider,
        cap: FreeTierCap = FreeTierCap.Default,
        gates: ProGates = ProGates.Current,
    ): VideoProfile {
        if (gates.unlocked(ProFeature.QUALITY, proState)) return profile

        val overResolution = profile.width > cap.resolution.width || profile.height > cap.resolution.height
        val width = if (overResolution) cap.resolution.width else profile.width
        val height = if (overResolution) cap.resolution.height else profile.height
        val maxFps = if (profile.maxFps <= 0) cap.maxFps else minOf(profile.maxFps, cap.maxFps)
        val bitrate = if (profile.bitrateKbps <= 0) cap.maxBitrateKbps
        else minOf(profile.bitrateKbps, cap.maxBitrateKbps)

        return profile.copy(
            width = width,
            height = height,
            maxFps = maxFps,
            bitrateKbps = bitrate,
            codec = FreeCodec,
        )
    }

    /**
     * 這個形態的串流是不是整個鎖在 Pro 後面（01 §3：Android TV 串流曾為 Pro）。
     *
     * 手機的免費層是「降畫質」，TV 是「不給串流」：01 設計原則二的「付錢前看過畫面」已經由
     * 手機免費檔滿足（docs/11 D4），TV 上不再給免費檔。
     *
     * @param gates 功能目錄（17 D10）；預設 [ProGates.Current]，現在 TV 串流免費，恆 false。
     */
    fun requiresPro(formFactor: FormFactor, gates: ProGates = ProGates.Current): Boolean =
        formFactor == FormFactor.TV && gates.requiresPro(ProFeature.TV_STREAM)

    /** 能不能建立串流會話。TV 收費且未購買回 false，其餘一律 true（手機的限制由 [enforce] 處理）。 */
    fun canStartStream(formFactor: FormFactor, proState: ProStateProvider, gates: ProGates = ProGates.Current): Boolean =
        !requiresPro(formFactor, gates) || proState.isPro
}

/**
 * 這個形態的串流要先購買（06 §9：新付費點的硬約束在 core-session）。
 *
 * 由 [RemoteSession] 在建構時丟出，而不是默默建一個會失敗的會話：呼叫端要能分辨
 * 「需要付費」與「連線失敗」，前者該開付費牆，後者才該重試或開連線醫生。
 *
 * @param source 付費牆來源代號（[PaywallSource]）。
 */
class ProRequiredException(val source: String) :
    IllegalStateException("streaming on this device requires Pro (source=$source)")
