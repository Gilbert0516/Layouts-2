package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StreamPolicyTest {

    private val free = ProStateProvider.Free
    private val pro = object : ProStateProvider {
        override val isPro: Boolean = true
    }

    /**
     * 擋人的路徑（17 D10 之前的行為）：既有功能現在全部免費，[ProGates.Current] 什麼都不擋，
     * 所以驗「免費層會夾」「TV 未購買被拒」「外接顯示要 Pro」時一律明確傳全部收費的目錄。
     */
    private val gated = ProGates.All

    /**
     * 付費期裝進來的身分（17 D9）：`CorekitProState` 對安裝時間早於截止時刻的人回的就是一個恆為
     * true 的 [ProStateProvider]，不碰 corekit 的 ProManager。本檔是 JVM 單測、沒有 Context，
     * 所以用同語意的 provider 代替；驗的是「PAID 下三個硬約束全部放行」。
     */
    private val paidEdition = object : ProStateProvider {
        override val isPro: Boolean get() = true
    }

    @Test
    fun `free tier is clamped to 720p 30fps h264 when gated`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265)
        val actual = StreamPolicy.enforce(requested, free, gates = gated)

        assertEquals(1280, actual.width)
        assertEquals(720, actual.height)
        assertEquals(30, actual.maxFps)
        assertEquals(VideoCodec.H264, actual.codec)
        assertEquals(VideoResolution.RES_720P.bitrateKbps, actual.bitrateKbps)
    }

    @Test
    fun `free tier keeps a profile that is already below the cap when gated`() {
        val requested = VideoProfile.preset(VideoResolution.RES_540P, VideoFps.FPS_30)
        assertEquals(requested, StreamPolicy.enforce(requested, free, gates = gated))
    }

    @Test
    fun `free tier never raises the bitrate above the 720p default when gated`() {
        val requested = VideoProfile(1280, 720, 30, 50_000, VideoCodec.H264)
        assertEquals(10_000, StreamPolicy.enforce(requested, free, gates = gated).bitrateKbps)
    }

    @Test
    fun `free tier repairs zero values when gated`() {
        val actual = StreamPolicy.enforce(VideoProfile(1280, 720, 0, 0, VideoCodec.H264), free, gates = gated)
        assertEquals(30, actual.maxFps)
        assertEquals(10_000, actual.bitrateKbps)
    }

    @Test
    fun `pro tier passes through untouched even when gated`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265_HDR)
        assertEquals(requested, StreamPolicy.enforce(requested, pro, gates = gated))
    }

    /**
     * 免費層硬約束的驗收條件（04 §3.2）：使用者的偏好可以寫成 1080p／60fps
     * （畫質頁被擋下時不寫，但舊版偏好或手動改檔都可能留下這個值），
     * 畫質收費且未購買時建立會話仍然只能拿到 720p30 H.264（02 §9：限制在會話層，不只藏 UI）。
     */
    @Test
    fun `preferences asking for 1080p60 still build a 720p30 session when gated and not purchased`() {
        val fromPreferences = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265)
        val session = RemoteSession(
            connectInfo = ConnectInfo(
                host = "192.0.2.10",
                isPs5 = true,
                registKey = ByteArray(16),
                morning = ByteArray(16),
                videoProfile = fromPreferences,
                mode = SessionMode.STREAM,
            ),
            proState = free,
            gates = gated,
        )

        assertEquals(1280, session.videoProfile.width)
        assertEquals(720, session.videoProfile.height)
        assertEquals(30, session.videoProfile.maxFps)
        assertEquals(VideoCodec.H264, session.videoProfile.codec)
        assertEquals(VideoResolution.RES_720P.bitrateKbps, session.videoProfile.bitrateKbps)
    }

    /** 同樣的偏好，已購買時原樣送進會話。 */
    @Test
    fun `preferences asking for 1080p60 build a 1080p60 session once purchased when gated`() {
        val fromPreferences = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60)
        val session = RemoteSession(
            connectInfo = ConnectInfo(
                host = "192.0.2.10",
                isPs5 = true,
                registKey = ByteArray(16),
                morning = ByteArray(16),
                videoProfile = fromPreferences,
                mode = SessionMode.STREAM,
            ),
            proState = pro,
            gates = gated,
        )

        assertEquals(fromPreferences, session.videoProfile)
    }

    @Test
    fun `only tv streaming requires pro when gated`() {
        assertEquals(false, StreamPolicy.requiresPro(FormFactor.PHONE, gated))
        assertEquals(true, StreamPolicy.requiresPro(FormFactor.TV, gated))
    }

    @Test
    fun `tv cannot start a stream until purchased while phone always can when gated`() {
        assertFalse(StreamPolicy.canStartStream(FormFactor.TV, free, gated))
        assertTrue(StreamPolicy.canStartStream(FormFactor.TV, pro, gated))
        assertTrue(StreamPolicy.canStartStream(FormFactor.PHONE, free, gated))
        assertTrue(StreamPolicy.canStartStream(FormFactor.PHONE, pro, gated))
    }

    /**
     * TV 付費點的驗收條件（01 §3、06 §9）：TV 串流收費且未購買時會話層直接拒絕，
     * 而且丟的是能分辨出「要開付費牆」的例外，不是一個會連線失敗的會話。
     */
    @Test
    fun `tv stream session is refused with a paywall source when gated and not purchased`() {
        val error = assertFailsWith<ProRequiredException> {
            RemoteSession(
                connectInfo = connectInfo(SessionMode.STREAM),
                proState = free,
                formFactor = FormFactor.TV,
                gates = gated,
            )
        }
        assertEquals(PaywallSource.TV, error.source)
    }

    @Test
    fun `tv stream session is built once purchased when gated`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60)
        val session = RemoteSession(
            connectInfo = connectInfo(SessionMode.STREAM, requested),
            proState = pro,
            formFactor = FormFactor.TV,
            gates = gated,
        )
        assertEquals(requested, session.videoProfile)
    }

    /** 控制器模式不受 TV 付費點影響。 */
    @Test
    fun `controller session ignores the tv paywall when gated`() {
        RemoteSession(
            connectInfo = connectInfo(SessionMode.CONTROLLER),
            proState = free,
            formFactor = FormFactor.TV,
            gates = gated,
        )
    }

    /** 沒帶形態的舊呼叫端等同手機：免費仍然建得起來（只被夾畫質）。 */
    @Test
    fun `default form factor keeps the phone free tier when gated`() {
        val session = RemoteSession(connectInfo = connectInfo(SessionMode.STREAM), proState = free, gates = gated)
        assertEquals(720, session.videoProfile.height)
    }

    private fun connectInfo(
        mode: SessionMode,
        profile: VideoProfile = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60),
    ) = ConnectInfo(
        host = "192.0.2.10",
        isPs5 = true,
        registKey = ByteArray(16),
        morning = ByteArray(16),
        videoProfile = profile,
        mode = mode,
    )

    @Test
    fun `preset table matches upstream values`() {
        assertEquals(VideoProfile(640, 360, 30, 2000, VideoCodec.H264), VideoProfile.preset(VideoResolution.RES_360P, VideoFps.FPS_30))
        assertEquals(VideoProfile(960, 540, 30, 6000, VideoCodec.H264), VideoProfile.preset(VideoResolution.RES_540P, VideoFps.FPS_30))
        assertEquals(VideoProfile(1280, 720, 60, 10_000, VideoCodec.H264), VideoProfile.preset(VideoResolution.RES_720P, VideoFps.FPS_60))
        assertEquals(VideoProfile(1920, 1080, 60, 15_000, VideoCodec.H264), VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60))
    }

    // ---- 外接顯示（13 §4.4）----

    /** 外接顯示收費且未購買時不接管：畫面留在手機上，外接交給系統鏡像。 */
    @Test
    fun `external display take over needs pro when gated`() {
        assertFalse(ExternalDisplayPolicy.canTakeOver(free, gated))
        assertTrue(ExternalDisplayPolicy.canTakeOver(pro, gated))
    }

    /** TV 本身就接在電視上，不去找「外接螢幕」，否則會把自己的主畫面認成外接。 */
    @Test
    fun `external display is not detected on tv`() {
        assertFalse(ExternalDisplayPolicy.supports(FormFactor.TV))
        assertTrue(ExternalDisplayPolicy.supports(FormFactor.PHONE))
    }

    /** 付費牆來源不與 TV 共用：兩者的使用者畫像不同，混在一起讀不出轉化。 */
    @Test
    fun `external display has its own paywall source`() {
        assertNotEquals(PaywallSource.TV, PaywallSource.EXTERNAL_DISPLAY)
    }

    // ---- 現在的預設目錄（17 D10）：既有功能全部免費 ----

    /** 沒買也不夾，連 HEVC HDR 都原樣送；Remote Config 把免費上限收再緊也一樣。 */
    @Test
    fun `current gates never clamp a free user`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265_HDR)
        assertEquals(requested, StreamPolicy.enforce(requested, free))
        assertEquals(requested, StreamPolicy.enforce(requested, free, FreeTierCap(VideoResolution.RES_360P, 30)))
    }

    @Test
    fun `current gates let a free tv start a stream`() {
        assertFalse(StreamPolicy.requiresPro(FormFactor.TV))
        assertTrue(StreamPolicy.canStartStream(FormFactor.TV, free))
        assertTrue(StreamPolicy.canStartStream(FormFactor.PHONE, free))
    }

    /** 會話層同樣不丟 ProRequiredException，profile 也不夾。 */
    @Test
    fun `current gates build an unclamped tv stream session for a free user`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265_HDR)
        val session = RemoteSession(
            connectInfo = connectInfo(SessionMode.STREAM, requested),
            proState = free,
            formFactor = FormFactor.TV,
        )
        assertEquals(requested, session.videoProfile)
    }

    @Test
    fun `current gates let a free user take over an external display`() {
        assertTrue(ExternalDisplayPolicy.canTakeOver(free))
    }

    // ---- 付費下載版（17 D2、批次 1）----

    /**
     * 付費版的驗收條件之一（17 §6-1）：畫質完全不夾。
     *
     * 這一條比「Pro 身分不夾」多一層意義：付費版的 `relaypad.edition` 沒接上時
     * `ProStateProvider` 會退回 ProManager 的 false，使用者付了錢卻只拿到 720p30 H.264，
     * 而畫面上不會有任何錯誤——所以硬約束這一層要有測試守著。用全部收費的目錄驗，
     * 日後重新收費時付費版也不能被夾。
     */
    @Test
    fun `paid edition never clamps the profile`() {
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60, VideoCodec.H265_HDR)
        assertEquals(requested, StreamPolicy.enforce(requested, paidEdition, gates = gated))
        // Remote Config 把免費上限收得再緊也不影響付費版
        assertEquals(
            requested,
            StreamPolicy.enforce(requested, paidEdition, FreeTierCap(VideoResolution.RES_360P, 30), gated),
        )
    }

    /** 付費版沒有付費牆，TV 與手機都建得起會話。 */
    @Test
    fun `paid edition can always start a stream`() {
        assertTrue(StreamPolicy.canStartStream(FormFactor.TV, paidEdition, gated))
        assertTrue(StreamPolicy.canStartStream(FormFactor.PHONE, paidEdition, gated))
        // 會話層也不能丟 ProRequiredException：TV 首次串流不再進付費牆（17 §6-4）
        val requested = VideoProfile.preset(VideoResolution.RES_1080P, VideoFps.FPS_60)
        val session = RemoteSession(
            connectInfo = connectInfo(SessionMode.STREAM, requested),
            proState = paidEdition,
            formFactor = FormFactor.TV,
            gates = gated,
        )
        assertEquals(requested, session.videoProfile)
    }

    /** 付費版接管外接螢幕不必購買（13 §4.4 的判定同樣經 ProStateProvider）。 */
    @Test
    fun `paid edition can take over an external display`() {
        assertTrue(ExternalDisplayPolicy.canTakeOver(paidEdition, gated))
    }
}
