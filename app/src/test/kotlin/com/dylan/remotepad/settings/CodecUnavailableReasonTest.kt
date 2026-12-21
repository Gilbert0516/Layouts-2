package com.dylan.remotepad.settings

import com.dylan.remotepad.core.data.prefs.StreamCodec
import com.dylan.remotepad.core.session.VideoCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 畫質頁編碼選項「為什麼不能選」的判定（02 §4）。
 *
 * 說明文字要跟原因對得上：螢幕不支援 HDR 卻寫「這台裝置不支援」，使用者會以為連 HEVC 都有問題；
 * 遠端關掉卻寫「不支援」，之後開回來使用者也不會再去看。
 */
class CodecUnavailableReasonTest {

    private val full = VideoCapability(h264 = true, hevc = true, hevcMain10 = true, displayHdr10 = true)
    private val noHevc = VideoCapability(h264 = true, hevc = false)
    private val noMain10 = VideoCapability(h264 = true, hevc = true, hevcMain10 = false, displayHdr10 = true)
    private val noHdrScreen = VideoCapability(h264 = true, hevc = true, hevcMain10 = true, displayHdr10 = false)

    private fun reason(codec: StreamCodec, capability: VideoCapability, hevcEnabled: Boolean = true) =
        QualityRules.unavailableReason(codec, capability, hevcEnabled)

    @Test
    fun `h264 is always available`() {
        assertNull(reason(StreamCodec.H264, noHevc, hevcEnabled = false))
    }

    @Test
    fun `everything is available on a full capability device`() {
        StreamCodec.entries.forEach { assertNull(reason(it, full)) }
    }

    @Test
    fun `remote config off wins over device capability`() {
        assertEquals(CodecUnavailableReason.REMOTE_DISABLED, reason(StreamCodec.HEVC, noHevc, hevcEnabled = false))
        assertEquals(CodecUnavailableReason.REMOTE_DISABLED, reason(StreamCodec.HEVC_HDR, full, hevcEnabled = false))
    }

    @Test
    fun `missing hevc decoder blames the device for both hevc options`() {
        assertEquals(CodecUnavailableReason.DEVICE, reason(StreamCodec.HEVC, noHevc))
        assertEquals(CodecUnavailableReason.DEVICE, reason(StreamCodec.HEVC_HDR, noHevc))
    }

    @Test
    fun `hdr without main10 blames the device and leaves hevc usable`() {
        assertNull(reason(StreamCodec.HEVC, noMain10))
        assertEquals(CodecUnavailableReason.DEVICE, reason(StreamCodec.HEVC_HDR, noMain10))
    }

    @Test
    fun `hdr without an hdr screen blames the screen`() {
        assertNull(reason(StreamCodec.HEVC, noHdrScreen))
        assertEquals(CodecUnavailableReason.SCREEN, reason(StreamCodec.HEVC_HDR, noHdrScreen))
    }
}
